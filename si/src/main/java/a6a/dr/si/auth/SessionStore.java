package a6a.dr.si.auth;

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
 * 网页登录会话（内存态）。服务端重启后玩家需要重新登录网页。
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

	private final Map<String, Session> tokens = new ConcurrentHashMap<>();
	private final long ttlMs;

	public SessionStore(int hours) {
		this.ttlMs = Math.max(1, hours) * 3_600_000L;
	}

	public String create(String name, UUID uuid, String ip) {
		byte[] raw = new byte[24];
		RANDOM.nextBytes(raw);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
		long now = System.currentTimeMillis();
		tokens.put(token, new Session(name, uuid, now + ttlMs, ip, now));
		cleanup();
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
		if (token != null) tokens.remove(token);
	}

	public void removeByName(String name) {
		tokens.entrySet().removeIf(e -> e.getValue().name.equalsIgnoreCase(name));
	}

	public void clear() {
		tokens.clear();
	}

	private void cleanup() {
		if (tokens.size() < 64) return;
		tokens.entrySet().removeIf(e -> e.getValue().expired());
	}
}
