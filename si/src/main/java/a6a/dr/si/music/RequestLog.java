package a6a.dr.si.music;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 点歌记录（内存环形缓冲），网页用来展示「播放中 / 排队中 / 已播完」。
 *
 * <p>全服播放时同一个请求会发给多个客户端，每个客户端各自回报状态。所以这里不是
 * 「最后一条回报覆盖全部」，而是按接收者分别记录，再聚合出一个整体状态：
 * 有人在播 → 播放中；没人播但还有人排队 → 排队中；全部有结果 → 播完 / 切歌 / 失败。</p>
 *
 * <p>推包时就登记接收者，玩家中途掉线由服务端补一个「已离线」终态，
 * 这样不会出现「人走了但网页一直显示播放中」。</p>
 */
public final class RequestLog {
	public static final String QUEUED = "QUEUED";
	public static final String PLAYING = "PLAYING";
	public static final String DONE = "DONE";
	public static final String FAILED = "FAILED";
	/**
	 * 旧客户端报上来的「被切掉」。新协议不再保留这个终态（状态 4 映射为 {@link #DONE}），
	 * 常量留着只为兼容还在用它的旧包，不会出现在对外的状态里。
	 */
	@Deprecated
	public static final String SKIPPED = "SKIPPED";
	/** 还在听的时候人走了，客户端不可能再回报状态，服务端自己落终态 */
	public static final String OFFLINE = "OFFLINE";

	/** 正在播放的客户端：一条记录对应一个 listener 的一条 PLAYING 回报 */
	public record PlayingClient(UUID uuid, String requestId, String title, String artist,
								String requester, long at) {
	}

	public static final class Entry {
		public String id;
		public String player;
		/** 点给谁听（全服播放时为空） */
		public String target;
		public String title;
		public String artist;
		/** 点歌时前端带的专辑封面地址；手填直链时为空 */
		public String cover = "";
		/** 实际推给客户端的音频地址（可能经过解析） */
		public String url;
		/** 解析前的地址：网易云歌曲页或玩家手填的直链 */
		public String originalUrl = "";
		/** 网易云歌曲 id，手填直链时为 0 */
		public long songId;
		public long durationMs;
		public boolean broadcast;
		public long requestedAt;
		public String state = QUEUED;
		public String message = "";
		/** 这次请求发给了谁，以及各自最近一次回报的状态（全服播放时会有多个） */
		public final Map<UUID, String> listeners = new LinkedHashMap<>();
		/** 此刻正在播的客户端数，网页用来显示「3 人播放中」 */
		public int playing;
	}

	private final int capacity;
	private final LinkedList<Entry> entries = new LinkedList<>();
	/** 只增计数：WebSocket 推送靠它判断「这次真的变了没有」，避免每秒全量序列化 */
	private volatile long version;

	public RequestLog(int capacity) {
		this.capacity = Math.max(5, capacity);
	}

	public long version() {
		return version;
	}

	public synchronized void add(Entry entry) {
		entries.addFirst(entry);
		while (entries.size() > capacity) {
			entries.removeLast();
		}
		version++;
	}

	/**
	 * 某个客户端回报状态。listener 为 null 时表示不知道是谁（兼容旧客户端）。
	 */
	public synchronized void update(String id, UUID listener, String state, String message) {
		Entry entry = find(id);
		if (entry == null) return;
		if (listener != null && state != null) {
			entry.listeners.put(listener, state);
		}
		if (message != null && !message.isBlank()) {
			entry.message = message;
		}
		recompute(entry);
		version++;
	}

	/**
	 * 登记一个接收者。
	 *
	 * <p>推送播放请求的当下就记上，服务端才知道「这条歌该由谁回报」。
	 * 客户端要是还没来得及回报就掉线，靠这条记录把它收尾，
	 * 不然网页会一直挂着「排队中 / 播放中」。</p>
	 */
	public synchronized void addListener(String id, UUID listener) {
		Entry entry = find(id);
		if (entry == null || listener == null) return;
		// 已经回报过就别覆盖：客户端可能比服务端登记还快
		entry.listeners.putIfAbsent(listener, QUEUED);
		recompute(entry);
		version++;
	}

