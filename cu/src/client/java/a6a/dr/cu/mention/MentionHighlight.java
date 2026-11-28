package a6a.dr.cu.mention;

import a6a.dr.client.CuClient;
import a6a.dr.cu.CuConfig;
import a6a.dr.cu.sound.CuSounds;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 聊天栏 @ 相关增强：
 * <ul>
 *   <li><b>高亮</b>：消息里 @ 了本机玩家时，把「@ + 名字」着色一段时间（可闪烁）</li>
 *   <li><b>提示音</b>：被 @ 时响一声</li>
 *   <li><b>头像</b>：消息里 @ 了在线玩家时，在该行左侧画被 @ 者的头像（可配为只在装了聊天头像模组时画）</li>
 * </ul>
 *
 * <p>高亮和头像都在渲染路径上按需计算，没有 @ 的行只做一次「有没有 @」的快速判断，
 * 不分配对象；真正的重排（重新拼 {@link FormattedCharSequence}）只发生在高亮窗口内。</p>
 */
public final class MentionHighlight {
	private MentionHighlight() {
	}

	/** 聊天行里的头像边长（聊天行高 9） */
	private static final int HEAD_SIZE = 8;
	/** 头像和文字的间距 */
	private static final int HEAD_GAP = 2;
	/** 闪烁半周期（毫秒） */
	private static final long BLINK_PERIOD_MS = 400L;

	/** 复用的扫描器：聊天栏每帧每行都要扫一遍，别每次都 new 一个 lambda */
	private static final ThreadLocal<PlainSink> SINK = ThreadLocal.withInitial(PlainSink::new);

	private static final class PlainSink implements FormattedCharSink {
		private final StringBuilder buffer = new StringBuilder(128);

		@Override
		public boolean accept(int index, Style style, int codepoint) {
			this.buffer.appendCodePoint(codepoint);
			return true;
		}

		StringBuilder scan(FormattedCharSequence seq) {
			this.buffer.setLength(0);
			seq.accept(this);
			return this.buffer;
		}
	}

	/** 是否装了「聊天头像」类模组，懒加载一次 */
	private static Boolean chatHeadMod;

	// ---------------------------------------------------------------- 对外入口

	/** 消息进聊天栏时调用：被 @ 就响一声 */
	public static void onChatMessage(Component content) {
		if (content == null) return;
		CuConfig cfg = CuClient.config;
		if (cfg == null || !cfg.mentionSound) return;
		String self = selfName();
		if (self == null) return;
		String text = content.getString();
		if (text.isEmpty() || text.indexOf('@') < 0) return;
		// 自己发出去的消息会以 <名字> 开头，别给自己响
		if (text.startsWith("<" + self + ">")) return;
		if (!containsMention(text, self)) return;
		try {
			Minecraft.getInstance().getSoundManager()
					.play(SimpleSoundInstance.forUI(CuSounds.resolve(cfg.mentionSoundId), cfg.mentionSoundVolume));
		} catch (Exception ignored) {
		}
	}

	/** 这一行现在是否处于「被 @ 高亮」窗口内 */
	public static boolean shouldHighlight(GuiMessage.Line line) {
		CuConfig cfg = CuClient.config;
		if (cfg == null || !cfg.mentionHighlight) return false;
		if (line == null) return false;
		GuiMessage parent = line.parent();
		if (parent == null) return false;
		int now = Minecraft.getInstance().gui.hud.getGuiTicks();
		int elapsed = now - parent.addedTime();
		if (elapsed < 0) return false;
		int duration = Math.max(20, Math.round(cfg.mentionHighlightSeconds * 20f));
		return elapsed <= duration;
	}

