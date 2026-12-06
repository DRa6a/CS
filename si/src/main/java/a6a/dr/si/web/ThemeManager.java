package a6a.dr.si.web;

import a6a.dr.Si;
import a6a.dr.si.SiConfig;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 官方主题包管理。
 *
 * <p>主题清单在 {@code config/si/themes.json}，改完保存即生效（网页每次请求
 * {@code /api/themes} 都会检查文件时间；有变化就异步下载新包，不重启服务器、
 * 不阻塞游戏线程）。主题包在磁盘上只留一份：{@code config/si/theme-pages/<id>.zip}
 * （缓存，重启不用重新下载）+ {@code <id>.json}（来源 / 哈希 / 版本），
 * 解压结果直接进内存，不再落一份展开的网页文件。WebServer 以同源页面提供，
 * 因此主题拥有完整网页能力，不再走沙箱/能力桥。</p>
 */
public final class ThemeManager {
	private static final Gson GSON = new Gson();
	private static final String CONFIG_NAME = "themes.json";
	/** 缓存的主题包：theme-pages/&lt;id&gt;.zip */
	private static final String ZIP_SUFFIX = ".zip";
	/** 缓存元数据：theme-pages/&lt;id&gt;.json（来源 / 哈希 / 名字 / 版本） */
	private static final String META_SUFFIX = ".json";
	private static final List<String> REQUIRED = List.of("index.html", "assets/css/app.css", "assets/js/core.js");
	private static final long MAX_ZIP_BYTES = 128L * 1024 * 1024;
	private static final int MAX_ENTRIES = 512;
	private static final String DEFAULT_URL = "https://raw.githubusercontent.com/DRa6a/CS/main/themes/default/si-web.zip";

	public record ThemeEntry(String id, String name, String url, String sha256) {
	}

	private static final class ThemeState {
		volatile boolean ready;
		volatile String status = "尚未检查";
		volatile String sha256 = "";
		volatile String installedUrl = "";
		volatile String name = "";
		volatile String version = "";
		volatile long versionNo;
		volatile Map<String, byte[]> assets = Map.of();
	}

	private final SiConfig config;
	private final Path base;
	private final Path configFile;
	private final Path pagesRoot;
	private final ExecutorService pool;
	private final Map<String, ThemeState> states = new ConcurrentHashMap<>();
	private volatile List<ThemeEntry> themes = List.of();
	private volatile String defaultId = "default";
	private volatile long configStamp = -1L;