	/**
	 * 某个客户端掉线了。它不会再回报状态，
	 * 所以把它名下还开着的条目落成终态（{@link #OFFLINE}）。
	 *
	 * <p>没有这一步的话，玩家在歌没播完时退出，网页会永远显示「播放中」。</p>
	 *
	 * @return 被收尾的条目数
	 */
	public synchronized int listenerOffline(UUID uuid) {
		if (uuid == null) return 0;
		int touched = 0;
		for (Entry entry : entries) {
			String state = entry.listeners.get(uuid);
			if (state == null) continue;
			// 已经落过终态的（播完 / 失败 / 切歌）不用动
			if (PLAYING.equals(state) || QUEUED.equals(state)) {
				entry.listeners.put(uuid, OFFLINE);
				recompute(entry);
				touched++;
			}
		}
		if (touched > 0) version++;
		return touched;
	}

	/**
	 * 服务端自己下的结论（没发出去 / 玩家离线 / 没有可播客户端）。
	 * 这种条目不会再收到客户端回报，所以直接落终态。
	 */
	public synchronized void finish(String id, String state, String message) {
		Entry entry = find(id);
		if (entry == null) return;
		entry.listeners.clear();
		entry.playing = 0;
		if (state != null) entry.state = state;
		if (message != null) entry.message = message;
		version++;
	}

	/** 由各接收者的状态聚合出整体状态 */
	private static void recompute(Entry entry) {
		if (entry.listeners.isEmpty()) return;
		int playing = 0;
		int queued = 0;
		int failed = 0;
		int done = 0;
		int offline = 0;
		for (String state : entry.listeners.values()) {
			switch (state) {
				case PLAYING -> playing++;
				case QUEUED -> queued++;
				case FAILED -> failed++;
				// 旧包的 SKIPPED 直接算播完，不再作为终态展示
				case SKIPPED -> done++;
				case OFFLINE -> offline++;
				default -> done++;
			}
		}
		entry.playing = playing;
		if (playing > 0) {
			entry.state = PLAYING;
		} else if (queued > 0) {
			entry.state = QUEUED;
		} else if (failed > 0) {
			entry.state = FAILED;
		} else if (offline > 0) {
			// 人走了，但歌没播完：单独标出来，别混进「已播完」
			entry.state = OFFLINE;
		} else {
			entry.state = DONE;
		}
	}

	public synchronized List<Entry> recent(int limit) {
		List<Entry> result = new ArrayList<>();
		for (Entry entry : entries) {
			if (result.size() >= limit) break;
			result.add(entry);
		}
		return result;
	}

	/** 所有正在播放的客户端（全服点歌会有多个），扫描 listeners 里的 PLAYING 回报 */
	public synchronized List<PlayingClient> playingClients() {
		List<PlayingClient> result = new ArrayList<>();
		for (Entry entry : entries) {
			for (Map.Entry<UUID, String> listener : entry.listeners.entrySet()) {
				if (!PLAYING.equals(listener.getValue())) continue;
				result.add(new PlayingClient(listener.getKey(), entry.id, entry.title, entry.artist,
						entry.player, entry.requestedAt));
			}
		}
		return result;
	}

	public synchronized List<Entry> recentFor(String player, int limit) {
		List<Entry> result = new ArrayList<>();
		for (Entry entry : entries) {
			if (result.size() >= limit) break;
			if (entry.player.equalsIgnoreCase(player)) result.add(entry);
		}
		return result;
	}

	public synchronized Entry find(String id) {
		for (Entry entry : entries) {
			if (entry.id.equals(id)) return entry;
		}
		return null;
	}
}
