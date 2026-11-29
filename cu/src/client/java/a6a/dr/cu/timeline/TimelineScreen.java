package a6a.dr.cu.timeline;

import a6a.dr.cu.audio.AudioEngine;
import a6a.dr.cu.audio.Track;
import a6a.dr.cu.input.CuKeys;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 歌曲时间轴：只负责展示与「叉掉」，不能在界面里暂停、切歌或拖动进度。
 *
 * <ul>
 *   <li>上方是播放时间轴，当前播放的卡片有一条只读进度条；</li>
 *   <li>下方是本地播放历史（{@link PlayHistory}）；</li>
 *   <li>Ctrl 多选、Del 删除选中项（队列移除对应歌曲，历史直接删除）；</li>
 *   <li>双击卡片空白处复制网易云链接；卡片右上角 × 叉掉。</li>
 * </ul>
 *
 * <p>整体用原版风格的灰白配色与按钮，不自己造霓虹深色风格。界面不持有队列状态，
 * 每 tick 比对 {@link AudioEngine#revision()} / {@link PlayHistory#revision()} 才重建快照。</p>
 */
public final class TimelineScreen extends Screen {
	/* 尺寸照原版成就条目：横向一条，左边图标格，右边标题 + 副标题 */
	private static final int CARD_W = 170;
	private static final int CARD_H = 38;
	private static final int ICON = 16;
	private static final int GAP = 10;
	private static final int STEP = CARD_W + GAP;
	private static final int PAD = 18;
	private static final int X_SIZE = 12;
	private static final int EDGE = 18;
	private static final int SCROLL_STEP = 60;

	/* 原版风格配色：半透明黑底 + 浅灰边框 + 白/灰文字。
	   进度条用原版绿，当前播放靠左侧竖条区分，不再用自定义青色。 */
	private static final int PANEL_BG = 0x99000000;
	private static final int PANEL_EDGE = 0xFF8B8B8B;
	private static final int CARD_BG = 0xAA101010;
	private static final int CARD_HOVER = 0xAA202020;
	private static final int CARD_CURRENT = 0xAA16210F;
	private static final int SELECTED = 0x995B8DB8;
	private static final int ROW_ALT = 0x22000000;
	private static final int BAR_BG = 0xFF303030;
	private static final int BAR_FG = 0xFF55FF55;
	private static final int WHITE = 0xFFFFFFFF;
	private static final int GRAY = 0xFFB0B0B0;
	private static final int DIM = 0xFF808080;
	private static final int X_BG = 0xFF444444;
	private static final int X_HOVER = 0xFFB04040;

	private final Screen parent;
	private List<Track> tracks = List.of();
	private List<PlayHistory.Entry> history = List.of();
	private final String txtPlaying = tr("cu.timeline.playing");
	private final String txtQueued = tr("cu.timeline.queued");
	private final String txtBy = tr("cu.timeline.by");
	private final String txtDone = tr("cu.timeline.done");
	private long lastRevision = -1L;
	private long lastHistoryRevision = -1L;
	/** 历史区现在是横向卡片流，滚动按像素算 */
	private int maxHistoryScroll;
	private int hoveredHistory = -1;

	private Button closeButton;

	// 布局
	private int stripLeft;
	private int stripRight;
	private int cardY;
	private int stripBottom;
	private int historyTop;
	private int historyBottom;
	private int baseX;
	private int maxScroll;
	private int scroll;

	// 交互
	private boolean panning;
	private double panStartX;
	private int panStartScroll;
	private int hovered = -1;
	private int hoveredX = -1;
	private int historyScroll;
	private final Set<String> selected = new HashSet<>();

	public TimelineScreen(Screen parent) {
		super(Component.translatable("cu.timeline.title"));
		this.parent = parent;
	}

	/** 快捷键的开关动作：只接管「无界面」和「时间轴自己」，不抢别人的界面 */
	public static void toggle(Minecraft minecraft) {
		Screen current = minecraft.gui.screen();
		if (current instanceof TimelineScreen timeline) {
			timeline.onClose();
		} else if (current == null) {
			minecraft.gui.setScreen(new TimelineScreen(null));
		}
	}

	// ---------------------------------------------------------------- 生命周期

	@Override
	protected void init() {
		this.clearWidgets();
		this.closeButton = addRenderableWidget(Button.builder(Component.translatable("cu.timeline.close"),
						b -> onClose())
				.bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());
		sync();
	}

	@Override
	public void added() {
		// 打开界面时 KeyMapping.releaseAll() 会清掉点击计数，这里再兜一次
		while (CuKeys.TIMELINE.consumeClick()) {
		}
	}

	@Override
	protected void repositionElements() {
		super.repositionElements();
		layout();
		clampScroll();
	}

	@Override
	public void tick() {
		AudioEngine engine = AudioEngine.get();
		if (engine.revision() != lastRevision || PlayHistory.revision() != lastHistoryRevision) {
			sync();
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void onClose() {
		while (CuKeys.TIMELINE.consumeClick()) {
		}
		if (this.minecraft != null) this.minecraft.gui.setScreen(parent);
	}

	private void sync() {
		AudioEngine engine = AudioEngine.get();
		this.tracks = engine.tracks();
		this.history = PlayHistory.snapshot();
		this.lastRevision = engine.revision();
		this.lastHistoryRevision = PlayHistory.revision();
		layout();
		clampScroll();
	}

	// ---------------------------------------------------------------- 交互

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.key() == GLFW.GLFW_KEY_DELETE && !selected.isEmpty()) {
			deleteSelected();
			return true;
		}
		return super.keyPressed(event);
	}

	private void deleteSelected() {
		for (String key : new HashSet<>(selected)) {
			String id = key.substring(2);
			if (key.startsWith("q:")) {
				AudioEngine.get().remove(id);
			} else if (key.startsWith("h:")) {
				PlayHistory.remove(id);
			}
		}
		selected.clear();
		sync();
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) return true;
		if (event.button() != 0) return false;
		double x = event.x();
		double y = event.y();

		if (x >= stripLeft && x <= stripRight && y >= cardY && y <= cardY + CARD_H) {
			int index = cardIndexAt(x);
			if (index >= 0) {
				String id = tracks.get(index).requestId();
				if (inX(x, y, index)) {
					AudioEngine.get().remove(id);
					selected.remove("q:" + id);
					sync();
					return true;
				}
				if (doubleClick) {
					copyLink(tracks.get(index));
					return true;
				}
				select("q:" + id, event.hasControlDown());
				return true;
			}
			panning = true;
			panStartX = x;
			panStartScroll = scroll;
			return true;
		}

		int index = historyCardIndexAt(x, y);
		if (index >= 0) {
			PlayHistory.Entry entry = history.get(index);
			if (doubleClick) {
				copyLink(entry);
				return true;
			}
			select("h:" + entry.requestId(), event.hasControlDown());
			return true;
		}
		return false;
	}

	private void select(String key, boolean additive) {
		if (additive) {
			if (!selected.add(key)) selected.remove(key);
		} else {
			selected.clear();
			selected.add(key);
		}
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
		if (panning) {
			scroll = clampScroll(panStartScroll - (int) (event.x() - panStartX));
			return true;
		}
		return super.mouseDragged(event, deltaX, deltaY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (panning) {
			panning = false;
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		double amount = Math.abs(scrollX) > Math.abs(scrollY) ? scrollX : -scrollY;
		int delta = (int) Math.round(amount * SCROLL_STEP);
		if (mouseY >= cardY && mouseY <= cardY + CARD_H) {
			scroll = clampScroll(scroll + delta);
			return true;
		}
		if (mouseY >= historyTop && mouseY <= historyTop + CARD_H) {
			historyScroll = clampHistoryScroll(historyScroll + delta);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	// ---------------------------------------------------------------- 复制链接

	private static String linkOf(String originalUrl, String songId, String fallback) {
		if (originalUrl != null && !originalUrl.isBlank()) return originalUrl;
		if (songId != null && songId.matches("\\d+")) {
			return "https://music.163.com/#/song?id=" + songId;
		}
		return fallback == null ? "" : fallback;
	}

	private static void copyLink(Track track) {
		copy(linkOf(track.originalUrl(), track.songId(), track.url()));
	}

	private static void copyLink(PlayHistory.Entry entry) {
		copy(linkOf(entry.originalUrl(), entry.songId(), null));
	}

	private static void copy(String link) {
		if (link.isEmpty()) return;
		try {
			Minecraft.getInstance().keyboardHandler.setClipboard(link);
		} catch (Exception ignored) {
		}
		Component message = Component.literal("[点歌台] 已复制歌曲链接：").withStyle(ChatFormatting.AQUA)
				.append(Component.literal(link).withStyle(ChatFormatting.GRAY));
		try {
			Minecraft.getInstance().gui.chatListener().handleSystemMessage(message, false);
		} catch (Exception ignored) {
		}
	}

	// ---------------------------------------------------------------- 绘制

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		hovered = cardIndexAt(mouseX);
		hoveredX = hovered >= 0 && inX(mouseX, mouseY, hovered) ? hovered : -1;

		/* 原版菜单都是先把游戏画面压暗再放控件，否则半透明面板会跟世界糊在一起 */
		graphics.fill(0, 0, this.width, this.height, 0x99101010);
		graphics.fill(EDGE, 8, this.width - EDGE, this.height - 40, PANEL_BG);
		graphics.outline(EDGE, 8, this.width - EDGE * 2, this.height - 48, PANEL_EDGE);

		super.extractRenderState(graphics, mouseX, mouseY, delta);

		graphics.centeredText(this.font, this.title, this.width / 2, 14, WHITE);

		// 播放时间轴
		graphics.enableScissor(stripLeft, cardY, stripRight, cardY + CARD_H);
		for (int i = 0; i < tracks.size(); i++) {
			int x = cardX(i);
			if (x + CARD_W < stripLeft - STEP || x > stripRight + STEP) continue;
			drawCard(graphics, i, x, cardY, tracks.get(i));
		}
		graphics.disableScissor();
		if (tracks.isEmpty()) {
			graphics.centeredText(this.font, Component.translatable("cu.timeline.empty"),
					this.width / 2, cardY + CARD_H / 2 - 4, DIM);
		}

		// 历史区：和上面的队列同一套卡片，只是状态显示「已播完」
		graphics.text(this.font, Component.translatable("cu.timeline.history"), stripLeft, historyTop - 13, GRAY);
		graphics.enableScissor(stripLeft, historyTop, stripRight, historyTop + CARD_H);
		hoveredHistory = historyCardIndexAt(mouseX, mouseY);
		if (history.isEmpty()) {
			graphics.text(this.font, Component.translatable("cu.timeline.history.empty"),
					stripLeft + 2, historyTop + 2, DIM);
		}
		for (int i = 0; i < history.size(); i++) {
			int x = historyCardX(i);
			if (x + CARD_W < stripLeft - STEP || x > stripRight + STEP) continue;
			drawHistoryCard(graphics, i, x, historyTop, history.get(i));
		}
		graphics.disableScissor();
	}

	/** 原版成就条目的外框：1px 黑边 + 深灰底，选中时描边换成高亮色 */
	private void drawAdvancementFrame(GuiGraphicsExtractor graphics, int x, int y,
									  boolean marked, boolean hover) {
		graphics.fill(x, y, x + CARD_W, y + CARD_H, marked ? BAR_FG : 0xFF000000);
		graphics.fill(x + 1, y + 1, x + CARD_W - 1, y + CARD_H - 1,
				hover ? 0xFF3A3A3A : 0xFF2B2B2B);
	}

	/** 左侧图标格，和成就页一样是一个 16×16 的方框 */
	private void drawIconSlot(GuiGraphicsExtractor graphics, int x, int y, String glyph, int color) {
		int ix = x + 6;
		int iy = y + (CARD_H - ICON) / 2;
		graphics.fill(ix, iy, ix + ICON, iy + ICON, 0xFF141414);
		/* outline 的参数是 (x, y, 宽, 高)，不是两个角坐标 */
		graphics.outline(ix, iy, ICON, ICON, 0xFF5A5A5A);
		graphics.centeredText(this.font, glyph, ix + ICON / 2, iy + (ICON - this.font.lineHeight) / 2, color);
	}

	private void drawCard(GuiGraphicsExtractor graphics, int index, int x, int y, Track track) {
		boolean current = track.playing();
		String key = "q:" + track.requestId();
		boolean marked = selected.contains(key);
		boolean hover = hovered == index;

		drawAdvancementFrame(graphics, x, y, marked, hover);
		/* 正在播放：左侧一条绿条 + 绿色音符，和「排队中」一眼区分 */
		if (current) graphics.fill(x + 1, y + 1, x + 3, y + CARD_H - 1, BAR_FG);
		drawIconSlot(graphics, x, y, "♪", current ? BAR_FG : 0xFFB0B0B0);

		AudioEngine engine = AudioEngine.get();
		int tx = x + 6 + ICON + 4;
		int maxW = x + CARD_W - X_SIZE - 8 - tx;
		graphics.text(this.font, ellipsize(nullToDash(track.title()), maxW), tx, y + 6, WHITE);

		String sub;
		if (current) {
			long elapsed = engine.currentTimeMs();
			sub = formatTime(elapsed)
					+ (track.durationMs() > 0L ? " / " + formatTime(track.durationMs()) : "")
					+ " · " + nullToDash(track.requester());
		} else {
			sub = String.format("%02d", index + 1) + " · " + txtQueued
					+ (track.durationMs() > 0L ? " · " + formatTime(track.durationMs()) : "")
					+ " · " + nullToDash(track.requester());
		}
		graphics.text(this.font, ellipsize(sub, maxW), tx, y + 19, GRAY);

		/* 当前播放的进度条压在卡片底边 */
		if (current && track.durationMs() > 0L) {
			int barW = CARD_W - 10;
			float ratio = Math.min(1f, Math.max(0f, (float) engine.currentTimeMs() / (float) track.durationMs()));
			graphics.fill(x + 5, y + CARD_H - 3, x + 5 + barW, y + CARD_H - 1, BAR_BG);
			graphics.fill(x + 5, y + CARD_H - 3, x + 5 + (int) (barW * ratio), y + CARD_H - 1, BAR_FG);
		}

		int bx = x + CARD_W - X_SIZE - 4;
		int by = y + 4;
		graphics.fill(bx, by, bx + X_SIZE, by + X_SIZE, hoveringX(index) ? X_HOVER : X_BG);
		graphics.centeredText(this.font, "×", bx + X_SIZE / 2, by + (X_SIZE - this.font.lineHeight) / 2, WHITE);
	}

	/** 历史卡片：和队列同一套成就条目样式，只是图标换成对勾、没有 × 按钮 */
	private void drawHistoryCard(GuiGraphicsExtractor graphics, int index, int x, int y, PlayHistory.Entry entry) {
		String key = "h:" + entry.requestId();
		boolean marked = selected.contains(key);
		boolean hover = hoveredHistory == index;

		drawAdvancementFrame(graphics, x, y, marked, hover);
		drawIconSlot(graphics, x, y, "✓", 0xFF7A7A7A);

		int tx = x + 6 + ICON + 4;
		int maxW = x + CARD_W - 8 - tx;
		graphics.text(this.font, ellipsize(nullToDash(entry.title()), maxW), tx, y + 6, 0xFFE0E0E0);
		String sub = formatClock(entry.playedAt()) + " · " + txtBy + " "
				+ nullToDash(entry.requester()) + " · " + txtDone;
		graphics.text(this.font, ellipsize(sub, maxW), tx, y + 19, GRAY);
	}

	private static String tr(String key) {
		return Component.translatable(key).getString();
	}

	private static String nullToDash(String value) {
		return value == null || value.isBlank() ? "—" : value;
	}

	private String ellipsize(String text, int maxWidth) {
		if (text == null || text.isEmpty()) return "";
		if (maxWidth <= 6) return "";
		if (this.font.width(text) <= maxWidth) return text;
		return this.font.plainSubstrByWidth(text, maxWidth - this.font.width("…")) + "…";
	}

	private static String formatTime(long ms) {
		long seconds = ms / 1000L;
		return String.format("%02d:%02d", seconds / 60L, seconds % 60L);
	}

	private static String formatClock(long epochMs) {
		if (epochMs <= 0L) return "--:--";
		java.time.LocalDateTime time = java.time.LocalDateTime.ofInstant(
				java.time.Instant.ofEpochMilli(epochMs), java.time.ZoneId.systemDefault());
		return String.format("%02d:%02d", time.getHour(), time.getMinute());
	}

	// ---------------------------------------------------------------- 布局 / 命中

	private void layout() {
		this.stripLeft = EDGE + 6;
		this.stripRight = Math.max(stripLeft + 80, this.width - EDGE - 6);
		this.cardY = 34;
		this.stripBottom = cardY + CARD_H + 6;
		this.historyTop = stripBottom + 26;
		this.historyBottom = historyTop + CARD_H;

		int stripWidth = stripRight - stripLeft;
		int content = tracks.isEmpty() ? 0 : PAD * 2 + tracks.size() * STEP - GAP;
		this.baseX = stripLeft + Math.max(PAD, (stripWidth - content) / 2);
		this.maxScroll = Math.max(0, content - stripWidth + PAD * 2);

		int histContent = history.isEmpty() ? 0 : PAD * 2 + history.size() * STEP - GAP;
		this.maxHistoryScroll = Math.max(0, histContent - stripWidth);
		this.historyScroll = clampHistoryScroll(historyScroll);
	}

	private int cardX(int index) {
		return baseX + index * STEP - scroll;
	}

	private void clampScroll() {
		scroll = clampScroll(scroll);
	}

	private int clampScroll(int value) {
		return Math.max(0, Math.min(maxScroll, value));
	}

	private int cardIndexAt(double mouseX) {
		if (mouseX < stripLeft || mouseX > stripRight) return -1;
		for (int i = 0; i < tracks.size(); i++) {
			int x = cardX(i);
			if (mouseX >= x && mouseX <= x + CARD_W) return i;
		}
		return -1;
	}

	private int clampHistoryScroll(int value) {
		return Math.max(0, Math.min(maxHistoryScroll, value));
	}

	private int historyCardX(int index) {
		return stripLeft + PAD + index * STEP - historyScroll;
	}

	private int historyCardIndexAt(double mouseX, double mouseY) {
		if (mouseY < historyTop || mouseY > historyTop + CARD_H) return -1;
		if (mouseX < stripLeft || mouseX > stripRight) return -1;
		for (int i = 0; i < history.size(); i++) {
			int x = historyCardX(i);
			if (mouseX >= x && mouseX <= x + CARD_W) return i;
		}
		return -1;
	}

	private boolean inX(double mouseX, double mouseY, int index) {
		int bx = cardX(index) + CARD_W - X_SIZE - 5;
		int by = cardY + 5;
		return mouseX >= bx && mouseX <= bx + X_SIZE && mouseY >= by && mouseY <= by + X_SIZE;
	}

	private boolean hoveringX(int index) {
		return hoveredX == index;
	}
}
