package a6a.dr.cu.sound;

import a6a.dr.cu.CuConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
	public static final Logger LOGGER = LoggerFactory.getLogger("Cu/Sound");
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
		if (BuiltInRegistries.SOUND_EVENT.containsKey(MENTION_ID)) {
			LOGGER.info("提示音事件已存在，跳过注册: {}", MENTION_ID);
			return;
		}
		Registry.register(BuiltInRegistries.SOUND_EVENT, MENTION_ID, MENTION);
		LOGGER.info("提示音事件已注册: {}（资源需为 assets/cu/sounds/mention.ogg）", MENTION_ID);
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
		SoundEvent registered = BuiltInRegistries.SOUND_EVENT.get(location).map(Holder::value).orElse(null);
		/* 已注册的（原版 / 其它模组）直接用注册表里的实例，
		   自己 new 出来的实例没有绑定 holder，播放时会变成 empty soundEvent。 */
		return registered != null ? registered : SoundEvent.createVariableRangeEvent(location);
	}

	/**
	 * 响一声提示音。
	 *
	 * <p>必须传 {@link Holder} 而不是裸 {@link SoundEvent}：{@code forUI(SoundEvent)} 内部要靠注册表
	 * 把事件包成 holder，查不到就静默不播。</p>
	 */
	public static void play(float volume) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) return;
		CuConfig cfg = a6a.dr.client.CuClient.config;
		SoundEvent event = resolve(cfg == null ? null : cfg.mentionSoundId);
		Holder<SoundEvent> holder = BuiltInRegistries.SOUND_EVENT.wrapAsHolder(event);
		LOGGER.info("播放提示音: id={} volume={} holderBound={}",
				event.location(), volume, holder.isBound());
		mc.getSoundManager().play(
				SimpleSoundInstance.forUI(holder, volume));
	}

	/** 用于调试：当前声音类别音量，帮助判断「没声音」是不是被 UI 音量压成 0 */
	public static float uiVolume() {
		Minecraft mc = Minecraft.getInstance();
		return mc == null ? -1f : mc.options.getSoundSourceVolume(SoundSource.MASTER);
	}
}
