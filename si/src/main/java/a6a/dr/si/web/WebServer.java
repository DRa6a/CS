package a6a.dr.si.web;

import a6a.dr.Si;
import a6a.dr.si.SiConfig;
import a6a.dr.si.SiCore;
import a6a.dr.si.auth.AccountStore;
import a6a.dr.si.auth.SessionStore;
import a6a.dr.si.message.ChatService;
import a6a.dr.si.message.EventLog;
import a6a.dr.si.music.FallbackSource;
import a6a.dr.si.music.ExternalSource;
import a6a.dr.si.music.MusicService;
import a6a.dr.si.music.NeteaseStore;
import a6a.dr.si.music.QrCodes;
import a6a.dr.si.music.RequestLog;
import a6a.dr.si.net.SiNetworking;
import a6a.dr.si.player.OnlineRegistry;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;

/**
 * 内嵌 HTTP 服务：静态页面 + JSON API。
 *
 * <p>网页只负责登录和点歌，密码在游戏内聊天框设置。</p>
 */
public final class WebServer {
	private static final String COOKIE = "si_session";
	private static final String ALL = "__all__";
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	/** 事件流里给前端一个现成的本地时间，省得每个客户端各写一遍 */
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
			.withZone(ZoneId.systemDefault());
	private static final Map<String, String> MIME = Map.of(
			"html", "text/html; charset=utf-8",
			"css", "text/css; charset=utf-8",
			"js", "application/javascript; charset=utf-8",
			"json", "application/json; charset=utf-8",
			"png", "image/png",
			"svg", "image/svg+xml",
			"ico", "image/x-icon"
	);

	private final SiConfig config;
	private final WebPageManager pages;
	private final HttpServer http;
	private final WsHub ws;
	private final ExecutorService pool;
	private final Map<String, byte[]> assets = new ConcurrentHashMap<>();
	/** 预压好的 gzip 版本，省得每次请求现压 */
	private final Map<String, byte[]> gzipped = new ConcurrentHashMap<>();
	private final Map<String, String> etags = new ConcurrentHashMap<>();
	/** 网页目录被替换后版本号变化，自动重新加载静态资源 */
	private volatile long assetsVersion = -1L;
	/** 宿主壳（登录、主题管理、恢复页）内置在 jar 里，任何主题都替换不了 */
	private final Map<String, byte[]> hostAssets = new ConcurrentHashMap<>();
	private final Map<String, byte[]> hostGzip = new ConcurrentHashMap<>();
	private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
	private final Map<String, Long> messageCooldowns = new ConcurrentHashMap<>();
	private final Map<String, Deque<Long>> loginAttempts = new ConcurrentHashMap<>();
	private final Map<String, QrEntry> qrSessions = new ConcurrentHashMap<>();
	private final WebSettingsStore webSettings;

	private record QrEntry(String owner, long expiresAt) {
	}

	public WebServer(SiConfig config, WebPageManager pages) throws IOException {
		this.config = config;
		this.pages = pages;
		this.webSettings = new WebSettingsStore(SiConfig.file().getParent().resolve("si").resolve("web-settings.json"));
		loadHostAssets();
		refreshAssets();
		// HttpServer 绑在回环的随机端口，外层 WsHub 在配置的端口上转发：
		// 普通请求交给 HttpServer，/ws 升级请求由 WsHub 自己处理，对外仍是一个端口。
		InetSocketAddress internal = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
		this.http = HttpServer.create(internal, 128);
		this.pool = newExecutor();
		this.http.setExecutor(pool);
		this.http.createContext("/", this::handle);
		this.http.createContext("/ws", exchange -> {
			try {
				byte[] text = "WebSocket upgrade required".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
				exchange.sendResponseHeaders(426, text.length);
				try (OutputStream out = exchange.getResponseBody()) {
					out.write(text);
				}
			} finally {
				exchange.close();
			}
		});
		this.ws = new WsHub(wsSource(), config.bindAddress, config.port, this.http.getAddress());
	}

	/**
	 * 网页线程池。
	 *
	 * <p>搜歌 / 探测播放地址都是阻塞的外网请求，固定 4 个线程时几个人同时搜歌就会把
	 * 轮询接口（每 3 秒一次）一起堵住。这里用「按需扩容 + 用完回收」的池子，
	 * 队列满了直接交给调度线程跑，保证不会无限堆积。</p>
	 *
	 * <p>核心线程也允许超时回收：没人用网页的时候线程数会归零，不白占栈内存。</p>
	 */
	private static ThreadPoolExecutor newExecutor() {
		AtomicInteger counter = new AtomicInteger();
		int core = Math.max(4, Math.min(8, Runtime.getRuntime().availableProcessors()));
		int max = Math.max(16, core * 8);
		ThreadPoolExecutor pool = new ThreadPoolExecutor(core, max, 60L, TimeUnit.SECONDS,
				new SynchronousQueue<>(), runnable -> {
					Thread thread = new Thread(runnable, "Si-Web-" + counter.incrementAndGet());
					thread.setDaemon(true);
					return thread;
				}, new ThreadPoolExecutor.CallerRunsPolicy());
		pool.allowCoreThreadTimeOut(true);
		return pool;
	}

	public void start() {
		http.start();
		ws.start();
	}

	public void stop() {
		ws.stop();
		try {
			http.stop(0);
		} catch (Exception ignored) {
		}
		pool.shutdownNow();
	}

	/** 给 WsHub 的上下文：鉴权、Origin 校验、五份与 REST 完全同结构的快照 */
	private WsHub.Source wsSource() {
		return new WsHub.Source() {
			@Override
			public long startedAt() {
				return SiCore.startedAt;
			}

			@Override
			public SessionStore.Session authenticate(String token, String cookie) {
				SessionStore.Session session = validSession(SiCore.sessions().get(cookie));
				if (session != null) return session;
				if (!config.tokenAuth) return null;
				return validSession(SiCore.sessions().get(token));
			}

			@Override
			public boolean originAllowed(String origin, String host) {
				List<String> allowed = config.trustedOrigins == null ? List.of() : config.trustedOrigins;
				if (!config.trustedOriginCheck) {
					// 老行为：显式白名单或同源（不区分 http/https）
					if (origin == null || origin.isBlank()) return true;
					for (String entry : allowed) if ("*".equals(entry)) return true;
					String lower = normalizeOrigin(origin);
					String expected = host == null ? "" : host.toLowerCase(Locale.ROOT);
					if (lower.equals("http://" + expected) || lower.equals("https://" + expected)) return true;
					for (String entry : allowed) if (normalizeOrigin(entry).equals(lower)) return true;
					return false;
				}
				// 新默认：只信任控制台地址 + 显式列出的可信来源
				String probe = origin == null || origin.isBlank() ? originFromHost(host) : origin;
				if (probe.isEmpty()) return false;
				if (matchesOrigin(probe, host)) return true;
				for (String entry : allowed) {
					if ("*".equals(entry) || matchesConfiguredOrigin(probe, entry)) return true;
				}
				return false;
			}

			@Override
			public String snapshot(String kind, SessionStore.Session session) {
				JsonObject body = switch (kind) {
					case "entries" -> entriesPayload(session);
					case "chat" -> chatPayload(session, 80, 0);
					case "playing" -> playingPayload(session);
					case "players" -> playersPayload(session);
					case "events" -> eventsPayload(session, 100, 0, "");
					default -> null;
				};
				return body == null ? null : GSON.toJson(body);
			}

			@Override
			public long version(String kind) {
				return switch (kind) {
					case "entries", "playing" -> SiCore.requests().version();
					case "chat" -> SiCore.chat().version();
					case "players" -> OnlineRegistry.version();
					case "events" -> SiCore.events().latest();
					default -> 0L;
				};
			}
		};
	}

	/**
	 * 从外部部署目录加载网页文件。下载任务替换目录后版本号会变，
	 * 下一次静态请求就会自动重新加载，不用重启服务器。
	 */
	private void refreshAssets() {
		if (assetsVersion == pages.version()) return;
		long version = pages.version();
		Map<String, byte[]> fresh = new java.util.HashMap<>();
		Map<String, byte[]> freshGzip = new java.util.HashMap<>();
		Map<String, String> freshEtags = new java.util.HashMap<>();
		if (pages.ready()) {
			try (Stream<Path> walk = Files.walk(pages.dir())) {
				for (Path path : walk.filter(Files::isRegularFile).toList()) {
					String name = pages.dir().relativize(path).toString().replace('\\', '/');
					byte[] data = Files.readAllBytes(path);
					fresh.put(name, data);
					freshEtags.put(name, etagOf(data));
					// 文本资源加载时就压好，之后每次请求直接吐 gzip
					if (compressible(name)) {
						byte[] small = gzip(data);
						if (small != null && small.length < data.length) freshGzip.put(name, small);
					}
				}
			} catch (Exception e) {
				Si.LOGGER.warn("读取点歌台网页文件失败", e);
			}
		}
		assets.clear();
		assets.putAll(fresh);
		gzipped.clear();
		gzipped.putAll(freshGzip);
		etags.clear();
		etags.putAll(freshEtags);
		assetsVersion = version;
		if (pages.ready()) Si.LOGGER.info("网页文件已加载：{} 个", fresh.size());
	}

	private static boolean compressible(String name) {
		return name.endsWith(".html") || name.endsWith(".css") || name.endsWith(".js")
				|| name.endsWith(".json") || name.endsWith(".svg");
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

	private static String etagOf(byte[] data) {
		CRC32 crc = new CRC32();
		crc.update(data);
		return "\"" + Integer.toHexString(data.length) + "-" + Long.toHexString(crc.getValue()) + "\"";
	}

	private static boolean acceptsGzip(HttpExchange exchange) {
		String header = exchange.getRequestHeaders().getFirst("Accept-Encoding");
		return header != null && header.toLowerCase(Locale.ROOT).contains("gzip");
	}

	// ------------------------------------------------------------- 分发

	private void handle(HttpExchange exchange) {
		String path = exchange.getRequestURI().getPath();
		try {
			// 跨域头要在写响应之前挂上，之后无论 200 / 304 / 4xx 都会带上
			applyCors(exchange);
			if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
				// 预检：外部页面带 Authorization 或 application/json 时浏览器先问一遍
				exchange.sendResponseHeaders(204, -1);
				return;
			}
			if (path.startsWith("/api/")) {
				handleApi(exchange, path);
			} else {
				handleStatic(exchange, path);
			}
		} catch (Exception e) {
			Si.LOGGER.warn("处理网页请求出错: {} {}", exchange.getRequestMethod(), path, e);
			try {
				JsonObject body = new JsonObject();
				body.addProperty("ok", false);
				body.addProperty("error", "服务器内部错误");
				sendJson(exchange, 500, body);
			} catch (Exception ignored) {
			}
		} finally {
			exchange.close();
		}
	}

