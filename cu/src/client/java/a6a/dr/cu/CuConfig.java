package a6a.dr.cu;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 客户端配置：config/cu.json
 */
public final class CuConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** 歌词位置取值 */
	public static final String POS_BOTTOM = "bottom";
	public static final String POS_CENTER = "center";
	public static final String POS_TOP = "top";
	public static final List<String> POSITIONS = List.of(POS_BOTTOM, POS_CENTER, POS_TOP);

	/** 本地默认音量（服务端下发的音量优先） */
	public float volume = 0.8f;
	/** 音频缓存上限（MB），超出后按最久未使用清理 */
	public int maxCacheMb = 512;
	/** 单首下载超时（秒） */
	public int downloadTimeoutSeconds = 20;
	/** 是否在聊天栏提示播放状态 */
	public boolean chatMessages = true;
	/** 播放结束后是否自动播下一首 */
	public boolean autoPlayNext = true;

	/** 兼容旧配置：true=有人点歌直接播放/切歌；false=弹窗手动同意。新配置以 receiveMode 为准 */
	public boolean autoAccept = true;

	/** 接收方式取值 */
	public static final String RECEIVE_AUTO = "auto";
	public static final String RECEIVE_MANUAL = "manual";
	public static final String RECEIVE_OFF = "off";
	public static final String RECEIVE_WHITELIST = "whitelist";
	public static final String RECEIVE_BLACKLIST = "blacklist";
	public static final List<String> RECEIVE_MODES = List.of(
			RECEIVE_AUTO, RECEIVE_MANUAL, RECEIVE_OFF, RECEIVE_WHITELIST, RECEIVE_BLACKLIST);

	/**
	 * 接收方式：auto=自动接收，manual=手动确认，off=不接收，
	 * whitelist=只接收名单内玩家，blacklist=拒绝名单内玩家。
	 * 为 null 时由旧的 autoAccept 迁移而来。
	 */
	public String receiveMode = null;
	/** 白名单 / 黑名单玩家名（比较时统一转小写） */
	public List<String> receiveList = new ArrayList<>();

	/** 新歌到来时的处理方式取值 */
	public static final String NEW_SONG_QUEUE = "queue";
	public static final String NEW_SONG_CUT = "cut";
	public static final List<String> NEW_SONG_MODES = List.of(NEW_SONG_QUEUE, NEW_SONG_CUT);

	/**
	 * 正在播一首时又有人点歌怎么办：
	 * <ul>
	 *   <li>{@code queue}：播完本首再放（排队）</li>
	 *   <li>{@code cut}：立刻停掉当前并清空队列，直接播新的（插播优先）</li>
	 * </ul>
	 * 只在 {@code autoAccept = true} 时生效；手动同意模式由确认框里的按钮决定。
	 */
	public String onNewSong = NEW_SONG_QUEUE;

	/** 是否显示歌词 HUD */
	public boolean lyricsEnabled = true;
	/** 是否显示歌词翻译（网易云官方翻译） */
	public boolean lyricsShowTranslation = true;
	/** 歌词位置：bottom / center / top */
	public String lyricsPosition = POS_BOTTOM;
	/** 歌词字号倍率 0.75 ~ 2.0 */
	public float lyricsScale = 1.0f;
	/** 歌词透明度 0.2 ~ 1.0 */
	public float lyricsOpacity = 0.85f;
	/** 是否给歌词画半透明底 */
	public boolean lyricsShowBackground = true;

	/** 聊天框输入 @ 是否自动补全玩家名 */
	public boolean mentionEnabled = true;

	/** 被 @ 时高亮「@ + 名字」 */
	public boolean mentionHighlight = true;
	/** 高亮持续秒数（从消息到达算起） */
	public float mentionHighlightSeconds = 6.0f;
	/** 高亮是否闪烁 */
	public boolean mentionBlink = true;
	/** 高亮颜色取值 */
	public static final List<String> MENTION_COLORS = List.of("gold", "yellow", "aqua", "green", "red", "pink");
	/** 高亮颜色 */
	public String mentionHighlightColor = "aqua";
	/** 被 @ 时是否播放提示音 */
	public boolean mentionSound = true;
	/** 提示音音量 0 ~ 1 */
	public float mentionSoundVolume = 1.0f;
	/**
	 * 提示音的声音 id。默认 {@code cu:mention}，走模组自己的声音事件，
	 * 资源包覆盖 {@code assets/cu/sounds.json} 就能换掉；也可以填别的已注册声音 id。
	 */
	public String mentionSoundId = "cu:mention";

	/** 聊天栏 @ 头像取值 */
	public static final String AVATAR_AUTO = "auto";
	public static final String AVATAR_ALWAYS = "always";
	public static final String AVATAR_OFF = "off";
	public static final List<String> AVATAR_MODES = List.of(AVATAR_AUTO, AVATAR_ALWAYS, AVATAR_OFF);

	/**
	 * 聊天栏里 @ 了在线玩家时，在那一行左侧画被 @ 者的头像：
	 * <ul>
	 *   <li>{@code auto}：只在检测到聊天头像模组时画（避免和它重复）</li>
	 *   <li>{@code always}：总是画</li>
	 *   <li>{@code off}：不画</li>
	 * </ul>
	 */
	public String mentionAvatar = AVATAR_AUTO;

	/**
	 * 网页在线玩家头像模板（TAB 列表 / @ 候选），{name} 会替换成玩家名。
	 * 默认走 LittleSkin（和网页端一致）；留空或格式不对会回退到默认值。
	 */
	public String webAvatarUrl = "https://littleskin.cn/avatar/player/{name}?size=96";

	/** 是否已把时间轴旧默认键 M 一次性迁移为 =（老 options.txt 会保留旧绑定） */
	public boolean timelineKeyMigrated = false;

	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("cu.json");
	}

	public static CuConfig load() {
		Path path = file();
		CuConfig config = new CuConfig();
		if (Files.exists(path)) {
			try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				CuConfig loaded = GSON.fromJson(reader, CuConfig.class);
				if (loaded != null) config = loaded;
			} catch (Exception ignored) {
			}
		}
		config.normalize();
		config.save();
		return config;
	}

	private void normalize() {
		// 旧配置只有 autoAccept：false 等价于现在的「手动确认」
		if (receiveMode == null || !RECEIVE_MODES.contains(receiveMode)) {
			receiveMode = autoAccept ? RECEIVE_AUTO : RECEIVE_MANUAL;
		}
		if (receiveList == null) {
			receiveList = new ArrayList<>();
		} else {
			Set<String> unique = new LinkedHashSet<>();
			for (String name : receiveList) {
				if (name == null || name.isBlank()) continue;
				unique.add(name.trim());
			}
			receiveList = new ArrayList<>(unique);
		}
		volume = Math.max(0f, Math.min(1f, volume));
		if (maxCacheMb < 32) maxCacheMb = 512;
		if (downloadTimeoutSeconds < 5) downloadTimeoutSeconds = 20;
		if (lyricsPosition == null || !POSITIONS.contains(lyricsPosition)) lyricsPosition = POS_BOTTOM;
		if (onNewSong == null || !NEW_SONG_MODES.contains(onNewSong)) onNewSong = NEW_SONG_QUEUE;
		lyricsScale = Math.max(0.75f, Math.min(2.0f, lyricsScale));
		lyricsOpacity = Math.max(0.2f, Math.min(1.0f, lyricsOpacity));
		mentionHighlightSeconds = Math.max(1f, Math.min(60f, mentionHighlightSeconds));
		mentionSoundVolume = Math.max(0f, Math.min(1f, mentionSoundVolume));
		if (mentionSoundId == null || mentionSoundId.isBlank()) mentionSoundId = "cu:mention";
		if (mentionHighlightColor == null || !MENTION_COLORS.contains(mentionHighlightColor)) {
			mentionHighlightColor = "aqua";
		}
		if (mentionAvatar == null || !AVATAR_MODES.contains(mentionAvatar)) mentionAvatar = AVATAR_AUTO;
		if (webAvatarUrl == null || webAvatarUrl.isBlank() || !webAvatarUrl.contains("{name}")) {
			webAvatarUrl = "https://littleskin.cn/avatar/player/{name}?size=96";
		}
	}

	/** 名单模式按点歌人判断（忽略大小写）；非名单模式恒为 true */
	public boolean allowsRequester(String requester) {
		if (RECEIVE_WHITELIST.equals(receiveMode)) {
			return containsName(requester);
		}
		if (RECEIVE_BLACKLIST.equals(receiveMode)) {
			return !containsName(requester);
		}
		return true;
	}

	private boolean containsName(String requester) {
		if (requester == null || receiveList == null) return false;
		String needle = requester.toLowerCase(Locale.ROOT);
		for (String name : receiveList) {
			if (name != null && name.toLowerCase(Locale.ROOT).equals(needle)) return true;
		}
		return false;
	}

	public void save() {
		try {
			Path path = file();
			Files.createDirectories(path.getParent());
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(this, writer);
			}
		} catch (Exception ignored) {
		}
	}
}