	/** 把行内的「@本机玩家」换成高亮色；没有 @ 自己就原样返回 */
	public static FormattedCharSequence highlight(FormattedCharSequence seq) {
		if (seq == null) return null;
		CuConfig cfg = CuClient.config;
		if (cfg == null) return seq;
		String self = selfName();
		if (self == null) return seq;

		StringBuilder text = plain(seq);
		if (text.indexOf("@") < 0) return seq;

		List<int[]> ranges = mentionRanges(text, self);
		if (ranges.isEmpty()) return seq;

		// 逐字符收集，顺便记下每个 code point 在字符串里的起始下标
		List<Integer> codepoints = new ArrayList<>();
		List<Style> styles = new ArrayList<>();
		seq.accept((index, style, codepoint) -> {
			codepoints.add(codepoint);
			styles.add(style);
			return true;
		});
		if (codepoints.isEmpty()) return seq;

		int[] starts = new int[codepoints.size()];
		int pos = 0;
		for (int i = 0; i < codepoints.size(); i++) {
			starts[i] = pos;
			pos += Character.charCount(codepoints.get(i));
		}

		boolean[] marked = new boolean[codepoints.size()];
		boolean any = false;
		for (int[] range : ranges) {
			for (int i = 0; i < codepoints.size(); i++) {
				if (starts[i] >= range[0] && starts[i] < range[1]) {
					marked[i] = true;
					any = true;
				}
			}
		}
		if (!any) return seq;

		int base = colorOf(cfg.mentionHighlightColor);
		boolean lit = !cfg.mentionBlink || blinkOn();
		int color = lit ? base : dim(base);

		List<FormattedCharSequence> parts = new ArrayList<>();
		int start = 0;
		for (int i = 1; i <= codepoints.size(); i++) {
			boolean cut = i == codepoints.size()
					|| !styles.get(i).equals(styles.get(start))
					|| marked[i] != marked[start];
			if (!cut) continue;
			StringBuilder part = new StringBuilder(i - start);
			for (int k = start; k < i; k++) part.appendCodePoint(codepoints.get(k));
			Style style = styles.get(start);
			if (marked[start]) style = style.withColor(color);
			parts.add(FormattedCharSequence.forward(part.toString(), style));
			start = i;
		}
		if (parts.isEmpty()) return seq;
		return parts.size() == 1 ? parts.get(0) : FormattedCharSequence.composite(parts);
	}

	/**
	 * 画这一行左侧的被 @ 者头像，返回文字需要右移的像素。
	 * 不画时返回 0，文字位置保持原样。
	 */
	public static int drawHead(GuiGraphicsExtractor graphics, FormattedCharSequence seq, int y) {
		CuConfig cfg = CuClient.config;
		if (cfg == null || graphics == null || !avatarEnabled(cfg)) return 0;
		String name = mentionedPlayer(seq);
		if (name == null) return 0;
		Minecraft minecraft = Minecraft.getInstance();
		PlayerInfo info = minecraft.getConnection() == null ? null : minecraft.getConnection().getPlayerInfo(name);
		if (info == null) return 0;
		try {
			PlayerFaceExtractor.extractRenderState(graphics, info.getSkin(), 0, y, HEAD_SIZE);
		} catch (Exception ignored) {
		}
		return HEAD_SIZE + HEAD_GAP;
	}

	/** 只算偏移不画（给可点击文本的命中框用，保证和实际绘制对齐） */
	public static int headOffset(FormattedCharSequence seq) {
		CuConfig cfg = CuClient.config;
		if (cfg == null || !avatarEnabled(cfg)) return 0;
		return mentionedPlayer(seq) == null ? 0 : HEAD_SIZE + HEAD_GAP;
	}

	/** 头像开关：auto 只在装了聊天头像模组时生效 */
	public static boolean avatarEnabled(CuConfig cfg) {
		if (cfg == null) return false;
		return switch (cfg.mentionAvatar) {
			case CuConfig.AVATAR_ALWAYS -> true;
			case CuConfig.AVATAR_OFF -> false;
			default -> chatHeadModPresent();
		};
	}