	/**
	 * 给响应挂 CORS 头，让外部网页（不同源、甚至本地双击打开的 html）能读到接口返回。
	 *
	 * <p>白名单在 {@code si.json} 的 {@code corsOrigins} 里，{@code "*"} 表示放行任意来源。
	 * 这里**不**开 {@code Access-Control-Allow-Credentials}：外部页面带不上 HttpOnly 的
	 * 会话 Cookie，鉴权统一走 {@code Authorization: Bearer}，也就不需要放开凭据。</p>
	 */
	private void applyCors(HttpExchange exchange) {
		String origin = exchange.getRequestHeaders().getFirst("Origin");
		if (origin == null || origin.isBlank()) return;
		String allowed = allowedOrigin(origin, exchange.getRequestHeaders().getFirst("Host"));
		if (allowed == null) return;
		exchange.getResponseHeaders().set("Access-Control-Allow-Origin", allowed);
		if (!"*".equals(allowed)) {
			// 回显具体来源时必须声明 Vary，否则中间缓存会把 A 站的响应喂给 B 站
			exchange.getResponseHeaders().add("Vary", "Origin");
		}
		exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
		exchange.getResponseHeaders().set("Access-Control-Allow-Headers",
				"Authorization, Content-Type, If-None-Match");
		exchange.getResponseHeaders().set("Access-Control-Expose-Headers", "ETag");
		exchange.getResponseHeaders().set("Access-Control-Max-Age", "86400");
		// Chrome 的私有网络访问限制：公网页面调内网地址时要显式点头
		if ("true".equalsIgnoreCase(exchange.getRequestHeaders()
				.getFirst("Access-Control-Request-Private-Network"))) {
			exchange.getResponseHeaders().set("Access-Control-Allow-Private-Network", "true");
		}
	}

	/** 命中白名单就返回要写进响应头的值（{@code *} 或原样回显来源），否则 null */
	private String allowedOrigin(String origin, String host) {
		if (config.trustedOriginCheck) {
			// 默认只允许控制台地址（没配 displayUrl 时按请求 Host 的同源判断）
			if (config.consoleOrigin().isEmpty() ? matchesOrigin(origin, host)
					: matchesConfiguredOrigin(origin, config.consoleOrigin())) return origin;
			List<String> trusted = config.trustedOrigins == null ? List.of() : config.trustedOrigins;
			for (String entry : trusted) {
				if ("*".equals(entry) || matchesConfiguredOrigin(origin, entry)) return origin;
			}
		}
		List<String> origins = config.corsOrigins;
		if (origins == null || origins.isEmpty()) return null;
		for (String entry : origins) {
			if ("*".equals(entry)) return "*";
		}
		for (String entry : origins) {
			// 本地文件（file://）的 Origin 是字符串 "null"，白名单里写 null 即可放行
			if (normalizeOrigin(entry).equals(normalizeOrigin(origin))) return origin;
		}
		return null;
	}

	private static String normalizeOrigin(String origin) {
		if (origin == null) return "";
		String value = origin.trim();
		while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
		return value.toLowerCase(Locale.ROOT);
	}

	private static String originFromHost(String host) {
		return host == null || host.isBlank() ? "" : "http://" + host.trim();
	}

	/** 请求来源是否等于控制台地址；displayUrl 没填时按 Host 头视为同源。 */
	private boolean matchesOrigin(String origin, String host) {
		String configured = config.consoleOrigin();
		if (!configured.isEmpty()) return matchesConfiguredOrigin(origin, configured);
		// 没配 displayUrl：按 Host 头判断同源，不区分 http/https（HTTPS 反代也能用）
		String value = normalizeOrigin(origin);
		int schemeEnd = value.indexOf("://");
		if (schemeEnd < 0) return false;
		String expected = host == null || host.isBlank() ? "" : host.trim().toLowerCase(Locale.ROOT);
		return expected.equals(value.substring(schemeEnd + 3));
	}

