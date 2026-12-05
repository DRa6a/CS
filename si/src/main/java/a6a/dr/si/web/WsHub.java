package a6a.dr.si.web;

import a6a.dr.si.auth.SessionStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * 内嵌 WebSocket 服务（RFC6455，只用 JDK 自带的类，不引第三方依赖）。
 *
 * <p>JDK 的 {@code HttpServer} 不能在 101 之后继续读写原始帧（响应流会被关掉），
 * 所以这里在 WebServer 的 HTTP 端口前面挂一层透明转发：普通 HTTP 请求原样转给
 * 内部的 HttpServer，{@code GET /ws} 且带 Upgrade 头的请求就地完成握手和帧收发。
 * 对外仍然只有一个端口，REST 行为不变。</p>
 *
 * <p>连接建立后先发 hello（带 startedAt），之后每秒把 entries / chat / playing /
 * players / events 五份 JSON 快照和上一次比较，变了才推。前端保留轮询做降级，
 * 这里出问题不影响 REST。</p>
 */
public final class WsHub {
	private static final Logger LOG = Logger.getLogger("Si-WebSocket");
	private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
	private static final String COOKIE_NAME = "si_session";
	private static final String[] KINDS = {"entries", "chat", "playing", "players", "events"};
	private static final int MAX_HEAD = 16 * 1024;
	private static final int MAX_FRAME = 1024 * 1024;

	/** WebServer 提供的上下文：鉴权、Origin 校验、五份 REST 同结构的 JSON 快照 */
	public interface Source {
		long startedAt();

		/** token 来自 ?token= 或 Authorization，cookie 来自 si_session；都不认识返回 null */
		SessionStore.Session authenticate(String token, String cookie);

		/** 按 trustedOrigins 判断；host 是请求的 Host 头，用于空列表时的同源判断 */
		boolean originAllowed(String origin, String host);

		/** kind 为 entries / chat / playing / players / events，返回完整 JSON 对象字符串 */
		String snapshot(String kind, SessionStore.Session session);

		/** 对应数据源的只增版本号：没变化时直接跳过序列化 */
		long version(String kind);
	}

