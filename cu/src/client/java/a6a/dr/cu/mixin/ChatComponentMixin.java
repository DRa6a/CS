package a6a.dr.cu.mixin;

import a6a.dr.cu.mention.MentionHighlight;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 消息真正进聊天栏时检查一次：@ 了本机玩家就响一声提示音。
 *
 * <p>放在 {@code addMessage} 的头部，聊天栏自己的消息、服务端系统消息、网页转发过来的消息都会经过这里，
 * 且此时还在客户端线程上，可以直接调声音。</p>
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentMixin {
	@Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;"
			+ "Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V",
			at = @At("HEAD"))
	private void cu$mentionSound(Component content, MessageSignature signature, GuiMessageSource source,
								 GuiMessageTag tag, CallbackInfo ci) {
		MentionHighlight.onChatMessage(content);
	}
}