	/**
	 * 来源与配置值比较：完整 scheme://host:port 精确匹配；配置里没写端口时，
	 * 同 scheme + 同主机即视为匹配（兼容只填域名或 IP 的 displayUrl）。
	 */
	private static boolean matchesConfiguredOrigin(String origin, String configured) {
		String a = normalizeOrigin(origin), b = normalizeOrigin(configured);
		if (a.isEmpty() || b.isEmpty() || "null".equals(a)) return a.equals(b);
		if (a.equals(b)) return true;
		try {
			java.net.URI ua = java.net.URI.create(a), ub = java.net.URI.create(b);
			if (ua.getHost() == null || ub.getHost() == null) return false;
			if (!ua.getHost().equalsIgnoreCase(ub.getHost())) return false;
			String as = ua.getScheme() == null ? "http" : ua.getScheme().toLowerCase(Locale.ROOT);
			String bs = ub.getScheme() == null ? "http" : ub.getScheme().toLowerCase(Locale.ROOT);
			return as.equals(bs) && ub.getPort() < 0;
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * 宿主壳 CSP：宿主本身不渲染主题 HTML，主题靠 iframe sandbox 隔离；
	 * 这里要允许浏览器直连主题站下载 zip，也要允许 srcdoc 继承到 inline 脚本。
	 */
	private static final String HOST_CSP = "default-src 'self' https: data: blob:; "
			+ "script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
			+ "img-src 'self' https: data:; connect-src 'self' https:; frame-src *; "
			+ "object-src 'none'; base-uri 'none'";

	private void loadHostAssets() {
		for (String name : List.of("index.html", "host.css", "host.js")) {
			try (InputStream in = WebServer.class.getResourceAsStream("/assets/si/host/" + name)) {
				if (in == null) {
					Si.LOGGER.error("缺少宿主壳资源: {}", name);
					continue;
				}
				byte[] data = in.readAllBytes();
				hostAssets.put(name, data);
				byte[] small = gzip(data);
				if (small != null && small.length < data.length) hostGzip.put(name, small);
			} catch (IOException e) {
				Si.LOGGER.error("读取宿主壳资源失败: {}", name, e);
			}
		}
	}

	private void handleStatic(HttpExchange exchange, String path) throws IOException {
		if (!config.serveBuiltinPage) {
			sendText(exchange, 404, "点歌台网页服务已在 si.json 中关闭，API 仍可使用。");
			return;
		}
		// 宿主壳固定从 jar 里出：登录、主题管理、/recover 都不会被主题包替换
		if ("/host.css".equals(path) || "/host.js".equals(path)) {
			serveHostAsset(exchange, path.substring(1));
			return;
		}
		if (path.isEmpty() || "/".equals(path) || "/recover".equals(path)
				|| "/chat".equals(path) || "/settings".equals(path) || "/api".equals(path)
				|| "/index.html".equals(path)) {
			serveHostIndex(exchange);
			return;
		}
		if ("/favicon.ico".equals(path) || "/favicon.svg".equals(path)) {
			exchange.sendResponseHeaders(204, -1);
			return;
		}
		// 兼容旧地址：/theme/* 仍可看服务端部署的旧页面（新入口不再用它）
		if (path.startsWith("/theme/")) {
			serveLegacyTheme(exchange, path.substring("/theme/".length()));
			return;
		}
		sendText(exchange, 404, "404 Not Found");
	}

	private void serveHostIndex(HttpExchange exchange) throws IOException {
		byte[] data = hostAssets.get("index.html");
		if (data == null) {
			sendText(exchange, 503, "宿主壳资源缺失，请重新安装模组。", "text/html; charset=utf-8");
			return;
		}
		exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.getResponseHeaders().set("Content-Security-Policy", HOST_CSP);
		exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
		exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
		exchange.sendResponseHeaders(200, data.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(data);
		}
	}

	private void serveHostAsset(HttpExchange exchange, String name) throws IOException {
		byte[] data = hostAssets.get(name);
		if (data == null) {
			sendText(exchange, 404, "404 Not Found");
			return;
		}
		String etag = etagOf(data);
		exchange.getResponseHeaders().set("ETag", etag);
		exchange.getResponseHeaders().set("Vary", "Accept-Encoding");
		if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		byte[] gz = hostGzip.get(name);
		boolean useGzip = gz != null && acceptsGzip(exchange);
		exchange.getResponseHeaders().set("Content-Type", name.endsWith(".css")
				? "text/css; charset=utf-8" : "application/javascript; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "public, max-age=600");
		if (useGzip) exchange.getResponseHeaders().set("Content-Encoding", "gzip");
		byte[] body = useGzip ? gz : data;
		exchange.sendResponseHeaders(200, body.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(body);
		}
	}

	private void serveLegacyTheme(HttpExchange exchange, String path) throws IOException {
		refreshAssets();
		String name = switch (path) {
			case "", "index.html" -> "index.html";
			case "chat", "chat.html" -> "chat.html";
			case "settings", "settings.html" -> "settings.html";
			case "api", "api.html" -> "api.html";
			default -> path;
		};
		if (name.contains("..")) {
			sendText(exchange, 404, "404 Not Found");
			return;
		}
		byte[] data = assets.get(name);
		if (data == null) {
			sendText(exchange, 404, "404 Not Found");
			return;
		}
		String etag = etags.get(name);
		if (etag != null) {
			exchange.getResponseHeaders().set("ETag", etag);
			exchange.getResponseHeaders().set("Vary", "Accept-Encoding");
			if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
				exchange.sendResponseHeaders(304, -1);
				return;
			}
		}
		byte[] gz = gzipped.get(name);
		boolean useGzip = gz != null && acceptsGzip(exchange);
		byte[] body = useGzip ? gz : data;
		int dot = name.lastIndexOf('.');
		String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
		exchange.getResponseHeaders().set("Content-Type", MIME.getOrDefault(ext, "application/octet-stream"));
		exchange.getResponseHeaders().set("Cache-Control", name.endsWith(".html") ? "no-store" : "public, max-age=600");
		if (useGzip) exchange.getResponseHeaders().set("Content-Encoding", "gzip");
		exchange.sendResponseHeaders(200, body.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(body);
		}
	}

	private void handleApi(HttpExchange exchange, String path) throws IOException {
		switch (path) {
			case "/api/login" -> apiLogin(exchange);
			case "/api/logout" -> apiLogout(exchange);
			case "/api/me" -> apiMe(exchange);
			case "/api/password" -> apiPassword(exchange);
			case "/api/netease/status" -> apiNeteaseStatus(exchange);
			case "/api/netease/login" -> apiNeteaseLogin(exchange);
			case "/api/netease/qr" -> apiNeteaseQr(exchange);
			case "/api/netease/qr/poll" -> apiNeteaseQrPoll(exchange);
			case "/api/netease/cookie" -> apiNeteaseCookie(exchange);
			case "/api/netease/logout" -> apiNeteaseLogout(exchange);
			case "/api/players" -> apiPlayers(exchange);
			case "/api/webplayers" -> apiWebPlayers(exchange);
			case "/api/search" -> apiSearch(exchange);
			case "/api/playlists" -> apiPlaylists(exchange);
			case "/api/playlist" -> apiPlaylist(exchange);
			case "/api/liked" -> apiLiked(exchange);
			case "/api/request" -> apiRequest(exchange);
			case "/api/resolve" -> apiResolve(exchange);
			case "/api/entries", "/api/history" -> apiEntries(exchange);
			case "/api/playing" -> apiPlaying(exchange);
			case "/api/message" -> apiMessage(exchange);
			case "/api/chat" -> apiChat(exchange);
			case "/api/events" -> apiEvents(exchange);
			case "/api/health" -> apiHealth(exchange);
			case "/api/server" -> apiServer(exchange);
			case "/api/image" -> apiImage(exchange);
			case "/api/avatar" -> apiAvatar(exchange);
			case "/api/settings" -> apiSettings(exchange);
			default -> sendError(exchange, 404, "接口不存在");
		}
	}

	/** 连通性探测：不需要登录，外部页面用它确认地址和跨域是否通 */
	private void apiHealth(HttpExchange exchange) throws IOException {
		JsonObject body = ok();
		body.addProperty("apiVersion", 1);
		body.addProperty("name", config.serverName);
		body.addProperty("url", SiCore.baseUrl());
		body.addProperty("online", OnlineRegistry.size());
		body.addProperty("tokenAuth", config.tokenAuth);
		body.addProperty("allowBroadcast", config.allowBroadcast);
		body.addProperty("musicSource", config.musicSource);
		body.addProperty("externalMusicEnabled", SiCore.external() != null && SiCore.external().enabled());
		body.addProperty("pageReady", pages.ready());
		body.addProperty("pageStatus", pages.status());
		// 宿主壳用它做默认主题地址；浏览器直接从该地址下载，不经过本服务
		body.addProperty("themeDefaultUrl", config.pageDownloadUrl == null ? "" : config.pageDownloadUrl);
		// 老字段保留在顶层；新网页从 server.startedAt 读启动时间戳
		body.add("server", serverPayload());
		JsonArray auth = new JsonArray();
		auth.add("cookie");
		if (config.tokenAuth) auth.add("bearer");
		body.add("auth", auth);
		sendJson(exchange, 200, body);
	}

	/** 服务器运行信息：启动时间戳、当前时间、运行时长（引 [1] 的续存判断依据） */
	private void apiServer(HttpExchange exchange) throws IOException {
		JsonObject body = ok();
		long now = System.currentTimeMillis();
		body.addProperty("startedAt", SiCore.startedAt);
		body.addProperty("serverTime", now);
		body.addProperty("uptimeMs", Math.max(0L, now - SiCore.startedAt));
		body.add("server", serverPayload());
		sendJson(exchange, 200, body);
	}

	/* ------------------------------------------------------ 图片代理
	   网易封面、皮肤站头像都带防盗链，浏览器跨站加载还会被 OpaqueResponseBlocking 拦掉
	   （页面里表现为 NS_ERROR_DOM_NETWORK_ERR、封面空白、头像只剩字母）。
	   由服务端取一次、同源吐给页面，顺带加一天缓存。只放行白名单域名，别变成任意 URL 代理。 */
	private static final int IMAGE_MAX_BYTES = 4 * 1024 * 1024;
	private record CachedImage(byte[] data, String type, long expiresAt) {
	}
	private final Map<String, CachedImage> avatarCache = new ConcurrentHashMap<>();

	private static boolean imageHostAllowed(String host) {
		String h = host.toLowerCase(Locale.ROOT);
		if (h.startsWith("p") && h.endsWith(".music.126.net")) return true;
		return h.equals("music.126.net") || h.endsWith(".music.126.net")
				|| h.equals("126.net") || h.endsWith(".126.net")
				|| h.equals("littleskin.cn") || h.endsWith(".littleskin.cn")
				|| h.equals("mc-heads.net") || h.endsWith(".mc-heads.net")
				|| h.equals("minotar.net") || h.endsWith(".minotar.net")
				|| h.equals("cravatar.cn") || h.endsWith(".cravatar.cn")
				|| h.equals("crafatar.com") || h.endsWith(".crafatar.com")
				|| h.equals("textures.minecraft.net");
	}

	/**
	 * 网易封面原图动辄 5MB，列表里只需要缩略图。
	 * CDN 自带 {@code ?param=宽y高}，换掉 URL 比服务端转码省事得多（200×200 约 60KB）。
	 */
	private static String thumbUrl(String url, int size) {
		if (url == null || url.isBlank()) return "";
		String lower = url.toLowerCase(Locale.ROOT);
		if (!lower.contains("music.126.net")) return url;
		if (lower.contains("param=")) return url;
		return url + (url.indexOf('?') >= 0 ? "&" : "?") + "param=" + size + "y" + size;
	}

	/** 取一张外站图片；失败返回 null（不抛，调用方自己决定回退） */
	private CachedImage fetchImage(String url, String referer) {
		java.net.HttpURLConnection conn = null;
		try {
			java.net.URI uri = java.net.URI.create(url);
			if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return null;
			if (!imageHostAllowed(uri.getHost())) return null;
			conn = (java.net.HttpURLConnection) uri.toURL().openConnection();
			conn.setConnectTimeout(6000);
			conn.setReadTimeout(8000);
			conn.setInstanceFollowRedirects(true);
			conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
			if (referer != null) conn.setRequestProperty("Referer", referer);
			if (conn.getResponseCode() != 200) return null;
			String type = conn.getContentType();
			if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("image/")) return null;
			try (InputStream in = conn.getInputStream()) {
				byte[] data = in.readNBytes(IMAGE_MAX_BYTES + 1);
				return data.length > IMAGE_MAX_BYTES ? null
						: new CachedImage(data, type, 0L);
			}
		} catch (Exception e) {
			return null;
		} finally {
			if (conn != null) conn.disconnect();
		}
	}

	private void sendImage(HttpExchange exchange, byte[] data, String type, int maxAge) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", type == null ? "image/png" : type);
		exchange.getResponseHeaders().set("Cache-Control", "public, max-age=" + maxAge);
		exchange.sendResponseHeaders(200, data.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(data);
		}
	}

