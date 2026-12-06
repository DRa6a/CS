package a6a.dr.cu.mention;

import a6a.dr.client.CuClient;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 网页在线玩家的头像纹理。
 *
 * <p>网页玩家没有 MC 的 {@code PlayerInfo}，原版皮肤解析拿不到他们，
 * 所以直接从皮肤站（默认 LittleSkin，和网页端一致）拉头像，裁成 8×8 的头部放进
 * 64×64 皮肤纹理的头部区域，再交给 {@code PlayerFaceExtractor} 绘制。
 * 下载在线程池里做，纹理注册回到主线程；失败时回退默认皮肤。</p>
 */
public final class WebSkinTextures {
	private static final Logger LOGGER = LoggerFactory.getLogger("Cu/WebSkin");
	private static final String DEFAULT_URL = "https://littleskin.cn/avatar/player/{name}?size=96";
	private static final Identifier DEFAULT = DefaultPlayerSkin.getDefaultTexture();

	private static final Map<String, Identifier> CACHE = new ConcurrentHashMap<>();
	private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
	private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
	private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "cu-web-skin");
		t.setDaemon(true);
		return t;
	});
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5)).build();

	private WebSkinTextures() {
	}

	/** 取头像纹理：没加载好时先返回默认皮肤，加载完成后下一帧自动换成真人头像 */
	public static Identifier get(String name) {
		if (name == null || name.isBlank()) return DEFAULT;
		String key = name.toLowerCase(Locale.ROOT);
		Identifier cached = CACHE.get(key);
		if (cached != null) return cached;
		if (FAILED.contains(key)) return DEFAULT;
		if (IN_FLIGHT.add(key)) {
			String url = buildUrl(name);
			CompletableFuture.supplyAsync(() -> {
				try {
					return fetch(url);
				} catch (Exception e) {
					LOGGER.debug("网页玩家 {} 头像下载失败: {}", name, e.getMessage());
					FAILED.add(key);
					IN_FLIGHT.remove(key);
					return null;
				}
			}, POOL).thenAccept(bytes -> {
				if (bytes == null) return;
				Minecraft.getInstance().execute(() -> apply(key, name, bytes));
			});
		}
		return DEFAULT;
	}

	private static String buildUrl(String name) {
		String template = CuClient.config == null ? null : CuClient.config.webAvatarUrl;
		if (template == null || template.isBlank() || !template.contains("{name}")) template = DEFAULT_URL;
		return template.replace("{name}", URLEncoder.encode(name, StandardCharsets.UTF_8))
				.replace("{uuid}", "");
	}

	private static byte[] fetch(String url) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(6))
				.header("User-Agent", "Mozilla/5.0 (CuMod web avatar)")
				.GET().build();
		HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
		if (response.statusCode() / 100 != 2) throw new IllegalStateException("HTTP " + response.statusCode());
		return response.body();
	}

	/** 主线程：把头像缩放进 64×64 皮肤的头部区域并注册纹理 */
	private static void apply(String key, String name, byte[] bytes) {
		try {
			NativeImage src = NativeImage.read(new ByteArrayInputStream(bytes));
			try {
				NativeImage skin = new NativeImage(NativeImage.Format.RGBA, 64, 64, false);
				skin.fillRect(0, 0, 64, 64, 0);
				int sw = src.getWidth();
				int sh = src.getHeight();
				for (int y = 0; y < 8; y++) {
					for (int x = 0; x < 8; x++) {
						int sx = Math.min(sw - 1, x * sw / 8);
						int sy = Math.min(sh - 1, y * sh / 8);
						skin.setPixel(8 + x, 8 + y, src.getPixel(sx, sy));
					}
				}
				DynamicTexture texture = new DynamicTexture(() -> "cu-web-" + name, skin);
				texture.upload();
				Identifier id = Identifier.fromNamespaceAndPath("cu",
						"webface/" + Integer.toHexString(key.hashCode() & 0x7fffffff));
				Minecraft.getInstance().getTextureManager().register(id, texture);
				CACHE.put(key, id);
			} finally {
				src.close();
			}
		} catch (Exception e) {
			LOGGER.debug("网页玩家 {} 头像纹理处理失败: {}", name, e.getMessage());
			FAILED.add(key);
		} finally {
			IN_FLIGHT.remove(key);
		}
	}
}
