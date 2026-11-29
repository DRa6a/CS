package a6a.dr.cu.sound;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

/**
 * 提示音。
 *
 * <p>用模组自己的声音事件 {@code cu:mention}（见 {@code assets/cu/sounds.json}）而不是直接播原版音效，
 * 这样**资源包**只要覆盖 {@code assets/cu/sounds.json}（或把里面的文件换成自己的 ogg）就能换掉提示音，
 * 不用改模组、不用改配置。</p>
 *
 * <p>配置里的 {@code mentionSoundId} 也能指向任意已注册的声音 id（原版或别的模组/资源包），
 * 解析不出来时回落到内置的 {@code cu:mention}。</p>
 */
public final class CuSounds {
	/** 内置提示音 id */
	public static final String DEFAULT_MENTION_ID = "cu:mention";
	public static final Identifier MENTION_ID = Identifier.fromNamespaceAndPath("cu", "mention");
	public static final SoundEvent MENTION = SoundEvent.createVariableRangeEvent(MENTION_ID);

	private CuSounds() {
	}

	/**
	 * 注册内置提示音。必须在客户端初始化阶段调用：
	 * 光有 {@code assets/cu/sounds.json} 不够，SoundEvent 没进注册表时播放会报
	 * {@code Unable to play empty soundEvent: cu:mention}。
	 */
	public static void register() {
		Registry.register(BuiltInRegistries.SOUND_EVENT, MENTION_ID, MENTION);
	}

	/** 把配置里的声音 id 解析成可播放的事件 */
	public static SoundEvent resolve(String id) {
		if (id == null || id.isBlank()) return MENTION;
		Identifier location;
		try {
			location = Identifier.tryParse(id.trim());
		} catch (Exception e) {
			return MENTION;
		}
		if (location == null) return MENTION;
		if (location.equals(MENTION_ID)) return MENTION;
		return SoundEvent.createVariableRangeEvent(location);
	}
}
