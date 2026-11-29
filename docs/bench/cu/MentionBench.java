import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cu 客户端两条「每帧热路径」的等价算法微基准（不依赖 Minecraft）。
 *
 * <p>只复刻时间复杂度和分配行为，用简化的 Style / FormattedCharSequence 代替原版类：
 * 原版 {@code GuiMessage.Line#content()} 每帧被背景 / 文字 / 命中框三趟绘制各取一次，
 * 所以「单次调用耗时 × 3 × 可见行数」就是每帧的真实成本。</p>
 *
 * 用法：{@code java MentionBench.java}
 */
public final class MentionBench {

	// ---------------------------------------------------------------- 最小复刻

	record Style(int color, boolean bold) {
		static final Style EMPTY = new Style(-1, false);
	}

	interface Sink {
		boolean accept(int index, Style style, int codepoint);
	}

	interface Seq {
		void accept(Sink sink);
	}

	/** 原版是把「字符 + 样式」压成一个 long 流；这里用 StringBuilder + 样式段模拟同样的遍历成本 */
	static final class SimpleSeq implements Seq {
		final String text;
		final Style[] styles;

		SimpleSeq(String text, Style[] styles) {
			this.text = text;
			this.styles = styles;
		}

		@Override
		public void accept(Sink sink) {
			int index = 0;
			for (int i = 0; i < text.length(); ) {
				int cp = text.codePointAt(i);
				sink.accept(index++, styles[i], cp);
				i += Character.charCount(cp);
			}
		}
	}

	// -------------------------------------------------- 现状：MentionHighlight 逻辑

	private static final Pattern AT_NAME = Pattern.compile("@([A-Za-z0-9_]{1,16})");
	private static final Map<String, Object> HEAD_CACHE = new HashMap<>();

	/** 与 MentionHighlight.highlight 逐行对应（去掉真实头像对象，只保留 cache 查询） */
	static Seq highlight(Seq seq, boolean colorize, String self) {
		if (seq == null) return null;
		StringBuilder text = new StringBuilder(128);
		seq.accept((index, style, cp) -> {
			text.appendCodePoint(cp);
			return true;
		});
		if (text.indexOf("@") < 0) return seq;

		List<int[]> ranges = colorize ? mentionRanges(text, self) : List.of();
		Map<Integer, String> heads = atNames(text);
		if (ranges.isEmpty() && heads.isEmpty()) return seq;

		List<Integer> codepoints = new ArrayList<>();
		List<Style> styles = new ArrayList<>();
		seq.accept((index, style, cp) -> {
			codepoints.add(cp);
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
		if (colorize) color = pulse(0xFFAA00);

		List<Seq> parts = new ArrayList<>();
		int start = 0;
		for (int i = 1; i <= codepoints.size(); i++) {
			boolean cut = i == codepoints.size()
					|| !styles.get(i).equals(styles.get(start))
					|| marked[i] != marked[start]
					|| (i < codepoints.size() && heads.containsKey(starts[i]));
			if (!cut) continue;
			boolean withHead = start < codepoints.size() && heads.containsKey(starts[start]);
			int from = start;
			if (withHead) {
				parts.add(headFor(heads.get(starts[start]), styles.get(start)));
				parts.add(new SimpleSeq(" ", new Style[]{styles.get(start)}));
			}
			if (from < i) {
				StringBuilder part = new StringBuilder(i - from);
				for (int k = from; k < i; k++) part.appendCodePoint(codepoints.get(k));
				Style style = styles.get(from);
				if (colorize && marked[from]) style = new Style(color, style.bold());
				parts.add(new SimpleSeq(part.toString(), new Style[]{style}));
			}
			start = i;
		}
		if (parts.isEmpty()) return seq;
		return parts.size() == 1 ? parts.get(0) : new Composite(parts);
	}

	static final class Composite implements Seq {
		private final List<Seq> parts;

		Composite(List<Seq> parts) {
			this.parts = parts;
		}

		@Override
		public void accept(Sink sink) {
			int index = 0;
			for (Seq part : parts) part.accept((i, s, cp) -> sink.accept(i, s, cp));
		}
	}

	static Seq headFor(String name, Style style) {
		Object cached = HEAD_CACHE.get(name);
		if (cached != null) return (Seq) cached;
		Seq created = new SimpleSeq("", new Style[]{style});
		if (HEAD_CACHE.size() < 256) HEAD_CACHE.put(name, created);
		return created;
	}

	static Map<Integer, String> atNames(CharSequence text) {
		Map<Integer, String> out = new LinkedHashMap<>();
		Matcher matcher = AT_NAME.matcher(text);
		while (matcher.find()) out.put(matcher.start(), matcher.group(1));
		return out;
	}

	static List<int[]> mentionRanges(CharSequence text, String name) {
		List<int[]> ranges = new ArrayList<>(2);
		String needle = "@" + name;
		int from = 0;
		while (true) {
			int at = indexOfIgnoreCase(text, needle, from);
			if (at < 0) break;
			int end = at + needle.length();
			if (end >= text.length() || !isNameChar(text.charAt(end))) ranges.add(new int[]{at, end});
			from = at + 1;
		}
		return ranges;
	}

	static boolean isNameChar(char c) {
		return c == '_' || Character.isLetterOrDigit(c);
	}

	static int indexOfIgnoreCase(CharSequence text, String needle, int from) {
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

	static int pulse(int rgb) {
		double phase = (System.currentTimeMillis() % 1100L) / 1100.0;
		double t = (1.0 + Math.cos(2.0 * Math.PI * phase)) / 2.0;
		int r = (rgb >> 16) & 0xFF;
		int g = (rgb >> 8) & 0xFF;
		int b = rgb & 0xFF;
		int br = (int) (r + (255 - r) * 0.5 * t);
		int bg = (int) (g + (255 - g) * 0.5 * t);
		int bb = (int) (b + (255 - b) * 0.5 * t);
		return (br << 16) | (bg << 8) | bb;
	}

	// ------------------------------------------------------------ 基准主程序

	static int sink = 0;

	static long time(Runnable body, int iters) {
		for (int i = 0; i < iters / 4; i++) body.run();      // 预热
		long best = Long.MAX_VALUE;
		for (int round = 0; round < 5; round++) {
			long t0 = System.nanoTime();
			for (int i = 0; i < iters; i++) body.run();
			long dt = System.nanoTime() - t0;
			best = Math.min(best, dt);
		}
		return best / iters; // ns/次
	}

	public static void main(String[] args) {
		String self = "Player69";

		// 实际聊天里常见的一行：中文正文 + 2 个 @ + 4 段样式（正文/名字/时间戳/高亮）
		String longText = "刚才 @Player69 和 @Alex_The_Great 都说这首好听，建议大家都听一下";
		Style[] longStyles = new Style[longText.length()];
		for (int i = 0; i < longStyles.length; i++) {
			longStyles[i] = i < 3 ? new Style(0xFFFFFF, false)
					: i < 12 ? new Style(0xFFFF55, false)
					: i < 17 ? new Style(0xFFFFFF, false)
					: i < 34 ? new Style(0xAAAAAA, false)
					: new Style(0xFFFFFF, false);
		}
		Seq longLine = new SimpleSeq(longText, longStyles);

		String shortText = "@Player69 好听";
		Style[] shortStyles = new Style[shortText.length()];
		for (int i = 0; i < shortStyles.length; i++) shortStyles[i] = Style.EMPTY;
		Seq shortLine = new SimpleSeq(shortText, shortStyles);

		String plainText = "这首歌叫什么名字，有人知道歌手吗谢谢";
		Style[] plainStyles = new Style[plainText.length()];
		for (int i = 0; i < plainStyles.length; i++) plainStyles[i] = Style.EMPTY;
		Seq plainLine = new SimpleSeq(plainText, plainStyles);

		int iters = 200_000;
		long plainNs = time(() -> sink += highlight(plainLine, false, self).hashCode(), iters);
		long shortNs = time(() -> sink += highlight(shortLine, false, self).hashCode(), iters);
		long longNs = time(() -> sink += highlight(longLine, false, self).hashCode(), iters);
		long longColorNs = time(() -> sink += highlight(longLine, true, self).hashCode(), iters);

		// 改法：按「行 + 是否高亮」缓存结果，命中后只做一次查表
		Map<Seq, Seq> cache = new HashMap<>();
		cache.put(longLine, highlight(longLine, false, self));
		long cachedNs = time(() -> sink += cache.get(longLine).hashCode(), iters);

		System.out.println("== MentionHighlight（每帧每行一次的等价算法）==");
		System.out.printf("无 @ 的普通行            : %8.1f ns/次%n", (double) plainNs);
		System.out.printf("1 个 @ 的短行            : %8.1f ns/次%n", (double) shortNs);
		System.out.printf("2 个 @ + 4 段样式的长行   : %8.1f ns/次%n", (double) longNs);
		System.out.printf("同上、且处于高亮窗口内     : %8.1f ns/次%n", (double) longColorNs);
		System.out.printf("改成缓存命中后            : %8.1f ns/次%n", (double) cachedNs);
		System.out.printf("长行 现状/缓存 倍数       : %.1fx%n", (double) longNs / Math.max(1, cachedNs));

		// 每帧总成本：原版每行每帧 3 次（背景 / 文字 / 命中框），这里按 HUD 10 行、聊天界面 20 行算
		for (int lines : new int[]{10, 20}) {
			double ms = lines * 3 * longNs / 1_000_000.0;
			double msOnlyMentioned = lines * 0.3 * 3 * longNs / 1_000_000.0; // 假定 30% 的行含 @
			System.out.printf("可见 %2d 行（全部含 @）→ %6.3f ms/帧；30%% 含 @ → %6.3f ms/帧%n",
					lines, ms, msOnlyMentioned);
		}

		// ------------------------------------------------ 歌词行定位
		List<long[]> lines100 = new ArrayList<>();
		List<String> texts = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			lines100.add(new long[]{i * 3000L});
			texts.add("第 " + i + " 行歌词文本，长度大概是这样");
		}
		long lyrNs = time(() -> {
			long idx = -1;
			long time = 150_000L;
			for (int i = 0; i < lines100.size(); i++) {
				if (lines100.get(i)[0] <= time) idx = i;
				else break;
			}
			sink += (int) idx;
		}, iters);
		long lyrBinNs = time(() -> {
			long time = 150_000L;
			int lo = 0, hi = lines100.size() - 1, idx = -1;
			while (lo <= hi) {
				int mid = (lo + hi) >>> 1;
				if (lines100.get(mid)[0] <= time) {
					idx = mid;
					lo = mid + 1;
				} else {
					hi = mid - 1;
				}
			}
			sink += idx;
		}, iters);
		System.out.println("== LyricRecord.indexAt（100 行歌词，每帧一次）==");
		System.out.printf("线性扫描（现状）  : %8.1f ns/次%n", (double) lyrNs);
		System.out.printf("二分（改法）      : %8.1f ns/次%n", (double) lyrBinNs);

		// ------------------------------------------------ 时间轴每帧的 String.format
		long fmtNs = time(() -> sink += String.format("%02d:%02d / %02d:%02d · %s", 2, 31, 4, 0, "Player69")
				.length(), 100_000);
		long sbNs = time(() -> {
			StringBuilder sb = new StringBuilder(32);
			pad(sb, 2).append(':').append(pad2(31)).append(" / ").append(pad2(4)).append(':').append(pad2(0));
			sink += sb.length();
		}, 100_000);
		System.out.println("== 时间轴卡片副标题（每张卡每帧）==");
		System.out.printf("String.format（现状）: %8.1f ns/次 → 8 张可见卡 = %.3f ms/帧%n",
				(double) fmtNs, 8 * fmtNs / 1_000_000.0);
		System.out.printf("StringBuilder（改法）: %8.1f ns/次%n", (double) sbNs);

		System.out.println("sink=" + sink);
	}

	static StringBuilder pad(StringBuilder sb, int v) {
		if (v < 10) sb.append('0');
		return sb.append(v);
	}

	static StringBuilder pad2(int v) {
		if (v < 10) return new StringBuilder(2).append('0').append(v);
		return new StringBuilder(2).append(v);
	}
}
