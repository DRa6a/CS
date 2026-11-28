package a6a.dr.cu.config;

import a6a.dr.client.CuClient;
import a6a.dr.cu.CuConfig;
import a6a.dr.cu.audio.AudioEngine;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Cu 配置页：点歌模式、歌词、翻译、@ 补全、音量。
 * 由 ModMenu 提供入口；歌曲时间轴是另一个界面，快捷键见 CuKeys。
 */
public final class CuConfigScreen extends Screen {
	private static final int ROW = 24;
	private static final int COL_W = 156;

	private final Screen parent;

	public CuConfigScreen(Screen parent) {
		super(Component.literal("点歌台 · 设置"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		CuConfig cfg = CuClient.config;
		int centerX = this.width / 2;
		int leftX = centerX - COL_W - 6;
		int rightX = centerX + 6;
		int y = 44;

		// 左列
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "点歌模式", cfg.autoAccept,
				"自动播放/切歌", "手动同意", value -> cfg.autoAccept = value);
		y += ROW;
		ConfigRows.cycle(this::addRenderableWidget, leftX, y, COL_W, "新歌处理",
				CuConfig.NEW_SONG_MODES.toArray(new String[0]),
				cfg.onNewSong, this::newSongLabel, value -> cfg.onNewSong = value);
		y += ROW;
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "歌词显示", cfg.lyricsEnabled, "开", "关",
				value -> cfg.lyricsEnabled = value);
		y += ROW;
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "歌词翻译", cfg.lyricsShowTranslation, "开", "关",
				value -> cfg.lyricsShowTranslation = value);
		y += ROW;
		ConfigRows.cycle(this::addRenderableWidget, leftX, y, COL_W, "歌词位置",
				CuConfig.POSITIONS.toArray(new String[0]),
				cfg.lyricsPosition, this::positionLabel, value -> cfg.lyricsPosition = value);
		y += ROW;
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "@ 补全", cfg.mentionEnabled, "开", "关",
				value -> cfg.mentionEnabled = value);
		y += ROW;
		addRenderableWidget(Button.builder(Component.literal("聊天 @ 增强…"),
						b -> this.minecraft.setScreenAndShow(new MentionConfigScreen(this)))
				.bounds(leftX, y, COL_W, 20).build());

		// 右列
		y = 44;
		ConfigRows.slider(this::addRenderableWidget, rightX, y, COL_W, "歌词字号", 0.75f, 2.0f, cfg.lyricsScale,
				v -> String.format("%.2fx", v), value -> cfg.lyricsScale = value);
		y += ROW;
		ConfigRows.slider(this::addRenderableWidget, rightX, y, COL_W, "歌词透明度", 0.2f, 1.0f, cfg.lyricsOpacity,
				v -> Math.round(v * 100) + "%", value -> cfg.lyricsOpacity = value);
		y += ROW;
		ConfigRows.toggle(this::addRenderableWidget, rightX, y, COL_W, "歌词背景", cfg.lyricsShowBackground, "开", "关",
				value -> cfg.lyricsShowBackground = value);
		y += ROW;
		ConfigRows.slider(this::addRenderableWidget, rightX, y, COL_W, "音量", 0f, 1f, cfg.volume,
				v -> Math.round(v * 100) + "%", value -> {
					cfg.volume = value;
					AudioEngine.get().setVolume(value);
				});

		// 完成
		addRenderableWidget(Button.builder(Component.literal("完成"), b -> onClose())
				.bounds(centerX - 60, this.height - 30, 120, 20).build());
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		graphics.centeredText(this.font, this.title, this.width / 2, 18, 0xFFFFFFFF);
		graphics.centeredText(this.font,
				Component.literal("有人点歌时如何响应 · 歌词与聊天增强").withStyle(ChatFormatting.GRAY),
				this.width / 2, 30, 0xFF9A9A9A);
	}

	@Override
	public void onClose() {
		CuClient.config.save();
		if (this.minecraft != null) {
			this.minecraft.setScreenAndShow(parent);
		}
	}

	private String positionLabel(String pos) {
		return switch (pos) {
			case CuConfig.POS_TOP -> "顶部";
			case CuConfig.POS_CENTER -> "居中";
			default -> "底部";
		};
	}

	private String newSongLabel(String mode) {
		return CuConfig.NEW_SONG_CUT.equals(mode) ? "立即切歌" : "播完再放";
	}
}
