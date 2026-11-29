package a6a.dr.client;

import a6a.dr.cu.CuConfig;
import a6a.dr.cu.audio.AudioEngine;
import a6a.dr.cu.hud.LyricHud;
import a6a.dr.cu.input.CuKeys;
import a6a.dr.cu.lyric.LyricService;
import a6a.dr.cu.mention.MentionHighlight;
import a6a.dr.cu.mention.MentionState;
import a6a.dr.cu.mention.WebOnlineRegistry;
import a6a.dr.cu.net.Packets;
import a6a.dr.cu.play.PlayApproval;
import a6a.dr.cu.sound.CuSounds;
import a6a.dr.cu.timeline.PlayHistory;
import a6a.dr.cu.timeline.TimelineScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

import java.net.URI;

public class CuClient implements ClientModInitializer {
	public static CuConfig config;

	@Override
	public void onInitializeClient() {
		CuSounds.register();
		config = CuConfig.load();

		/* 被 @ 时响一声。走 Fabric 的消息事件而不是注入 addMessage：
		   玩家聊天（CHAT）和系统消息（GAME，网页转发走这条）都能覆盖，
		   而且回调就在客户端线程上，可以直接调声音。 */
		ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, at) ->
				MentionHighlight.onChatMessage(message));
		ClientReceiveMessageEvents.GAME.register((message, overlay) ->
				MentionHighlight.onChatMessage(message));
		PlayHistory.load();
		AudioEngine.get().init(config);

		// 歌曲时间轴快捷键（默认 =，可在「选项 → 控制」里改）
		CuKeys.init();

		// 歌词 HUD（当前行 + 翻译，可配）
		HudElementRegistry.addLast(LyricHud.ID, new LyricHud());

		// 收到播放请求
		ClientPlayNetworking.registerGlobalReceiver(Packets.Play.TYPE, (payload, context) -> {
			String mode = config.receiveMode;
			if (CuConfig.RECEIVE_OFF.equals(mode) || !config.allowsRequester(payload.requester())) {
				// 不接收 / 名单不匹配：直接告诉服务端「已播完」，本地不播
				reportDone(payload);
				return;
			}
			if (CuConfig.RECEIVE_MANUAL.equals(mode)) {
				// 手动同意：弹确认框（播放 / 切歌 / 拒绝）
				context.client().execute(() -> PlayApproval.offer(payload, context.client().gui.screen()));
				return;
			}
			// 自动接收（含白名单 / 黑名单中放行的请求）
			if (CuConfig.NEW_SONG_CUT.equals(config.onNewSong)) {
				AudioEngine.get().replaceWith(payload);
			} else {
				AudioEngine.get().enqueue(payload);
			}
			if (config.chatMessages) {
				context.client().execute(() -> chatPlayNotice(payload));
			}
		});

		// 停止播放
		ClientPlayNetworking.registerGlobalReceiver(Packets.Stop.TYPE, (payload, context) -> {
			AudioEngine.get().stopAll(payload.reason());
			context.client().execute(() -> chat(Component.literal("[点歌台] ").withStyle(ChatFormatting.DARK_AQUA)
					.append(Component.literal(payload.reason()).withStyle(ChatFormatting.GRAY)), true));
		});

		// 音量
		ClientPlayNetworking.registerGlobalReceiver(Packets.Volume.TYPE, (payload, context) -> {
			AudioEngine.get().setVolume(payload.value());
			config.volume = payload.value();
			config.save();
			context.client().execute(() -> chat(Component.literal("[点歌台] ").withStyle(ChatFormatting.DARK_AQUA)
					.append(Component.literal("音量 " + Math.round(payload.value() * 100) + "%")
							.withStyle(ChatFormatting.GRAY)), true));
		});

		// /si url：服务端让客户端直接用浏览器打开点歌台
		ClientPlayNetworking.registerGlobalReceiver(Packets.OpenUrl.TYPE, (payload, context) ->
				context.client().execute(() -> openUrl(payload.url())));

		// 网页在线玩家名单：进服拉一次，之后每 30 秒刷新一次（只给 @ 补全 / TAB 列表用）
		ClientPlayNetworking.registerGlobalReceiver(Packets.WebPlayers.TYPE, (payload, context) ->
				WebOnlineRegistry.update(payload.names()));
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> requestWebPlayers());

		// 主线程只处理队列里的轻量任务（发状态、压背景音乐），顺便响应时间轴快捷键
		final boolean[] keyMigrationDone = {false};
		final int[] webPlayersTick = {0};
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			AudioEngine.get().tick();
			if (client.getConnection() != null && ++webPlayersTick[0] >= 600) {
				webPlayersTick[0] = 0;
				requestWebPlayers();
			}
			// 旧版本把默认 M 存进了 options.txt；只迁移一次，之后玩家自己改的键不再被动
			if (!keyMigrationDone[0] && !config.timelineKeyMigrated) {
				keyMigrationDone[0] = CuKeys.migrateLegacyBinding(client);
				if (keyMigrationDone[0]) {
					config.timelineKeyMigrated = true;
					config.save();
				}
			}
			if (CuKeys.pollToggle(client)) {
				TimelineScreen.toggle(client);
			}
		});

		// 断线时停止播放并清理临时状态
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			AudioEngine.get().stopAll("已断开连接");
			PlayApproval.clear();
			MentionState.clear();
			WebOnlineRegistry.clear();
			LyricService.get().reset();
		});
	}

	private static void openUrl(String url) {
		if (url == null || url.isBlank()) return;
		try {
			Util.getPlatform().openUri(URI.create(url));
		} catch (Exception e) {
			chat(Component.literal("[点歌台] 无法自动打开浏览器，请手动复制：")
					.withStyle(ChatFormatting.DARK_AQUA)
					.append(Component.literal(url).withStyle(ChatFormatting.GRAY)), false);
		}
	}

	private static void requestWebPlayers() {
		try {
			if (ClientPlayNetworking.canSend(Packets.RequestWebPlayers.TYPE)) {
				ClientPlayNetworking.send(new Packets.RequestWebPlayers());
			}
		} catch (Exception ignored) {
		}
	}

	/** 拒绝 / 不接收的歌按「已播完」回报，避免服务端一直挂在排队中 */
	public static void reportDone(Packets.Play payload) {
		Minecraft client = Minecraft.getInstance();
		client.execute(() -> {
			try {
				if (ClientPlayNetworking.canSend(Packets.Status.TYPE)) {
					ClientPlayNetworking.send(new Packets.Status(
							payload.requestId(), AudioEngine.STATE_DONE, ""));
				}
			} catch (Exception ignored) {
			}
		});
	}

	private static void chatPlayNotice(Packets.Play payload) {
		var message = Component.literal("[点歌台] ").withStyle(ChatFormatting.DARK_AQUA)
				.append(Component.literal(payload.title()).withStyle(ChatFormatting.WHITE))
				.append(Component.literal(" — " + payload.artist()).withStyle(ChatFormatting.GRAY))
				.append(Component.literal("  点歌人 " + payload.requester())
						.withStyle(ChatFormatting.DARK_GRAY));
		if (payload.broadcast()) {
			message.append(Component.literal(" [全服]").withStyle(ChatFormatting.GOLD));
		}
		chat(message, false);
	}

	private static void chat(Component component, boolean overlay) {
		try {
			Minecraft.getInstance().gui.chatListener().handleSystemMessage(component, overlay);
		} catch (Exception ignored) {
		}
	}
}
