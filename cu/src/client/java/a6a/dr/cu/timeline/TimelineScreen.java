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
	private static final int CARD_W = 150;
	private static final int CARD_H = 86;
	private static final int GAP = 10;
	private static final int STEP = CARD_W + GAP;
	private static final int PAD = 18;
	private static final int X_SIZE = 12;
	private static final int EDGE = 18;
	private static final int SCROLL_STEP = 60;
	private static final int HISTORY_ROW = 16;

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
	/** 每帧都要画的文案/历史行，变化时才重建，避免 60fps 反复分配 Component */
	private List<Component> historyLines = List.of();
	private final String txtPlaying = tr("cu.timeline.playing");
	private final String txtQueued = tr("cu.timeline.queued");
	private final String txtBy = tr("cu.timeline.by");
	private final String txtDone = tr("cu.timeline.done");
	private long lastRevision = -1L;
	private long lastHistoryRevision = -1L;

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
		if (this.lastHistoryRevision != PlayHistory.revision()) {
			this.historyLines = this.history.stream().map(this::historyLine).toList();
		}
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

		int row = historyIndexAt(y);
		if (row >= 0 && x >= stripLeft && x <= stripRight) {
			PlayHistory.Entry entry = history.get(row);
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
		if (mouseY >= historyTop && mouseY <= historyBottom) {
			historyScroll = Math.max(0, historyScroll - (int) Math.round(amount * 2));
			historyScroll = Math.min(historyScroll, Math.max(0, history.size() - visibleHistoryRows()));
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

		graphics.fill(EDGE, 8, this.width - EDGE, this.height - 40, PANEL_BG);
		graphics.outline(EDGE, 8, this.width - EDGE, this.height - 40, PANEL_EDGE);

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

		// 历史区
		graphics.text(this.font, Component.translatable("cu.timeline.history"), stripLeft, historyTop - 13, GRAY);
		graphics.enableScissor(stripLeft, historyTop, stripRight, historyBottom);
		if (history.isEmpty()) {
			graphics.text(this.font, Component.translatable("cu.timeline.history.empty"),
					stripLeft + 2, historyTop + 2, DIM);
		}
		int rows = visibleHistoryRows();
		for (int i = 0; i < rows && historyScroll + i < history.size(); i++) {
			int index = historyScroll + i;
			drawHistoryRow(graphics, index, history.get(index), stripLeft, historyTop + i * HISTORY_ROW);
		}
		graphics.disableScissor();
	}

	private void drawCard(GuiGraphicsExtractor graphics, int index, int x, int y, Track track) {
		boolean current = track.playing();
		String key = "q:" + track.requestId();
		boolean marked = selected.contains(key);
		boolean hover = hovered == index;
		int bg = marked ? SELECTED : current ? CARD_CURRENT : hover ? CARD_HOVER : CARD_BG;
		graphics.fill(x, y, x + CARD_W, y + CARD_H, bg);
		graphics.outline(x, y, x + CARD_W, y + CARD_H, marked ? BAR_FG : PANEL_EDGE);
		/* 正在播放的卡片左侧一条原版绿竖条：和「排队中」一眼区分开 */
		if (current) graphics.fill(x, y, x + 2, y + CARD_H, BAR_FG);

		String status = current
				? txtPlaying
				: String.format("%02d · %s", index + 1, txtQueued);
		graphics.text(this.font, ellipsize(status, CARD_W - X_SIZE - 20), x + 8, y + 6,
				current ? WHITE : GRAY);
		graphics.text(this.font, ellipsize(nullToDash(track.title()), CARD_W - 16), x + 8, y + 20, WHITE);
		graphics.text(this.font, ellipsize(nullToDash(track.artist()), CARD_W - 16), x + 8, y + 33, GRAY);
		graphics.text(this.font, ellipsize(txtBy + " " + nullToDash(track.requester()),
				CARD_W - 16), x + 8, y + 46, GRAY);

		AudioEngine engine = AudioEngine.get();
		if (current) {
			long elapsed = engine.currentTimeMs();
			int barY = y + CARD_H - 17;
			if (track.durationMs() > 0L) {
				int barW = CARD_W - 16;
				graphics.fill(x + 8, barY, x + 8 + barW, barY + 6, BAR_BG);
				float ratio = Math.min(1f, Math.max(0f, (float) elapsed / (float) track.durationMs()));
				graphics.fill(x + 8, barY, x + 8 + (int) (barW * ratio), barY + 6, BAR_FG);
				graphics.text(this.font, formatTime(elapsed) + " / " + formatTime(track.durationMs()),
						x + 8, y + CARD_H - 29, GRAY);
			} else {
				graphics.text(this.font, formatTime(elapsed), x + 8, y + CARD_H - 21, GRAY);
			}
		} else if (track.durationMs() > 0L) {
			graphics.text(this.font, formatTime(track.durationMs()), x + 8, y + CARD_H - 21, DIM);
		}

		int bx = x + CARD_W - X_SIZE - 5;
		int by = y + 5;
		graphics.fill(bx, by, bx + X_SIZE, by + X_SIZE, hoveringX(index) ? X_HOVER : X_BG);
		graphics.centeredText(this.font, "×", bx + X_SIZE / 2, by + (X_SIZE - this.font.lineHeight) / 2, WHITE);
	}

	private void drawHistoryRow(GuiGraphicsExtractor graphics, int index, PlayHistory.Entry entry, int x, int y) {
		String key = "h:" + entry.requestId();
		/* 历史是「已经放过的流水」，用隔行浅底 + 更暗的文字，和上面的队列卡片区分开 */
		if ((index & 1) == 1) {
			graphics.fill(x - 2, y - 1, stripRight, y + HISTORY_ROW - 1, ROW_ALT);
		}
		if (selected.contains(key)) {
			graphics.fill(x - 2, y - 1, stripRight, y + HISTORY_ROW - 1, SELECTED);
		}
		Component line = index < historyLines.size() ? historyLines.get(index) : historyLine(entry);
		graphics.text(this.font, ellipsize(line.getString(), stripRight - x - 4), x + 2, y + 2,
				selected.contains(key) ? WHITE : GRAY);
	}

	private Component historyLine(PlayHistory.Entry entry) {
		return Component.literal(formatClock(entry.playedAt())).withStyle(ChatFormatting.GRAY)
				.append(Component.literal("  " + nullToDash(entry.title())).withStyle(ChatFormatting.WHITE))
				.append(Component.literal(" — " + nullToDash(entry.artist())).withStyle(ChatFormatting.GRAY))
				.append(Component.literal("  · " + txtBy + " " + nullToDash(entry.requester()))
						.withStyle(ChatFormatting.DARK_GRAY))
				.append(Component.literal("  · " + statusLabel(entry.status()))
						.withStyle(ChatFormatting.AQUA));
	}

	private String statusLabel(String status) {
		return "done".equals(status) ? txtDone : txtPlaying;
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
		this.historyBottom = Math.max(historyTop + HISTORY_ROW, this.height - 56);

		int stripWidth = stripRight - stripLeft;
		int content = tracks.isEmpty() ? 0 : PAD * 2 + tracks.size() * STEP - GAP;
		this.baseX = stripLeft + Math.max(PAD, (stripWidth - content) / 2);
		this.maxScroll = Math.max(0, content - stripWidth + PAD * 2);
	}

	private int visibleHistoryRows() {
		return Math.max(1, (historyBottom - historyTop) / HISTORY_ROW);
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

	private int historyIndexAt(double mouseY) {
		if (mouseY < historyTop || mouseY > historyBottom) return -1;
		int row = (int) ((mouseY - historyTop) / HISTORY_ROW) + historyScroll;
		return row >= 0 && row < history.size() ? row : -1;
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
