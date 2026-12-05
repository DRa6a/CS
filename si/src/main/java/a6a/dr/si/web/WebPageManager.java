package a6a.dr.si.web;

import a6a.dr.Si;
import a6a.dr.si.SiConfig;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 点歌台网页的外部部署管理器。
 *
 * <p>模组不再自带网页文件。服务器启动时检查 {@code config/si/web-pages/}，
 * 缺少必要文件（或下载地址发生变化）就从 {@code si.json -> pageDownloadUrl}
 * 下载一个 zip 包，校验 SHA-256 后解压到该目录。下载在守护线程里进行，
 * 与游戏进程并行，不阻塞开服；网页服务本身照常启动，只是页面不可用时给提示。</p>
 *
 * <p>下载地址变化时的哈希探测顺序：HEAD 的 {@code X-Checksum-Sha256} /
 * {@code X-Web-Sha256} / {@code Digest: sha-256=...} / 形如 SHA-256 的 ETag，
 * 再退回到 {@code <下载地址>.sha256} 小文本。能拿到且和本地一致就不下载。</p>
 */
public final class WebPageManager {
	private static final Gson GSON = new Gson();
	private static final List<String> REQUIRED = List.of(
			"index.html", "assets/css/app.css", "assets/js/core.js");
	private static final String META_NAME = "web-source.json";
	private static final String TMP_NAME = "si-web-download.part";
	private static final String STAGING_NAME = "si-web-staging";
	private static final long MAX_ZIP_BYTES = 128L * 1024 * 1024;
	private static final int MAX_ENTRIES = 512;

	private final SiConfig config;
	private final Path base;
	private final Path dir;
	private final Path metaFile;
	private final AtomicLong version = new AtomicLong();

	private volatile boolean ready;
	private volatile String status = "尚未检查";
	private volatile String sha256 = "";
	private volatile String installedUrl = "";

	public WebPageManager(SiConfig config) {
		this.config = config;
		this.base = SiConfig.file().getParent().resolve("si");
		this.dir = base.resolve("web-pages");
		this.metaFile = base.resolve(META_NAME);
		checkLocal();
	}

	public Path dir() {
		return dir;
	}

	public boolean ready() {
		return ready;
	}

	public String status() {
		return status;
	}

	public String sha256() {
		return sha256;
	}

	public long version() {
		return version.get();
	}

	/** 读取已部署的网页文件；文件不存在返回 null。路径必须留在网页目录内。 */
	public byte[] read(String name) {
		if (!ready || name == null || name.isBlank() || name.contains("..") || name.startsWith("/")) return null;
		try {
			Path path = dir.resolve(name).normalize();
			if (!path.startsWith(dir) || !Files.isRegularFile(path)) return null;
			return Files.readAllBytes(path);
		} catch (IOException e) {
			return null;
		}
	}

	/** 开服时调用：启动异步检查/下载，绝不阻塞游戏进程。 */
	public void startAsync() {
		if (!config.enabled || !config.serveBuiltinPage) {
			status = "网页服务已在配置中关闭";
			return;
		}
		String url = normalizedUrl(config.pageDownloadUrl);
		if (url.isEmpty()) {
			if (ready) {
				Si.LOGGER.info("点歌台网页已就绪：{}（未配置 pageDownloadUrl，不会自动更新）", dir);
			} else {
				status = "网页目录缺少必要文件，且 si.json 未配置 pageDownloadUrl";
				Si.LOGGER.warn("点歌台网页不可用：{} 缺少 {}；请在 si.json 配置 pageDownloadUrl。"
						+ "游戏不受影响，API 仍可使用。", dir, String.join("、", REQUIRED));
			}
			return;
		}
		Thread thread = new Thread(this::sync, "Si-Web-Download");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		thread.start();
	}

