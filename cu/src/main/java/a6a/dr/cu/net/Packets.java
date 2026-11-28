package a6a.dr.cu.net;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 与 Si 端一致的自定义数据包定义（同一套 channel id）。
 */
public final class Packets {
	private Packets() {
	}

	private static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath("si", path);
	}

	private static String safe(String value, int max) {
		if (value == null) return "";
		return value.length() > max ? value.substring(0, max) : value;
	}

	public static void register() {
		PayloadTypeRegistry.clientboundPlay().register(Play.TYPE, Play.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Stop.TYPE, Stop.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Volume.TYPE, Volume.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(WebPlayers.TYPE, WebPlayers.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(OpenUrl.TYPE, OpenUrl.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(Status.TYPE, Status.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(RequestWebPlayers.TYPE, RequestWebPlayers.CODEC);
	}

	// ------------------------------------------------------------------ S2C

	public record Play(String requestId, String url, String title, String artist,
					   String requester, float volume, boolean broadcast,
					   String originalUrl, String songId, long durationMs) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<Play> TYPE = new CustomPacketPayload.Type<>(id("play"));
		public static final StreamCodec<FriendlyByteBuf, Play> CODEC = StreamCodec.of(
				(buf, value) -> {
					buf.writeUtf(safe(value.requestId, 48));
					buf.writeUtf(safe(value.url, 1024));
					buf.writeUtf(safe(value.title, 256));
					buf.writeUtf(safe(value.artist, 256));
					buf.writeUtf(safe(value.requester, 64));
					buf.writeFloat(value.volume);
					buf.writeBoolean(value.broadcast);
					buf.writeUtf(safe(value.originalUrl, 1024));
					buf.writeUtf(safe(value.songId, 64));
					buf.writeLong(value.durationMs);
				},
				buf -> new Play(buf.readUtf(48), buf.readUtf(1024), buf.readUtf(256), buf.readUtf(256),
						buf.readUtf(64), buf.readFloat(), buf.readBoolean(),
						buf.readUtf(1024), buf.readUtf(64), buf.readLong())
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public record Stop(String reason) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<Stop> TYPE = new CustomPacketPayload.Type<>(id("stop"));
		public static final StreamCodec<FriendlyByteBuf, Stop> CODEC = StreamCodec.of(
				(buf, value) -> buf.writeUtf(safe(value.reason, 256)),
				buf -> new Stop(buf.readUtf(256))
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public record Volume(float value) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<Volume> TYPE = new CustomPacketPayload.Type<>(id("volume"));
		public static final StreamCodec<FriendlyByteBuf, Volume> CODEC = StreamCodec.of(
				(buf, value) -> buf.writeFloat(value.value),
				buf -> new Volume(buf.readFloat())
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** 网页在线玩家名单（仅网页在线、MC 不在线的也算在内；与 MC 名单的去重由客户端做） */
	public record WebPlayers(List<String> names) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<WebPlayers> TYPE =
				new CustomPacketPayload.Type<>(id("web_players"));
		public static final StreamCodec<FriendlyByteBuf, WebPlayers> CODEC = StreamCodec.of(
				(buf, value) -> {
					List<String> names = value.names() == null ? List.of() : value.names();
					buf.writeVarInt(names.size());
					for (String name : names) buf.writeUtf(safe(name, 48));
				},
				buf -> {
					int count = Math.max(0, Math.min(buf.readVarInt(), 1024));
					List<String> names = new ArrayList<>(count);
					for (int i = 0; i < count; i++) names.add(buf.readUtf(48));
					return new WebPlayers(names);
				}
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** 服务端让客户端帮忙打开点歌台网页 */
	public record OpenUrl(String url) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<OpenUrl> TYPE =
				new CustomPacketPayload.Type<>(id("open_url"));
		public static final StreamCodec<FriendlyByteBuf, OpenUrl> CODEC = StreamCodec.of(
				(buf, value) -> buf.writeUtf(safe(value.url, 1024)),
				buf -> new OpenUrl(buf.readUtf(1024))
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	// ------------------------------------------------------------------ C2S

	/** 请求服务端下发当前网页在线玩家名单 */
	public record RequestWebPlayers() implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<RequestWebPlayers> TYPE =
				new CustomPacketPayload.Type<>(id("req_web_players"));
		public static final StreamCodec<FriendlyByteBuf, RequestWebPlayers> CODEC = StreamCodec.of(
				(buf, value) -> {
				},
				buf -> new RequestWebPlayers()
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public record Status(String requestId, int state, String message) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<Status> TYPE = new CustomPacketPayload.Type<>(id("status"));
		public static final StreamCodec<FriendlyByteBuf, Status> CODEC = StreamCodec.of(
				(buf, value) -> {
					buf.writeUtf(safe(value.requestId, 48));
					buf.writeByte(value.state);
					buf.writeUtf(safe(value.message, 256));
				},
				buf -> new Status(buf.readUtf(48), buf.readUnsignedByte(), buf.readUtf(256))
		);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}
}
