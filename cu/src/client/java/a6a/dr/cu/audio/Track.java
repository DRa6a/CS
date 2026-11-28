package a6a.dr.cu.audio;

/**
 * 时间轴上的一首歌：播放引擎队列的只读快照。
 *
 * <p>界面只拿这个，不直接接触内部的 Job / 音频线程。{@code playing} 为 true
 * 表示这是当前正在播（或正准备播）的那首，排在第 0 位。</p>
 */
public record Track(String requestId, String title, String artist, String requester,
					boolean broadcast, boolean playing) {
}
