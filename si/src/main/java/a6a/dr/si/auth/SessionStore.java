package a6a.dr.si.auth;

import a6a.dr.Si;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网页登录会话。
 *
 * <p>令牌落盘到 {@code config/si/sessions.json}：服务端重启（改配置、更新模组、重开服）
 * 不会把所有人踢下线，只要没超过 {@code sessionHours} 就还是登录状态。
 * 文件里只有随机令牌和对应玩家名/uuid/过期时间，和 accounts.json 同一层信任边界。</p>
 */
public final class SessionStore {
	public record Session(String name, UUID uuid, long expiresAt, String ip, long lastSeen) {
		public boolean expired() {
			return System.currentTimeMillis() > expiresAt;
		}
	}

	/** 网页在线玩家：按玩家名去重，uuid 可能为空（老会话没有存 uuid） */
	public record WebPlayer(String name, String uuid, long lastSeen) {
	}

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Gson GSON = new Gson();

	private final Map<String, Session> tokens = new ConcurrentHashMap<>();
	private final long ttlMs;
	/** 落盘位置；null 表示纯内存（测试或不需要持久化时） */
	private final Path storeFile;

	public SessionStore(int hours) {
		this(hours, null);
	}

	public SessionStore(int hours, Path storeFile) {
		this.ttlMs = Math.max(1, hours) * 3_600_000L;
		this.storeFile = storeFile;
		load();
	}

	public String create(String name, UUID uuid, String ip) {
		byte[] raw = new byte[24];
		RANDOM.nextBytes(raw);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
		long now = System.currentTimeMillis();
		tokens.put(token, new Session(name, uuid, now + ttlMs, ip, now));
		cleanup();
		save();
		return token;
	}

	/** 取会话并刷新 lastSeen；过期的会话顺手删掉 */
	public Session get(String token) {
		if (token == null || token.isEmpty()) return null;
		Session[] found = new Session[1];
		tokens.computeIfPresent(token, (key, session) -> {
			if (session.expired()) return null;
			long now = System.currentTimeMillis();
			found[0] = new Session(session.name(), session.uuid(), session.expiresAt, session.ip(), now);
			return found[0];
		});
		return found[0];
	}

	/**
	 * 当前网页在线的玩家。只算没过期的会话；同一个人开多个标签页只留最近用过的一条。
	 */
	public List<WebPlayer> webPlayers() {
		List<WebPlayer> result = new ArrayList<>();
		Map<String, WebPlayer> unique = new LinkedHashMap<>();
		for (Session session : tokens.values()) {
			if (session.expired() || session.name() == null || session.name().isBlank()) continue;
			String key = session.name().toLowerCase(Locale.ROOT);
			WebPlayer player = new WebPlayer(session.name(),
					session.uuid() == null ? "" : session.uuid().toString(), session.lastSeen());
			unique.merge(key, player, (a, b) -> a.lastSeen() >= b.lastSeen() ? a : b);
		}
		result.addAll(unique.values());
		return result;
	}

	public void remove(String token) {
		if (token != null && tokens.remove(token) != null) save();
	}

	public void removeByName(String name) {
		if (tokens.entrySet().removeIf(e -> e.getValue().name.equalsIgnoreCase(name))) save();
	}

	public void clear() {
		tokens.clear();
		save();
	}

	private void cleanup() {
		if (tokens.size() < 64) return;
		tokens.entrySet().removeIf(e -> e.getValue().expired());
	}

	// ------------------------------------------------------------ 落盘

	private void load() {
		if (storeFile == null || !Files.isRegularFile(storeFile)) return;
		try {
			JsonObject root = JsonParser.parseString(Files.readString(storeFile, StandardCharsets.UTF_8)).getAsJsonObject();
			JsonArray array = root.has("sessions") && root.get("sessions").isJsonArray()
					? root.getAsJsonArray("sessions") : new JsonArray();
			long now = System.currentTimeMillis();
			int kept = 0;
			for (JsonElement element : array) {
				if (!element.isJsonObject()) continue;
				JsonObject o = element.getAsJsonObject();
				String token = text(o, "token", "");
				String name = text(o, "name", "");
				long expiresAt = o.has("expiresAt") ? o.get("expiresAt").getAsLong() : 0L;
				if (token.isEmpty() || name.isEmpty() || expiresAt <= now) continue;
				UUID uuid = null;
				try {
					String raw = text(o, "uuid", "");
					if (!raw.isEmpty()) uuid = UUID.fromString(raw);
				} catch (Exception ignored) {
				}
				tokens.put(token, new Session(name, uuid, expiresAt, text(o, "ip", ""),
						o.has("lastSeen") ? o.get("lastSeen").getAsLong() : now));
				kept++;
			}
			if (kept > 0) Si.LOGGER.info("已恢复 {} 个网页登录会话（重启不用重新登录）", kept);
		} catch (Exception e) {
			Si.LOGGER.warn("读取网页会话失败，按未登录处理：{}", e.toString());
		}
	}

	private void save() {
		if (storeFile == null) return;
		JsonArray array = new JsonArray();
		for (Map.Entry<String, Session> entry : tokens.entrySet()) {
			Session session = entry.getValue();
			if (session.expired()) continue;
			JsonObject o = new JsonObject();
			o.addProperty("token", entry.getKey());
			o.addProperty("name", session.name());
			o.addProperty("uuid", session.uuid() == null ? "" : session.uuid().toString());
			o.addProperty("expiresAt", session.expiresAt());
			o.addProperty("ip", session.ip() == null ? "" : session.ip());
			o.addProperty("lastSeen", session.lastSeen());
			array.add(o);
		}
		JsonObject root = new JsonObject();
		root.add("sessions", array);
		try {
			Files.createDirectories(storeFile.getParent());
			Path tmp = storeFile.resolveSibling(storeFile.getFileName() + ".tmp");
			Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
			Files.move(tmp, storeFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			Si.LOGGER.warn("保存网页会话失败：{}", e.toString());
		}
	}

	private static String text(JsonObject o, String key, String fallback) {
		return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : fallback;
	}
}
