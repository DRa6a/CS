package a6a.dr.cu.mixin;

import a6a.dr.cu.mention.WebOnlineRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 在原版 TAB 玩家列表后面追加「网页在线但 MC 不在线」的玩家，灰字标注「网页在线」。
 * 服务端已经过滤过一次，这里再做一次去重：同名的 MC 客户端在线时只显示客户端那一行。
 *
 * <p>26.2 的绘制走 {@code extractRenderState}。这里按原版同样的列宽 / 行数算法算出列表底部，
 * 再把网页玩家画在紧挨着下面的新块里；不改动原版列表本身的绘制。</p>
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
	@Shadow
	private Component header;

	@Inject(
			method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;I"
					+ "Lnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V",
			at = @At("TAIL"))
	private void cu$appendWebPlayers(GuiGraphicsExtractor graphics, int screenWidth,
									 Scoreboard scoreboard, Objective objective, CallbackInfo ci) {
		List<String> webNames = webOnlyNames();
		if (webNames.isEmpty()) return;
		Minecraft minecraft = Minecraft.getInstance();
		Font font = minecraft.font;
		PlayerTabOverlay overlay = (PlayerTabOverlay) (Object) this;

		List<PlayerInfo> mcPlayers = minecraft.getConnection() == null
				? List.of() : List.copyOf(minecraft.getConnection().getOnlinePlayers());
		int columnCount = 1;
		int rowsPerColumn = mcPlayers.size();
		while (rowsPerColumn > 20) {
			columnCount++;
			rowsPerColumn = (mcPlayers.size() + columnCount - 1) / columnCount;
		}
		int nameWidth = 0;
		for (PlayerInfo info : mcPlayers) {
			nameWidth = Math.max(nameWidth, font.width(overlay.getNameForDisplay(info)));
		}
		int columnWidth = (minecraft.getConnection() != null && minecraft.getConnection().onlineMode() ? 9 : 0)
				+ nameWidth + 13;
		columnWidth = Math.min(columnWidth, screenWidth - 50) / Math.max(1, columnCount);
		int listWidth = columnWidth * columnCount + (columnCount - 1) * 5;

		int headerLines = header == null ? 0 : font.split(header, screenWidth - 50).size();
		int listY = 10 + headerLines * 9;
		int rowHeight = 9;
		int y = listY + rowsPerColumn * rowHeight + 3;

		/* 行结构和原版一致：8×8 头像 + 1px 间隔 + 名字，行高 9 */
		int faceSize = 8;
		int textOffset = faceSize + 1;
		int width = listWidth;
		for (String name : webNames) {
			width = Math.max(width, textOffset + font.width(label(name)) + 4);
		}
		int x = screenWidth / 2 - width / 2;

		graphics.fill(x - 1, y - 1, x + width + 1, y + webNames.size() * rowHeight + 1, 0x99000000);
		var skin = DefaultPlayerSkin.getDefaultSkin();
		for (int i = 0; i < webNames.size(); i++) {
			int rowY = y + i * rowHeight;
			/* 网页玩家没有皮肤，用原版默认皮肤头，至少和上面几行的排版对齐 */
			PlayerFaceExtractor.extractRenderState(graphics, skin, x + 1, rowY, faceSize);
			graphics.text(font, label(webNames.get(i)), x + textOffset + 1, rowY, 0xFFFFFFFF);
		}
	}

	/** 每帧都会画，名字没变就复用同一个 Component，别每帧重新拼 */
	private static final java.util.Map<String, Component> LABELS = new java.util.concurrent.ConcurrentHashMap<>();

	private static Component label(String name) {
		Component cached = LABELS.get(name);
		if (cached != null) return cached;
		Component created = Component.literal(name)
				.append(Component.literal(" 网页在线").withStyle(ChatFormatting.GRAY));
		if (LABELS.size() < 128) LABELS.put(name, created);
		return created;
	}

	private static long cacheKey = Long.MIN_VALUE;
	private static List<String> cache = List.of();

	private static List<String> webOnlyNames() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.getConnection() == null) return List.of();
		long key = WebOnlineRegistry.version() * 31L
				+ minecraft.getConnection().getOnlinePlayers().size()
				+ ((long) minecraft.getConnection().getOnlinePlayers().hashCode() << 8);
		if (key == cacheKey) return cache;
		Set<String> mcNames = new HashSet<>();
		for (PlayerInfo info : minecraft.getConnection().getOnlinePlayers()) {
			if (info.getProfile() != null && info.getProfile().name() != null) {
				mcNames.add(info.getProfile().name().toLowerCase(Locale.ROOT));
			}
		}
		List<String> out = new ArrayList<>();
		for (String name : WebOnlineRegistry.snapshot()) {
			if (!mcNames.contains(name.toLowerCase(Locale.ROOT))) out.add(name);
		}
		cache = List.copyOf(out);
		cacheKey = key;
		return cache;
	}
}
