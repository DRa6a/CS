package a6a.dr.cu.audio;

import a6a.dr.Cu;
import a6a.dr.cu.CuConfig;
import a6a.dr.cu.net.Packets;
import a6a.dr.cu.timeline.PlayHistory;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * 播放引擎。
 *
 * <p>线程划分（渲染线程不做任何重活）：</p>
 * <ul>
 *   <li><b>Cu-Audio</b>：解码 + 写入声卡，逐首播放</li>
 *   <li><b>Cu-Download</b>：低优先级，提前把下一首下载到缓存，避免切歌卡顿</li>
 *   <li><b>客户端主线程</b>：只从队列里取出「发状态包 / 压背景音乐」这类轻量任务执行</li>
 * </ul>
 */
public final class AudioEngine {
	public static final int STATE_QUEUED = 0;
	public static final int STATE_PLAYING = 1;
	public static final int STATE_DONE = 2;
	public static final int STATE_FAILED = 3;
	/** 已废弃：服务端现在把 4 也映射为「已播完」，客户端统一报 2 */
	@Deprecated
	public static final int STATE_SKIPPED = 4;

	private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
			+ "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
	private static final long MAX_BYTES = 96L * 1024 * 1024;
	private static final char[] HEX = "0123456789abcdef".toCharArray();
	/** 缓存清理最短间隔：每下一首就扫一遍目录太浪费 */
	private static final long TRIM_INTERVAL_MS = 30_000L;
	/** 淡入淡出按实际写进声卡的采样数计算，墙钟淡入会被设备缓冲吃掉，听感像突然出声 */
	private static final float FADE_IN_MS = 220f;
	private static final float FADE_OUT_MS = 260f;
	private static final float SOFT_KNEE = 0.85f;

	private static final AudioEngine INSTANCE = new AudioEngine();

	private final LinkedBlockingDeque<Job> queue = new LinkedBlockingDeque<>();
	private final Map<String, CompletableFuture<Path>> prefetched = new ConcurrentHashMap<>();
	private final ConcurrentLinkedQueue<Runnable> mainThreadTasks = new ConcurrentLinkedQueue<>();
	private final AtomicReference<Job> current = new AtomicReference<>();
	/** 队列结构变更的锁：重排 / 移除时别和播放线程抢 deque */
	private final Object queueLock = new Object();
	/** 暂停状态的等待锁，只由播放线程等待、主线程唤醒 */
	private final Object pauseLock = new Object();
	/**
	 * 队列 / 当前曲目的版本号。时间轴界面每 tick 比对一次，变了才重建列表，
	 * 这样切歌、新歌入队、拖拽、移除都能自动反映到界面上。
	 */
	private final AtomicLong revision = new AtomicLong();
	private volatile boolean paused;
	private volatile long pausedAt;

	private ExecutorService downloader;
	private Thread worker;
	private volatile float volume = 0.8f;
	private volatile CuConfig config;
	private volatile long lastTrimAt;
	/** 只在渲染线程读写 */
	private int quietTicks;
	/** 复用的输出线路：每首歌都开关一次音频设备要几十毫秒，也容易让游戏音频抖一下 */
	private volatile SourceDataLine sharedLine;
	private volatile AudioFormat sharedFormat;

	private AudioEngine() {
	}

	public static AudioEngine get() {
		return INSTANCE;
	}

	public void init(CuConfig config) {
		this.config = config;
		this.volume = config.volume;
		if (downloader == null) {
			downloader = Executors.newSingleThreadExecutor(runnable -> {
				Thread thread = new Thread(runnable, "Cu-Download");
				thread.setDaemon(true);
				thread.setPriority(Thread.MIN_PRIORITY);
				return thread;
			});
		}
		if (worker == null) {
			worker = new Thread(this::loop, "Cu-Audio");
			worker.setDaemon(true);
			worker.start();
		}
	}

	/** 客户端 tick 调用：只做轻量主线程任务 */
	public void tick() {
		Runnable task;
		while ((task = mainThreadTasks.poll()) != null) {
			try {
				task.run();
			} catch (Exception ignored) {
			}
		}
		// 背景音乐每 4 tick（5 次/秒）按一次就够了，没必要占满 20 次
		if (current.get() != null && (++quietTicks & 3) == 0) {
			MusicDucker.keepQuiet();
		}
	}

	public float volume() {
		return volume;
	}

	public void setVolume(float value) {
		this.volume = Math.max(0f, Math.min(1f, value));
	}

	public boolean isPlaying() {
		return current.get() != null;
	}

	public int queueSize() {
		return queue.size();
	}

	/**
	 * 队列 / 当前曲目的版本号。时间轴界面每 tick 比对一次，变了才重建列表——
	 * 切歌、新歌入队、拖拽重排、移除都会让它自增。
	 */
	public long revision() {
		return revision.get();
	}

