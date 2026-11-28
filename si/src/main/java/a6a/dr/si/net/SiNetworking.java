package a6a.dr.si.net;

import a6a.dr.Si;
import a6a.dr.si.SiCore;
import a6a.dr.si.music.RequestLog;
import a6a.dr.si.auth.SessionStore;
import a6a.dr.si.player.OnlineRegistry;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

public final class SiNetworking {
	private SiNetworking() {
	}

	public static void register() {
		PayloadTypeRegistry.clientboundPlay().register(Packets.Play.TYPE, Packets.Play.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Packets.Stop.TYPE, Packets.Stop.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Packets.Volume.TYPE, Packets.Volume.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Packets.WebPlayers.TYPE, Packets.WebPlayers.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Packets.OpenUrl.TYPE, Packets.OpenUrl.CODEC);

		PayloadTypeRegistry.serverboundPlay().register(Packets.Status.TYPE, Packets.Status.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(Packets.RequestWebPlayers.TYPE, Packets.RequestWebPlayers.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(Packets.Status.TYPE,
				(payload, context) -> handleStatus(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(Packets.RequestWebPlayers.TYPE,
				(payload, context) -> handleRequestWebPlayers(context.player()));
	}

	/** 网页在线玩家名单：客户端和网页同时在线时按客户端在线算，不重复显示 */
	private static void handleRequestWebPlayers(ServerPlayer player) {
		if (player == null) return;
		List<String> names = new ArrayList<>();
		for (SessionStore.WebPlayer web : SiCore.sessions().webPlayers()) {
			if (OnlineRegistry.byName(web.name()) != null) continue;
			names.add(web.name());
		}
		sendWebPlayers(player, names);
	}

	private static void handleStatus(ServerPlayer player, Packets.Status payload) {
		String state = switch (payload.state()) {
			case 1 -> RequestLog.PLAYING;
			case 2 -> RequestLog.DONE;
			case 3 -> RequestLog.FAILED;
			// 旧客户端的「被切掉」现在按播完处理，服务端不再保留 SKIPPED 终态
			case 4 -> RequestLog.DONE;
			default -> RequestLog.QUEUED;
		};
		// 带上是谁报的：全服播放时同一个请求会有多个客户端各自回报
		SiCore.requests().update(payload.requestId(), player == null ? null : player.getUUID(), state, payload.message());
		if (RequestLog.FAILED.equals(state)) {
			Si.LOGGER.info("点歌 {} 播放失败：{}", payload.requestId(), payload.message());
		}
	}

	// ------------------------------------------------------------ 发包工具

	public static boolean canPlay(ServerPlayer player) {
		return ServerPlayNetworking.canSend(player, Packets.Play.TYPE);
	}

	public static void sendPlay(ServerPlayer player, String requestId, String url, String title,
								String artist, String requester, float volume, boolean broadcast,
								String originalUrl, String songId, long durationMs) {
		if (!canPlay(player)) return;
		ServerPlayNetworking.send(player, new Packets.Play(requestId, url, title, artist, requester,
				volume, broadcast, originalUrl, songId, durationMs));
	}

	public static void sendStop(ServerPlayer player, String reason) {
		if (!ServerPlayNetworking.canSend(player, Packets.Stop.TYPE)) return;
		ServerPlayNetworking.send(player, new Packets.Stop(reason));
	}

	public static void sendVolume(ServerPlayer player, float volume) {
		if (!ServerPlayNetworking.canSend(player, Packets.Volume.TYPE)) return;
		ServerPlayNetworking.send(player, new Packets.Volume(volume));
	}

	public static boolean canOpenUrl(ServerPlayer player) {
		return player != null && ServerPlayNetworking.canSend(player, Packets.OpenUrl.TYPE);
	}

	public static void sendWebPlayers(ServerPlayer player, List<String> names) {
		if (player == null || !ServerPlayNetworking.canSend(player, Packets.WebPlayers.TYPE)) return;
		ServerPlayNetworking.send(player, new Packets.WebPlayers(names));
	}

	public static void sendOpenUrl(ServerPlayer player, String url) {
		if (player == null || !ServerPlayNetworking.canSend(player, Packets.OpenUrl.TYPE)) return;
		ServerPlayNetworking.send(player, new Packets.OpenUrl(url));
	}

	// ------------------------------------------------------------ 文本工具

	public static MutableComponent prefix() {
		return Component.literal("[点歌台] ").withStyle(ChatFormatting.DARK_AQUA);
	}

	public static MutableComponent link(String url) {
		return Component.literal(url).withStyle(style -> style
				.withColor(ChatFormatting.AQUA)
				.withUnderlined(true)
				.withClickEvent(new ClickEvent.OpenUrl(URI.create(url))));
	}
}
