package a6a.dr.cu.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/**
 * Cu 的快捷键。
 *
 * <p>默认 {@code =}：打开 / 收起歌曲时间轴。玩家可以在「选项 → 控制」里改键，
 * 分类是 {@code key.category.cu.timeline}。</p>
 */
public final class CuKeys {
	public static final String TIMELINE_NAME = "key.cu.timeline";

	/** 单独一个分类，控制设置里一眼能找到 */
	public static final KeyMapping.Category CATEGORY =
			KeyMapping.Category.register(Identifier.fromNamespaceAndPath("cu", "timeline"));

	public static final KeyMapping TIMELINE = KeyMappingHelper.registerKeyMapping(
			new KeyMapping(TIMELINE_NAME, InputConstants.Type.KEYSYM, InputConstants.KEY_EQUALS, CATEGORY));

	/** 上一 tick 物理按键是否按着：用它识别「按下沿」 */
	private static boolean held;

	private CuKeys() {
	}

	/** 在客户端初始化阶段调用：触发静态注册，必须早于 GameOptions 初始化 */
	public static void init() {
		// 访问一次静态字段即可完成注册
		if (TIMELINE == null) throw new IllegalStateException("Cu 时间轴快捷键注册失败");
	}

	/**
	 * 把旧版本写进 {@code options.txt} 的默认键 {@code M} 迁移到新的 {@code =}。
	 *
	 * <p>Minecraft 加载时以已保存的绑定为准，只改构造函数里的默认键对老客户端不起作用。
	 * 这里只在「绑定仍恰好是旧默认 M」时才改写并保存，玩家主动改过的其它键一律不碰；
	 * 是否只执行一次由调用方用配置标记控制，避免日后玩家自己改回 M 又被覆盖。</p>
	 *
	 * @return 是否已完成处理（调用方据此写入一次性标记）；保存失败时返回 false，下次启动再试
	 */
	public static boolean migrateLegacyBinding(Minecraft client) {
		try {
			InputConstants.Key bound = KeyMappingHelper.getBoundKeyOf(TIMELINE);
			if (bound != null && bound.getType() == InputConstants.Type.KEYSYM
					&& bound.getValue() == InputConstants.KEY_M) {
				TIMELINE.setKey(InputConstants.Type.KEYSYM.getOrCreate(InputConstants.KEY_EQUALS));
				client.options.save();
			}
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/**
	 * 每 tick 调一次，返回「这一下是不是该开关时间轴」。
	 *
	 * <p>不用 {@link KeyMapping#consumeClick()} 当开关信号：界面打开时 MC 不会给普通
	 * 快捷键累计点击，而系统按键重复又会在界面关闭后连着发一串 click，
	 * 长按绑定的键就会「开→关→开」来回跳。这里直接读 GLFW 的物理按键状态取按下沿，
	 * 顺带处理「按下并抬起都发生在同一 tick 内」的极短点击。</p>
	 */
	public static boolean pollToggle(Minecraft client) {
		boolean clicked = false;
		while (TIMELINE.consumeClick()) clicked = true; // 丢掉 MC 累计的点击
		boolean down = rawDown(client);
		boolean press = (down && !held) || (clicked && !down && !held);
		held = down;
		return press;
	}

	/** 读实际绑定的键（支持玩家改键到键盘或鼠标），不受 KeyMapping.releaseAll() 影响 */
	private static boolean rawDown(Minecraft client) {
		try {
			InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(TIMELINE);
			if (key == null) return false;
			if (key.getType() == InputConstants.Type.MOUSE) {
				return GLFW.glfwGetMouseButton(client.getWindow().handle(), key.getValue()) == GLFW.GLFW_PRESS;
			}
			return InputConstants.isKeyDown(client.getWindow(), key.getValue());
		} catch (Throwable ignored) {
			return false;
		}
	}
}