	private void bump() {
		revision.incrementAndGet();
	}

	// ------------------------------------------------------------ 暂停 / 继续

	public boolean isPaused() {
		return paused;
	}

	public void togglePause() {
		setPaused(!paused);
	}

	/**
	 * 暂停 / 继续。真正停住声卡的动作由播放线程在帧边界做（见 {@link #awaitResume}），
	 * 这里只改标志位并修正计时，避免和正在进行的 {@code line.write()} 抢同一条线路。
	 */
	public void setPaused(boolean value) {
		if (value == paused) return;
		long now = System.currentTimeMillis();
		if (value) {
			pausedAt = now;
			paused = true;
			synchronized (pauseLock) {
				pauseLock.notifyAll();
			}
			return;
		}
		resumeClock(now);
		paused = false;
		pausedAt = 0L;
		synchronized (pauseLock) {
			pauseLock.notifyAll();
		}
	}

	/** 把暂停这段时间从「开播时间戳」里扣掉，歌词 / 进度才不会在暂停时继续往前跑 */
	private void resumeClock(long now) {
		Job job = current.get();
		if (job == null || job.startedAt <= 0L || pausedAt <= 0L) return;
		long from = Math.max(pausedAt, job.startedAt);
		if (now > from) job.startedAt += now - from;
	}

	/** 停止 / 插播 / 断线时取消暂停，顺手把声卡线路恢复成运行状态 */
	private void cancelPause() {
		if (!paused) return;
		resumeClock(System.currentTimeMillis());
		paused = false;
		pausedAt = 0L;
		synchronized (pauseLock) {
			pauseLock.notifyAll();
		}
		startSharedLine();
	}

