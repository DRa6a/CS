package a6a.dr.cu.mixin;

import a6a.dr.cu.mention.MentionHighlight;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 头像把文字顶开 10 像素后，命中框要跟着走，否则点聊天里的链接/按钮会偏一格。
 *
 * <p>{@code ClickableTextOnlyGraphicsAccess} 只收集可点击区域、不绘制，所以这里只补偏移，
 * 判定逻辑和 {@link ChatAccessMixin} 里的绘制共用 {@link MentionHighlight#headOffset}。</p>
 */
@Mixin(targets = "net.minecraft.client.gui.components.ChatComponent$ClickableTextOnlyGraphicsAccess")
public abstract class ChatHitboxMixin {
	@Redirect(method = "handleMessage", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/ActiveTextCollector;accept(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/util/FormattedCharSequence;)V"))
	private void cu$shiftForMentionHead(ActiveTextCollector collector, TextAlignment alignment, int x, int y,
										FormattedCharSequence content) {
		collector.accept(alignment, x + MentionHighlight.headOffset(content), y, content);
	}
}
