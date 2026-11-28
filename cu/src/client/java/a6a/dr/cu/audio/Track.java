package a6a.dr.cu.audio;

/**
 * 时间轴上的一首歌：播放引擎队列的只读快照。
 *
 * <p>界面只拿这个，不直接接触内部的 Job / 音频线程。{@code playing} 为 true
 * 表示这是当前正在播（或正准备播）的那首，排在第 0 位。</p>
 *
 * <p>除了基础歌曲信息，还带上解析前的链接、歌曲 id、时长和开播时间戳，
 * 供卡片显示进度、双击复制原始链接、写入本地历史使用。</p>
 */
public record Track(String requestId, String url, String title, String artist, String requester,
					boolean broadcast, boolean playing, String originalUrl, String songId,
					long durationMs, long playedAt) {
}