	/** GET /api/image?url= —— 专辑封面等外站图片的同源代理 */
	private void apiImage(HttpExchange exchange) throws IOException {
		String raw = queryParam(exchange, "url").trim();
		if (raw.isEmpty()) {
			sendError(exchange, 400, "缺少 url");
			return;
		}
		java.net.URI uri;
		try {
			uri = java.net.URI.create(raw);
		} catch (Exception e) {
			sendError(exchange, 400, "地址不合法");
			return;
		}
		if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
			sendError(exchange, 400, "只支持 https 地址");
			return;
		}
		if (!imageHostAllowed(uri.getHost())) {
			sendError(exchange, 403, "这个域名不在允许列表里");
			return;
		}
		CachedImage image = fetchImage(raw, "https://music.163.com/");
		if (image == null) {
			sendError(exchange, 502, "取图失败");
			return;
		}
		sendImage(exchange, image.data(), image.type(), 86400);
	}

	/**
	 * GET /api/avatar?name=&size= —— 玩家头像。
	 *
	 * <p>先按配置的模板取（默认 littleskin），拿不到再回退 mc-heads：
	 * 正版号在皮肤站通常没有档案，只认前者就会一直是字母占位。</p>
	 */
	private void apiAvatar(HttpExchange exchange) throws IOException {
		String name = queryParam(exchange, "name").trim();
		if (name.isEmpty() || name.length() > 32) {
			sendError(exchange, 400, "缺少玩家名");
			return;
		}
		int size = 96;
		try {
			size = Math.max(16, Math.min(256, Integer.parseInt(queryParam(exchange, "size").trim())));
		} catch (Exception ignored) {
		}
		String key = name.toLowerCase(Locale.ROOT) + '@' + size;
		CachedImage cached = avatarCache.get(key);
		long now = System.currentTimeMillis();
		if (cached != null && cached.expiresAt() > now) {
			sendImage(exchange, cached.data(), cached.type(), 3600);
			return;
		}
		String encoded = java.net.URLEncoder.encode(name, StandardCharsets.UTF_8);
		LinkedHashSet<String> sources = new LinkedHashSet<>();
		String template = config.avatarUrl;
		if (template != null && !template.isBlank()) {
			sources.add(template.replace("{name}", encoded).replace("{uuid}", "")
					.replace("{size}", String.valueOf(size)));
		}
		sources.add("https://mc-heads.net/avatar/" + encoded + "/" + size);
		for (String src : sources) {
			CachedImage image = fetchImage(src, "https://littleskin.cn/");
			if (image != null) {
				CachedImage entry = new CachedImage(image.data(), image.type(), now + 3600_000L);
				avatarCache.put(key, entry);
				sendImage(exchange, entry.data(), entry.type(), 3600);
				return;
			}
		}
		sendError(exchange, 404, "没有头像");
	}

	/**
	 * 跨设备网页设置：GET 读取，POST 全量替换（前端始终发完整 JSON）。
	 *
	 * <p>服务端不解释里面的字段，只按玩家名存盘，限制 16KB 防止被当垃圾场。</p>
	 */
	private void apiSettings(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		if ("POST".equals(exchange.getRequestMethod())) {
			String length = exchange.getRequestHeaders().getFirst("Content-Length");
			if (length != null) {
				try {
					if (Long.parseLong(length.trim()) > 16 * 1024L) {
						sendError(exchange, 413, "设置内容不能超过 16KB");
						return;
					}
				} catch (NumberFormatException ignored) {
				}
			}
			JsonObject settings = readJson(exchange, 16 * 1024);
			long updatedAt = webSettings.put(session.name(), settings);
			JsonObject body = ok();
			body.add("settings", settings);
			body.addProperty("updatedAt", updatedAt);
			sendJson(exchange, 200, body);
			return;
		}
		if (!"GET".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 GET 或 POST");
			return;
		}
		WebSettingsStore.Settings stored = webSettings.get(session.name());
		JsonObject body = ok();
		body.add("settings", stored.json());
		body.addProperty("updatedAt", stored.updatedAt());
		sendJson(exchange, 200, body);
	}

	// --------------------------------------------------------------- 账号

	private void apiLogin(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		String ip = ipOf(exchange);
		if (!allowLogin(ip)) {
			sendError(exchange, 429, "尝试次数过多，请稍后再试");
			return;
		}
		JsonObject body = readJson(exchange);
		String username = str(body, "username");
		String password = str(body, "password");
		if (username.isEmpty() || password.isEmpty()) {
			sendError(exchange, 400, "请输入玩家名和密码");
			return;
		}
		if (!SiCore.accounts().exists(username)) {
			sendError(exchange, 400, "该玩家还没有设置密码，请先进服在聊天框设置");
			return;
		}
		if (!SiCore.accounts().verify(username, password)) {
			sendError(exchange, 401, "玩家名或密码错误");
			return;
		}
		if (config.blockBannedFromConsole && SiCore.accounts().isBanned(username)) {
			// 之前可能已经登录过：封禁后立刻踢掉他的会话
			SiCore.sessions().removeByName(username);
			sendError(exchange, 403, "该玩家已被禁止使用点歌台", "banned");
			return;
		}
		String token = SiCore.sessions().create(username, SiCore.uuidByName(username), ip);
		setCookie(exchange, token);
		JsonObject payload = userPayload(username);
		// 同一个 token 也放进响应体：外部页面拿不到 Cookie，靠它做 Bearer 鉴权
		payload.addProperty("token", token);
		payload.addProperty("tokenType", "Bearer");
		payload.addProperty("expiresIn", Math.max(1, config.sessionHours) * 3600L);
		sendJson(exchange, 200, payload);
	}

	private void apiLogout(HttpExchange exchange) throws IOException {
		SiCore.sessions().remove(cookie(exchange, COOKIE));
		if (config.tokenAuth) {
			SiCore.sessions().remove(bearerToken(exchange));
		}
		exchange.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=/; HttpOnly; Max-Age=0");
		sendJson(exchange, 200, ok());
	}

	private void apiMe(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			JsonObject body = new JsonObject();
			body.addProperty("ok", true);
			body.addProperty("loggedIn", false);
			body.add("server", serverPayload());
			sendJson(exchange, 200, body);
			return;
		}
		sendJson(exchange, 200, userPayload(session.name()));
	}

	private void apiPassword(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		JsonObject body = readJson(exchange);
		String oldPassword = str(body, "oldPassword");
		String newPassword = str(body, "newPassword");
		if (!SiCore.accounts().verify(session.name(), oldPassword)) {
			sendError(exchange, 400, "原密码不正确");
			return;
		}
		String error = AccountStore.validatePassword(newPassword);
		if (error != null) {
			sendError(exchange, 400, error);
			return;
		}
		if (oldPassword.equals(newPassword)) {
			sendError(exchange, 400, "新密码和原密码一样");
			return;
		}
		String result = SiCore.accounts().resetPassword(session.name(), newPassword);
		if (result != null) {
			sendError(exchange, 400, result);
			return;
		}
		Si.LOGGER.info("玩家 {} 修改了网页密码", session.name());
		JsonObject response = ok();
		response.addProperty("message", "密码已更新，下次登录请使用新密码");
		sendJson(exchange, 200, response);
	}

	// --------------------------------------------------------- 网易云账号

	private void apiNeteaseStatus(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		JsonObject body = ok();
		body.add("netease", neteasePayload(session.name()));
		sendJson(exchange, 200, body);
	}

	private void apiNeteaseLogin(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		if (!config.neteaseLogin) {
			sendError(exchange, 403, "服务器已关闭网易云登录");
			return;
		}
		JsonObject request = readJson(exchange);
		String phone = str(request, "phone");
		String password = str(request, "password");
		if (phone.isEmpty() || password.isEmpty()) {
			sendError(exchange, 400, "请输入手机号和密码");
			return;
		}
		try {
			MusicService.Profile profile = SiCore.music().login(phone, password);
			saveNetease(session.name(), profile);
			JsonObject body = ok();
			body.addProperty("nickname", profile.nickname());
			body.add("netease", neteasePayload(session.name()));
			sendJson(exchange, 200, body);
		} catch (IOException e) {
			sendError(exchange, 400, e.getMessage());
		} catch (Exception e) {
			Si.LOGGER.warn("网易云登录异常", e);
			sendError(exchange, 500, "登录失败：" + e.getMessage());
		}
	}

	/** 扫码登录：申请 key + 二维码图片 */
	private void apiNeteaseQr(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		if (!config.neteaseLogin) {
			sendError(exchange, 403, "服务器已关闭网易云登录");
			return;
		}
		long now = System.currentTimeMillis();
		qrSessions.entrySet().removeIf(entry -> entry.getValue().expiresAt < now);
		try {
			String key = SiCore.music().qrKey();
			String image = QrCodes.pngDataUrl("https://music.163.com/login?codekey=" + key, 260);
			if (image == null) {
				sendError(exchange, 500, "二维码生成失败");
				return;
			}
			qrSessions.put(key, new QrEntry(session.name(), now + 180_000L));
			JsonObject body = ok();
			body.addProperty("key", key);
			body.addProperty("image", image);
			sendJson(exchange, 200, body);
		} catch (IOException e) {
			sendError(exchange, 502, e.getMessage());
		}
	}

	/** 扫码登录：轮询状态 */
	private void apiNeteaseQrPoll(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		String key = queryParam(exchange, "key");
		QrEntry entry = key == null ? null : qrSessions.get(key);
		if (entry == null || entry.expiresAt < System.currentTimeMillis()
				|| !entry.owner.equalsIgnoreCase(session.name())) {
			sendError(exchange, 400, "二维码已过期，请刷新");
			return;
		}
		try {
			MusicService.QrState state = SiCore.music().qrPoll(key);
			String status = switch (state.code()) {
				case 800 -> "EXPIRED";
				case 802 -> "SCANNED";
				case 803 -> "CONFIRMED";
				default -> "WAITING";
			};
			JsonObject body = ok();
			body.addProperty("status", status);
			body.addProperty("message", state.message());
			if ("CONFIRMED".equals(status) && state.profile() != null) {
				saveNetease(session.name(), state.profile());
				qrSessions.remove(key);
				body.add("netease", neteasePayload(session.name()));
				body.addProperty("nickname", state.profile().nickname());
			}
			if ("EXPIRED".equals(status)) {
				qrSessions.remove(key);
			}
			sendJson(exchange, 200, body);
		} catch (IOException e) {
			sendError(exchange, 502, e.getMessage());
		}
	}

	/** 兜底方式：直接粘贴浏览器里的 MUSIC_U */	private void apiNeteaseCookie(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		if (!config.neteaseLogin) {
			sendError(exchange, 403, "服务器已关闭网易云登录");
			return;
		}
		JsonObject request = readJson(exchange);
		String musicU = str(request, "musicU");
		if (musicU.contains("MUSIC_U=")) {
			musicU = musicU.substring(musicU.indexOf("MUSIC_U=") + "MUSIC_U=".length());
		}
		int semicolon = musicU.indexOf(';');
		if (semicolon >= 0) musicU = musicU.substring(0, semicolon);
		musicU = musicU.trim();
		if (musicU.isEmpty()) {
			sendError(exchange, 400, "请填写 MUSIC_U");
			return;
		}
		MusicService.Profile profile = SiCore.music().profile(musicU);
		if (profile == null) {
			sendError(exchange, 400, "Cookie 无效或已过期，请重新从浏览器复制");
			return;
		}
		saveNetease(session.name(), profile);
		JsonObject body = ok();
		body.addProperty("nickname", profile.nickname());
		body.add("netease", neteasePayload(session.name()));
		sendJson(exchange, 200, body);
	}

	private void apiNeteaseLogout(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		SiCore.netease().remove(session.name());
		JsonObject body = ok();
		body.add("netease", neteasePayload(session.name()));
		sendJson(exchange, 200, body);
	}

	private void saveNetease(String mcName, MusicService.Profile profile) {
		NeteaseStore.Entry entry = new NeteaseStore.Entry();
		entry.musicU = profile.musicU();
		entry.nickname = profile.nickname();
		entry.uid = profile.uid();
		entry.savedAt = System.currentTimeMillis();
		SiCore.netease().put(mcName, entry);
		Si.LOGGER.info("玩家 {} 绑定了网易云账号 {}", mcName, profile.nickname());
	}

	// --------------------------------------------------------------- 点歌

	private void apiPlayers(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		sendJsonCacheable(exchange, playersPayload(session));
	}

	/** 和 REST 完全同结构，WebSocket 的 players 快照直接复用 */
	JsonObject playersPayload(SessionStore.Session session) {
		JsonArray array = new JsonArray();
		for (OnlineRegistry.Info info : OnlineRegistry.all()) {
			JsonObject item = new JsonObject();
			item.addProperty("name", info.name());
			item.addProperty("hasCu", info.hasCu());
			item.addProperty("self", info.name().equalsIgnoreCase(session.name()));
			array.add(item);
		}
		JsonObject body = ok();
		body.add("players", array);
		body.addProperty("allowBroadcast", config.allowBroadcast);
		/* 前端拿它决定「放给谁听」下拉框怎么显示：没人能收歌时不该让人以为点了就有效果 */
		body.addProperty("online", OnlineRegistry.size());
		body.addProperty("canHear", OnlineRegistry.countWithCu());
		return body;
	}

	/** 网页在线玩家（给客户端 TAB 列表用；客户端与网页同时在线时客户端优先） */
	private void apiWebPlayers(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		JsonArray array = new JsonArray();
		for (SessionStore.WebPlayer player : SiCore.sessions().webPlayers()) {
			JsonObject item = new JsonObject();
			item.addProperty("name", player.name());
			item.addProperty("uuid", player.uuid());
			item.addProperty("lastSeen", player.lastSeen());
			array.add(item);
		}
		JsonObject body = ok();
		body.add("players", array);
		body.addProperty("startedAt", SiCore.startedAt);
		sendJson(exchange, 200, body);
	}

	private void apiSearch(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		String keyword = queryParam(exchange, "q");
		if (keyword.isBlank()) {
			JsonObject body = ok();
			body.add("songs", new JsonArray());
			sendJson(exchange, 200, body);
			return;
		}
		try {
			String cookie = SiCore.netease().cookie(session.name());
			// 默认匿名搜索；只有前端明确要 withCookie=true 时才带用户的网易云登录态。
			// 解析服务只用于拿到歌曲信息后的取地址，不参与搜索。
			boolean withCookie = "true".equalsIgnoreCase(queryParam(exchange, "withCookie"));
			List<MusicService.Song> songs = SiCore.music().search(keyword, 20, withCookie ? cookie : null);
			JsonObject body = ok();
			body.add("songs", songsPayload(songs, cookie));
			body.addProperty("neteaseBound", cookie != null);
			sendJson(exchange, 200, body);
		} catch (Exception e) {
			sendError(exchange, 502, "网易云搜索失败：" + e.getMessage() + "（可以试试直接粘贴歌曲直链）");
		}
	}

	/**
	 * 歌曲数组 → JSON，顺便批量标出「可播 / 需要登录 / 无版权」。
	 *
	 * <p>搜索、歌单详情、我喜欢的音乐都用这一份，避免三处各写一遍。</p>
	 */
	private JsonArray songsPayload(List<MusicService.Song> songs, String cookie) {
		JsonArray array = new JsonArray();
		if (songs == null || songs.isEmpty()) return array;
		List<Long> ids = new ArrayList<>(songs.size());
		for (MusicService.Song song : songs) ids.add(song.id());
		Map<Long, MusicService.Resolved> resolved = SiCore.music().resolveUrls(ids, cookie);
		/* 开了外部解析（解析服务可用 + 音源允许 external/auto）时，列表里的网易云试听、
		   甚至完全没地址的歌，都不算「听不了」——真正播放前会走 /api/resolve 拿完整音源。
		   列表本身不做解析，避免一页 30 首把第三方接口打爆。 */
		ExternalSource extSource = SiCore.external();
		boolean externalReady = extSource != null && extSource.enabled()
				&& !"netease".equals(config.musicSource);
		for (MusicService.Song song : songs) {
			MusicService.Resolved state = resolved.get(song.id());
			/* 试听判定要多看一层：接口自称的 trial，或者返回时长明显短于歌曲本身
			   （免费/无版权歌曲 time 就是整首，不会命中）。 */
			boolean trial = state != null && (state.trial()
					|| (state.timeMs() > 0L && song.durationMs() > 0L
						&& state.timeMs() * 5L < song.durationMs() * 4L));
			String playState = state == null ? "UNKNOWN"
					: state.needLogin() ? "LOGIN"
					: trial ? (externalReady ? "OK" : "TRIAL")
					: state.playable() ? "OK" : (externalReady ? "OK" : "NONE");
			JsonObject item = new JsonObject();
			item.addProperty("id", song.id());
			item.addProperty("name", song.name());
			item.addProperty("artist", song.artist());
			item.addProperty("album", song.album());
			item.addProperty("duration", song.durationMs());
			item.addProperty("cover", thumbUrl(song.cover(), 200));
			item.addProperty("fee", song.fee());
			item.addProperty("state", playState);
			item.addProperty("trial", trial);
			/* 试听也把地址给出去，作为「按需解析失败」时的兜底；
			   前端看到 trial 会先调 /api/resolve 要完整音源。 */
			item.addProperty("url", state != null && state.playable()
					? state.url()
					: SiCore.music().outerUrl(song.id()));
			array.add(item);
		}
		return array;
	}

	/** 搜歌单：GET /api/playlists?q=&limit= */
	private void apiPlaylists(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		String keyword = queryParam(exchange, "q");
		if (keyword.isBlank()) {
			JsonObject body = ok();
			body.add("playlists", new JsonArray());
			sendJson(exchange, 200, body);
			return;
		}
		int limit = intParam(exchange, "limit", 20, 1, 50);
		try {
			String cookie = SiCore.netease().cookie(session.name());
			List<MusicService.Playlist> playlists = SiCore.music().searchPlaylists(keyword, limit, cookie);
			JsonArray array = new JsonArray();
			for (MusicService.Playlist playlist : playlists) {
				array.add(playlistPayload(playlist));
			}
			JsonObject body = ok();
			body.add("playlists", array);
			body.addProperty("neteaseBound", cookie != null);
			sendJson(exchange, 200, body);
		} catch (Exception e) {
			sendError(exchange, 502, "歌单搜索失败：" + e.getMessage());
		}
	}

	/** 歌单详情：GET /api/playlist?id=&limit= */
	private void apiPlaylist(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		long id = longParam(exchange, "id", 0);
		if (id <= 0) {
			sendError(exchange, 400, "缺少歌单 id");
			return;
		}
		int limit = intParam(exchange, "limit", 100, 1, 500);
		try {
			String cookie = SiCore.netease().cookie(session.name());
			MusicService.PlaylistDetail detail = SiCore.music().playlistDetail(id, cookie, limit);
			JsonObject body = ok();
			body.add("playlist", playlistPayload(detail.playlist()));
			body.add("songs", songsPayload(detail.songs(), cookie));
			body.addProperty("neteaseBound", cookie != null);
			sendJson(exchange, 200, body);
		} catch (Exception e) {
			sendError(exchange, 502, "读取歌单失败：" + e.getMessage());
		}
	}

	/** 我喜欢的音乐：GET /api/liked?limit=&offset=（需要绑定网易云） */
	private void apiLiked(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		NeteaseStore.Entry entry = SiCore.netease() == null ? null : SiCore.netease().get(session.name());
		if (entry == null || entry.musicU == null || entry.musicU.isBlank()) {
			sendError(exchange, 400, "先在「账号设置 → 网易云账号」绑定，才能读我喜欢的音乐");
			return;
		}
		// 老数据可能没存 uid（早期只存了 Cookie），现查一次补上
		long uid = entry.uid;
		if (uid <= 0) {
			MusicService.Profile profile = SiCore.music().profile(entry.musicU);
			if (profile != null && profile.uid() > 0) {
				uid = profile.uid();
				entry.uid = uid;
				SiCore.netease().put(session.name(), entry);
			}
		}
		int limit = intParam(exchange, "limit", 100, 1, 200);
		int offset = intParam(exchange, "offset", 0, 0, 100_000);
		try {
			MusicService.Liked liked = SiCore.music().likedSongs(entry.musicU, uid, limit, offset);
			JsonObject body = ok();
			body.add("songs", songsPayload(liked.songs(), entry.musicU));
			body.addProperty("offset", liked.offset());
			body.addProperty("limit", limit);
			body.addProperty("neteaseBound", true);
			sendJson(exchange, 200, body);
		} catch (IOException e) {
			sendError(exchange, 400, e.getMessage());
		}
	}

	private JsonObject playlistPayload(MusicService.Playlist playlist) {
		JsonObject item = new JsonObject();
		item.addProperty("id", playlist.id());
		item.addProperty("name", playlist.name());
		item.addProperty("cover", thumbUrl(playlist.cover(), 300));
		item.addProperty("trackCount", playlist.trackCount());
		item.addProperty("creator", playlist.creator());
		item.addProperty("playCount", playlist.playCount());
		item.addProperty("description", playlist.description());
		return item;
	}

	/** 一次音源解析的结果：地址 + 实际用到的音源 */
	private record Pick(String url, String source) {
	}

	/**
	 * 按配置的音源顺序解析一首歌：external（third-party 解析）→ netease → null。
	 *
	 * <p>点歌（{@code /api/request}）和网页按需播放（{@code /api/resolve}）都走这里，
	 * 避免出现「点歌能吃全曲、网页试听还停在网易云试听片段」这种两套行为。</p>
	 */
	private Pick pickById(long songId, String cookie, String want) {
		if (songId <= 0L) return new Pick(null, "netease");
		if ("external".equals(want) || "auto".equals(want)) {
			ExternalSource ext = SiCore.external();
			if (ext != null && ext.enabled()) {
				String extUrl = ext.resolve(songId);
				if (extUrl != null && !extUrl.isBlank()) return new Pick(extUrl, "external");
			}
		}
		if (!"external".equals(want)) {
			String netUrl = SiCore.music().resolveUrl(songId, cookie);
			if (netUrl != null && !netUrl.isBlank()) return new Pick(netUrl, "netease");
		}
		return new Pick(null, "netease");
	}

	/**
	 * GET /api/resolve?id=&source= —— 网页真正要播时按需解析一次。
	 *
	 * <p>列表接口不可能为 30 首歌逐首调外部解析（会把第三方接口打爆），所以列表里
	 * 只标 {@code trial}；等到用户点播放，再在这里解析一次。external 自带 3 分钟缓存，
	 * 同一首歌重复播放不会重复请求。</p>
	 */
	private void apiResolve(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		long id = longParam(exchange, "id", 0L);
		if (id <= 0L) {
			sendError(exchange, 400, "缺少歌曲 id");
			return;
		}
		String cookie = SiCore.netease().cookie(session.name());
		String want = queryParam(exchange, "source").trim().toLowerCase(Locale.ROOT);
		if (!"netease".equals(want) && !"external".equals(want) && !"auto".equals(want)) {
			want = config.musicSource == null ? "netease" : config.musicSource;
		}

		Pick pick = pickById(id, cookie, want);
		JsonObject body = ok();
		body.addProperty("id", id);
		body.addProperty("source", pick.source());
		if (pick.url() == null) {
			body.addProperty("url", "");
			body.addProperty("reason", "解析不到完整音源");
			sendJson(exchange, 200, body);
			return;
		}
		/* 顺手探一下能不能真的取到音频，前端就不用先播一次再失败 */
		MusicService.Probe probe = SiCore.music().probe(pick.url());
		body.addProperty("url", pick.url());
		body.addProperty("playable", probe.ok());
		if (!probe.ok() && probe.error() != null) body.addProperty("reason", probe.error());
		sendJson(exchange, 200, body);
	}

	private void apiRequest(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}

		JsonObject body = readJson(exchange);
		String title = str(body, "name");
		String artist = str(body, "artist");
		String rawUrl = str(body, "url");
		long songId = longValue(body, "id");
		long durationMs = longValue(body, "duration");
		String suppliedOriginal = str(body, "originalUrl");
		String targetName = str(body, "target");
		boolean broadcast = ALL.equals(targetName) && config.allowBroadcast;

		// 决定放给谁听：点歌人自己 / 指定玩家 / 全服
		OnlineRegistry.Info requester = OnlineRegistry.byName(session.name());
		/* 装好 Cu、真的能收歌的人数。0 说明点了也没人听得见，提前说清楚。 */
		int audience = OnlineRegistry.countWithCu();
		UUID targetUuid = null;
		if (!broadcast) {
			if (ALL.equals(targetName)) {
				sendError(exchange, 403, "服务器没有开放全服点歌，请选一位在线玩家", "broadcast_off");
				return;
			}
			if (targetName.isBlank() || targetName.equalsIgnoreCase("self")) {
				if (requester == null) {
					sendError(exchange, 400,
							"你现在不在服务器里。可以选「让全服一起听」，或者直接在网页上试听",
							"requester_offline");
					return;
				}
				targetName = requester.name();
			}
			OnlineRegistry.Info target = OnlineRegistry.byName(targetName);
			if (target == null) {
				sendError(exchange, 400, "玩家 " + targetName + " 不在线", "target_offline");
				return;
			}
			if (!target.hasCu()) {
				sendError(exchange, 400, target.name() + " 的客户端没有安装 Cu 模组", "target_no_cu");
				return;
			}
			targetName = target.name();
			targetUuid = target.uuid();
		} else if (audience == 0) {
			/* 全服广播但一个能收歌的玩家都没有：以前会先返回成功、再悄悄变成 FAILED，
			   网页上只看到「已点《x》」，游戏里永远没声音 —— 这里直接拒绝。 */
			sendError(exchange, 409,
					"现在服务器里没有能收歌的玩家（要在线，并且客户端装了 Cu 模组）",
					"no_audience");
			return;
		}

		long now = System.currentTimeMillis();
		long cooldownMs = config.requestCooldownSeconds * 1000L;
		String cooldownKey = session.name().toLowerCase(Locale.ROOT);
		Long last = cooldowns.get(cooldownKey);
		if (last != null && now - last < cooldownMs) {
			long wait = (cooldownMs - (now - last) + 999) / 1000;
			sendError(exchange, 429, "点歌太快了，请 " + wait + " 秒后再试");
			return;
		}

		String cookie = SiCore.netease().cookie(session.name());
		boolean neteaseBound = cookie != null;
		if (title.isBlank()) title = "未知歌曲";
		if (artist.isBlank()) artist = "未知歌手";

		// 音源选择：请求体里的 source 字段可临时覆盖配置默认（netease / external / auto）
		String want = str(body, "source").trim().toLowerCase(Locale.ROOT);
		if (!"netease".equals(want) && !"external".equals(want) && !"auto".equals(want)) {
			want = config.musicSource == null ? "netease" : config.musicSource;
		}

		String url = null;
		String source = "netease";
		if (songId > 0) {
			/* 与 /api/resolve 共用同一套顺序：external（解析服务）→ netease → 兜底 */
			Pick pick = pickById(songId, cookie, want);
			url = pick.url();
			source = pick.source();
		}
		if (url == null && !rawUrl.isBlank()) {
			url = rawUrl;
		}
		if (url == null && songId > 0) {
			url = SiCore.music().outerUrl(songId);
			source = "netease";
		}
		if (url == null || url.isBlank()) {
			sendError(exchange, 400, "缺少歌曲地址");
			return;
		}
		if (!url.startsWith("http://") && !url.startsWith("https://")) {
			sendError(exchange, 400, "只支持 http/https 音频地址");
			return;
		}

		MusicService.Probe probe = SiCore.music().probe(url);

		// 主源放不了 → 试一次备用源
		if (!probe.ok() && songId > 0) {
			FallbackSource fallback = SiCore.fallback();
			if (fallback != null && fallback.enabled()) {
				String alternative = fallback.resolve(songId, title, artist);
				if (alternative != null && !alternative.isBlank()) {
					MusicService.Probe altProbe = SiCore.music().probe(alternative);
					if (altProbe.ok()) {
						url = alternative;
						probe = altProbe;
						source = "fallback";
						Si.LOGGER.info("《{}》主源不可用，已改用备用源", title);
					}
				}
			}
		}

		if (!probe.ok()) {
			String message = probe.error() == null ? "这首歌暂时无法播放" : probe.error();
			if (!neteaseBound && songId > 0 && message.contains("VIP")) {
				message += "，在「账号设置 → 网易云账号」绑定后可以播放 VIP 歌曲";
			}
			sendError(exchange, 400, message);
			return;
		}

		String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
		RequestLog.Entry entry = new RequestLog.Entry();
		entry.id = requestId;
		entry.player = session.name();
		entry.target = broadcast ? "" : targetName;
		entry.title = title;
		entry.artist = artist;
		// 封面只在点歌时带一次，网页队列/历史不用等歌被搜到才显示
		String cover = str(body, "cover");
		entry.cover = cover.startsWith("http://") || cover.startsWith("https://") ? cover : "";
		entry.url = url;
		entry.songId = songId;
		entry.durationMs = durationMs;
		// 历史里要能复制「解析前」的链接：优先前端显式给的，其次按 id 还原网易云歌曲页，
		// 手填直链（没有 id）就用玩家填的原地址。
		if (!suppliedOriginal.isBlank()) {
			entry.originalUrl = suppliedOriginal;
		} else if (songId > 0) {
			entry.originalUrl = "https://music.163.com/song?id=" + songId;
		} else {
			entry.originalUrl = rawUrl;
		}
		entry.broadcast = broadcast;
		entry.requestedAt = now;
		entry.state = RequestLog.QUEUED;
		SiCore.requests().add(entry);
		cooldowns.put(cooldownKey, now);

		// 点歌也是聊天页能看到的信息：只写数据源，不往游戏聊天里再发一遍
		String songText = ChatService.clean("点歌《" + title + "》 - " + artist);
		SiCore.chat().add(session.name(), songText, ChatService.SONG);
		SiCore.events().add(EventLog.REQUEST, session.name(), songText,
				"title=" + title + ", artist=" + artist + ", target=" + (broadcast ? "全服" : targetName));

		String playSongId = entry.songId > 0 ? Long.toString(entry.songId) : "";
		dispatch(targetUuid, requestId, url, entry.originalUrl, playSongId, entry.durationMs,
				title, artist, session.name(), broadcast);

		JsonObject response = ok();
		response.addProperty("requestId", requestId);
		response.addProperty("title", title);
		response.addProperty("broadcast", broadcast);
		response.addProperty("target", broadcast ? "" : targetName);
		response.addProperty("source", source);
		/* 这条能传到几个人耳朵里。前端据此把「已点」说清楚，而不是一律报喜。 */
		response.addProperty("listeners", broadcast ? audience : 1);
		/* 点歌人自己有没有在游戏里。没在的话前端会在这台设备上也放一遍——
		   否则「服务端投递成功、自己却听不到」看起来就像没点成。 */
		response.addProperty("requesterOnline", requester != null);
		/* 要了适配服务却没走成，把原因带回去：日志、调试台、前端都能一眼看到为什么 */
		if (("external".equals(want) || "auto".equals(want)) && !"external".equals(source)) {
			ExternalSource ext = SiCore.external();
			String why;
			if (ext == null) why = "适配服务未初始化";
			else if (!ext.enabled()) why = "适配服务未启用（检查 externalMusicEnabled 与 externalParseBase）";
			else if (!ext.lastError().isBlank()) why = ext.lastError();
			else why = "适配服务没给出可用地址";
			response.addProperty("sourceNote", why);
		}
		sendJson(exchange, 200, response);
	}

	private void apiEntries(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		sendJsonCacheable(exchange, entriesPayload(session));
	}

	JsonObject entriesPayload(SessionStore.Session session) {
		JsonArray array = new JsonArray();
		for (RequestLog.Entry entry : SiCore.requests().recent(config.historySize)) {
			String target = entry.target == null ? "" : entry.target;
			String targetName = entry.broadcast ? "全服"
					: (target.isBlank() || target.equalsIgnoreCase(entry.player) ? "自己" : target);
			JsonObject item = new JsonObject();
			item.addProperty("id", entry.id);
			item.addProperty("player", entry.player);
			item.addProperty("target", target);
			// 新字段：明确「由谁点给谁」以及解析前的链接，老字段全部保留
			item.addProperty("targetName", targetName);
			item.addProperty("from", entry.player);
			item.addProperty("to", targetName);
			item.addProperty("originalUrl", entry.originalUrl == null ? "" : entry.originalUrl);
			item.addProperty("durationMs", entry.durationMs);
			item.addProperty("songId", entry.songId);
			item.addProperty("title", entry.title);
			item.addProperty("artist", entry.artist);
			item.addProperty("cover", entry.cover == null ? "" : entry.cover);
			item.addProperty("state", entry.state);
			item.addProperty("message", entry.message);
			item.addProperty("playing", entry.playing);
			item.addProperty("listeners", entry.listeners.size());
			item.addProperty("broadcast", entry.broadcast);
			item.addProperty("requestedAt", entry.requestedAt);
			item.addProperty("mine", entry.player.equalsIgnoreCase(session.name()));
			array.add(item);
		}
		JsonObject body = ok();
		body.add("entries", array);
		body.addProperty("online", OnlineRegistry.size());
		return body;
	}

	/** 各客户端正在播放的歌曲：GET /api/playing */
	private void apiPlaying(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		sendJson(exchange, 200, playingPayload(session));
	}

	JsonObject playingPayload(SessionStore.Session session) {
		List<RequestLog.PlayingClient> clients = SiCore.requests().playingClients();
		JsonArray array = new JsonArray();
		for (RequestLog.PlayingClient client : clients) {
			JsonObject item = new JsonObject();
			item.addProperty("uuid", client.uuid() == null ? "" : client.uuid().toString());
			// 侧栏悬停头像要名字：优先在线表，掉线后仍能显示历史名字
			OnlineRegistry.Info info = OnlineRegistry.get(client.uuid());
			String playerName = info == null ? "" : info.name();
			item.addProperty("name", playerName);
			// 头像地址跟 /api/me、/api/chat 走同一个模板，否则前端只能画字母占位
			item.addProperty("avatar", playerName.isEmpty()
					? "" : avatarFor(playerName, SiCore.accounts().get(playerName)));
			item.addProperty("requestId", client.requestId());
			item.addProperty("title", client.title());
			item.addProperty("artist", client.artist());
			item.addProperty("requester", client.requester());
			item.addProperty("at", client.at());
			array.add(item);
		}
		JsonObject body = ok();
		body.addProperty("count", clients.size());
		body.addProperty("startedAt", SiCore.startedAt);
		body.add("clients", array);
		return body;
	}

	// --------------------------------------------------------------- 消息

	/** 网页发一条消息，直接出现在目标玩家（或全服）的聊天栏里 */
	private void apiMessage(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			sendError(exchange, 405, "请使用 POST");
			return;
		}
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}

		JsonObject request = readJson(exchange);
		String text = ChatService.clean(str(request, "text"));
		if (text.isEmpty()) {
			sendError(exchange, 400, "先写点什么吧");
			return;
		}

		String targetName = str(request, "target");
		boolean broadcast = ALL.equals(targetName) && config.allowBroadcast;

		long now = System.currentTimeMillis();
		long cooldownMs = 3000L;
		String cooldownKey = session.name().toLowerCase(Locale.ROOT);
		Long last = messageCooldowns.get(cooldownKey);
		if (last != null && now - last < cooldownMs) {
			long wait = (cooldownMs - (now - last) + 999) / 1000;
			sendError(exchange, 429, "发得太快了，请 " + wait + " 秒后再试");
			return;
		}

		UUID targetUuid = null;
		if (!broadcast) {
			if (targetName.isBlank() || targetName.equalsIgnoreCase("self")) {
				OnlineRegistry.Info self = OnlineRegistry.byName(session.name());
				if (self == null) {
					sendError(exchange, 400, "你当前不在服务器里，请选择一位在线玩家");
					return;
				}
				targetName = self.name();
			}
			OnlineRegistry.Info target = OnlineRegistry.byName(targetName);
			if (target == null) {
				sendError(exchange, 400, "玩家 " + targetName + " 不在线");
				return;
			}
			targetName = target.name();
			targetUuid = target.uuid();
		}

		MinecraftServer server = SiCore.server;
		if (server == null) {
			sendError(exchange, 503, "服务器还没准备好");
			return;
		}

		ChatService.Line line = SiCore.chat().add(session.name(), text, ChatService.WEB);
		SiCore.events().add(EventLog.WEB, session.name(), text);
		messageCooldowns.put(cooldownKey, now);

		final UUID uuid = targetUuid;
		final String to = targetName;
		final boolean toAll = broadcast;
		server.executeIfPossible(() -> deliver(uuid, session.name(), text, to, toAll));

		JsonObject body = ok();
		body.addProperty("id", line.id);
		body.addProperty("text", text);
		body.addProperty("target", broadcast ? "" : to);
		body.addProperty("broadcast", broadcast);
		body.addProperty("at", line.at);
		sendJson(exchange, 200, body);
	}

	/** 游戏内对话：玩家在游戏里说的话 + 网页发进来的消息 */
	/**
	 * 游戏内对话：GET /api/chat?limit=&before=
	 *
	 * <p>{@code before} 是消息 id 游标，用来往上翻更早的消息；不传就是最新的 limit 条。
	 * 响应里的 {@code hasMore} 告诉前端上面还有没有，避免一直空翻。</p>
	 */
	private void apiChat(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		int limit = intParam(exchange, "limit", 80, 1, 200);
		long before = longParam(exchange, "before", 0);
		sendJsonCacheable(exchange, chatPayload(session, limit, before));
	}

	JsonObject chatPayload(SessionStore.Session session, int limit, long before) {
		/* 多取一条用来判断「还有没有更早的」，返回前再砍掉 */
		List<ChatService.Line> slice = SiCore.chat().olderThan(limit + 1, before);
		boolean hasMore = slice.size() > limit;
		if (hasMore) slice = slice.subList(slice.size() - limit, slice.size());

		JsonArray array = new JsonArray();
		for (ChatService.Line line : slice) {
			JsonObject item = new JsonObject();
			item.addProperty("id", line.id);
			item.addProperty("name", line.name);
			item.addProperty("text", line.text);
			item.addProperty("source", line.source);
			item.addProperty("at", line.at);
			item.addProperty("mine", line.name.equalsIgnoreCase(session.name()));
			item.addProperty("avatar", avatarFor(line.name, SiCore.accounts().get(line.name)));
			array.add(item);
		}
		JsonObject body = ok();
		body.add("messages", array);
		body.addProperty("maxLength", ChatService.MAX_LENGTH);
		body.addProperty("hasMore", hasMore);
		return body;
	}

	/**
	 * 事件流：GET /api/events?since=&limit=&types=
	 *
	 * <p>聊天、进服、离服、死亡、执行命令都在这条流里，每条带 {@code at}（毫秒）和
	 * {@code time}（HH:mm:ss）。客户端拿响应里的 {@code latest} 当下次的 {@code since}，
	 * 就只回新增的那几条。</p>
	 *
	 * <p>记录哪几类由 {@code si.json} 的 {@code eventTypes} 决定，关掉的类型不会出现在这里。</p>
	 */
	private void apiEvents(HttpExchange exchange) throws IOException {
		SessionStore.Session session = session(exchange);
		if (session == null) {
			sendError(exchange, 401, "请先登录");
			return;
		}
		long since = longParam(exchange, "since", 0);
		int limit = intParam(exchange, "limit", 100, 1, 400);
		sendJsonCacheable(exchange, eventsPayload(session, limit, since, queryParam(exchange, "types")));
	}

	JsonObject eventsPayload(SessionStore.Session session, int limit, long since, String raw) {
		Set<String> types = new LinkedHashSet<>();
		if (raw != null && !raw.isBlank()) {
			for (String part : raw.split(",")) {
				String value = part.trim().toLowerCase(Locale.ROOT);
				if (!value.isEmpty()) types.add(value);
			}
		}

		EventLog log = SiCore.events();
		JsonArray array = new JsonArray();
		for (EventLog.Event event : log.recent(limit, since, types)) {
			JsonObject item = new JsonObject();
			item.addProperty("id", event.id);
			item.addProperty("at", event.at);
			item.addProperty("time", TIME.format(Instant.ofEpochMilli(event.at)));
			item.addProperty("type", event.type);
			item.addProperty("player", event.player);
			item.addProperty("text", event.text);
			if (event.detail != null && !event.detail.isBlank()) {
				item.addProperty("detail", event.detail);
			}
			array.add(item);
		}

		JsonArray recorded = new JsonArray();
		for (String type : log.types()) recorded.add(type);

		JsonObject body = ok();
		body.add("events", array);
		body.addProperty("latest", log.latest());
		body.addProperty("enabled", !log.types().isEmpty());
		body.add("recorded", recorded);
		return body;
	}

	/** 必须在服务端线程执行 */
	private void deliver(UUID targetUuid, String from, String text, String to, boolean broadcast) {
		MinecraftServer server = SiCore.server;
		if (server == null) return;
		// 尽量贴近原版聊天：<名字> 内容，网页来的在行首加个 [Web]
		MutableComponent line = Component.literal("[Web] ").withStyle(ChatFormatting.DARK_AQUA)
				.append(Component.literal("<" + from + "> ").withStyle(ChatFormatting.WHITE))
				.append(Component.literal(text).withStyle(ChatFormatting.WHITE));
		if (broadcast) {
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				player.sendSystemMessage(line);
			}
			return;
		}
		ServerPlayer target = server.getPlayerList().getPlayer(targetUuid);
		if (target != null) {
			target.sendSystemMessage(line);
			return;
		}
		Si.LOGGER.info("消息没能送达 {}（已离线）：{}", to, text);
	}

	// --------------------------------------------------------- 内部工具

	private void dispatch(UUID targetUuid, String requestId, String url, String originalUrl,
						  String songId, long durationMs, String title,
						  String artist, String requester, boolean broadcast) {
		MinecraftServer server = SiCore.server;
		if (server == null) {
			SiCore.requests().finish(requestId, RequestLog.FAILED, "服务器未就绪");
			return;
		}
		server.executeIfPossible(() -> {
			if (broadcast) {
				int sent = 0;
				for (ServerPlayer player : server.getPlayerList().getPlayers()) {
					if (SiNetworking.canPlay(player)) {
						// 先登记接收者：半路掉线的话服务端才知道这条该收尾
						SiCore.requests().addListener(requestId, player.getUUID());
						SiNetworking.sendPlay(player, requestId, url, title, artist, requester,
								SiCore.volumeOf(player.getUUID()), true,
								originalUrl, songId, durationMs);
						sent++;
					}
				}
				if (sent == 0) {
					SiCore.requests().finish(requestId, RequestLog.FAILED, "没有可播放的客户端");
				}
				return;
			}
			ServerPlayer target = server.getPlayerList().getPlayer(targetUuid);
			if (target == null) {
				SiCore.requests().finish(requestId, RequestLog.FAILED, "玩家已离线");
				return;
			}
			if (!SiNetworking.canPlay(target)) {
				SiCore.requests().finish(requestId, RequestLog.FAILED, "客户端未安装 Cu 模组");
				return;
			}
			SiCore.requests().addListener(requestId, target.getUUID());
			SiNetworking.sendPlay(target, requestId, url, title, artist, requester,
					SiCore.volumeOf(targetUuid), false, originalUrl, songId, durationMs);
		});
	}

	private JsonObject userPayload(String username) {
		JsonObject body = ok();
		body.addProperty("loggedIn", true);
		OnlineRegistry.Info info = OnlineRegistry.byName(username);
		AccountStore.Account account = SiCore.accounts().get(username);
		JsonObject user = new JsonObject();
		user.addProperty("name", username);
		user.addProperty("online", info != null);
		user.addProperty("hasCu", info != null && info.hasCu());
		user.addProperty("avatar", avatarFor(username, account));
		user.addProperty("createdAt", account == null ? 0L : account.createdAt);
		body.add("user", user);
		body.add("netease", neteasePayload(username));
		body.add("server", serverPayload());
		return body;
	}

	private String avatarFor(String name, AccountStore.Account account) {
		String template = config.avatarUrl;
		if (template == null || template.isBlank()) return "";
		String uuid = account == null || account.uuid == null ? "" : account.uuid;
		return template
				.replace("{name}", java.net.URLEncoder.encode(name, StandardCharsets.UTF_8))
				.replace("{uuid}", uuid);
	}

	private JsonObject neteasePayload(String username) {
		NeteaseStore.Entry entry = SiCore.netease() == null ? null : SiCore.netease().get(username);
		JsonObject body = new JsonObject();
		body.addProperty("enabled", config.neteaseLogin);
		body.addProperty("bound", entry != null);
		body.addProperty("nickname", entry == null ? "" : entry.nickname);
		return body;
	}

	private JsonObject serverPayload() {
		JsonObject server = new JsonObject();
		server.addProperty("name", config.serverName);
		server.addProperty("url", SiCore.baseUrl());
		server.addProperty("online", OnlineRegistry.size());
		server.addProperty("allowBroadcast", config.allowBroadcast);
		server.addProperty("startedAt", SiCore.startedAt);
		// 网页设置页用它填充解析服务默认地址；用户改了只影响自己的浏览器，不改服务器配置
		JsonObject parse = new JsonObject();
		parse.addProperty("enabled", config.externalMusicEnabled);
		parse.addProperty("base", config.externalParseBase == null ? "" : config.externalParseBase);
		parse.addProperty("mode", config.externalParseMode);
		parse.addProperty("proxyBase", config.externalProxyBase == null ? "" : config.externalProxyBase);
		server.add("parse", parse);
		return server;
	}

	private static JsonObject ok() {
		JsonObject object = new JsonObject();
		object.addProperty("ok", true);
		return object;
	}

	/** 小段纯文本/HTML 响应（网页未就绪提示、404 等）。 */
	private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
		sendText(exchange, status, text, "text/plain; charset=utf-8");
	}

	private static void sendText(HttpExchange exchange, int status, String text, String type) throws IOException {
		byte[] data = text.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", type);
		exchange.sendResponseHeaders(status, data.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(data);
		}
	}

	private static String escapeHtml(String text) {
		if (text == null) return "";
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
				.replace("\"", "&quot;").replace("'", "&#39;");
	}

	/** JSON 压缩阈值：小于这个体积 gzip 反而得不偿失 */
	private static final int JSON_GZIP_THRESHOLD = 1024;

	/**
	 * 写出 JSON。浏览器会自动带 Accept-Encoding，超过 1KB 就 gzip，
	 * 前端代码完全不用改；ETag 仍按未压缩字节算，304 行为不受影响。
	 */
	private void sendJson(HttpExchange exchange, int status, JsonObject body) throws IOException {
		byte[] data = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		if (data.length >= JSON_GZIP_THRESHOLD && acceptsGzip(exchange)) {
			byte[] packed = gzip(data);
			if (packed != null && packed.length < data.length) {
				exchange.getResponseHeaders().set("Content-Encoding", "gzip");
				exchange.getResponseHeaders().add("Vary", "Accept-Encoding");
				data = packed;
			}
		}
		exchange.sendResponseHeaders(status, data.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(data);
		}
	}

	private void sendError(HttpExchange exchange, int status, String message) throws IOException {
		sendError(exchange, status, message, null);
	}

	/**
	 * 带错误码的失败响应。前端靠 {@code code} 分辨「为什么没点成」，
	 * 不用去猜中文文案，改动措辞也不会破坏前端逻辑。
	 */
	private void sendError(HttpExchange exchange, int status, String message, String code) throws IOException {
		JsonObject body = new JsonObject();
		body.addProperty("ok", false);
		body.addProperty("error", message);
		if (code != null) body.addProperty("code", code);
		sendJson(exchange, status, body);
	}

	/**
	 * 带 ETag 的 JSON 响应：内容没变就回 304。
	 *
	 * <p>网页每 3 秒轮询一次 /api/entries，绝大多数时候内容是一样的，
	 * 用 304 省掉整包传输和前端的一次 JSON 解析。Cache-Control 用 no-cache
	 * （允许缓存，但每次都要回来确认一次）。</p>
	 */
	private void sendJsonCacheable(HttpExchange exchange, JsonObject body) throws IOException {
		byte[] data = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		String etag = etagOf(data);
		exchange.getResponseHeaders().set("ETag", etag);
		exchange.getResponseHeaders().set("Cache-Control", "no-cache");
		exchange.getResponseHeaders().add("Vary", "Accept-Encoding");
		if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		if (data.length >= JSON_GZIP_THRESHOLD && acceptsGzip(exchange)) {
			byte[] packed = gzip(data);
			if (packed != null && packed.length < data.length) {
				exchange.getResponseHeaders().set("Content-Encoding", "gzip");
				data = packed;
			}
		}
		exchange.sendResponseHeaders(200, data.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(data);
		}
	}

	private JsonObject readJson(HttpExchange exchange) {
		return readJson(exchange, 64 * 1024);
	}

	private JsonObject readJson(HttpExchange exchange, int maxBytes) {
		try (InputStream in = exchange.getRequestBody()) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[4096];
			int total = 0;
			int n;
			while (total < maxBytes && (n = in.read(buffer, 0, Math.min(buffer.length, maxBytes - total))) > 0) {
				out.write(buffer, 0, n);
				total += n;
			}
			String text = out.toString(StandardCharsets.UTF_8);
			if (text.isBlank()) return new JsonObject();
			JsonElement element = JsonParser.parseString(text);
			return element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
		} catch (Exception e) {
			return new JsonObject();
		}
	}

	private static String str(JsonObject object, String key) {
		if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
		try {
			return object.get(key).getAsString().trim();
		} catch (Exception e) {
			return "";
		}
	}

	private static long longValue(JsonObject object, String key) {
		if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0L;
		try {
			return object.get(key).getAsLong();
		} catch (Exception e) {
			return 0L;
		}
	}

	/** 整数查询参数，越界自动夹到 [min, max]，解析失败用默认值 */
	private static int intParam(HttpExchange exchange, String key, int fallback, int min, int max) {
		String raw = queryParam(exchange, key);
		if (raw == null || raw.isBlank()) return fallback;
		try {
			int value = Integer.parseInt(raw.trim());
			return Math.max(min, Math.min(max, value));
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static long longParam(HttpExchange exchange, String key, long fallback) {
		String raw = queryParam(exchange, key);
		if (raw == null || raw.isBlank()) return fallback;
		try {
			return Long.parseLong(raw.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static String queryParam(HttpExchange exchange, String key) {
		String query = exchange.getRequestURI().getRawQuery();
		if (query == null || query.isEmpty()) return "";
		for (String pair : query.split("&")) {
			int eq = pair.indexOf('=');
			if (eq < 0) continue;
			String name = java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
			if (name.equals(key)) {
				return java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
			}
		}
		return "";
	}

	/**
	 * 取当前会话：Cookie 优先（内置网页），其次 {@code Authorization: Bearer}（外部页面），
	 * 最后 {@code ?token=}（给没法加请求头的场景兜底，比如简单 <img>/<a> 调试）。
	 */
	private SessionStore.Session session(HttpExchange exchange) {
		SessionStore.Session session = validSession(SiCore.sessions().get(cookie(exchange, COOKIE)));
		if (session != null) return session;
		if (!config.tokenAuth) return null;
		return validSession(SiCore.sessions().get(bearerToken(exchange)));
	}

	/** 已登录也要每次校验封禁：封禁后不等会话过期，下一次请求就失效 */
	private SessionStore.Session validSession(SessionStore.Session session) {
		if (session == null) return null;
		if (config.blockBannedFromConsole && SiCore.accounts().isBanned(session.name())) {
			SiCore.sessions().removeByName(session.name());
			return null;
		}
		return session;
	}

	/** 从 Authorization 头或 ?token= 里取 token，没有就返回 null */
	private static String bearerToken(HttpExchange exchange) {
		String header = exchange.getRequestHeaders().getFirst("Authorization");
		if (header != null && !header.isBlank()) {
			String value = header.trim();
			if (value.regionMatches(true, 0, "Bearer ", 0, 7)) {
				value = value.substring(7).trim();
			}
			// 有的工具只填 token 不写 Bearer 前缀，也认
			if (!value.isEmpty() && value.indexOf(' ') < 0) return value;
			return null;
		}
		String token = queryParam(exchange, "token");
		return token.isBlank() ? null : token;
	}

	private static String cookie(HttpExchange exchange, String name) {
		List<String> headers = exchange.getRequestHeaders().get("Cookie");
		if (headers == null) return null;
		for (String header : headers) {
			for (String part : header.split(";")) {
				String trimmed = part.trim();
				if (trimmed.startsWith(name + "=")) {
					return trimmed.substring(name.length() + 1);
				}
			}
		}
		return null;
	}

	private void setCookie(HttpExchange exchange, String token) {
		long maxAge = Math.max(1, config.sessionHours) * 3600L;
		exchange.getResponseHeaders().add("Set-Cookie",
				COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + maxAge);
	}

	private static String ipOf(HttpExchange exchange) {
		String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
		if (forwarded != null && !forwarded.isBlank()) {
			return forwarded.split(",")[0].trim();
		}
		InetSocketAddress remote = exchange.getRemoteAddress();
		return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
	}

	private boolean allowLogin(String ip) {
		long now = System.currentTimeMillis();
		if (loginAttempts.size() > 256) {
			// 扫一遍，把 5 分钟内没再尝试过的 IP 清掉，避免被刷爆内存
			loginAttempts.entrySet().removeIf(entry -> {
				Deque<Long> deque = entry.getValue();
				synchronized (deque) {
					Long last = deque.peekLast();
					return last == null || now - last > 5 * 60_000L;
				}
			});
		}
		Deque<Long> attempts = loginAttempts.computeIfAbsent(ip, k -> new ArrayDeque<>());
		synchronized (attempts) {
			while (!attempts.isEmpty() && now - attempts.peekFirst() > 5 * 60_000L) {
				attempts.pollFirst();
			}
			if (attempts.size() >= 12) return false;
			attempts.addLast(now);
			return true;
		}
	}
}