	public ThemeManager(SiConfig config) {
		this.config = config;
		this.base = SiConfig.file().getParent().resolve("si");
		this.configFile = base.resolve(CONFIG_NAME);
		this.pagesRoot = base.resolve("theme-pages");
		this.pool = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "Si-Theme-Download");
			t.setDaemon(true);
			return t;
		});
		loadConfig();
		syncAll();
	}

	public void close() {
		pool.shutdownNow();
	}

	/** 网页每次读主题列表时都调一次：配置文件变了就重载并异步部署。 */
	public void reloadIfChanged() {
		long stamp = stamp();
		if (stamp != configStamp) loadConfigAndSync();
	}

	private long stamp() {
		try {
			return Files.exists(configFile) ? Files.getLastModifiedTime(configFile).toMillis() : 0L;
		} catch (IOException e) {
			return -1L;
		}
	}

	private void loadConfigAndSync() {
		configStamp = stamp();
		loadConfig();
		syncAll();
	}

	private void loadConfig() {
		List<ThemeEntry> list = new ArrayList<>();
		String def = "default";
		try {
			Files.createDirectories(base);
			if (!Files.exists(configFile)) {
				String url = config.pageDownloadUrl == null || config.pageDownloadUrl.isBlank()
						? DEFAULT_URL : config.pageDownloadUrl;
				String json = "{\n  \"default\": \"default\",\n  \"themes\": [\n    {\n"
						+ "      \"id\": \"default\",\n      \"name\": \"默认主题\",\n"
						+ "      \"url\": \"" + url + "\",\n      \"sha256\": \"\"\n    }\n  ]\n}\n";
				Files.writeString(configFile, json, StandardCharsets.UTF_8);
				Si.LOGGER.info("已生成官方主题配置：{}", configFile.toAbsolutePath());
			}
			JsonObject root = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8)).getAsJsonObject();
			if (root.has("default") && !root.get("default").isJsonNull()) def = root.get("default").getAsString();
			JsonArray array = root.has("themes") && root.get("themes").isJsonArray()
					? root.getAsJsonArray("themes") : new JsonArray();
			for (JsonElement element : array) {
				if (!element.isJsonObject()) continue;
				JsonObject o = element.getAsJsonObject();
				String id = text(o, "id", "");
				if (!id.matches("[a-zA-Z0-9_-]{1,40}")) continue;
				list.add(new ThemeEntry(id, text(o, "name", id), text(o, "url", ""), text(o, "sha256", "").toLowerCase(Locale.ROOT)));
			}
		} catch (Exception e) {
			Si.LOGGER.warn("读取主题配置失败：{}", e.toString());
		}
		if (list.isEmpty()) {
			list.add(new ThemeEntry("default", "默认主题",
					config.pageDownloadUrl == null || config.pageDownloadUrl.isBlank() ? DEFAULT_URL : config.pageDownloadUrl, ""));
		}
		themes = List.copyOf(list);
		String chosen = def;
		defaultId = list.stream().anyMatch(t -> t.id().equals(chosen)) ? chosen : list.get(0).id();
		configStamp = stamp();
	}

	private static String text(JsonObject o, String key, String fallback) {
		return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : fallback;
	}

	private void syncAll() {
		for (ThemeEntry entry : themes) {
			ThemeState state = states.computeIfAbsent(entry.id(), k -> new ThemeState());
			state.name = entry.name();
			pool.submit(() -> sync(entry, state));
		}
	}

	private void sync(ThemeEntry entry, ThemeState state) {
		try {
			Path zip = pagesRoot.resolve(entry.id() + ZIP_SUFFIX);
			Path meta = pagesRoot.resolve(entry.id() + META_SUFFIX);
			migrateLegacyDir(pagesRoot.resolve(entry.id()), zip, meta);
			String url = normalizeUrl(entry.url());
			Cached cached = readMeta(meta);
			boolean haveZip = Files.isRegularFile(zip);
			if (haveZip && url.equals(normalized(cached.url()))
					&& (entry.sha256().isEmpty() || entry.sha256().equals(cached.sha256()))) {
				/* 缓存包还在、来源没变：先按配置哈希复核一遍（防止文件被手改），再直接用 */
				String actual = sha256(zip);
				if (entry.sha256().isEmpty() || entry.sha256().equals(actual)) {
					applyAssets(state, readZip(zip), cached.name());
					state.sha256 = actual;
					state.installedUrl = url;
					state.status = "已就绪";
					state.ready = true;
					return;
				}
				Si.LOGGER.warn("主题 {} 缓存包哈希不符（配置 {}，实际 {}），重新下载", entry.id(), entry.sha256(), actual);
			}
			if (url.isEmpty()) {
				if (haveZip) {
					/* 没配下载地址就只用本地缓存包（手动放进 theme-pages/<id>.zip） */
					applyAssets(state, readZip(zip), cached.name());
					state.sha256 = cached.sha256().isEmpty() ? sha256(zip) : cached.sha256();
					state.installedUrl = "";
					state.status = "已就绪（本地缓存）";
					state.ready = true;
				} else {
					state.status = "缺少网页文件且没有下载地址";
					state.ready = false;
				}
				return;
			}
			state.status = "正在下载…";
			Path tmp = pagesRoot.resolve(entry.id() + ".zip.part");
			try {
				download(url, tmp);
				String sha = sha256(tmp);
				if (!entry.sha256().isEmpty() && !entry.sha256().equals(sha)) {
					Files.deleteIfExists(tmp);
					throw new IOException("SHA-256 与配置不一致：" + sha);
				}
				/* 先解析再替换缓存：包坏了不至于把还能用的旧包冲掉 */
				Map<String, byte[]> map = readZip(tmp);
				requireFiles(map);
				Files.createDirectories(pagesRoot);
				Files.move(tmp, zip, StandardCopyOption.REPLACE_EXISTING);
				applyAssets(state, map, entry.name());
				state.sha256 = sha;
				state.installedUrl = url;
				state.status = "已就绪";
				state.ready = true;
				writeMeta(meta, url, sha, state.name, state.version);
				Si.LOGGER.info("官方主题已就绪：{}（{}，SHA-256={}）", entry.id(), url, sha);
			} catch (Exception e) {
				Files.deleteIfExists(tmp);
				if (!haveZip) throw e;
				/* 下载/校验失败但有能用的旧包：继续用缓存，别让主题整个挂掉 */
				applyAssets(state, readZip(zip), cached.name());
				state.sha256 = cached.sha256().isEmpty() ? sha256(zip) : cached.sha256();
				state.installedUrl = cached.url();
				state.status = "更新失败，沿用本地缓存：" + e.getMessage();
				state.ready = true;
				Si.LOGGER.warn("主题 {} 更新失败，沿用本地缓存：{}", entry.id(), e.toString());
			}
		} catch (Exception e) {
			state.status = "主题更新失败：" + e.getMessage();
			Si.LOGGER.warn("更新主题 {} 失败：{}", entry.id(), e.toString());
		}
	}

	/** 缓存元数据：来源地址、包哈希、主题名（版本从包里的 theme.json 读） */
	private record Cached(String url, String sha256, String name) {
	}

	private Cached readMeta(Path meta) {
		if (!Files.isRegularFile(meta)) return new Cached("", "", "");
		try {
			JsonObject m = JsonParser.parseString(Files.readString(meta, StandardCharsets.UTF_8)).getAsJsonObject();
			return new Cached(text(m, "url", ""), text(m, "sha256", ""), text(m, "name", ""));
		} catch (Exception e) {
			return new Cached("", "", "");
		}
	}

	private void writeMeta(Path meta, String url, String sha, String name, String version) {
		try {
			JsonObject m = new JsonObject();
			m.addProperty("url", url);
			m.addProperty("sha256", sha);
			m.addProperty("name", name);
			m.addProperty("version", version);
			m.addProperty("installedAt", System.currentTimeMillis());
			Files.createDirectories(meta.getParent());
			Files.writeString(meta, GSON.toJson(m), StandardCharsets.UTF_8);
		} catch (IOException e) {
			Si.LOGGER.warn("写入主题元数据失败：{}", e.toString());
		}
	}

	/** 主题包只在内存里用：解析成 文件名→字节，不再往磁盘解一份。 */
	private static Map<String, byte[]> readZip(Path zip) throws IOException {
		Map<String, byte[]> map = new LinkedHashMap<>();
		int entries = 0;
		try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
			ZipEntry entry;
			while ((entry = in.getNextEntry()) != null) {
				if (entry.isDirectory()) continue;
				if (++entries > MAX_ENTRIES) throw new IOException("压缩包条目过多");
				String name = entry.getName().replace('\\', '/');
				while (name.startsWith("./")) name = name.substring(2);
				if (name.isEmpty() || name.startsWith("/") || name.contains("..")) {
					throw new IOException("压缩包包含非法路径：" + entry.getName());
				}
				if (map.containsKey(name)) continue;
				map.put(name, in.readAllBytes());
			}
		}
		return map;
	}

	private static void requireFiles(Map<String, byte[]> map) throws IOException {
		for (String required : REQUIRED) {
			if (!map.containsKey(required)) throw new IOException("主题包缺少文件：" + required);
		}
	}

	/** 把解析出来的文件放进内存状态，名字/版本以包里的 theme.json 为准。 */
	private static void applyAssets(ThemeState state, Map<String, byte[]> map, String fallbackName) {
		JsonObject manifest = manifestOf(map);
		String name = manifest.has("name") && !manifest.get("name").getAsString().isBlank()
				? manifest.get("name").getAsString() : fallbackName;
		if (name != null && !name.isBlank()) state.name = name;
		state.version = manifest.has("version") ? manifest.get("version").getAsString() : "";
		state.assets = Map.copyOf(map);
		state.versionNo++;
	}

	private static JsonObject manifestOf(Map<String, byte[]> map) {
		byte[] raw = map.get("theme.json");
		if (raw == null) return new JsonObject();
		try {
			return JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (Exception e) {
			return new JsonObject();
		}
	}

	private static String normalizeUrl(String raw) {
		if (raw == null || raw.isBlank()) return "";
		String url = raw.trim();
		if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
		if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")
				&& !url.startsWith("http://localhost")) return "";
		while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
		return url;
	}
	private static String normalized(String raw) {
		return normalizeUrl(raw);
	}

	private static void download(String url, Path tmp) throws IOException {
		Files.createDirectories(tmp.getParent());
		HttpURLConnection connection = null;
		try {
			connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
			connection.setInstanceFollowRedirects(true);
			connection.setConnectTimeout(8000);
			connection.setReadTimeout(15000);
			connection.setRequestProperty("User-Agent", "Si-Theme/1.0");
			int status = connection.getResponseCode();
			if (status != 200) throw new IOException("HTTP " + status);
			long total = connection.getContentLengthLong();
			try (InputStream in = new BufferedInputStream(connection.getInputStream(), 64 * 1024);
				 java.io.OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp))) {
				byte[] buf = new byte[32 * 1024];
				long done = 0, last = 0;
				int n;
				while ((n = in.read(buf)) >= 0) {
					out.write(buf, 0, n);
					done += n;
					if (done > MAX_ZIP_BYTES) throw new IOException("主题包超过 128MB");
					if (total > 0 && done - last > Math.max(total / 4, 64 * 1024)) {
						last = done;
						Si.LOGGER.info("下载主题进度：{}% ({} / {} 字节)", done * 100 / total, done, total);
					}
				}
			}
		} finally {
			if (connection != null) connection.disconnect();
		}
	}

	private static String sha256(Path file) throws IOException {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			try (InputStream in = Files.newInputStream(file)) {
				byte[] buf = new byte[64 * 1024];
				int n;
				while ((n = in.read(buf)) >= 0) md.update(buf, 0, n);
			}
			StringBuilder sb = new StringBuilder();
			for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
			return sb.toString();
		} catch (Exception e) {
			throw new IOException("计算 SHA-256 失败", e);
		}
	}

	/**
	 * 老版本会把主题解压成 {@code theme-pages/<id>/} 目录，磁盘上等于存了两份网页文件。
	 * 这里把它打包成 {@code <id>.zip} 缓存再删掉目录，之后只从 zip 读进内存。
	 */
	private static void migrateLegacyDir(Path dir, Path zip, Path meta) {
		if (!Files.isDirectory(dir)) return;
		try {
			if (!Files.isRegularFile(zip)) {
				Files.createDirectories(zip.getParent());
				Path root = dir.toAbsolutePath().normalize();
				try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip));
						Stream<Path> files = Files.walk(root)) {
					for (Path path : files.filter(Files::isRegularFile).toList()) {
						String name = root.relativize(path).toString().replace('\\', '/');
						out.putNextEntry(new ZipEntry(name));
						Files.copy(path, out);
						out.closeEntry();
					}
				}
				Si.LOGGER.info("已把旧的主题目录打包成缓存：{}", zip.getFileName());
				if (!Files.isRegularFile(meta)) {
					JsonObject m = new JsonObject();
					m.addProperty("url", "");
					m.addProperty("sha256", sha256(zip));
					m.addProperty("name", "");
					m.addProperty("version", "");
					m.addProperty("installedAt", System.currentTimeMillis());
					Files.writeString(meta, GSON.toJson(m), StandardCharsets.UTF_8);
				}
			}
			/* 打包失败就留着目录，别把能用的文件删了 */
			if (Files.isRegularFile(zip)) deleteQuietly(dir);
		} catch (IOException e) {
			Si.LOGGER.warn("迁移旧主题目录 {} 失败：{}", dir.getFileName(), e.toString());
		}
	}

	private static void deleteQuietly(Path path) {
		try {
			if (!Files.exists(path)) return;
			try (Stream<Path> files = Files.walk(path)) {
				for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
			}
		} catch (IOException ignored) {
		}
	}

	// ---------------------------------------------------------------- 对外接口

	public List<ThemeEntry> themes() {
		return themes;
	}

	public String defaultId() {
		return defaultId;
	}

	public ThemeState state(String id) {
		return states.get(id);
	}

	public boolean ready(String id) {
		ThemeState s = state(id);
		return s != null && s.ready;
	}

	public String status(String id) {
		ThemeState s = state(id);
		return s == null ? "未知主题" : s.status;
	}

	public long version(String id) {
		ThemeState s = state(id);
		return s == null ? 0L : s.versionNo;
	}

	public Map<String, byte[]> assets(String id) {
		ThemeState s = state(id);
		return s == null ? Map.of() : s.assets;
	}

	public byte[] read(String id, String name) {
		if (name == null || name.isBlank() || name.contains("..") || name.startsWith("/")) return null;
		return assets(id).get(name);
	}

	public JsonArray listJson() {
		JsonArray array = new JsonArray();
		for (ThemeEntry entry : themes) {
			ThemeState s = states.get(entry.id());
			JsonObject o = new JsonObject();
			o.addProperty("id", entry.id());
			o.addProperty("name", s != null && !s.name.isEmpty() ? s.name : entry.name());
			o.addProperty("version", s == null ? "" : s.version);
			o.addProperty("url", entry.url());
			o.addProperty("sha256", entry.sha256().isEmpty() ? (s == null ? "" : s.sha256) : entry.sha256());
			o.addProperty("ready", s != null && s.ready);
			o.addProperty("status", s == null ? "尚未检查" : s.status);
			array.add(o);
		}
		return array;
	}
}