	/** 本机玩家名；不在游戏里返回 null */
	public static String selfName() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null) return null;
		return minecraft.player.getGameProfile().name();
	}

	// ---------------------------------------------------------------- 内部实现

	private static boolean blinkOn() {
		return (System.currentTimeMillis() / BLINK_PERIOD_MS) % 2L == 0L;
	}

	private static int colorOf(String key) {
		return switch (key == null ? "" : key) {
			case "yellow" -> 0xFFFF55;
			case "aqua" -> 0x55FFFF;
			case "green" -> 0x55FF55;
			case "red" -> 0xFF5555;
			case "pink" -> 0xFF77FF;
			default -> 0xFFAA00; // gold
		};
	}

	/** 闪烁的暗态：同一个色相压暗，宽度不变，看起来是「脉动」而不是忽隐忽现 */
	private static int dim(int rgb) {
		int r = (int) (((rgb >> 16) & 0xFF) * 0.35f);
		int g = (int) (((rgb >> 8) & 0xFF) * 0.35f);
		int b = (int) ((rgb & 0xFF) * 0.35f);
		return (r << 16) | (g << 8) | b;
	}

	/** 把格式化文本摊平成纯字符序列（复用缓冲区，别跨调用持有返回值） */
	private static StringBuilder plain(FormattedCharSequence seq) {
		return SINK.get().scan(seq);
	}

	/** 文本里「@名字」出现的位置（字符下标区间，含 @） */
	private static List<int[]> mentionRanges(CharSequence text, String name) {
		List<int[]> ranges = new ArrayList<>(2);
		String needle = "@" + name;
		int from = 0;
		while (true) {
			int at = indexOfIgnoreCase(text, needle, from);
			if (at < 0) break;
			int end = at + needle.length();
			// 名字后面不能紧跟字母数字下划线，避免 @Alex 命中 @Alexander
			if (end >= text.length() || !isNameChar(text.charAt(end))) {
				ranges.add(new int[]{at, end});
			}
			from = at + 1;
		}
		return ranges;
	}

	private static boolean containsMention(CharSequence text, String name) {
		return !mentionRanges(text, name).isEmpty();
	}

	/** 行里第一个 @在线玩家，返回其标准名字；没有返回 null */
	private static String mentionedPlayer(FormattedCharSequence seq) {
		if (seq == null) return null;
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.getConnection() == null) return null;
		StringBuilder text = plain(seq);
		int at = text.indexOf("@");
		while (at >= 0) {
			int start = at + 1;
			int end = start;
			while (end < text.length() && end - start < 16 && isNameChar(text.charAt(end))) end++;
			if (end > start) {
				String candidate = text.substring(start, end);
				PlayerInfo info = minecraft.getConnection().getPlayerInfo(candidate);
				if (info != null) return candidate;
				String resolved = resolveIgnoreCase(candidate);
				if (resolved != null) return resolved;
			}
			at = text.indexOf("@", at + 1);
		}
		return null;
	}

	private static String resolveIgnoreCase(String name) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.getConnection() == null) return null;
		for (PlayerInfo info : minecraft.getConnection().getOnlinePlayers()) {
			if (info.getProfile() != null && name.equalsIgnoreCase(info.getProfile().name())) {
				return info.getProfile().name();
			}
		}
		return null;
	}

	private static boolean isNameChar(char c) {
		return c == '_' || Character.isLetterOrDigit(c);
	}

	private static int indexOfIgnoreCase(CharSequence text, String needle, int from) {
		int limit = text.length() - needle.length();
		for (int i = Math.max(0, from); i <= limit; i++) {
			boolean hit = true;
			for (int k = 0; k < needle.length(); k++) {
				if (Character.toLowerCase(text.charAt(i + k)) != Character.toLowerCase(needle.charAt(k))) {
					hit = false;
					break;
				}
			}
			if (hit) return i;
		}
		return -1;
	}

	/** 是否装了「聊天头像」类模组（Chat Heads 等），只查一次 */
	private static boolean chatHeadModPresent() {
		if (chatHeadMod != null) return chatHeadMod;
		boolean found = false;
		try {
			for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
				String id = mod.getMetadata().getId().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
				String name = mod.getMetadata().getName().toLowerCase(Locale.ROOT);
				if (id.contains("chathead") || name.contains("chathead") || name.contains("chat head")) {
					found = true;
					break;
				}
			}
		} catch (Throwable ignored) {
		}
		chatHeadMod = found;
		return found;
	}
}
