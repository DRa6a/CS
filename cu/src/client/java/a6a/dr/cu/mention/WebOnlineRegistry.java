package a6a.dr.cu.mention;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 网页在线玩家名单的轻量全局注册表。
 *
 * <p>进服和每 30 秒由 {@code CuClient} 向服务端请求一次，收到 {@code WebPlayers} 包后覆盖更新；
 * 断线时清空。这里只存名字，不持有任何网络连接或玩家对象。</p>
 */
public final class WebOnlineRegistry {
	private static final Set<String> NAMES = new LinkedHashSet<>();
	private static volatile long version;

	private WebOnlineRegistry() {
	}

	/** 名单变化计数，供 TAB 渲染缓存判断是否需要重算 */
	public static long version() {
		return version;
	}

	public static synchronized void update(List<String> names) {
		NAMES.clear();
		if (names == null) {
			version++;
			return;
		}
		Set<String> seen = new LinkedHashSet<>();
		for (String name : names) {
			if (name == null || name.isBlank()) continue;
			String trimmed = name.trim();
			if (seen.add(trimmed.toLowerCase(Locale.ROOT))) NAMES.add(trimmed);
		}
		version++;
	}

	public static synchronized List<String> snapshot() {
		return new ArrayList<>(NAMES);
	}

	public static synchronized boolean contains(String name) {
		if (name == null) return false;
		for (String known : NAMES) {
			if (known.equalsIgnoreCase(name)) return true;
		}
		return false;
	}

	public static synchronized void clear() {
		NAMES.clear();
		version++;
	}
}
