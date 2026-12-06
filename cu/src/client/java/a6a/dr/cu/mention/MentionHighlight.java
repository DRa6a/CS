package a6a.dr.cu.mention;

import a6a.dr.client.CuClient;
import a6a.dr.cu.CuConfig;
import a6a.dr.cu.sound.CuSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 聊天栏 @ 相关增强：
 * <ul>
 *   <li><b>高亮</b>：消息里 @ 了本机玩家时，把「@ + 名字」着色一段时间（可闪烁）</li>
 *   <li><b>提示音</b>：被 @ 时响一声</li>
 * </ul>
 *
 * <p>不再插入 / 移动头像，原版和其它模组的聊天头像绘制保持原样。
 * 高亮在渲染路径上按需计算，没有 @ 的行只做一次「有没有 @」的快速判断，
 * 不分配对象；真正的重排（重新拼 {@link FormattedCharSequence}）只发生在高亮窗口内。</p>
 */
public final class MentionHighlight {
	private MentionHighlight() {
	}

	/** 闪烁周期（毫秒）：一个完整的亮→暗→亮循环 */
	private static final long BLINK_PERIOD_MS = 1100L;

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
			CuSounds.play(cfg.mentionSoundVolume);
		} catch (Exception e) {
			CuSounds.LOGGER.warn("播放提示音失败", e);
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

	/** 文本里的 {@code @名字}：名字按 MC 用户名规则取，最长 16 位 */
	private static final Pattern AT_NAME = Pattern.compile("@([A-Za-z0-9_]{1,16})(?![A-Za-z0-9_])");
	/** 头像序列每帧都要用，按名字缓存一份，别在渲染循环里反复构造 Component */
	private static final Map<String, FormattedCharSequence> HEAD_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

	/** @ 的位置 -> 被 @ 的名字 */
	private static Map<Integer, String> atNames(CharSequence text) {
		Map<Integer, String> out = new LinkedHashMap<>();
		Matcher matcher = AT_NAME.matcher(text);
		while (matcher.find()) out.put(matcher.start(), matcher.group(1));
		return out;
	}

	/**
	 * 玩家头像（聊天内的小人头）。
	 *
	 * <p>用 26.2 的 {@link PlayerSprite} 聊天对象：正版/离线玩家都走同一套皮肤解析，
	 * 解析不到就是默认皮肤，不会出现「有时有头像有时没有」。</p>
	 */
	private static FormattedCharSequence headFor(String name) {
		FormattedCharSequence cached = HEAD_CACHE.get(name);
		if (cached != null) return cached;
		FormattedCharSequence created;
		try {
			/* hat=true：和原版 Tab / 皮肤预览一致，把帽子层（头发、帽子）也画出来 */
			Component head = Component.object(
					new PlayerSprite(ResolvableProfile.createUnresolved(name), true));
			created = head.getVisualOrderText();
		} catch (Exception e) {
			created = FormattedCharSequence.forward("", Style.EMPTY);
		}
		if (HEAD_CACHE.size() < 256) HEAD_CACHE.put(name, created);
		return created;
	}

	/**
	 * 把行内的 {@code @名字} 渲染成「头像 + 名字」。
	 *
	 * <p>头像<b>始终</b>显示（不随高亮窗口消失），{@code colorize} 只决定要不要把
	 * 「@本机玩家」染成高亮色——以前整段逻辑都挂在 6 秒窗口上，
	 * 所以头像会「一会有一会没有」。</p>
	 */
	public static FormattedCharSequence highlight(FormattedCharSequence seq, boolean colorize) {
		if (seq == null) return null;
		StringBuilder text = plain(seq);
		if (text.indexOf("@") < 0) return seq;

		CuConfig cfg = CuClient.config;
		String self = selfName();
		List<int[]> ranges = (colorize && cfg != null && self != null)
				? mentionRanges(text, self) : List.of();
		Map<Integer, String> heads = atNames(text);
		if (ranges.isEmpty() && heads.isEmpty()) return seq;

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
		if (!any && heads.isEmpty()) return seq;

		int color = 0xFFFFFF;
		if (colorize && cfg != null) {
			int base = colorOf(cfg.mentionHighlightColor);
			color = cfg.mentionBlink ? pulse(base) : base;
		}

		List<FormattedCharSequence> parts = new ArrayList<>();
		int start = 0;
		for (int i = 1; i <= codepoints.size(); i++) {
			boolean cut = i == codepoints.size()
					|| !styles.get(i).equals(styles.get(start))
					|| marked[i] != marked[start]
					/* 在 @ 前切一段，好把 @ 换成玩家头像 */
					|| (i < codepoints.size() && heads.containsKey(starts[i]));
			if (!cut) continue;
			boolean withHead = start < codepoints.size() && heads.containsKey(starts[start]);
			/* 头像插在 '@' 前面，'@' 本身保留；中间垫一个空格，
			   否则头像字形和 '@' 会贴在一起，看起来像 '@' 被啃掉一块 */
			int from = start;
			if (withHead) {
				parts.add(headFor(heads.get(starts[start])));
				parts.add(FormattedCharSequence.forward(" ", styles.get(start)));
			}
			if (from < i) {
				StringBuilder part = new StringBuilder(i - from);
				for (int k = from; k < i; k++) part.appendCodePoint(codepoints.get(k));
				Style style = styles.get(from);
				if (colorize && marked[from]) style = style.withColor(color);
				parts.add(FormattedCharSequence.forward(part.toString(), style));
			}
			start = i;
		}
		if (parts.isEmpty()) return seq;
		return parts.size() == 1 ? parts.get(0) : FormattedCharSequence.composite(parts);
	}

	/** 本机玩家名；不在游戏里返回 null */
	public static String selfName() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null) return null;
		return minecraft.player.getGameProfile().name();
	}

	// ---------------------------------------------------------------- 内部实现

	/** 柔和脉动：在原色与更亮一档之间平滑过渡；幅度足够大，肉眼能看出在闪 */
	private static int pulse(int rgb) {
		double phase = (System.currentTimeMillis() % BLINK_PERIOD_MS) / (double) BLINK_PERIOD_MS;
		double t = (1.0 + Math.cos(2.0 * Math.PI * phase)) / 2.0;
		int r = (rgb >> 16) & 0xFF;
		int g = (rgb >> 8) & 0xFF;
		int b = rgb & 0xFF;
		int brightR = (int) (r + (255 - r) * t);
		int brightG = (int) (g + (255 - g) * t);
		int brightB = (int) (b + (255 - b) * t);
		return (brightR << 16) | (brightG << 8) | brightB;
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

	/**
	 * 玩家名只允许 ASCII 字母数字下划线（MC 用户名规则）。
	 * 之前用 {@code Character.isLetterOrDigit} 会把中文也算成名字字符，
	 * 导致「@名字你好」这类紧跟中文的 @ 被判定成无效提及 —— 提示音和高亮都丢失。
	 */
	private static boolean isNameChar(char c) {
		return c == '_'
				|| (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
				|| (c >= '0' && c <= '9');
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

}