	private void checkLocal() {
		try {
			boolean ok = true;
			for (String name : REQUIRED) {
				Path file = dir.resolve(name);
				if (!Files.isRegularFile(file) || Files.size(file) < 16) {
					ok = false;
					break;
				}
			}
			if (!ok) {
				ready = false;
				status = "网页目录缺少必要文件：" + String.join("、", REQUIRED);
				return;
			}
			if (Files.isRegularFile(metaFile)) {
				JsonObject meta = GSON.fromJson(Files.readString(metaFile, StandardCharsets.UTF_8), JsonObject.class);
				if (meta != null) {
					installedUrl = normalizedUrl(string(meta, "url"));
					sha256 = string(meta, "sha256");
				}
			}
			ready = true;
			status = "网页已就绪";
			version.incrementAndGet();
		} catch (Exception e) {
			ready = false;
			status = "读取网页目录失败：" + e.getMessage();
			Si.LOGGER.warn("读取点歌台网页目录失败", e);
		}
	}

	private void sync() {
		String url = normalizedUrl(config.pageDownloadUrl);
		if (url.isEmpty()) return;
		if (ready && url.equals(installedUrl)) {
			Si.LOGGER.info("点歌台网页下载地址未变化，跳过检查：{}", url);
			return;
		}
		Si.LOGGER.info("检查点歌台网页更新：{}", url);
		String remote = probeHash(url);
		if (remote != null && remote.equalsIgnoreCase(sha256) && ready) {
			installedUrl = url;
			status = "网页已就绪";
			writeMeta();
			Si.LOGGER.info("下载地址变化但压缩包哈希一致（{}），跳过下载", remote);
			return;
		}
		if (remote == null) {
			Si.LOGGER.info("下载地址未提供可读取的 SHA-256，下载压缩包后对比");
		}
		download(url, remote);
	}

	/** 尽量不下载整包就拿到远端哈希；拿不到时返回 null。 */
	private String probeHash(String url) {
		HttpURLConnection connection = null;
		try {
			connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
			connection.setRequestMethod("HEAD");
			connection.setInstanceFollowRedirects(true);
			connection.setConnectTimeout(8_000);
			connection.setReadTimeout(8_000);
			connection.setRequestProperty("User-Agent", "Si-Web-Updater/1");
			int code = connection.getResponseCode();
			if (code >= 200 && code < 300) {
				// 只信明确声明算法的头。GitHub Raw 的 ETag 也是 64 位十六进制，
				// 但它是对象 ETag，不是文件 SHA-256，误用会导致校验必然失败。
				String[] candidates = {
						connection.getHeaderField("X-Checksum-Sha256"),
						connection.getHeaderField("X-Web-Sha256"),
						digestHash(connection.getHeaderField("Digest")),
						etagHash(connection.getHeaderField("ETag"))
				};
				for (String candidate : candidates) {
					String hash = hashOf(candidate);
					if (hash != null) return hash;
				}
			}
		} catch (Exception e) {
			Si.LOGGER.debug("HEAD 探测网页哈希失败：{}", e.toString());
		} finally {
			if (connection != null) connection.disconnect();
		}
		// 常见静态托管做法：包旁边放一个同名 .sha256 文本
		HttpURLConnection sidecar = null;
		try {
			sidecar = (HttpURLConnection) URI.create(url + ".sha256").toURL().openConnection();
			sidecar.setInstanceFollowRedirects(true);
			sidecar.setConnectTimeout(8_000);
			sidecar.setReadTimeout(8_000);
			if (sidecar.getResponseCode() / 100 == 2) {
				try (InputStream in = sidecar.getInputStream()) {
					String text = new String(in.readNBytes(4096), StandardCharsets.UTF_8);
					return hashOf(text);
				}
			}
		} catch (Exception e) {
			Si.LOGGER.debug("读取 .sha256 失败：{}", e.toString());
		} finally {
			if (sidecar != null) sidecar.disconnect();
		}
		return null;
	}

