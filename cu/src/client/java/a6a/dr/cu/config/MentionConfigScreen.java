package a6a.dr.cu.config;

import a6a.dr.client.CuClient;
import a6a.dr.cu.CuConfig;
import a6a.dr.cu.sound.CuSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;

/**
 * 聊天 @ 增强设置：被 @ 时的高亮 / 闪烁 / 时长 / 颜色 / 提示音，以及聊天行里的 @ 头像。
 */
public final class MentionConfigScreen extends Screen {
	private static final int ROW = 24;
	private static final int COL_W = 156;

	private final Screen parent;
	/** 提示音 id 输入框（关闭时写回配置） */
	private EditBox soundField;

	public MentionConfigScreen(Screen parent) {
		super(Component.literal("点歌台 · 聊天 @ 增强"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		CuConfig cfg = CuClient.config;
		int centerX = this.width / 2;
		int leftX = centerX - COL_W - 6;
		int rightX = centerX + 6;
		int y = 44;

		// 左列：高亮
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "被 @ 高亮", cfg.mentionHighlight, "开", "关",
				value -> cfg.mentionHighlight = value);
		y += ROW;
		ConfigRows.toggle(this::addRenderableWidget, leftX, y, COL_W, "高亮闪烁", cfg.mentionBlink, "开", "关",
				value -> cfg.mentionBlink = value);
		y += ROW;
		ConfigRows.slider(this::addRenderableWidget, leftX, y, COL_W, "高亮时长", 1f, 30f,
				cfg.mentionHighlightSeconds, v -> Math.round(v) + " 秒",
				value -> cfg.mentionHighlightSeconds = value);
		y += ROW;
		ConfigRows.cycle(this::addRenderableWidget, leftX, y, COL_W, "高亮颜色",
				CuConfig.MENTION_COLORS.toArray(new String[0]),
				cfg.mentionHighlightColor, this::colorLabel, value -> cfg.mentionHighlightColor = value);

		// 右列：提示音 / 头像
		y = 44;
		ConfigRows.toggle(this::addRenderableWidget, rightX, y, COL_W, "提示音", cfg.mentionSound, "开", "关",
				value -> cfg.mentionSound = value);
		y += ROW;
		ConfigRows.slider(this::addRenderableWidget, rightX, y, COL_W, "提示音音量", 0f, 1f,
				cfg.mentionSoundVolume, v -> Math.round(v * 100) + "%",
				value -> cfg.mentionSoundVolume = value);
		y += ROW;
		ConfigRows.cycle(this::addRenderableWidget, rightX, y, COL_W, "@ 头像",
				CuConfig.AVATAR_MODES.toArray(new String[0]),
				cfg.mentionAvatar, this::avatarLabel, value -> cfg.mentionAvatar = value);
		y += ROW;

		// 提示音 id：默认 cu:mention，资源包换掉 assets/cu/sounds.json 就能改
		this.soundField = new EditBox(this.font, rightX, y, COL_W - 44, 20, Component.literal("提示音 id"));
		this.soundField.setMaxLength(64);
		this.soundField.setValue(cfg.mentionSoundId);
		this.soundField.setHint(Component.literal("cu:mention").withStyle(ChatFormatting.DARK_GRAY));
		addRenderableWidget(this.soundField);
		addRenderableWidget(Button.builder(Component.literal("试听"), b -> previewSound())
				.bounds(rightX + COL_W - 40, y, 40, 20).build());

		addRenderableWidget(Button.builder(Component.literal("完成"), b -> onClose())
				.bounds(centerX - 60, this.height - 30, 120, 20).build());
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		graphics.centeredText(this.font, this.title, this.width / 2, 18, 0xFFFFFFFF);
		graphics.centeredText(this.font,
				Component.literal("有人在聊天栏 @ 你时怎么提示").withStyle(ChatFormatting.GRAY),
				this.width / 2, 30, 0xFF9A9A9A);
	}

	@Override
	public void onClose() {
		if (this.soundField != null) {
			String value = this.soundField.getValue().trim();
			CuClient.config.mentionSoundId = value.isEmpty() ? CuSounds.DEFAULT_MENTION_ID : value;
		}
		CuClient.config.save();
		if (this.minecraft != null) {
			this.minecraft.setScreenAndShow(parent);
		}
	}

	private void previewSound() {
		try {
			String id = this.soundField == null ? CuSounds.DEFAULT_MENTION_ID : this.soundField.getValue().trim();
			this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(
					CuSounds.resolve(id), CuClient.config.mentionSoundVolume));
		} catch (Exception ignored) {
		}
	}

	private String colorLabel(String key) {
		return switch (key) {
			case "yellow" -> "黄色";
			case "aqua" -> "青色";
			case "green" -> "绿色";
			case "red" -> "红色";
			case "pink" -> "粉色";
			default -> "金色";
		};
	}

	private String avatarLabel(String mode) {
		return switch (mode) {
			case CuConfig.AVATAR_ALWAYS -> "总是显示";
			case CuConfig.AVATAR_OFF -> "关闭";
			default -> "跟随聊天头像模组";
		};
	}
}
