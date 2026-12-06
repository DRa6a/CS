package a6a.dr.cu.mention;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * @ 提人匹配逻辑，复用自 MojiDrop 的 PlayerMentionService：
 * 从在线玩家列表里按 @ 后面的前缀匹配玩家名。
 */
public final class MentionService {
	/** 候选里网页玩家的标注：只用于显示，插入输入框时会去掉 */
	public static final String WEB_TAG = "（网页）";

	private MentionService() {
	}

	/** 候选显示名 -> 真正要插入的玩家名 */
	public static String insertName(String display) {
		return display != null && display.endsWith(WEB_TAG)
				? display.substring(0, display.length() - WEB_TAG.length())
				: display;
	}

	/** 当前光标前是否是「@ 前缀」状态，且不在命令里 */
	public static boolean shouldTrigger(String input, int cursor) {
		if (input == null || cursor <= 0 || cursor > input.length()) return false;
		String before = input.substring(0, cursor);
		int at = before.lastIndexOf('@');
		if (at < 0) return false;
		String afterAt = before.substring(at + 1);
		return !afterAt.contains(" ") && !before.trim().startsWith("/");
	}

	/** @ 符号的下标；没有返回 -1 */
	public static int atIndex(String input, int cursor) {
		if (input == null || cursor <= 0) return -1;
		return input.substring(0, Math.min(cursor, input.length())).lastIndexOf('@');
	}

	/** 匹配到的玩家名（最多 32 个，按名字排序） */
	public static List<String> matches(String input, int cursor) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.getConnection() == null) return List.of();
		int at = atIndex(input, cursor);
		if (at < 0) return List.of();
		String query = input.substring(at + 1, cursor).toLowerCase(Locale.ROOT);

		List<String> names = new ArrayList<>();
		Set<String> mcNames = new HashSet<>();
		for (PlayerInfo info : minecraft.getConnection().getOnlinePlayers()) {
			GameProfile profile = info.getProfile();
			if (profile == null || profile.name() == null) continue;
			String name = profile.name();
			mcNames.add(name.toLowerCase(Locale.ROOT));
			if (query.isEmpty() || name.toLowerCase(Locale.ROOT).startsWith(query)) {
				names.add(name);
			}
		}
		// 网页在线的也纳入候选；MC 客户端已在线的只显示客户端那一行，并标注来源
		for (String name : WebOnlineRegistry.snapshot()) {
			if (mcNames.contains(name.toLowerCase(Locale.ROOT))) continue;
			String display = name + WEB_TAG;
			if (query.isEmpty() || name.toLowerCase(Locale.ROOT).startsWith(query)) {
				names.add(display);
			}
		}
		names.sort(String.CASE_INSENSITIVE_ORDER);
		if (names.size() > 32) {
			return new ArrayList<>(names.subList(0, 32));
		}
		return names;
	}
}
