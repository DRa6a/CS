package a6a.dr.si.web;

import a6a.dr.Si;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网页设置的跨设备同步：按玩家名存一份任意 JSON（主题、解析设置、字号……）。
 *
 * <p>文件在 {@code config/si/web-settings.json}。服务端不解释 JSON 内容，
 * 前端发全量、服务端整体替换，老字段不兼容的问题由前端自己处理。</p>
 */
public final class WebSettingsStore {
	/** 空设置也返回一个对象，前端不用判空 */
	public record Settings(JsonObject json, long updatedAt) {
	}

	private final Path file;
	private final Map<String, Settings> data = new ConcurrentHashMap<>();
	private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public WebSettingsStore(Path file) {
		this.file = file;
		load();
	}

	private static String key(String name) {
		return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
	}

	public synchronized Settings get(String name) {
		Settings found = data.get(key(name));
		if (found == null) return new Settings(new JsonObject(), 0L);
		return new Settings(found.json().deepCopy(), found.updatedAt());
	}

	/** 整体替换，返回写入后的时间戳 */
	public synchronized long put(String name, JsonObject settings) {
		long updatedAt = System.currentTimeMillis();
		data.put(key(name), new Settings(settings == null ? new JsonObject() : settings.deepCopy(), updatedAt));
		save();
		return updatedAt;
	}

	private void load() {
		if (!Files.exists(file)) return;
		try {
			JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) return;
			for (Map.Entry<String, JsonElement> entry : parsed.getAsJsonObject().entrySet()) {
				if (!entry.getValue().isJsonObject()) continue;
				JsonObject value = entry.getValue().getAsJsonObject();
				long updatedAt = value.has("updatedAt") && value.get("updatedAt").isJsonPrimitive()
						? value.get("updatedAt").getAsLong() : 0L;
				JsonObject json = value.has("settings") && value.get("settings").isJsonObject()
						? value.getAsJsonObject("settings").deepCopy() : new JsonObject();
				data.put(key(entry.getKey()), new Settings(json, updatedAt));
			}
		} catch (Exception e) {
			Si.LOGGER.warn("读取网页设置失败: {}", file, e);
		}
	}

	private void save() {
		try {
			Files.createDirectories(file.getParent());
			JsonObject root = new JsonObject();
			for (Map.Entry<String, Settings> entry : data.entrySet()) {
				JsonObject value = new JsonObject();
				value.addProperty("updatedAt", entry.getValue().updatedAt());
				value.add("settings", entry.getValue().json());
				root.add(entry.getKey(), value);
			}
			Path tmp = file.resolveSibling("web-settings.json.tmp");
			Files.writeString(tmp, gson.toJson(root), StandardCharsets.UTF_8);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			Si.LOGGER.warn("保存网页设置失败", e);
		}
	}
}