	/**
	 * 播放线程在每一帧开头调用：暂停时停住线路并等待，恢复时再启动线路。
	 *
	 * <p>用 {@code stop()}（保留缓冲）而不是 {@code flush()}，恢复后不会丢掉半秒音频；
	 * 等待带 100ms 超时，这样「暂停期间被移除 / 切歌」也能及时退出。</p>
	 */
	private void awaitResume(SourceDataLine line, Job job) {
		if (!paused) return;
		if (line != null) {
			try {
				line.stop();
			} catch (Exception ignored) {
			}
		}
		synchronized (pauseLock) {
			while (paused && !job.cancelled) {
				try {
					pauseLock.wait(100L);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		if (line != null) {
			try {
				line.start();
			} catch (Exception ignored) {
			}
		}
	}

	private void startSharedLine() {
		SourceDataLine line = sharedLine;
		if (line == null) return;
		try {
			line.start();
		} catch (Exception ignored) {
		}
	}

	// ---------------------------------------------------- 当前曲目（给歌词 / HUD / 时间轴用）

	public String currentRequestId() {
		Job job = current.get();
		return job == null ? null : job.requestId;
	}

	public String currentTitle() {
		Job job = current.get();
		return job == null ? null : job.title;
	}

	public String currentArtist() {
		Job job = current.get();
		return job == null ? null : job.artist;
	}

	public String currentUrl() {
		Job job = current.get();
		return job == null ? null : job.url;
	}

	/** 当前曲目已播放的毫秒数；暂停时冻结、未开始播放返回 0 */
	public long currentTimeMs() {
		Job job = current.get();
		if (job == null || job.startedAt <= 0L) return 0L;
		long now = System.currentTimeMillis();
		long elapsed = now - job.startedAt;
		if (paused && pausedAt > 0L) {
			long frozen = now - Math.max(pausedAt, job.startedAt);
			if (frozen > 0L) elapsed -= frozen;
		}
		return Math.max(0L, elapsed);
	}

	/** 时间轴快照：正在播的排最前，后面按实际播放顺序 */
	public List<Track> tracks() {
		List<Track> out = new ArrayList<>();
		Job cur = current.get();
		String currentId = null;
		if (cur != null && !cur.cancelled) {
			currentId = cur.requestId;
			out.add(trackOf(cur, true));
		}
		for (Job job : queue) {
			if (job.cancelled || job.requestId.equals(currentId)) continue;
			out.add(trackOf(job, false));
		}
		return out;
	}

	private static Track trackOf(Job job, boolean playing) {
		Packets.Play p = job.payload;
		return new Track(job.requestId, job.url, job.title, job.artist, job.requester, job.broadcast,
				playing, p.originalUrl(), p.songId(), p.durationMs(), job.startedAt);
	}

	public void enqueue(Packets.Play payload) {
		Job job = new Job(payload);
		queue.addLast(job);
		report(job, STATE_QUEUED, "");
		bump();
	}

	/**
	 * 把一首歌移出队列。没有「被切掉」状态了：
	 * <ul>
	 *   <li>正在播的：立即按「已播完」回报，播放线程接着播下一首；</li>
	 *   <li>排队中的：先记一个延迟标记、界面上不再显示；等调度到它时再回报「已播完」并跳过播放，
	 *       这样它在服务端的排队顺序不会被打乱。</li>
	 * </ul>
	 */
	public boolean remove(String requestId) {
		if (requestId == null || requestId.isBlank()) return false;
		Job cur = current.get();
		if (cur != null && !cur.cancelled && requestId.equals(cur.requestId)) {
			cur.cancelled = true;
			flushLine();
			report(cur, STATE_DONE, "已从队列移除");
			bump();
			return true;
		}
		Job removed = null;
		synchronized (queueLock) {
			for (Job job : queue) {
				if (requestId.equals(job.requestId)) {
					removed = job;
					break;
				}
			}
			if (removed != null) {
				removed.cancelled = true;
				removed.reportWhenScheduled = true;
				bump();
			}
		}
		if (removed == null) return false;
		invalidatePrefetch();
		return true;
	}

	/**
	 * 按时间轴给出的完整顺序重建队列（第 0 项就是「现在该播的」）。
	 *
	 * <p>如果队首换成了别的歌，当前这首会被停掉，并作为一个新 Job 放回它在新顺序里的
	 * 位置——「把正在播的往后拖」也有明确结果，不会凭空丢歌。重排只动队列，
	 * 下载缓存按 url 复用，所以即时生效且不会重新下载。</p>
	 */
	public void reorder(List<String> order) {
		if (order == null || order.isEmpty()) return;
		Job cur = current.get();
		String currentId = cur == null || cur.cancelled ? null : cur.requestId;
		boolean keepCurrent = currentId != null && currentId.equals(order.get(0));

		Map<String, Job> available = new LinkedHashMap<>();
		synchronized (queueLock) {
			for (Job job : queue) {
				if (!job.cancelled) available.putIfAbsent(job.requestId, job);
			}
		}

		Job requeued = null;
		if (currentId != null && !keepCurrent) {
			cur.cancelled = true;
			flushLine();
			report(cur, STATE_DONE, "已调整播放顺序");
			requeued = new Job(cur.payload);
			available.putIfAbsent(currentId, requeued);
			currentId = null;
		}

		List<Job> rebuilt = new ArrayList<>();
		Set<String> used = new HashSet<>();
		for (String id : order) {
			if (id == null || id.isBlank() || !used.add(id)) continue;
			if (currentId != null && id.equals(currentId)) continue; // 正在播，不重复入队
			Job job = available.remove(id);
			if (job != null) rebuilt.add(job);
		}
		for (Job job : available.values()) rebuilt.add(job); // 界面快照之后刚到的新歌补到末尾

		synchronized (queueLock) {
			List<Job> late = new ArrayList<>();
			for (Job job : queue) {
				if (!job.cancelled && !rebuilt.contains(job)) late.add(job);
			}
			queue.clear();
			queue.addAll(rebuilt);
			queue.addAll(late);
		}
		if (requeued != null) report(requeued, STATE_QUEUED, "");
		invalidatePrefetch();
		bump();
	}

	/** 队首变了就丢掉旧的预取结果，避免张冠李戴 */
	private void invalidatePrefetch() {
		Job head = queue.peekFirst();
		String keep = head == null ? null : head.requestId;
		// 先从表里摘掉再取消：播放线程此刻可能正好取走这个 future，
		// 取消一个已经交给它的 future 会让那首歌直接报「下载失败」
		for (Map.Entry<String, CompletableFuture<Path>> entry : prefetched.entrySet()) {
			if (entry.getKey().equals(keep)) continue;
			if (prefetched.remove(entry.getKey(), entry.getValue())) {
				entry.getValue().cancel(false);
			}
		}
	}

	/**
	 * 停止当前播放并清空队列。
	 *
	 * <p>没播完的那些统一按「已播完」回报——否则网页上会一直停在
	 * 「播放中」，看起来像卡住了。</p>
	 */
	public void stopAll(String reason) {
		cancelPause();
		Job job = current.get();
		if (job != null) {
			job.cancelled = true;
			// 把缓冲区里还没播完的残留直接丢掉，比关掉再重开设备快得多
			flushLine();
			report(job, STATE_DONE, reason);
		}
		clearQueue(reason);
		mainThreadTasks.add(MusicDucker::restore);
		bump();
		Cu.LOGGER.info("停止播放：{}", reason);
	}

	/**
	 * 立刻换歌：停掉当前这首，把新的插到队首（别人已经排的歌不丢，等这首放完接着放）。
	 *
	 * <p>「新歌处理 = 立即切歌」走这条路径。不恢复背景音乐——新歌马上就开播，
	 * 中间闪一下反而难听。</p>
	 */
	public void replaceWith(Packets.Play payload) {
		cancelPause();
		Job job = current.get();
		if (job != null) {
			job.cancelled = true;
			flushLine();
			report(job, STATE_DONE, "被新歌打断");
		}
		Job next = new Job(payload);
		queue.addFirst(next);
		report(next, STATE_QUEUED, "");
		bump();
	}

	/** 清空排队中的歌，并给每一首一个明确结局 */
	private void clearQueue(String reason) {
		for (Job queued : queue) {
			queued.cancelled = true;
			report(queued, STATE_DONE, reason);
		}
		queue.clear();
		List<CompletableFuture<Path>> stale = new ArrayList<>(prefetched.values());
		prefetched.clear();
		stale.forEach(future -> future.cancel(true));
	}

	// ------------------------------------------------------------ 工作线程

	private void loop() {
		while (true) {
			Job job;
			try {
				job = queue.take();
			} catch (InterruptedException e) {
				return;
			}
			if (job.cancelled) {
				// 排队时被叉掉的歌：轮到它的时候才回报「已播完」，直接跳过播放
				if (job.reportWhenScheduled) report(job, STATE_DONE, "已从队列移除");
				continue;
			}
			current.set(job);
			bump();
			try {
				Path file = resolve(job);
				if (job.cancelled) continue;
				job.startedAt = System.currentTimeMillis();
				mainThreadTasks.add(MusicDucker::duck);
				report(job, STATE_PLAYING, "");
				PlayHistory.add(new PlayHistory.Entry(job.requestId, job.title, job.artist, job.requester,
						job.payload.originalUrl(), job.payload.songId(),
						System.currentTimeMillis(), "playing"));
				prefetchNext();
				play(file, job);
				if (!job.cancelled) report(job, STATE_DONE, "");
			} catch (Throwable e) {
				// 出错了就把线路关掉，下一首重新开，避免半死状态一直被沿用
				releaseLine();
				if (!job.cancelled) {
					String reason = friendly(e);
					Cu.LOGGER.warn("播放《{}》失败: {}", job.title, e.toString());
					report(job, STATE_FAILED, reason);
					/* 游戏内也提示一句：否则「没声音也没提示」，只能靠翻日志 */
					a6a.dr.client.CuClient.notifyPlaybackFailed(job.title, reason);
				}
			} finally {
				if (job.startedAt > 0L) PlayHistory.markDone(job.requestId);
				current.compareAndSet(job, null);
				bump();
				cleanupPrefetch();
				if (queue.isEmpty()) {
					mainThreadTasks.add(MusicDucker::restore);
				}
			}
		}
	}

	private static String friendly(Throwable e) {
		String message = e.getMessage();
		if (message == null || message.isBlank()) message = e.getClass().getSimpleName();
		if (message.contains("HTTP 404") || message.contains("HTTP 403")) {
			return "歌曲无法播放（可能是 VIP / 无版权）";
		}
		if (e instanceof javax.sound.sampled.UnsupportedAudioFileException) {
			return "下载到的不是音频（可能拿到的是 VIP/版权提示页或解析失败）";
		}
		return message.length() > 120 ? message.substring(0, 120) : message;
	}

	private void report(Job job, int state, String message) {
		mainThreadTasks.add(() -> {
			try {
				if (ClientPlayNetworking.canSend(Packets.Status.TYPE)) {
					ClientPlayNetworking.send(new Packets.Status(job.requestId, state, message));
				}
			} catch (Exception ignored) {
			}
		});
	}

	// -------------------------------------------------------------- 下载

	private Path resolve(Job job) throws IOException {
		CompletableFuture<Path> future = prefetched.remove(job.requestId);
		if (future != null) {
			try {
				return future.get();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("已取消");
			} catch (Exception e) {
				Throwable cause = e.getCause() == null ? e : e.getCause();
				throw new IOException(cause.getMessage() == null ? "下载失败" : cause.getMessage());
			}
		}
		return download(job);
	}

	/** 当前歌开播后，顺手把下一首也下载了 */
	private void prefetchNext() {
		Job next = queue.peek();
		if (next == null || next.cancelled || downloader == null) return;
		prefetched.computeIfAbsent(next.requestId, key -> CompletableFuture.supplyAsync(() -> {
			try {
				return download(next);
			} catch (IOException e) {
				throw new CompletionException(e);
			}
		}, downloader));
	}

	/** 丢掉已经不在队列里的预取结果，避免这张表随着播放一直变长 */
	private void cleanupPrefetch() {
		if (prefetched.isEmpty()) return;
		Job next = queue.peek();
		String keep = next == null ? null : next.requestId;
		prefetched.keySet().removeIf(id -> !id.equals(keep));
	}

	private Path cacheDir() throws IOException {
		Path dir = FabricLoader.getInstance().getConfigDir().resolve("cu-cache");
		Files.createDirectories(dir);
		return dir;
	}

	private Path download(Job job) throws IOException {
		Path dir = cacheDir();
		String key = sha1(job.url);
		Path target = dir.resolve(key + ".bin");
		if (Files.isRegularFile(target) && Files.size(target) > 2048) {
			/* 缓存也可能是以前存下的坏文件（当时没校验），先看一眼头部 */
			boolean ok = false;
			try (InputStream sniff = Files.newInputStream(target)) {
				byte[] head = new byte[12];
				int n = sniff.read(head);
				ok = n >= 4 && looksLikeAudio(head);
			} catch (IOException ignored) {
			}
			if (ok) {
				target.toFile().setLastModified(System.currentTimeMillis());
				return target;
			}
			Files.deleteIfExists(target);
		}
		Path tmp = dir.resolve(key + ".part");
		String currentUrl = job.url;
		int timeout = config == null ? 20 : config.downloadTimeoutSeconds;
		for (int hop = 0; hop < 6; hop++) {
			HttpURLConnection connection = (HttpURLConnection) URI.create(currentUrl).toURL().openConnection();
			connection.setInstanceFollowRedirects(false);
			connection.setConnectTimeout(10_000);
			connection.setReadTimeout(timeout * 1000);
			connection.setRequestProperty("User-Agent", UA);
			connection.setRequestProperty("Referer", "https://music.163.com/");
			int status = connection.getResponseCode();
			if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
				String location = connection.getHeaderField("Location");
				connection.disconnect();
				if (location == null || location.isBlank()) throw new IOException("重定向缺少地址");
				currentUrl = URI.create(currentUrl).resolve(location).toString();
				continue;
			}
			if (status != 200) {
				connection.disconnect();
				throw new IOException("HTTP " + status);
			}
			long total = 0;
			boolean complete = false;
			try (InputStream in = connection.getInputStream();
				 OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp), 256 * 1024)) {
				byte[] buffer = new byte[32 * 1024];
				int n;
				while (!job.cancelled && (n = in.read(buffer)) > 0) {
					total += n;
					if (total > MAX_BYTES) throw new IOException("音频文件过大");
					out.write(buffer, 0, n);
				}
				complete = !job.cancelled;
			} finally {
				// 正常下完就不断开，连接留在池里，下一首省掉一次 TCP + TLS 握手
				if (!complete) connection.disconnect();
			}
			if (job.cancelled) {
				Files.deleteIfExists(tmp);
				throw new IOException("已取消");
			}
			if (total < 2048) {
				Files.deleteIfExists(tmp);
				throw new IOException("音频内容为空（可能是 VIP / 无版权）");
			}
			/* 头几个字节不像音频就别缓存：否则下次点同一首还会拿这份坏文件，
			   表现就是「没声音、直接停了」而且没有任何提示。 */
			byte[] head = new byte[12];
			try (InputStream sniff = Files.newInputStream(tmp)) {
				int n = sniff.read(head);
				if (n < 4 || !looksLikeAudio(head)) {
					Files.deleteIfExists(tmp);
					throw new IOException("下载到的不是音频（头部 " + hexHead(head, Math.max(n, 0))
							+ "，可能拿到的是 VIP/版权提示页）");
				}
			}
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			trimCache();
			return target;
		}
		throw new IOException("重定向次数过多");
	}

