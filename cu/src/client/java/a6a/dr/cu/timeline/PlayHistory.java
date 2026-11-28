package a6a.dr.cu.timeline;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本地播放历史：{@code config/cu/history.json}，最多保留 100 条，不上传服务端。
 */
public final class PlayHistory {
	public static final int MAX_ENTRIES = 100;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final List<Entry> ENTRIES = new ArrayList<>();
	private static final AtomicLong REVISION = new AtomicLong();
	/** 历史写盘合并到后台线程：切歌路径上不碰磁盘，避免主线程/音频线程卡一下 */
	private static final ScheduledExecutorService WRITER = Executors.newSingleThreadScheduledExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Cu-History-Save");
		thread.setDaemon(true);
		return thread;
	});
	private static volatile boolean dirty;

	public record Entry(String requestId, String title, String artist, String requester,
						String originalUrl, String songId, long playedAt, String status) {
	}

	private PlayHistory() {
	}

	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("cu").resolve("history.json");
	}

	public static long revision() {
		return REVISION.get();
	}

	public static synchronized void load() {
		ENTRIES.clear();
		Path path = file();
		if (!Files.exists(path)) return;
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			Entry[] loaded = GSON.fromJson(reader, Entry[].class);
			if (loaded != null) {
				for (Entry entry : loaded) {
					if (entry != null) ENTRIES.add(entry);
					if (ENTRIES.size() >= MAX_ENTRIES) break;
				}
			}
		} catch (Exception ignored) {
		}
		REVISION.incrementAndGet();
	}

	public static synchronized void add(Entry entry) {
		if (entry == null) return;
		ENTRIES.removeIf(old -> old.requestId() != null && old.requestId().equals(entry.requestId()));
		ENTRIES.add(0, entry);
		if (ENTRIES.size() > MAX_ENTRIES) {
			ENTRIES.subList(MAX_ENTRIES, ENTRIES.size()).clear();
		}
		scheduleSave();
		REVISION.incrementAndGet();
	}

	public static synchronized void markDone(String requestId) {
		for (int i = 0; i < ENTRIES.size(); i++) {
			Entry old = ENTRIES.get(i);
			if (old.requestId() != null && old.requestId().equals(requestId)
					&& !"done".equals(old.status())) {
				ENTRIES.set(i, new Entry(old.requestId(), old.title(), old.artist(), old.requester(),
						old.originalUrl(), old.songId(), old.playedAt(), "done"));
				scheduleSave();
				REVISION.incrementAndGet();
				return;
			}
		}
	}

	public static synchronized void remove(String requestId) {
		if (ENTRIES.removeIf(entry -> entry.requestId() != null && entry.requestId().equals(requestId))) {
			scheduleSave();
			REVISION.incrementAndGet();
		}
	}

	public static synchronized List<Entry> snapshot() {
		return new ArrayList<>(ENTRIES);
	}

	/** 合并 1 秒内的多次变更，只写一次盘 */
	private static void scheduleSave() {
		if (dirty) return;
		dirty = true;
		WRITER.schedule(PlayHistory::saveNow, 1, TimeUnit.SECONDS);
	}

	private static synchronized void saveNow() {
		if (!dirty) return;
		dirty = false;
		try {
			Path path = file();
			Files.createDirectories(path.getParent());
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(ENTRIES, writer);
			}
		} catch (Exception ignored) {
		}
	}
}
