package a6a.dr.cu.mixin;

import a6a.dr.cu.mention.MentionHighlight;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 聊天行里出现 @在线玩家 时，在该行左侧画被 @ 者的头像，并把文字右移让出位置。
 *
 * <p>两个绘制访问器（聚焦态 {@code DrawingFocusedGraphicsAccess}、非聚焦态
 * {@code DrawingBackgroundGraphicsAccess}）的 {@code handleMessage} 结构一致：都是把
 * 一行文本以 x=0 交给 {@link ActiveTextCollector}。这里拦下这次调用，先画头像再带上偏移绘制，
 * 头像和文字共用同一套坐标与缩放，不用自己算聊天栏布局。</p>
 */
@Mixin(targets = {
		"net.minecraft.client.gui.components.ChatComponent$DrawingBackgroundGraphicsAccess",
		"net.minecraft.client.gui.components.ChatComponent$DrawingFocusedGraphicsAccess"
})
public abstract class ChatAccessMixin {
	/**
	 * 目标类是通过字符串指定的内部类，注解处理器没法确认这个字段在混淆表里的名字，
	 * 所以显式关掉重映射（本项目按 official 名字构建与运行）。
	 */
	@Shadow(remap = false)
	@Final
	private GuiGraphicsExtractor graphics;

	@Redirect(method = "handleMessage", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/ActiveTextCollector;accept(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/client/gui/ActiveTextCollector$Parameters;Lnet/minecraft/util/FormattedCharSequence;)V"))
	private void cu$drawMentionHead(ActiveTextCollector collector, TextAlignment alignment, int x, int y,
									ActiveTextCollector.Parameters parameters, FormattedCharSequence content) {
		int offset = MentionHighlight.drawHead(this.graphics, content, y);
		collector.accept(alignment, x + offset, y, parameters, content);
	}
}
