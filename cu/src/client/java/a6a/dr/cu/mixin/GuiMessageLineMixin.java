package a6a.dr.cu.mixin;

import a6a.dr.cu.mention.MentionHighlight;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 被 @ 时高亮「@ + 名字」。
 *
 * <p>注入在 {@link GuiMessage.Line#content()} 的返回处：这是聊天栏每一行真正的文本来源，
 * 背景、文字、命中框三趟绘制都从这里取，改在这里三趟自然一致（不会出现「看到的」和「点得到的」错位）。</p>
 *
 * <p>只有落在高亮窗口内的行才会重新拼 {@link FormattedCharSequence}，其余行只做一次
 * 便宜的时间判断就原样返回，不进分配。</p>
 */
@Mixin(GuiMessage.Line.class)
public abstract class GuiMessageLineMixin {
	@Inject(method = "content", at = @At("RETURN"), cancellable = true)
	private void cu$highlightMention(CallbackInfoReturnable<FormattedCharSequence> cir) {
		FormattedCharSequence original = cir.getReturnValue();
		if (original == null) return;
		/* 头像要常驻，只有「染成高亮色」这件事受 6 秒窗口控制；
		   以前整段都挂在 shouldHighlight 上，所以头像会一会有一会没有。 */
		boolean colorize = MentionHighlight.shouldHighlight((GuiMessage.Line) (Object) this);
		FormattedCharSequence styled = MentionHighlight.highlight(original, colorize);
		if (styled != null && styled != original) {
			cir.setReturnValue(styled);
		}
	}
}