	/** 认一下常见的音频容器：ID3/MPEG 帧头、RIFF(WAV)、OggS、fLaC、ftyp(M4A) */
	private static boolean looksLikeAudio(byte[] h) {
		if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') return true;
		int b0 = h[0] & 0xFF, b1 = h[1] & 0xFF;
		if (b0 == 0xFF && (b1 & 0xE0) == 0xE0) return true;
		if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F') return true;
		if (h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S') return true;
		if (h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') return true;
		return h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p';
	}

	private static String hexHead(byte[] head, int n) {
		if (n <= 0) return "空";
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < Math.min(n, 8); i++) sb.append(String.format("%02X ", head[i]));
		return sb.toString().trim();
	}

	private void trimCache() {
		long now = System.currentTimeMillis();
		if (now - lastTrimAt < TRIM_INTERVAL_MS) return;
		lastTrimAt = now;
		try {
			Path dir = cacheDir();
			long limit = (long) (config == null ? 512 : config.maxCacheMb) * 1024 * 1024;
			long total = 0;
			List<Path> files = new ArrayList<>();
			try (Stream<Path> stream = Files.list(dir)) {
				for (Path path : stream.toList()) {
					if (!Files.isRegularFile(path)) continue;
					total += Files.size(path);
					files.add(path);
				}
			}
			if (total <= limit) return;
			files.sort(Comparator.comparingLong(path -> path.toFile().lastModified()));
			for (Path path : files) {
				if (total <= limit) break;
				long size = Files.size(path);
				if (Files.deleteIfExists(path)) total -= size;
			}
		} catch (Exception ignored) {
		}
	}

	private static String sha1(String text) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
			char[] out = new char[digest.length * 2];
			for (int i = 0; i < digest.length; i++) {
				int value = digest[i] & 0xFF;
				out[i * 2] = HEX[value >>> 4];
				out[i * 2 + 1] = HEX[value & 0x0F];
			}
			return new String(out);
		} catch (Exception e) {
			return Integer.toHexString(text.hashCode());
		}
	}

	// -------------------------------------------------------------- 播放

	private void play(Path file, Job job) throws Exception {
		byte[] head = new byte[4];
		try (InputStream in = Files.newInputStream(file)) {
			int read = in.read(head);
			if (read < 4) throw new IOException("音频文件损坏");
		}
		if (isMp3(head)) {
			playMp3(file, job);
		} else {
			playGeneric(file, job);
		}
	}

	private static boolean isMp3(byte[] head) {
		if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') return true;
		int b0 = head[0] & 0xFF;
		int b1 = head[1] & 0xFF;
		return b0 == 0xFF && (b1 & 0xE0) == 0xE0;
	}

	/** 短采样缓冲转 16bit 小端 PCM 后写声卡，pcm 缓冲复用避免每帧分配 */
	private static void writePcm(SourceDataLine line, short[] samples, int count, byte[] pcm) {
		for (int i = 0, j = 0; i < count; i++, j += 2) {
			short value = samples[i];
			pcm[j] = (byte) value;
			pcm[j + 1] = (byte) (value >> 8);
		}
		line.write(pcm, 0, count * 2);
	}

	private void playMp3(Path file, Job job) throws Exception {
		try (InputStream raw = new BufferedInputStream(Files.newInputStream(file), 128 * 1024)) {
			Bitstream bitstream = new Bitstream(raw);
			Decoder decoder = new Decoder();
			SourceDataLine line = null;
			PcmTail tail = null;
			byte[] pcm = new byte[8192];
			short[] staged = new short[2048];
			int frames = 0;
			/* 解码出来的采样数：用来和实际耗时对比，判断声卡到底有没有真的在放 */
			long decodedSamples = 0;
			float outRate = 0f;
			int outChannels = 1;
			try {
				Header header;
				while (!job.cancelled && (header = bitstream.readFrame()) != null) {
					frames++;
					// 暂停在这里生效：停住线路、等待继续，缓冲里的音频不丢
					awaitResume(line, job);
					if (job.cancelled) break;
					SampleBuffer samples = (SampleBuffer) decoder.decodeFrame(header, bitstream);
					float sampleRate = decoder.getOutputFrequency();
					int channels = decoder.getOutputChannels();
					outRate = sampleRate;
					outChannels = Math.max(1, channels);
					if (line == null) {
						line = acquireLine(new AudioFormat(sampleRate, 16, channels, true, false));
						// 留最后一小段做淡出，避免歌曲末尾突然截断产生爆音
						tail = new PcmTail(Math.max(1, (int) (sampleRate * FADE_OUT_MS / 1000f)) * channels);
					}
					short[] buffer = samples.getBuffer();
					decodedSamples += samples.getBufferLength();
					tail.push(buffer, samples.getBufferLength());
					int ready = tail.ready();
					while (ready > 0) {
						int count = Math.min(ready, staged.length);
						int written = tail.drain(staged, count, job, sampleRate, channels, false);
						writePcm(line, staged, written, pcm);
						ready -= written;
					}
					bitstream.closeFrame();
				}
				if (line != null && tail != null && !job.cancelled) {
					awaitResume(line, job);
					// 把保留的尾部按递减增益写完，收尾干净
					float sampleRate = decoder.getOutputFrequency();
					int channels = decoder.getOutputChannels();
					int left = tail.size();
					while (left > 0) {
						int count = Math.min(left, staged.length);
						int written = tail.drain(staged, count, job, sampleRate, channels, true);
						writePcm(line, staged, written, pcm);
						left -= written;
					}
					line.drain();
				}
			} finally {
				try {
					bitstream.close();
				} catch (Exception ignored) {
				}
			}
			/* 一帧都没解出来 = 一个声音都没发出去。以前这里静悄悄 return，
			   调用方按「播完」回报，网页就显示已播完，看起来像放过了。 */
			if (frames == 0 && !job.cancelled) {
				throw new IOException(emptyAudioReason(file));
			}
			/* 解码了很长一段，实际却几秒就结束了：声卡根本没在放（写缓冲瞬间被排空）。
			   以前这种情况也按「播完」上报，用户听到的是「没声音，然后停了」。 */
			checkRealPlaytime(job, decodedSamples, outRate, outChannels);
		}
	}

	/**
	 * 解码出来的时长和实际耗时对不上，说明声卡没在真正播放（写缓冲被瞬间排空，
	 * 常见于音频设备被占用 / 选错输出设备 / 独占模式冲突）。
	 * 以前这种情况会安静地「播完」，用户只听到「没声音，然后停了」。
	 */
	private static void checkRealPlaytime(Job job, long decodedSamples, float sampleRate, int channels) throws IOException {
		if (job.cancelled || decodedSamples <= 0 || sampleRate <= 0 || job.startedAt <= 0) return;
		long expectedMs = (long) (decodedSamples / (double) channels / sampleRate * 1000);
		long actualMs = System.currentTimeMillis() - job.startedAt;
		if (expectedMs < 3000) return;                 // 太短，没法判断
		if (actualMs * 3 >= expectedMs) return;        // 正常：实际耗时至少是应播时长的一半
		throw new IOException("音频设备没真正出声（应播 " + expectedMs / 1000 + " 秒，实际 "
				+ Math.max(0, actualMs / 1000) + " 秒；检查系统输出设备是否被占用）");
	}

	/** 「下回来的不是音频」的诊断信息：大小 + 头几个字节，够判断是空文件还是 HTML/JSON */
	private static String emptyAudioReason(Path file) {
		long size = 0;
		String head = "";
		try {
			size = Files.size(file);
			byte[] buf = new byte[16];
			try (InputStream in = Files.newInputStream(file)) {
				int n = in.read(buf);
				if (n > 0) {
					StringBuilder sb = new StringBuilder();
					for (int i = 0; i < Math.min(n, 8); i++) sb.append(String.format("%02X ", buf[i]));
					head = sb.toString().trim();
				}
			}
		} catch (Exception ignored) {
		}
		return "没有解出任何音频（文件 " + size + " 字节，头部 " + (head.isEmpty() ? "空" : head) + "）";
	}

	private void playGeneric(Path file, Job job) throws Exception {
		try (AudioInputStream in = AudioSystem.getAudioInputStream(file.toFile())) {
			AudioFormat format = in.getFormat();
			SourceDataLine line = acquireLine(format);
			boolean pcm16 = format.getSampleSizeInBits() == 16 && !format.isBigEndian();
			int channels = Math.max(1, format.getChannels());
			float sampleRate = format.getSampleRate();
			byte[] buffer = new byte[16 * 1024];
			long played = 0;
			int n;
			while (!job.cancelled && (n = in.read(buffer)) > 0) {
				awaitResume(line, job);
				if (job.cancelled) break;
				if (pcm16) applyGain(buffer, n, job, sampleRate, channels);
				line.write(buffer, 0, n);
				played += n;
			}
			if (!job.cancelled) {
				awaitResume(line, job);
				line.drain();
			}
			/* 和 MP3 那条路一样：一个字节都没发出去就不算播过 */
			if (played == 0 && !job.cancelled) throw new IOException(emptyAudioReason(file));
			if (!job.cancelled && played > 0 && format.getFrameSize() > 0 && format.getFrameRate() > 0) {
				long expectedMs = (long) (played / (double) format.getFrameSize() / format.getFrameRate() * 1000);
				long actualMs = System.currentTimeMillis() - job.startedAt;
				if (expectedMs >= 3000 && actualMs * 3 < expectedMs) {
					throw new IOException("音频设备没真正出声（应播 " + expectedMs / 1000 + " 秒，实际 "
							+ Math.max(0, actualMs / 1000) + " 秒；检查系统输出设备是否被占用）");
				}
			}
		}
	}

	/** 16bit PCM 增益：按帧计数淡入，四舍五入 + 软限幅，避免向零截断和硬削波失真 */
	private void applyGain(byte[] buffer, int length, Job job, float sampleRate, int channels) {
		for (int i = 0; i + 1 < length; i += 2) {
			int value = (short) ((buffer[i] & 0xFF) | (buffer[i + 1] << 8));
			value = shape(Math.round(value * fadeGain(job, sampleRate, channels)));
			buffer[i] = (byte) value;
			buffer[i + 1] = (byte) (value >> 8);
			job.writtenSamples++;
		}
	}

	/** 当前帧应有的增益（只做淡入，淡出由 PcmTail 负责） */
	private float fadeGain(Job job, float sampleRate, int channels) {
		float fadeFrames = sampleRate * FADE_IN_MS / 1000f;
		float frames = job.writtenSamples / (float) channels;
		return volume * (fadeFrames <= 0f ? 1f : Math.min(1f, frames / fadeFrames));
	}

	/**
	 * 接近满刻度时用软拐点压缩而不是直接 clamp：
	 * 0.85 以下完全线性，之上平滑趋近 ±1，去掉硬削波产生的刺耳高频。
	 */
	private static int shape(int value) {
		float x = value / 32768f;
		float a = Math.abs(x);
		if (a > SOFT_KNEE) {
			a = SOFT_KNEE + (1f - SOFT_KNEE)
					* (float) Math.tanh((a - SOFT_KNEE) / (1f - SOFT_KNEE));
			x = x < 0f ? -a : a;
		}
		int out = Math.round(x * 32767f);
		return Math.max(-32768, Math.min(32767, out));
	}

	/**
	 * 末尾 PCM 环形缓冲：播放时只吐出「除了最后 FADE_OUT_MS 之外」的采样，
	 * 自然结束时再把留下的部分线性淡出到 0。
	 */
	private final class PcmTail {
		private final short[] data;
		/** 末尾留出来做淡出的采样数：这部分一直压在缓冲里，等歌结束时才吐 */
		private final int reserve;
		private int head;
		private int size;

		PcmTail(int reserve) {
			this.reserve = Math.max(16, reserve);
			/* 环形缓冲必须比「保留量」大一截：以前 data 长度 == 保留量，
			   push 又把 size 卡在 data.length，于是 size - data.length 恒为 0，
			   一个采样都吐不出去 —— 整首歌只在最后写了几毫秒淡出，
			   表现就是「没声音，然后瞬间播完」。 */
			data = new short[this.reserve * 2];
		}

		void push(short[] source, int count) {
			for (int i = 0; i < count; i++) {
				data[(head + size) % data.length] = source[i];
				if (size < data.length) size++;
				else head = (head + 1) % data.length;
			}
		}

		/** 除了留给淡出的那一段，其它都可以吐出去 */
		int ready() {
			return Math.max(0, size - reserve);
		}

		int size() {
			return size;
		}

		/** count 必须不超过当前可吐出的采样数；返回实际写入 dst 的采样数 */
		int drain(short[] dst, int count, Job job, float sampleRate, int channels, boolean fadeOut) {
			int n = Math.min(count, size);
			for (int i = 0; i < n; i++) {
				short sample = data[(head + i) % data.length];
				float gain = fadeOut ? Math.min(1f, (n - i) / (float) n)
						: fadeGain(job, sampleRate, channels);
				int value = shape(Math.round(sample * gain));
				dst[i] = (short) value;
				if (!fadeOut) job.writtenSamples++;
			}
			head = (head + n) % data.length;
			size -= n;
			return n;
		}
	}

	/**
	 * 拿一条输出线路。格式没变就复用上一条——每次 getSourceDataLine + open + close
	 * 在 Windows 上要几十毫秒，反复申请/释放音频设备也容易让游戏那边抖一下。
	 */
	private synchronized SourceDataLine acquireLine(AudioFormat format) throws Exception {
		if (sharedLine != null && sharedFormat != null && sharedFormat.matches(format)) {
			// 上一首可能是在暂停状态下结束的，确保线路处于运行状态（start 对已运行的线路是无操作）
			startSharedLine();
			return sharedLine;
		}
		closeShared();
		SourceDataLine line = AudioSystem.getSourceDataLine(format);
		line.open(format, 1 << 16);
		line.start();
		sharedLine = line;
		sharedFormat = format;
		return line;
	}

	/** 丢掉缓冲区里还没播完的声音（停止播放时用），线路本身留着复用 */
	private void flushLine() {
		SourceDataLine line = sharedLine;
		if (line == null) return;
		try {
			line.flush();
		} catch (Exception ignored) {
		}
	}

	/** 关闭并丢弃复用的线路（播放出错时用，下一首会重新开） */
	private synchronized void releaseLine() {
		closeShared();
	}

	private void closeShared() {
		SourceDataLine line = sharedLine;
		sharedLine = null;
		sharedFormat = null;
		if (line == null) return;
		try {
			line.stop();
			line.flush();
			line.close();
		} catch (Exception ignored) {
		}
	}

	// ---------------------------------------------------------------- Job

	private static final class Job {
		/** 原始请求：把当前曲目重新排回队列时要靠它重建一个干净的 Job */
		final Packets.Play payload;
		final String requestId;
		final String url;
		final String title;
		final String artist;
		final String requester;
		final boolean broadcast;
		volatile boolean cancelled;
		/** 排队时被叉掉：调度到这一首时再回报「已播完」 */
		volatile boolean reportWhenScheduled;
		volatile long startedAt = 0L;
		/** 实际写进声卡的采样数，用来做采样级淡入（播放线程独占） */
		long writtenSamples;

		Job(Packets.Play payload) {
			this.payload = payload;
			this.requestId = payload.requestId();
			this.url = payload.url();
			this.title = payload.title();
			this.artist = payload.artist();
			this.requester = payload.requester();
			this.broadcast = payload.broadcast();
		}
	}
}
