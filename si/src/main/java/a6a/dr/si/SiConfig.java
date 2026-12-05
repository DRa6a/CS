package a6a.dr.si;

import a6a.dr.Si;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 配置文件：config/si.json
 */
public final class SiConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	/** 是否启用内嵌网页服务 */
	public boolean enabled = true;
	/**
	 * 是否在本机端口上提供点歌台页面（index.html / app.css / app.js）。
	 *
	 * <p>模组不再自带网页文件。页面由 {@link #pageDownloadUrl} 下载到
	 * {@code config/si/web-pages/} 后由本服务部署。关掉后静态路径只给提示，
	 * 仍然保留 {@code /api/*}。</p>
	 */
	public boolean serveBuiltinPage = true;
	/**
	 * 点歌台网页压缩包（zip）下载地址。留空表示不自动下载，使用本地已部署的文件。
	 *
	 * <p>首次运行或 {@code config/si/web-pages/} 缺少必要文件时下载；每次开服
	 * 检查地址是否变化。地址变化时优先用 HEAD 的 X-Checksum-Sha256 / Digest /
	 * ETag，或 {@code <地址>.sha256} 小文件读取远端哈希，一致就不下载整包。</p>
	 */
	public String pageDownloadUrl = "";
	/** 监听地址，0.0.0.0 表示所有网卡 */
	public String bindAddress = "0.0.0.0";
	/** 监听端口（需要在防火墙/安全组放行） */
	public int port = 8765;
	/**
	 * 显示给玩家的点歌台地址（聊天栏提示、/si url、网页副标题都读这个）。
	 *
	 * <p>留空就自动取内网 IP。可以只写域名（mc.example.com），会自动补 http://。
	 * 老版本里的 {@code publicUrl} 已合并到这里，读取时会自动迁移。</p>
	 */
	public String displayUrl = "";
	/** 网页标题里显示的服务器名 */
	public String serverName = "我的世界服务器";
	/** 登录会话有效期（小时） */
	public int sessionHours = 12;
	/** 单次点歌冷却（秒） */
	public int requestCooldownSeconds = 8;
	/** 是否允许「全服播放」 */
	public boolean allowBroadcast = true;
	/** 默认音量 0~1 */
	public float defaultVolume = 0.8f;
	/** 网页里保留的点歌记录条数 */
	public int historySize = 40;
	/** 网易云搜索请求超时（秒） */
	public int searchTimeoutSeconds = 10;
	/** 管理员名单（可用 /si reset 重置玩家密码），控制台无需在此列中 */
	public List<String> admins = new ArrayList<>();
	/** 玩家头像地址模板，支持 {name} 和 {uuid} 占位；留空则不显示头像 */
	public String avatarUrl = "https://littleskin.cn/avatar/player/{name}?size=96";
	/** 是否允许网页绑定网易云账号（绑定后可播放 VIP 歌曲） */
	public boolean neteaseLogin = true;
	/** 备用音源开关：网易云拿不到地址时再试一次 */
	public boolean fallbackEnabled = false;
	/** 备用音源 URL 模板，支持 {id} {name} {artist}，例如 https://your-host/song?id={id} */
	public String fallbackUrlTemplate = "";
	/** 备用接口若返回 JSON，填装着音频地址的字段（如 url 或 data.url）；留空表示接口直接返回音频 */
	public String fallbackJsonField = "";

	// ---------------------------------------------------------- 适配服务（方案文档：解析服务 + 可选代理转发层）
	/**
	 * 是否启用「适配服务」作为 id → 直链的解析源。
	 *
	 * <p>这套服务独立、无鉴权，不依赖网易云账号（cookie 不参与）。
	 * 默认关闭；开启后由 {@code musicSource} 决定它是否真正参与点歌取地址。</p>
	 */
	public boolean externalMusicEnabled = false;
	/** 解析服务基址，支持 {id} {br} 占位，例如 https://host/api/url?id={id}&br={br} 或 https://host/song/ */
	public String externalParseBase = "";
	/** 代理转发层基址（跨域 / 防盗链兜底），可空 */
	public String externalProxyBase = "";
	/** 解析返回形态：302 / text / json，默认 302 */
	public String externalParseMode = "302";
	/** mode=json 时取音频地址的字段，支持 a.b.c 嵌套，如 data.url */
	public String externalParseJsonField = "url";
	/** 音质参数，如 320 */
	public int externalBitrate = 320;
	/** 是否强制所有解析结果都走代理转发层 */
	public boolean externalForceProxy = false;
	/** 解析超时（秒） */
	public int externalTimeoutSeconds = 10;
	/**
	 * 音源选择器：决定 /api/request 点歌默认用哪套解析源。
	 *
	 * <ul>
	 *   <li>{@code netease}（默认）：只用网易云；</li>
	 *   <li>{@code external}：只用适配服务（取不到就报错，不回退）；</li>
	 *   <li>{@code auto}：适配服务优先，拿不到再回退网易云。</li>
	 * </ul>
	 * 前端点歌请求体里的 {@code source} 字段可临时覆盖这里的默认值。
	 */
	public String musicSource = "netease";

	/**
	 * 是否启用可信请求来源检查。默认开启：REST 和 WebSocket 都只接受来自
	 * {@link #displayUrl} 所指控制台地址的请求，外加下面两个白名单里显式列出的来源。
	 * 只有明确关掉它，才会退回老版本「未列出即按同源」的行为。
	 */
	public boolean trustedOriginCheck = true;
	/**
	 * 允许哪些外部网页调用 /api/*（CORS 白名单）。默认空，只有控制台地址能读响应。
	 *
	 * <p>填 {@code "*"} 表示任意站点都可以接入，适合个人定制页面；也可以写具体来源，
	 * 如 {@code "https://mc.example.com"}，本机双击打开的 html 文件来源是字符串
	 * {@code "null"}，需要时把它也加进列表。</p>
	 */
	public List<String> corsOrigins = new ArrayList<>();
	/**
	 * WebSocket 的可信来源域名（Origin 校验）。默认空，只放行控制台地址。
	 *
	 * <p>和 {@link #corsOrigins} 是两套独立配置：corsOrigins 管的是浏览器能不能读
	 * REST 响应（HTTP 层），trustedOrigins 管的是谁可以连 {@code /ws}（长连接层）。
	 * 写具体域名则精确匹配（结尾斜杠会自动去掉），例如 {@code "https://mc.example.com"}；
	 * 写 {@code "*"} 表示放行任意来源。</p>
	 *
	 * <p>注意：WebSocket 鉴权仍然走会话（token / Cookie），这里只挡跨站建立连接，
	 * 不能代替登录。</p>
	 */
	public List<String> trustedOrigins = new ArrayList<>();
	/** 被封禁的玩家是否禁止登录网页/控制台；关掉后封禁只影响游戏内，不挡网页 */
	public boolean blockBannedFromConsole = true;
	/**
	 * 允许用 {@code Authorization: Bearer <token>} 鉴权。
	 *
	 * <p>跨站页面带不上 HttpOnly 的会话 Cookie，外部接入靠这条走 token；
	 * token 由 {@code POST /api/login} 返回。关掉后只认 Cookie（等于禁止外部接入）。</p>
	 */
	public boolean tokenAuth = true;
	/** 事件流总开关：关掉后 /api/events 恒为空 */
	public boolean eventsEnabled = true;
	/**
	 * 记录哪些事件，可选 {@code chat}（游戏聊天）、{@code web}（网页消息）、
	 * {@code join}（进服）、{@code quit}（离服）、{@code death}（死亡）、{@code command}（执行命令）、
	 * {@code request}（点歌）。删掉某一项就不记那类，比如不想暴露玩家执行的命令就把 command 去掉。
	 */
	public List<String> eventTypes = new ArrayList<>(List.of("chat", "web", "join", "quit", "death", "command", "request"));
	/** 事件环形缓冲保留多少条 */
	public int eventHistorySize = 400;

	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("si.json");
	}

	public static SiConfig load() {
		Path path = file();
		SiConfig config = new SiConfig();
		if (Files.exists(path)) {
			try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				JsonObject raw = JsonParser.parseReader(reader).getAsJsonObject();
				SiConfig loaded = GSON.fromJson(raw, SiConfig.class);
				if (loaded != null) {
					config = loaded;
				}
				// 老版本这个字段叫 publicUrl，现在统一成 displayUrl：新的没填就沿用旧的
				if (config.displayUrl == null || config.displayUrl.isBlank()) {
					JsonElement legacy = raw.get("publicUrl");
					if (legacy != null && !legacy.isJsonNull()) {
						config.displayUrl = legacy.getAsString();
					}
				}
				// 安全默认值升级：旧配置里 ["*"] 是历史默认值而不是用户显式放行，
				// 升级后收敛为「只信任控制台地址」。用户自己填过的具体域名不受影响。
				if (!raw.has("trustedOriginCheck")) {
					if (wildcardOnly(config.corsOrigins)) config.corsOrigins = new ArrayList<>();
					if (wildcardOnly(config.trustedOrigins)) config.trustedOrigins = new ArrayList<>();
				}
			} catch (Exception e) {
				Si.LOGGER.warn("读取 si.json 失败，将使用默认配置", e);
			}
		}
		config.normalize();
		// 写回一次，老的 publicUrl 键就自然消失了
		config.save();
		return config;
	}

	private static boolean wildcardOnly(List<String> origins) {
		return origins != null && origins.size() == 1 && "*".equals(origins.get(0));
	}

	/**
	 * 控制台地址对应的 Origin（scheme://host[:port]）。没配 displayUrl 时返回空串，
	 * 调用方用请求自己的 Host 头作为同源依据。
	 */
	public String consoleOrigin() {
		String value = displayUrl == null ? "" : displayUrl.trim();
		if (value.isEmpty()) return "";
		if (!value.contains("://")) value = "http://" + value;
		try {
			java.net.URI uri = java.net.URI.create(value);
			String host = uri.getHost();
			if (host == null) return "";
			String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
			return scheme + "://" + host.toLowerCase(Locale.ROOT)
					+ (uri.getPort() > 0 ? ":" + uri.getPort() : "");
		} catch (Exception e) {
			return "";
		}
	}

	private void normalize() {
		if (bindAddress == null || bindAddress.isBlank()) bindAddress = "0.0.0.0";
		if (port < 1 || port > 65535) port = 8765;
		if (sessionHours < 1) sessionHours = 12;
		if (requestCooldownSeconds < 0) requestCooldownSeconds = 8;
		if (defaultVolume < 0f) defaultVolume = 0f;
		if (defaultVolume > 1f) defaultVolume = 1f;
		if (historySize < 5) historySize = 40;
		if (searchTimeoutSeconds < 3) searchTimeoutSeconds = 10;
		if (admins == null) admins = new ArrayList<>();
		if (serverName == null || serverName.isBlank()) serverName = "我的世界服务器";
		if (displayUrl == null) displayUrl = "";
		if (pageDownloadUrl == null) pageDownloadUrl = "";
		if (avatarUrl == null) avatarUrl = "";
		if (fallbackUrlTemplate == null) fallbackUrlTemplate = "";
		if (fallbackJsonField == null) fallbackJsonField = "";
		if (externalParseBase == null) externalParseBase = "";
		if (externalProxyBase == null) externalProxyBase = "";
		if (externalParseMode == null
				|| (!"302".equals(externalParseMode) && !"text".equals(externalParseMode) && !"json".equals(externalParseMode))) {
			externalParseMode = "302";
		}
		if (externalParseJsonField == null) externalParseJsonField = "";
		if (externalBitrate < 0) externalBitrate = 320;
		if (externalTimeoutSeconds < 3) externalTimeoutSeconds = 10;
		if (musicSource == null
				|| (!"netease".equals(musicSource) && !"external".equals(musicSource) && !"auto".equals(musicSource))) {
			musicSource = "netease";
		}
		if (corsOrigins == null) corsOrigins = new ArrayList<>();
		// 去掉空白项和结尾的斜杠，写 https://a.com/ 和 https://a.com 等价
		List<String> cleaned = new ArrayList<>();
		for (String origin : corsOrigins) {
			if (origin == null || origin.isBlank()) continue;
			String value = origin.trim();
			if (!"*".equals(value)) {
				while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
			}
			cleaned.add(value);
		}
		corsOrigins = cleaned;
		if (trustedOrigins == null) trustedOrigins = new ArrayList<>();
		List<String> trustedCleaned = new ArrayList<>();
		for (String origin : trustedOrigins) {
			if (origin == null || origin.isBlank()) continue;
			String value = origin.trim();
			if (!"*".equals(value)) {
				while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
			}
			trustedCleaned.add(value);
		}
		trustedOrigins = trustedCleaned;
		if (eventTypes == null) eventTypes = new ArrayList<>();
		if (eventHistorySize < 50) eventHistorySize = 400;
		if (eventHistorySize > 5000) eventHistorySize = 5000;
	}

	public void save() {
		try {
			Path path = file();
			Files.createDirectories(path.getParent());
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(this, writer);
			}
		} catch (Exception e) {
			Si.LOGGER.warn("保存 si.json 失败", e);
		}
	}
}
