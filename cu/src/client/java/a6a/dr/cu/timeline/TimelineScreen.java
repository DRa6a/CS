package a6a.dr.cu.timeline;

import a6a.dr.cu.audio.AudioEngine;
import a6a.dr.cu.audio.Track;
import a6a.dr.cu.input.CuKeys;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 歌曲时间轴：按播放顺序横向铺开当前队列。
 *
 * <p>能力：</p>
 * <ul>
 *   <li>一个明确的快捷键（默认 {@code M}）打开 / 收起，控制设置里可改键；</li>
 *   <li>拖动卡片重排，松手立刻写回 {@link AudioEngine} 的播放队列；</li>
 *   <li>每张卡片右上角的 × 把歌移出队列（移掉当前这首就是切到下一首）；</li>
 *   <li>暂停 / 继续按钮，以及在界面里按空格切换；</li>
 *   <li>打开、切歌、队列变化时自动重建列表、把正在播放的卡片居中并高亮。</li>
 * </ul>
 *
 * <p>界面不持有队列状态：每 tick 比对 {@link AudioEngine#revision()} 和当前曲目 id，
 * 变了才重新拉快照。所以网页点歌、插播、手动同意、/si stop 都会自然同步过来。</p>
 */
public final class TimelineScreen extends Screen {
	private static final int CARD_W = 138;
	private static final int CARD_H = 72;
	private static final int GAP = 14;
	private static final int STEP = CARD_W + GAP;
	private static final int PAD = 18;
	private static final int X_SIZE = 12;
	private static final int EDGE = 20;
	private static final int SCROLL_STEP = 60;

	private static final int PANEL_BG = 0xE20B1018;
	private static final int PANEL_EDGE = 0xFF2B3A52;
	private static final int AXIS = 0xFF3B4C68;
	private static final int CARD_BG = 0xF0182030;
	private static final int CARD_HOVER = 0xF0263550;
	private static final int CARD_CURRENT = 0xF01B3B56;
	private static final int CARD_HOLE = 0x80101824;
	private static final int CARD_FLOAT = 0xF5223450;
	private static final int ACCENT = 0xFF66D9FF;
	private static final int DOT = 0xFF7E90AE;
	private static final int DROP = 0xFFFFD166;
	private static final int WHITE = 0xFFFFFFFF;
	private static final int GRAY = 0xFFA9B7CC;
	private static final int DIM = 0xFF71819A;
	private static final int X_BG = 0xFF3A2632;
	private static final int X_HOVER = 0xFFC4505C;

	private final Screen parent;
	private List<Track> tracks = List.of();
	private long lastRevision = -1L;
	private String lastCurrentId = null;

	private Button pauseButton;
	private Button locateButton;
	private Button closeButton;

	// 布局（每次 init / resize / 队列变化重算）
	private int stripLeft;
	private int stripRight;
	private int stripTop;
	private int stripBottom;
	private int axisY;
	private int cardY;
	private int baseX;
	private int maxScroll;
	private int scroll;

	// 交互
	private boolean dragging;
	private int dragFrom = -1;
	private int dragTarget = -1;
	private double lastMouseX;
	private boolean panning;
	private double panStartX;
	private int panStartScroll;
	private int hovered = -1;
	private int hoveredX = -1;
	private int focusedIndex = -1;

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
			// 快捷键是在客户端 tick 里响应的，用 Gui#setScreen 就好，
			// 不用 setScreenAndShow（那个会强制补一帧，tick 里套渲染没必要）
			minecraft.gui.setScreen(new TimelineScreen(null));
		}
	}

	// ---------------------------------------------------------------- 生命周期

	@Override
	protected void init() {
		this.clearWidgets();
		int centerX = this.width / 2;
		int y = this.height - 30;
		this.pauseButton = addRenderableWidget(Button.builder(Component.translatable("cu.timeline.pause"),
						b -> {
							AudioEngine.get().togglePause();
							sync(false);
						})
				.bounds(centerX - 166, y, 104, 20).build());
		this.locateButton = addRenderableWidget(Button.builder(Component.translatable("cu.timeline.locate"),
						b -> focusCurrent())
				.bounds(centerX - 52, y, 104, 20).build());
		this.closeButton = addRenderableWidget(Button.builder(Component.translatable("cu.timeline.close"),
						b -> onClose())
				.bounds(centerX + 62, y, 104, 20).build());
		sync(true);
	}

	@Override
	public void added() {
		// 打开界面时 KeyMapping.releaseAll() 会清掉点击计数，这里再兜一次，
		// 免得「按 M 打开」的那一下在下一 tick 又把界面关上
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
		long revision = engine.revision();
		String currentId = engine.currentRequestId();
		if (revision != lastRevision || !Objects.equals(currentId, lastCurrentId)) {
			sync(true);
		} else {
			updateButtons();
		}
		if (dragging) {
			// 拖到边缘自动滚动，长队列也能一路拖到底
			if (lastMouseX > stripRight - 28) scroll = clampScroll(scroll + 10);
			else if (lastMouseX < stripLeft + 28) scroll = clampScroll(scroll - 10);
			dragTarget = targetIndexAt(lastMouseX);
		}
	}

	/** 重新拉一次队列快照，重算布局；focus=true 时把当前曲目拉到视野中间 */
	private void sync(boolean focus) {
		AudioEngine engine = AudioEngine.get();
		// 外部变化（别人点歌 / 插播 / 切歌）让索引失效时，取消正在进行的拖拽，
		// 否则松手时会按旧下标去移动另一首歌
		dragging = false;
		panning = false;
		dragFrom = -1;
		dragTarget = -1;
		this.tracks = engine.tracks();
		this.lastRevision = engine.revision();
		this.lastCurrentId = engine.currentRequestId();
		layout();
		clampScroll();
		focusedIndex = indexOfPlaying();
		if (focus) focusCurrent();
		updateButtons();
	}

	@Override
	public boolean isPauseScreen() {
		// 只是看一眼队列，不要把单人游戏也暂停掉
		return false;
	}

	@Override
	public void onClose() {
		while (CuKeys.TIMELINE.consumeClick()) {
		}
		if (this.minecraft != null) this.minecraft.gui.setScreen(parent);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		// 开关快捷键统一由 CuKeys.pollToggle 按「物理按下沿」处理：
		// 这里再关一次的话，系统按键重复会把刚打开的界面立刻收起
		if (event.key() == InputConstants.KEY_SPACE) {
			AudioEngine.get().togglePause();
			sync(false);
			return true;
		}
		return super.keyPressed(event);
	}

	// ---------------------------------------------------------------- 交互

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) return true;
		if (event.button() != 0) return false;
		double x = event.x();
		double y = event.y();
		if (x < stripLeft || x > stripRight || y < stripTop || y > stripBottom) return false;

		int index = cardIndexAt(x, y);
		if (index >= 0) {
			if (inX(x, y, index)) {
				AudioEngine.get().remove(tracks.get(index).requestId());
				sync(true);
				return true;
			}
			dragging = true;
			dragFrom = index;
			dragTarget = index;
			lastMouseX = x;
			setFocused(null);
			return true;
		}
		panning = true;
		panStartX = x;
		panStartScroll = scroll;
		return true;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
		if (dragging) {
			lastMouseX = event.x();
			dragTarget = targetIndexAt(lastMouseX);
			return true;
		}
		if (panning) {
			scroll = clampScroll(panStartScroll - (int) (event.x() - panStartX));
			return true;
		}
		return super.mouseDragged(event, deltaX, deltaY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (dragging) {
			int from = dragFrom;
			int to = dragTarget;
			dragging = false;
			dragFrom = -1;
			dragTarget = -1;
			if (from >= 0 && from < tracks.size() && to >= 0 && to != from) {
				List<String> order = new ArrayList<>(tracks.size());
				for (Track track : tracks) order.add(track.requestId());
				String moved = order.remove(from);
				order.add(Math.max(0, Math.min(to, order.size())), moved);
				AudioEngine.get().reorder(order);
			}
			sync(true);
			return true;
		}
		if (panning) {
			panning = false;
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= stripLeft && mouseX <= stripRight && mouseY >= stripTop && mouseY <= stripBottom) {
			double amount = Math.abs(scrollX) > Math.abs(scrollY) ? scrollX : -scrollY;
			scroll = clampScroll(scroll + (int) Math.round(amount * SCROLL_STEP));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public void mouseMoved(double mouseX, double mouseY) {
		this.lastMouseX = mouseX;
	}

	// ---------------------------------------------------------------- 绘制

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		this.lastMouseX = mouseX;
		hovered = cardIndexAt(mouseX, mouseY);
		hoveredX = hovered >= 0 && inX(mouseX, mouseY, hovered) ? hovered : -1;

		int panelTop = 8;
		int panelBottom = this.height - 44;
		graphics.fill(EDGE, panelTop, this.width - EDGE, panelBottom, PANEL_BG);
		graphics.outline(EDGE, panelTop, this.width - EDGE, panelBottom, PANEL_EDGE);

		super.extractRenderState(graphics, mouseX, mouseY, delta);

		graphics.centeredText(this.font, this.title, this.width / 2, 16, WHITE);
		graphics.centeredText(this.font,
				Component.translatable("cu.timeline.hint", CuKeys.TIMELINE.getTranslatedKeyMessage()),
				this.width / 2, 29, GRAY);

		graphics.enableScissor(stripLeft, stripTop, stripRight, stripBottom);
		graphics.fill(stripLeft + 6, axisY, stripRight - 6, axisY + 1, AXIS);

		for (int i = 0; i < tracks.size(); i++) {
			int x = cardX(i);
			if (x + CARD_W < stripLeft - STEP || x > stripRight + STEP) continue;
			Track track = tracks.get(i);
			boolean current = track.playing();
			int center = x + CARD_W / 2;
			graphics.fill(center - (current ? 4 : 2), axisY - (current ? 4 : 2),
					center + (current ? 4 : 2), axisY + (current ? 4 : 2), current ? ACCENT : DOT);

			if (dragging && i == dragFrom) {
				graphics.fill(x, cardY, x + CARD_W, cardY + CARD_H, CARD_HOLE);
				graphics.outline(x, cardY, x + CARD_W, cardY + CARD_H, DIM);
			} else {
				drawCard(graphics, i, x, cardY, track, false);
			}
		}

		if (dragging && dragTarget >= 0) {
			int marker = cardX(dragTarget) - GAP / 2;
			graphics.fill(marker - 1, cardY - 6, marker + 1, cardY + CARD_H + 6, DROP);
			if (dragFrom >= 0 && dragFrom < tracks.size()) {
				int floatX = (int) mouseX - CARD_W / 2;
				drawCard(graphics, dragFrom, floatX, cardY - 10, tracks.get(dragFrom), true);
			}
		}
		graphics.disableScissor();

		AudioEngine engine = AudioEngine.get();
		String state = engine.isPaused()
				? Component.translatable("cu.timeline.paused").getString()
				: focusedIndex >= 0
				? Component.translatable("cu.timeline.playing").getString()
				: Component.translatable("cu.timeline.idle").getString();
		if (tracks.isEmpty()) {
			graphics.centeredText(this.font, Component.translatable("cu.timeline.empty"),
					this.width / 2, axisY - 14, DIM);
		}
		graphics.centeredText(this.font,
				Component.translatable("cu.timeline.status", tracks.size(), state),
				this.width / 2, panelBottom - 14, GRAY);
	}

	private void drawCard(GuiGraphicsExtractor graphics, int index, int x, int y, Track track, boolean floating) {
		boolean current = track.playing();
		boolean hover = !floating && hovered == index;
		int bg = floating ? CARD_FLOAT : current ? CARD_CURRENT : hover ? CARD_HOVER : CARD_BG;
		graphics.fill(x, y, x + CARD_W, y + CARD_H, bg);
		graphics.fill(x, y, x + CARD_W, y + 2, current || floating ? ACCENT : PANEL_EDGE);
		if (current && !floating && focusedIndex == index) {
			graphics.outline(x - 1, y - 1, x + CARD_W + 1, y + CARD_H + 1, ACCENT);
		} else {
			graphics.outline(x, y, x + CARD_W, y + CARD_H, current ? ACCENT : PANEL_EDGE);
		}

		AudioEngine engine = AudioEngine.get();
		String status = current
				? (engine.isPaused() ? tr("cu.timeline.paused") : tr("cu.timeline.playing"))
				: String.format("%02d · %s", index + 1, tr("cu.timeline.queued"));
		graphics.text(this.font, ellipsize(status, CARD_W - X_SIZE - 20), x + 8, y + 7,
				current ? ACCENT : DIM);
		graphics.text(this.font, ellipsize(nullToDash(track.title()), CARD_W - 16), x + 8, y + 21, WHITE);
		graphics.text(this.font, ellipsize(nullToDash(track.artist()), CARD_W - 16), x + 8, y + 34, GRAY);

		String footer = current
				? formatTime(engine.currentTimeMs())
				: tr("cu.timeline.by") + " " + nullToDash(track.requester());
		graphics.text(this.font, ellipsize(footer, CARD_W - 16), x + 8, y + CARD_H - 13, DIM);

		int bx = x + CARD_W - X_SIZE - 5;
		int by = y + 5;
		graphics.fill(bx, by, bx + X_SIZE, by + X_SIZE, hoveringX(index) ? X_HOVER : X_BG);
		graphics.centeredText(this.font, "×", bx + X_SIZE / 2, by + (X_SIZE - this.font.lineHeight) / 2, WHITE);
	}

	private boolean hoveringX(int index) {
		return hoveredX == index && !dragging;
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

	// ---------------------------------------------------------------- 布局 / 命中

	private void layout() {
		this.stripLeft = EDGE + 6;
		this.stripRight = Math.max(stripLeft + 80, this.width - EDGE - 6);
		int panelBottom = this.height - 44;
		this.axisY = Math.max(52, Math.min(this.height / 2 + 4, panelBottom - CARD_H - 40));
		this.cardY = this.axisY + 16;
		this.stripTop = this.cardY - 34;
		this.stripBottom = Math.min(panelBottom - 24, this.cardY + CARD_H + 12);

		int stripWidth = stripRight - stripLeft;
		int content = tracks.isEmpty() ? 0 : PAD * 2 + tracks.size() * STEP - GAP;
		this.baseX = stripLeft + Math.max(PAD, (stripWidth - content) / 2);
		this.maxScroll = Math.max(0, content - stripWidth + PAD * 2);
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

	private int targetIndexAt(double mouseX) {
		if (tracks.isEmpty()) return -1;
		int raw = (int) Math.round((mouseX - baseX + scroll - CARD_W / 2.0) / STEP);
		return Math.max(0, Math.min(tracks.size() - 1, raw));
	}

	private int cardIndexAt(double mouseX, double mouseY) {
		if (mouseX < stripLeft || mouseX > stripRight || mouseY < cardY || mouseY > cardY + CARD_H) return -1;
		for (int i = 0; i < tracks.size(); i++) {
			int x = cardX(i);
			if (mouseX >= x && mouseX <= x + CARD_W) return i;
		}
		return -1;
	}

	private boolean inX(double mouseX, double mouseY, int index) {
		int bx = cardX(index) + CARD_W - X_SIZE - 5;
		int by = cardY + 5;
		return mouseX >= bx && mouseX <= bx + X_SIZE && mouseY >= by && mouseY <= by + X_SIZE;
	}

	private int indexOfPlaying() {
		for (int i = 0; i < tracks.size(); i++) {
			if (tracks.get(i).playing()) return i;
		}
		return -1;
	}

	/** 把正在播放的卡片拉到视野中间，同时更新视觉焦点 */
	private void focusCurrent() {
		focusedIndex = indexOfPlaying();
		if (focusedIndex < 0) return;
		int center = (stripLeft + stripRight) / 2;
		scroll = clampScroll(baseX + focusedIndex * STEP + CARD_W / 2 - center);
	}

	private Boolean lastButtonPaused = null;

	private void updateButtons() {
		if (pauseButton == null) return;
		AudioEngine engine = AudioEngine.get();
		boolean paused = engine.isPaused();
		if (!Objects.equals(lastButtonPaused, paused)) {
			pauseButton.setMessage(Component.translatable(paused ? "cu.timeline.resume" : "cu.timeline.pause"));
			lastButtonPaused = paused;
		}
		pauseButton.active = engine.isPlaying() || paused;
		if (locateButton != null) locateButton.active = !tracks.isEmpty();
	}
}