	private final Source source;
	private final ServerSocket server;
	private final InetAddress upstreamHost;
	private final int upstreamPort;
	private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Si-WS-Tick");
		thread.setDaemon(true);
		return thread;
	});
	private final java.util.Set<Client> clients = ConcurrentHashMap.newKeySet();
	private final Map<String, Long> lastVersions = new ConcurrentHashMap<>();
	private volatile boolean running;

	public WsHub(Source source, String bindAddress, int port, InetSocketAddress upstream) throws IOException {
		this.source = source;
		InetAddress bind = (bindAddress == null || bindAddress.isBlank() || "0.0.0.0".equals(bindAddress))
				? null : InetAddress.getByName(bindAddress);
		this.server = new ServerSocket();
		this.server.setReuseAddress(true);
		this.server.bind(new InetSocketAddress(bind, port));
		this.upstreamHost = upstream.getAddress();
		this.upstreamPort = upstream.getPort();
	}

	public void start() {
		running = true;
		// 2 秒一次足够「实时」，比每秒全量快照省很多 CPU；真正变化时才序列化
		ticker.scheduleWithFixedDelay(this::pushUpdates, 1, 2, TimeUnit.SECONDS);
		Thread accept = new Thread(this::acceptLoop, "Si-WS-Accept");
		accept.setDaemon(true);
		accept.start();
	}

	public void stop() {
		running = false;
		ticker.shutdownNow();
		try {
			server.close();
		} catch (IOException ignored) {
		}
		for (Client client : clients) client.close();
		clients.clear();
	}

	// ------------------------------------------------------------ 连接分发

	private void acceptLoop() {
		while (running) {
			try {
				Socket socket = server.accept();
				socket.setTcpNoDelay(true);
				// 每个连接一个虚拟线程：HTTP 转发和 WS 帧循环都是阻塞 IO，虚拟线程不占平台线程
				Thread.ofVirtual().name("Si-WS-Conn").start(() -> route(socket));
			} catch (SocketException e) {
				if (running) LOG.warning("WebSocket 监听出错: " + e.getMessage());
				return;
			} catch (IOException e) {
				if (running) LOG.warning("WebSocket 接受连接失败: " + e.getMessage());
			}
		}
	}

	private void route(Socket socket) {
		try {
			// 握手阶段给个超时，避免半开连接把虚拟线程一直挂住
			socket.setSoTimeout(15_000);
			byte[] head = readHead(socket.getInputStream());
			if (head == null) {
				socket.close();
				return;
			}
			Request request = Request.parse(head);
			if (request != null && "GET".equalsIgnoreCase(request.method)
					&& "/ws".equals(request.path)
					&& "websocket".equalsIgnoreCase(header(request.headers, "Upgrade"))
					&& containsToken(header(request.headers, "Connection"), "upgrade")) {
				handleWebSocket(socket, request);
			} else {
				relay(socket, head);
			}
		} catch (Exception e) {
			if (running) LOG.fine("处理连接出错: " + e);
			closeQuietly(socket);
		}
	}

	/** 普通 HTTP：原样转发给内部 HttpServer，顺便把真实 IP 放进 X-Forwarded-For */
	private void relay(Socket client, byte[] head) throws IOException {
		Socket upstream = new Socket(upstreamHost, upstreamPort);
		upstream.setTcpNoDelay(true);
		try {
			OutputStream out = upstream.getOutputStream();
			out.write(withRealIp(head, client.getInetAddress() == null ? "" : client.getInetAddress().getHostAddress()));
			out.flush();
			pump(client.getInputStream(), out, client, upstream);
			pump(upstream.getInputStream(), client.getOutputStream(), client, upstream);
		} catch (IOException e) {
			closeQuietly(client);
			closeQuietly(upstream);
		}
	}

	private void pump(InputStream in, OutputStream out, Socket a, Socket b) {
		Thread.ofVirtual().name("Si-WS-Relay").start(() -> {
			try {
				byte[] buffer = new byte[8192];
				int n;
				while ((n = in.read(buffer)) > 0) {
					out.write(buffer, 0, n);
					out.flush();
				}
			} catch (IOException ignored) {
			} finally {
				closeQuietly(a);
				closeQuietly(b);
			}
		});
	}

	private static byte[] withRealIp(byte[] head, String ip) {
		int end = indexOf(head, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
		if (end < 0) return head;
		ByteArrayOutputStream out = new ByteArrayOutputStream(head.length + 64);
		String headerText = new String(head, 0, end, StandardCharsets.ISO_8859_1);
		for (String line : headerText.split("\r\n")) {
			if (line.toLowerCase(Locale.ROOT).startsWith("x-forwarded-for:")) continue;
			out.writeBytes(line.getBytes(StandardCharsets.ISO_8859_1));
			out.writeBytes("\r\n".getBytes(StandardCharsets.ISO_8859_1));
		}
		out.writeBytes(("X-Forwarded-For: " + ip + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
		out.write(head, end + 4, head.length - end - 4);
		return out.toByteArray();
	}

	// ------------------------------------------------------------ WebSocket

	/** 握手 + 鉴权 + 帧循环 */
	private void handleWebSocket(Socket socket, Request request) throws IOException {
		String host = header(request.headers, "Host");
		String origin = header(request.headers, "Origin");
		if (!source.originAllowed(origin, host)) {
			reject(socket, 403, "Origin 不在 trustedOrigins 中");
			return;
		}
		String token = request.query.get("token");
		if (token == null || token.isEmpty()) {
			String auth = header(request.headers, "Authorization");
			if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
				token = auth.substring(7).trim();
			}
			if (token == null || token.isEmpty()) token = cookie(request.headers, COOKIE_NAME);
		}
		SessionStore.Session session = source.authenticate(token, cookie(request.headers, COOKIE_NAME));
		if (session == null) {
			reject(socket, 403, "请先登录点歌台");
			return;
		}

		String key = header(request.headers, "Sec-WebSocket-Key");
		if (key == null || key.isBlank()) {
			reject(socket, 400, "缺少 Sec-WebSocket-Key");
			return;
		}
		String accept;
		try {
			byte[] hash = MessageDigest.getInstance("SHA-1")
					.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
			accept = Base64.getEncoder().encodeToString(hash);
		} catch (Exception e) {
			reject(socket, 500, "握手失败");
			return;
		}

		String response = "HTTP/1.1 101 Switching Protocols\r\n"
				+ "Upgrade: websocket\r\n"
				+ "Connection: Upgrade\r\n"
				+ "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
		OutputStream out = socket.getOutputStream();
		out.write(response.getBytes(StandardCharsets.ISO_8859_1));
		out.flush();
		// 握手完成后恢复阻塞读：WebSocket 可能长时间没有上行帧
		socket.setSoTimeout(0);

		// 新网页在 /ws 上带 c=gzip，声明自己会解压；老网页收不到压缩帧，行为不变
		boolean gzip = "gzip".equalsIgnoreCase(request.query.get("c"));
		Client client = new Client(socket, session, gzip);
		clients.add(client);
		try {
			sendFrame(client, 0x1, ("{\"type\":\"hello\",\"startedAt\":" + source.startedAt()
					+ ",\"serverTime\":" + System.currentTimeMillis() + ",\"gzip\":" + gzip + "}")
					.getBytes(StandardCharsets.UTF_8));
			readFrames(client);
		} finally {
			clients.remove(client);
			client.close();
		}
	}

	/**
	 * 先按数据源版本号判断有没有变化，再对在线客户端逐个生成快照。
	 *
	 * <p>没人连接时整段直接返回；数据没变时连 GSON 都不跑，空闲时几乎零开销。</p>
	 */
	private void pushUpdates() {
		if (clients.isEmpty()) return;
		List<String> changed = new ArrayList<>(KINDS.length);
		for (String kind : KINDS) {
			long version;
			try {
				version = source.version(kind);
			} catch (Exception e) {
				version = Long.MIN_VALUE;
			}
			Long previous = lastVersions.put(kind, version);
			if (previous == null || previous != version) changed.add(kind);
		}
		if (changed.isEmpty()) return;
		for (Client client : clients) {
			if (client.socket.isClosed()) {
				clients.remove(client);
				continue;
			}
			for (String kind : changed) {
				try {
					String json = source.snapshot(kind, client.session);
					if (json == null) continue;
					String previous = client.last.put(kind, json);
					if (previous != null && previous.equals(json)) continue;
					String message = "{\"type\":\"" + kind + "\",\"data\":" + json + "}";
					byte[] payload = message.getBytes(StandardCharsets.UTF_8);
					if (client.gzip && payload.length >= 2048) {
						byte[] packed = gzip(payload);
						if (packed != null && packed.length < payload.length) {
							message = "{\"type\":\"" + kind + "\",\"gz\":\""
									+ Base64.getEncoder().encodeToString(packed) + "\"}";
						}
					}
					sendFrame(client, 0x1, message.getBytes(StandardCharsets.UTF_8));
				} catch (Exception e) {
					LOG.fine("推送 " + kind + " 快照失败: " + e);
				}
			}
		}
	}

	private void readFrames(Client client) {
		InputStream in;
		try {
			in = client.socket.getInputStream();
		} catch (IOException e) {
			return;
		}
		ByteArrayOutputStream fragment = new ByteArrayOutputStream();
		while (running && !client.socket.isClosed()) {
			Frame frame;
			try {
				frame = readFrame(in);
			} catch (IOException e) {
				break;
			}
			if (frame == null) break;
			try {
				switch (frame.opcode) {
					case 0x8 -> { // close
						sendFrame(client, 0x8, frame.payload);
						return;
					}
					case 0x9 -> sendFrame(client, 0xA, frame.payload); // ping -> pong
					case 0xA -> { /* pong */ }
					case 0x1 -> {
						if (frame.fin) {
							// 客户端文本目前只当心跳用，不需要业务处理
							fragment.reset();
						} else {
							fragment.write(frame.payload);
						}
					}
					case 0x0 -> {
						fragment.write(frame.payload);
						if (frame.fin) fragment.reset();
					}
					case 0x2 -> { /* 二进制忽略 */ }
					default -> {
						sendFrame(client, 0x8, new byte[0]);
						return;
					}
				}
			} catch (IOException e) {
				break;
			}
		}
	}

	private static Frame readFrame(InputStream in) throws IOException {
		byte[] first = in.readNBytes(2);
		if (first.length < 2) return null;
		boolean fin = (first[0] & 0x80) != 0;
		int opcode = first[0] & 0x0F;
		boolean masked = (first[1] & 0x80) != 0;
		long length = first[1] & 0x7F;
		if (length == 126) {
			byte[] ext = in.readNBytes(2);
			if (ext.length < 2) return null;
			length = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
		} else if (length == 127) {
			byte[] ext = in.readNBytes(8);
			if (ext.length < 8) return null;
			length = 0;
			for (byte b : ext) length = (length << 8) | (b & 0xFF);
		}
		if (length > MAX_FRAME) return null;
		byte[] mask = masked ? in.readNBytes(4) : null;
		if (masked && mask.length < 4) return null;
		byte[] payload = in.readNBytes((int) length);
		if (payload.length < length) return null;
		if (masked) {
			for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
		}
		return new Frame(fin, opcode, payload);
	}

	private record Frame(boolean fin, int opcode, byte[] payload) {
	}

	private void sendFrame(Client client, int opcode, byte[] payload) throws IOException {
		int length = payload.length;
		ByteArrayOutputStream head = new ByteArrayOutputStream(10);
		head.write(0x80 | opcode);
		if (length < 126) {
			head.write(length);
		} else if (length <= 0xFFFF) {
			head.write(126);
			head.write((length >>> 8) & 0xFF);
			head.write(length & 0xFF);
		} else {
			head.write(127);
			for (int shift = 56; shift >= 0; shift -= 8) head.write((length >>> shift) & 0xFF);
		}
		synchronized (client.out) {
			client.out.write(head.toByteArray());
			client.out.write(payload);
			client.out.flush();
		}
	}

	private static byte[] gzip(byte[] data) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length / 3));
			try (GZIPOutputStream gzip = new GZIPOutputStream(out, 8192)) {
				gzip.write(data);
			}
			return out.toByteArray();
		} catch (IOException e) {
			return null;
		}
	}

	private final class Client {
		final Socket socket;
		final SessionStore.Session session;
		final OutputStream out;
		final boolean gzip;
		final Map<String, String> last = new ConcurrentHashMap<>();

		Client(Socket socket, SessionStore.Session session, boolean gzip) throws IOException {
			this.socket = socket;
			this.session = session;
			this.out = socket.getOutputStream();
			this.gzip = gzip;
		}

		void close() {
			closeQuietly(socket);
		}
	}

	// ------------------------------------------------------------ HTTP 小工具

	private static byte[] readHead(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		int matched = 0;
		String end = "\r\n\r\n";
		while (matched < 4) {
			int b = in.read();
			if (b < 0) return null;
			out.write(b);
			if (b == end.charAt(matched)) {
				matched++;
			} else {
				matched = b == '\r' ? 1 : 0;
			}
			if (out.size() > MAX_HEAD) return null;
		}
		return out.toByteArray();
	}

	private static int indexOf(byte[] data, byte[] needle) {
		outer:
		for (int i = 0; i + needle.length <= data.length; i++) {
			for (int j = 0; j < needle.length; j++) {
				if (data[i + j] != needle[j]) continue outer;
			}
			return i;
		}
		return -1;
	}

	private static void reject(Socket socket, int status, String reason) throws IOException {
		byte[] body = reason.getBytes(StandardCharsets.UTF_8);
		String title = status == 403 ? "Forbidden" : status == 400 ? "Bad Request" : "Error";
		String head = "HTTP/1.1 " + status + " " + title + "\r\n"
				+ "Content-Type: text/plain; charset=utf-8\r\n"
				+ "Content-Length: " + body.length + "\r\n"
				+ "Connection: close\r\n\r\n";
		OutputStream out = socket.getOutputStream();
		out.write(head.getBytes(StandardCharsets.ISO_8859_1));
		out.write(body);
		out.flush();
		socket.close();
	}

	private static void closeQuietly(Socket socket) {
		try {
			if (socket != null) socket.close();
		} catch (IOException ignored) {
		}
	}

	private static boolean containsToken(String value, String token) {
		if (value == null) return false;
		for (String part : value.split(",")) {
			if (part.trim().equalsIgnoreCase(token)) return true;
		}
		return false;
	}

	private static String header(Map<String, String> headers, String name) {
		return headers == null ? null : headers.get(name.toLowerCase(Locale.ROOT));
	}

	private static String cookie(Map<String, String> headers, String name) {
		String raw = header(headers, "Cookie");
		if (raw == null) return null;
		for (String part : raw.split(";")) {
			String trimmed = part.trim();
			if (trimmed.startsWith(name + "=")) return trimmed.substring(name.length() + 1);
		}
		return null;
	}

	private record Request(String method, String path, Map<String, String> headers,
						   Map<String, String> query) {
		static Request parse(byte[] head) {
			String text = new String(head, StandardCharsets.ISO_8859_1);
			String[] lines = text.split("\r\n");
			if (lines.length == 0) return null;
			String[] parts = lines[0].split(" ");
			if (parts.length < 2) return null;
			String target = parts[1];
			int q = target.indexOf('?');
			String path = q < 0 ? target : target.substring(0, q);
			Map<String, String> query = new TreeMap<>();
			if (q >= 0) {
				for (String pair : target.substring(q + 1).split("&")) {
					int eq = pair.indexOf('=');
					if (eq < 0) continue;
					try {
						query.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
								URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
					} catch (Exception ignored) {
					}
				}
			}
			Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
			for (int i = 1; i < lines.length; i++) {
				int colon = lines[i].indexOf(':');
				if (colon <= 0) continue;
				headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
						lines[i].substring(colon + 1).trim());
			}
			return new Request(parts[0], path, headers, query);
		}
	}
}
