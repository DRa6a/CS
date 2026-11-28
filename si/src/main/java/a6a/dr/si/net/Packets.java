package a6a.dr.si.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Si ⇄ Cu 之间的私有协议。命名空间统一为 si。
 *
 * <p>S2C：play（播放） / stop（停止） / volume（音量） / web_players（网页在线玩家） /
 * open_url（让客户端打开浏览器）<br>
 * C2S：status（播放状态回报） / req_web_players（请求网页在线玩家）</p>
 *
 * <p>字段顺序和编解码必须与 Cu 端 {@code a6a.dr.cu.net.Packets} 逐字一致。</p>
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

	// ------------------------------------------------------------------ S2C

	/** 播放一首歌。末尾三个字段是历史/复制原链接用的元数据，Cu 按同样顺序读。 */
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

	/** 停止播放 */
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

	/** 调整客户端音量 0~1 */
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

	/** 网页在线玩家名（已经排除掉 MC 里在线的玩家） */
	public record WebPlayers(List<String> names) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<WebPlayers> TYPE = new CustomPacketPayload.Type<>(id("web_players"));
		public static final StreamCodec<FriendlyByteBuf, WebPlayers> CODEC = StreamCodec.of(
				(buf, value) -> {
					List<String> names = value.names() == null ? List.of() : value.names();
					int count = Math.min(names.size(), 1024);
					buf.writeVarInt(count);
					for (int i = 0; i < count; i++) buf.writeUtf(safe(names.get(i), 48));
				},
				buf -> {
					int count = Math.min(Math.max(buf.readVarInt(), 0), 1024);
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

	/** 让客户端用浏览器打开点歌台地址 */
	public record OpenUrl(String url) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<OpenUrl> TYPE = new CustomPacketPayload.Type<>(id("open_url"));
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

	/** 客户端请求当前网页在线玩家（TAB 列表用） */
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

	/** 客户端回报播放状态：0=排队 1=播放中 2=播放完 3=失败，4=旧版「被切掉」（按播完处理） */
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