	private void download(String url, String expectedHash) {
		HttpURLConnection connection = null;
		Path tmp = base.resolve(TMP_NAME);
		Path staging = base.resolve(STAGING_NAME);
		try {
			Files.createDirectories(base);
			connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
			connection.setInstanceFollowRedirects(true);
			connection.setConnectTimeout(15_000);
			connection.setReadTimeout(30_000);
			connection.setRequestProperty("User-Agent", "Si-Web-Updater/1");
			int code = connection.getResponseCode();
			if (code / 100 != 2) throw new IOException("HTTP " + code);
			long total = connection.getContentLengthLong();
			long done = 0;
			long nextStep = 25;
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			Si.LOGGER.info("开始下载点歌台网页：{}", url);
			try (InputStream in = new BufferedInputStream(connection.getInputStream(), 64 * 1024);
				 OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp), 64 * 1024)) {
				byte[] buffer = new byte[64 * 1024];
				int n;
				while ((n = in.read(buffer)) > 0) {
					done += n;
					if (done > MAX_ZIP_BYTES) throw new IOException("网页压缩包过大");
					out.write(buffer, 0, n);
					digest.update(buffer, 0, n);
					int percent = total > 0 ? (int) (done * 100 / total) : -1;
					if (total > 0 ? percent >= nextStep : done >= nextStep * 2 * 1024 * 1024) {
						Si.LOGGER.info("下载网页进度：{}% ({} / {} 字节)",
								total > 0 ? percent : nextStep, done, total > 0 ? total : "未知");
						nextStep += 25;
					}
				}
			}
			if (done < 100) throw new IOException("网页压缩包为空");
			String actual = hex(digest.digest());
			Si.LOGGER.info("网页压缩包下载完成：{} 字节，SHA-256={}", done, actual);
			if (expectedHash != null && !expectedHash.equalsIgnoreCase(actual)) {
				throw new IOException("压缩包哈希与远端声明不一致：" + actual + " != " + expectedHash);
			}
			if (!ready && actual.equalsIgnoreCase(sha256)) {
				// 本地文件被删了，但包没变：没必要重新解压，重新校验后按旧文件处理也不安全，
				// 这里仍然解压一遍，保证目录内容一定和哈希对应。
				Si.LOGGER.info("本地网页文件缺失，按同一压缩包重新部署");
			}
			unpack(tmp, staging);
			Files.deleteIfExists(tmp);
			install(staging, url, actual);
		} catch (Exception e) {
			status = "网页下载失败：" + e.getMessage();
			Si.LOGGER.warn("更新点歌台网页失败：{}", e.toString());
			deleteQuietly(staging);
		} finally {
			if (connection != null) connection.disconnect();
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException ignored) {
			}
		}
	}

	private void unpack(Path zip, Path staging) throws IOException {
		deleteQuietly(staging);
		Files.createDirectories(staging);
		// Fabric 在开发环境可能给出相对路径，normalize 会吃掉开头的 "."，
		// 统一转绝对路径再比较，否则合法条目也会被误判成路径穿越
		Path root = staging.toAbsolutePath().normalize();
		int entries = 0;
		try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
			ZipEntry entry;
			while ((entry = in.getNextEntry()) != null) {
				if (entry.isDirectory()) continue;
				if (++entries > MAX_ENTRIES) throw new IOException("压缩包条目过多");
				String name = entry.getName().replace('\\', '/');
				while (name.startsWith("./")) name = name.substring(2);
				Path target = root.resolve(name).normalize();
				if (!target.startsWith(root)) throw new IOException("压缩包包含非法路径：" + entry.getName());
				Files.createDirectories(target.getParent());
				Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		// 有些打包工具会套一层顶层目录，去掉后按标准结构校验
		if (!Files.isRegularFile(staging.resolve("index.html"))) {
			try (Stream<Path> children = Files.list(staging)) {
				List<Path> roots = children.filter(Files::isDirectory).toList();
				if (roots.size() == 1 && Files.isRegularFile(roots.get(0).resolve("index.html"))) {
					Path flat = base.resolve(STAGING_NAME + "-flat");
					deleteQuietly(flat);
					Files.createDirectories(flat);
					try (Stream<Path> files = Files.walk(roots.get(0))) {
						for (Path path : files.filter(Files::isRegularFile).toList()) {
							Path target = flat.resolve(roots.get(0).relativize(path)).normalize();
							Files.createDirectories(target.getParent());
							Files.move(path, target);
						}
					}
					deleteQuietly(staging);
					Files.move(flat, staging);
				}
			}
		}
		for (String name : REQUIRED) {
			if (!Files.isRegularFile(staging.resolve(name))) {
				throw new IOException("压缩包缺少网页文件：" + name);
			}
		}
	}

	private void install(Path staging, String url, String hash) throws IOException {
		deleteQuietly(dir);
		try {
			Files.move(staging, dir, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			Files.move(staging, dir, StandardCopyOption.REPLACE_EXISTING);
		}
		installedUrl = url;
		sha256 = hash;
		writeMeta();
		ready = true;
		status = "网页已就绪";
		version.incrementAndGet();
		Si.LOGGER.info("点歌台网页已部署：{}（{}，SHA-256={})", dir, url, hash);
	}

	private void writeMeta() {
		try {
			JsonObject meta = new JsonObject();
			meta.addProperty("url", installedUrl);
			meta.addProperty("sha256", sha256);
			meta.addProperty("installedAt", System.currentTimeMillis());
			Files.createDirectories(metaFile.getParent());
			Files.writeString(metaFile, GSON.toJson(meta), StandardCharsets.UTF_8);
		} catch (IOException e) {
			Si.LOGGER.warn("保存网页来源信息失败", e);
		}
	}

	private static void deleteQuietly(Path path) {
		if (path == null || !Files.exists(path)) return;
		try (Stream<Path> walk = Files.walk(path)) {
			for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
				try {
					Files.deleteIfExists(p);
				} catch (IOException ignored) {
				}
			}
		} catch (IOException ignored) {
		}
	}

	private static String normalizedUrl(String value) {
		if (value == null) return "";
		String url = value.trim();
		while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
		return url;
	}

	private static String string(JsonObject object, String key) {
		if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
		try {
			return object.get(key).getAsString();
		} catch (Exception e) {
			return "";
		}
	}

	private static String digestHash(String header) {
		if (header == null) return null;
		for (String part : header.split(",")) {
			String value = part.trim();
			if (value.toLowerCase(Locale.ROOT).startsWith("sha-256=")) return value.substring(8).trim();
		}
		return null;
	}

	/** 只接受显式带 sha256 前缀的 ETag，普通 ETag 不能当文件哈希用 */
	private static String etagHash(String header) {
		if (header == null) return null;
		String value = header.trim();
		if (value.startsWith("W/")) value = value.substring(2).trim();
		if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
			value = value.substring(1, value.length() - 1);
		}
		String lower = value.toLowerCase(Locale.ROOT);
		if (lower.startsWith("sha256-") || lower.startsWith("sha256:")) return value.substring(7);
		return null;
	}

	private static String hashOf(String text) {
		if (text == null) return null;
		String value = text.trim().replaceAll("\\s+", "");
		if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
			value = value.substring(1, value.length() - 1);
		}
		if (value.toLowerCase(Locale.ROOT).startsWith("sha-256=")) value = value.substring(8);
		if (value.length() != 64) return null;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return null;
		}
		return value.toLowerCase(Locale.ROOT);
	}

	private static String hex(byte[] bytes) {
		char[] chars = new char[bytes.length * 2];
		String digits = "0123456789abcdef";
		for (int i = 0; i < bytes.length; i++) {
			int v = bytes[i] & 0xFF;
			chars[i * 2] = digits.charAt(v >>> 4);
			chars[i * 2 + 1] = digits.charAt(v & 0x0F);
		}
		return new String(chars);
	}
}
