package a6a.dr.si.music;

import a6a.dr.Si;
import a6a.dr.si.util.TtlCache;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 网易云检索 / 登录 / 播放地址解析。
 *
 * <p>没有绑定账号时走「外链」（只有免费歌能放）；
 * 绑定网易云账号后，搜索带 Cookie，播放地址改用 v1 接口，VIP 歌曲也能拿到真实音频。</p>
 */
public final class MusicService {
	public record Song(long id, String name, String artist, String album, long durationMs, String cover, int fee) {
	}

	/** 歌单摘要（搜索结果 / 详情头部） */
	public record Playlist(long id, String name, String cover, int trackCount, String creator,
						   long playCount, String description) {
	}

	/** 歌单详情：头部信息 + 前若干首（网易云只给前 1000 首，这里再截一次） */
	public record PlaylistDetail(Playlist playlist, List<Song> songs) {
	}

	/** 我喜欢的音乐：当前窗口内的歌曲 */
	public record Liked(List<Song> songs, int offset) {
	}

	public record Probe(boolean ok, int status, String contentType, long length, String finalUrl, String error) {
	}

	public record Profile(String musicU, String nickname, long uid) {
	}

	/** 扫码状态：800 过期 / 801 等待扫码 / 802 待确认 / 803 成功 */
	public record QrState(int code, String message, Profile profile) {
	}

	/**
	 * 单首歌的可播性：code 200 可播 / -110 需要登录 / 404 无版权。
	 *
	 * <p>{@code timeMs} 是接口返回的音频实际时长，{@code trial} 表示这只是试听片段。
	 * 网易云对付费/无版权歌曲会返回 <b>code 200 + url + freeTrialInfo</b>，
	 * 也就是说「有地址」并不等于「能听完整首」，必须单独判断，否则网页会播 30 秒就断。</p>
	 */
	public record Resolved(long id, int code, String url, int fee, long timeMs, boolean trial) {
		public boolean playable() {
			return url != null && !url.isBlank();
		}

		/** 完整可播（不是试听片段） */
		public boolean full() {
			return playable() && !trial;
		}

		public boolean needLogin() {
			return code == -110;
		}
	}

	private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
			+ "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
	private static final String BASE_COOKIE = "os=pc; appver=2.10.13; osver=Microsoft-Windows-10; deviceId=si-mod";
	private static final String OUTER = "https://music.163.com/song/media/outer/url?id=";

	private final int timeoutMs;

	/**
	 * 三层缓存，挡住重复的外网往返：
	 * <ul>
	 *   <li>搜索结果：关键词命中率最高（前端边打字边搜）</li>
	 *   <li>播放地址：按歌曲 id 存，TTL 短一些——地址是带签名会过期的</li>
	 *   <li>可播探测：同一个链接反复点歌不用每次都发 Range 请求</li>
	 * </ul>
	 */
	private final TtlCache<String, List<Song>> searchCache = new TtlCache<>(128, 5 * 60_000L);
	private final TtlCache<String, Resolved> resolveCache = new TtlCache<>(512, 3 * 60_000L);
	private final TtlCache<String, Probe> probeCache = new TtlCache<>(256, 3 * 60_000L);
	private final TtlCache<String, List<Playlist>> playlistSearchCache = new TtlCache<>(64, 5 * 60_000L);
	private final TtlCache<String, PlaylistDetail> playlistCache = new TtlCache<>(32, 5 * 60_000L);
	/** 我喜欢的音乐：短缓存，刚点过赞的能马上看到 */
	private final TtlCache<String, Liked> likedCache = new TtlCache<>(16, 60_000L);

	public MusicService() {
		this(10);
	}

	public MusicService(int timeoutSeconds) {
		this.timeoutMs = Math.max(3, timeoutSeconds) * 1000;
	}

	// ---------------------------------------------------------------- 搜索

	public List<Song> search(String keyword, int limit) throws IOException {
		return search(keyword, limit, null);
	}

	public List<Song> search(String keyword, int limit, String musicU) throws IOException {
		String query = keyword == null ? "" : keyword.trim();
		if (query.isEmpty()) return List.of();
		int size = Math.min(Math.max(limit, 1), 50);

		// 搜索结果本身和 Cookie 无关，但绑定与否会影响返回的曲库，分开存
		String cacheKey = query.toLowerCase(Locale.ROOT) + "|" + size
				+ (musicU == null || musicU.isBlank() ? "|anon" : "|bound");
		List<Song> cached = searchCache.get(cacheKey);
		if (cached != null) return cached;

		String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);

		Map<String, String> headers = musicHeaders(musicU);

		List<String> endpoints = List.of(
				"https://music.163.com/api/search/get/web?csrf_token=&s=" + encoded
						+ "&type=1&offset=0&total=true&limit=" + size,
				"https://music.163.com/api/search/get?s=" + encoded
						+ "&type=1&offset=0&limit=" + size
		);

		IOException last = null;
		for (String endpoint : endpoints) {
			try {
				Response response = request(endpoint, "GET", headers, 3, 4 * 1024 * 1024);
				if (response.status != 200) throw new IOException("HTTP " + response.status);
				List<Song> songs = parseSongs(new String(response.body, StandardCharsets.UTF_8));
				if (songs != null) {
					songs = fillCovers(songs, musicU);
					searchCache.put(cacheKey, songs);
					return songs;
				}
			} catch (IOException e) {
				last = e;
			}
		}
		throw last != null ? last : new IOException("网易云没有返回可解析的数据");
	}

	/**
	 * 搜索结果里的 album 只有 {@code picId}，没有 {@code picUrl}，
	 * 直接用它拼封面链接要网易那套加密算法；补一次 song/detail 拿现成地址最省事。
	 */
	private List<Song> fillCovers(List<Song> songs, String musicU) {
		boolean missing = false;
		for (Song song : songs) {
			if (song.cover() == null || song.cover().isBlank()) {
				missing = true;
				break;
			}
		}
		if (!missing) return songs;
		try {
			List<Long> ids = new ArrayList<>(songs.size());
			for (Song song : songs) ids.add(song.id());
			Map<Long, Song> byId = new HashMap<>();
			for (Song song : songsByIds(ids, musicU)) byId.put(song.id(), song);
			List<Song> merged = new ArrayList<>(songs.size());
			for (Song song : songs) {
				Song detail = byId.get(song.id());
				if (detail == null || detail.cover() == null || detail.cover().isBlank()) {
					merged.add(song);
				} else {
					merged.add(new Song(song.id(), song.name(), song.artist(), song.album(),
							song.durationMs(), detail.cover(), song.fee()));
				}
			}
			return merged;
		} catch (IOException e) {
			Si.LOGGER.debug("补封面失败: {}", e.toString());
			return songs;
		}
	}

	private List<Song> parseSongs(String body) {
		if (body == null || body.isBlank()) return null;
		try {
			JsonObject root = JsonParser.parseString(body).getAsJsonObject();
			if (!root.has("result") || root.get("result").isJsonNull()) return null;
			JsonObject result = root.getAsJsonObject("result");
			JsonArray songs = result.has("songs") && !result.get("songs").isJsonNull()
					? result.getAsJsonArray("songs")
					: null;
			if (songs == null) return null;
			List<Song> list = new ArrayList<>(songs.size());
			for (JsonElement element : songs) {
				if (!element.isJsonObject()) continue;
				JsonObject song = element.getAsJsonObject();
				long id = song.has("id") ? song.get("id").getAsLong() : 0L;
				if (id == 0L) continue;
				String name = string(song, "name", "未知歌曲");

				StringBuilder artists = new StringBuilder();
				if (song.has("artists") && song.get("artists").isJsonArray()) {
					for (JsonElement artist : song.getAsJsonArray("artists")) {
						if (!artist.isJsonObject()) continue;
						if (artists.length() > 0) artists.append(" / ");
						artists.append(string(artist.getAsJsonObject(), "name", "未知歌手"));
					}
				}
				if (artists.length() == 0) artists.append("未知歌手");

				String album = "";
				String cover = null;
				if (song.has("album") && song.get("album").isJsonObject()) {
					JsonObject albumObject = song.getAsJsonObject("album");
					album = string(albumObject, "name", "");
					cover = string(albumObject, "picUrl", null);
				}
				long duration = song.has("duration") ? song.get("duration").getAsLong() : 0L;
				int fee = song.has("fee") ? song.get("fee").getAsInt() : 0;
				list.add(new Song(id, name, artists.toString(), album, duration, cover, fee));
			}
			return list;
		} catch (Exception e) {
			Si.LOGGER.debug("解析搜索结果失败: {}", e.toString());
			return null;
		}
	}

	private static String string(JsonObject object, String key, String fallback) {
		if (object.has(key) && !object.get(key).isJsonNull()) {
			try {
				return object.get(key).getAsString();
			} catch (Exception ignored) {
				return fallback;
			}
		}
		return fallback;
	}

	// ------------------------------------------------------------ 歌单

	/** 搜歌单（网易云 type=1000） */
	public List<Playlist> searchPlaylists(String keyword, int limit, String musicU) throws IOException {
		String query = keyword == null ? "" : keyword.trim();
		if (query.isEmpty()) return List.of();
		int size = Math.min(Math.max(limit, 1), 50);
		String cacheKey = query.toLowerCase(Locale.ROOT) + "|" + size + cookieTag(musicU);
		List<Playlist> cached = playlistSearchCache.get(cacheKey);
		if (cached != null) return cached;

		String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
		Map<String, String> headers = musicHeaders(musicU);
		List<String> endpoints = List.of(
				"https://music.163.com/api/search/get/web?csrf_token=&s=" + encoded
						+ "&type=1000&offset=0&total=true&limit=" + size,
				"https://music.163.com/api/search/get?s=" + encoded
						+ "&type=1000&offset=0&limit=" + size
		);

		IOException last = null;
		for (String endpoint : endpoints) {
			try {
				Response response = request(endpoint, "GET", headers, 3, 4 * 1024 * 1024);
				if (response.status != 200) throw new IOException("HTTP " + response.status);
				List<Playlist> playlists = parsePlaylists(new String(response.body, StandardCharsets.UTF_8));
				if (playlists != null) {
					playlistSearchCache.put(cacheKey, playlists);
					return playlists;
				}
			} catch (IOException e) {
				last = e;
			}
		}
		throw last != null ? last : new IOException("网易云没有返回可解析的歌单");
	}

	private List<Playlist> parsePlaylists(String body) {
		JsonObject root = parse(body);
		if (root == null || !root.has("result") || !root.get("result").isJsonObject()) return null;
		JsonObject result = root.getAsJsonObject("result");
		if (!result.has("playlists") || !result.get("playlists").isJsonArray()) return null;
		List<Playlist> list = new ArrayList<>();
		for (JsonElement element : result.getAsJsonArray("playlists")) {
			if (!element.isJsonObject()) continue;
			Playlist playlist = playlistOf(element.getAsJsonObject());
			if (playlist.id() > 0) list.add(playlist);
		}
		return list;
	}

	/** 歌单详情（含前若干首歌） */
	public PlaylistDetail playlistDetail(long id, String musicU, int limit) throws IOException {
		if (id <= 0) throw new IOException("缺少歌单 id");
		int keep = Math.min(Math.max(limit, 1), 500);
		String cacheKey = id + "|" + keep + cookieTag(musicU);
		PlaylistDetail cached = playlistCache.get(cacheKey);
		if (cached != null) return cached;

		// v6 给的数据最全，老接口兜底（个别歌单只有其中一个能拿到）
		List<String> endpoints = List.of(
				"https://music.163.com/api/v6/playlist/detail?id=" + id + "&n=1000&s=0",
				"https://music.163.com/api/playlist/detail?id=" + id
		);
		IOException last = null;
		for (String endpoint : endpoints) {
			try {
				Response response = request(endpoint, "GET", musicHeaders(musicU), 3, 8 * 1024 * 1024);
				if (response.status != 200) throw new IOException("HTTP " + response.status);
				PlaylistDetail detail = parsePlaylistDetail(new String(response.body, StandardCharsets.UTF_8), keep);
				if (detail != null) {
					playlistCache.put(cacheKey, detail);
					return detail;
				}
			} catch (IOException e) {
				last = e;
			}
		}
		throw last != null ? last : new IOException("歌单不存在或无权访问");
	}

	private PlaylistDetail parsePlaylistDetail(String body, int limit) {
		JsonObject root = parse(body);
		if (root == null) return null;
		JsonObject object = null;
		if (root.has("playlist") && root.get("playlist").isJsonObject()) {
			object = root.getAsJsonObject("playlist");
		} else if (root.has("result") && root.get("result").isJsonObject()) {
			object = root.getAsJsonObject("result");
		}
		if (object == null) return null;
		Playlist playlist = playlistOf(object);
		if (playlist.id() <= 0) return null;
		JsonArray tracks = object.has("tracks") && object.get("tracks").isJsonArray()
				? object.getAsJsonArray("tracks")
				: new JsonArray();
		List<Song> songs = parseTracks(tracks);
		if (songs.size() > limit) songs = new ArrayList<>(songs.subList(0, limit));
		return new PlaylistDetail(playlist, songs);
	}

	/**
	 * 我喜欢的音乐。
	 *
	 * <p>like/get 只回 id 列表，歌曲信息要再查一次 song/detail；
	 * 没有绑定账号时这里会抛异常，由调用方转成 400。</p>
	 */
	public Liked likedSongs(String musicU, long uid, int limit, int offset) throws IOException {
		if (musicU == null || musicU.isBlank()) throw new IOException("还没有绑定网易云账号");
		if (uid <= 0) throw new IOException("缺少网易云 uid，请重新绑定一次账号");
		int size = Math.min(Math.max(limit, 1), 200);
		int skip = Math.max(offset, 0);

		String cacheKey = uid + "|" + size + "|" + skip + cookieTag(musicU);
		Liked cached = likedCache.get(cacheKey);
		if (cached != null) return cached;

		String url = "https://music.163.com/api/song/like/get?uid=" + uid
				+ "&limit=" + size + "&offset=" + skip;
		Response response = request(url, "GET", musicHeaders(musicU), 3, 2 * 1024 * 1024);
		if (response.status != 200) throw new IOException("HTTP " + response.status);
		JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
		if (root == null) throw new IOException("网易云返回异常");
		int code = root.has("code") ? root.get("code").getAsInt() : 200;
		if (code != 200) throw new IOException("读取喜欢的音乐失败（code " + code + "），登录态可能已过期");

		JsonArray ids = root.has("ids") && root.get("ids").isJsonArray()
				? root.getAsJsonArray("ids")
				: new JsonArray();
		List<Long> idList = new ArrayList<>(ids.size());
		for (JsonElement element : ids) {
			try {
				long id = element.getAsLong();
				if (id > 0) idList.add(id);
			} catch (Exception ignored) {
			}
		}
		List<Song> songs = idList.isEmpty() ? List.of() : songsByIds(idList, musicU);
		Liked liked = new Liked(songs, skip);
		likedCache.put(cacheKey, liked);
		return liked;
	}

	/** 按 id 批量取歌曲详情，200 首一批 */
	public List<Song> songsByIds(List<Long> ids, String musicU) throws IOException {
		List<Song> songs = new ArrayList<>(ids.size());
		int batch = 200;
		for (int start = 0; start < ids.size(); start += batch) {
			List<Long> slice = ids.subList(start, Math.min(ids.size(), start + batch));
			StringBuilder param = new StringBuilder();
			for (Long id : slice) {
				if (param.length() > 0) param.append(',');
				param.append(id);
			}
			String url = "https://music.163.com/api/song/detail?ids=%5B" + param + "%5D";
			Response response = request(url, "GET", musicHeaders(musicU), 3, 8 * 1024 * 1024);
			if (response.status != 200) throw new IOException("HTTP " + response.status);
			JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
			if (root == null || !root.has("songs") || !root.get("songs").isJsonArray()) continue;
			songs.addAll(parseTracks(root.getAsJsonArray("songs")));
		}
		return songs;
	}

	/**
	 * 解析歌曲数组，兼容两套字段名：
	 * v3 / v6 用 {@code ar / al / dt}，老的搜索接口用 {@code artists / album / duration}。
	 */
	private List<Song> parseTracks(JsonArray array) {
		List<Song> list = new ArrayList<>(array.size());
		for (JsonElement element : array) {
			if (!element.isJsonObject()) continue;
			JsonObject song = element.getAsJsonObject();
			long id = longOf(song, "id");
			if (id <= 0) continue;

			StringBuilder artists = new StringBuilder();
			JsonArray artistArray = song.has("ar") && song.get("ar").isJsonArray()
					? song.getAsJsonArray("ar")
					: (song.has("artists") && song.get("artists").isJsonArray()
					? song.getAsJsonArray("artists") : null);
			if (artistArray != null) {
				for (JsonElement artist : artistArray) {
					if (!artist.isJsonObject()) continue;
					if (artists.length() > 0) artists.append(" / ");
					artists.append(string(artist.getAsJsonObject(), "name", "未知歌手"));
				}
			}
			if (artists.length() == 0) artists.append("未知歌手");

			String album = "";
			String cover = null;
			JsonObject albumObject = song.has("al") && song.get("al").isJsonObject()
					? song.getAsJsonObject("al")
					: (song.has("album") && song.get("album").isJsonObject()
					? song.getAsJsonObject("album") : null);
			if (albumObject != null) {
				album = string(albumObject, "name", "");
				cover = string(albumObject, "picUrl", null);
			}

			long duration = song.has("dt") ? longOf(song, "dt") : longOf(song, "duration");
			int fee = song.has("fee") ? song.get("fee").getAsInt() : 0;
			list.add(new Song(id, string(song, "name", "未知歌曲"), artists.toString(), album, duration, cover, fee));
		}
		return list;
	}

	private static Playlist playlistOf(JsonObject object) {
		String creator = object.has("creator") && object.get("creator").isJsonObject()
				? string(object.getAsJsonObject("creator"), "nickname", "")
				: "";
		int trackCount = object.has("trackCount") && !object.get("trackCount").isJsonNull()
				? object.get("trackCount").getAsInt() : 0;
		return new Playlist(
				longOf(object, "id"),
				string(object, "name", "未命名歌单"),
				string(object, "coverImgUrl", null),
				trackCount,
				creator,
				longOf(object, "playCount"),
				string(object, "description", "")
		);
	}

	// -------------------------------------------------------------- 账号

	/** 手机号 + 密码登录，返回 MUSIC_U Cookie 与昵称 */
	public Profile login(String phone, String password) throws IOException {
		String json = "{\"phone\":\"" + escape(phone) + "\",\"password\":\"" + escape(password)
				+ "\",\"countrycode\":\"86\",\"csrf_token\":\"\",\"rememberLogin\":\"true\"}";
		Map<String, String> form = WeApi.encrypt(json);
		String body = "params=" + URLEncoder.encode(form.get("params"), StandardCharsets.UTF_8)
				+ "&encSecKey=" + URLEncoder.encode(form.get("encSecKey"), StandardCharsets.UTF_8);

		Response response = postForm("https://music.163.com/weapi/login/cellphone?csrf_token=", body, null);
		String text = new String(response.body, StandardCharsets.UTF_8);
		JsonObject root = parse(text);
		if (root == null) {
			throw new IOException("网易云返回异常，请稍后重试");
		}
		int code = root.has("code") ? root.get("code").getAsInt() : -1;
		if (code != 200) {
			throw new IOException(loginError(code, root));
		}
		String musicU = extractMusicU(response.setCookie);
		if (musicU == null) {
			throw new IOException("登录成功但没有拿到 Cookie，请改用粘贴 Cookie 的方式");
		}
		String nickname = root.has("profile") && root.get("profile").isJsonObject()
				? string(root.getAsJsonObject("profile"), "nickname", "网易云用户")
				: "网易云用户";
		long uid = root.has("account") && root.get("account").isJsonObject()
				? longOf(root.getAsJsonObject("account"), "id")
				: 0L;
		return new Profile(musicU, nickname, uid);
	}

	// -------------------------------------------------------------- 扫码

	/** 申请一个扫码登录的 key */
	public String qrKey() throws IOException {
		Response response = request("https://music.163.com/api/login/qrcode/unikey?type=1", "POST",
				musicHeaders(null), 3, 64 * 1024, "");
		JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
		if (root == null || !root.has("unikey") || root.get("unikey").isJsonNull()) {
			throw new IOException("获取二维码失败，请稍后重试");
		}
		return root.get("unikey").getAsString();
	}

	/** 轮询扫码状态，803 时返回登录态 */
	public QrState qrPoll(String key) throws IOException {
		if (key == null || key.isBlank()) throw new IOException("缺少 key");
		String url = "https://music.163.com/api/login/qrcode/client/login?key="
				+ URLEncoder.encode(key, StandardCharsets.UTF_8) + "&type=1";
		Response response = request(url, "GET", musicHeaders(null), 3, 256 * 1024);
		JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
		int code = root != null && root.has("code") ? root.get("code").getAsInt() : -1;
		String message = root != null && root.has("message") && !root.get("message").isJsonNull()
				? root.get("message").getAsString()
				: "";
		if (code == 803) {
			String musicU = extractMusicU(response.setCookie);
			if (musicU == null) {
				return new QrState(803, "授权成功但没有拿到 Cookie", null);
			}
			Profile profile = profile(musicU);
			if (profile == null) profile = new Profile(musicU, "网易云用户", 0L);
			return new QrState(803, "登录成功", profile);
		}
		return new QrState(code, message, null);
	}

	/** 校验 MUSIC_U 是否有效，无效返回 null */
	public Profile profile(String musicU) {		if (musicU == null || musicU.isBlank()) return null;
		try {
			Response response = request("https://music.163.com/api/nuser/account/get", "GET",
					musicHeaders(musicU), 3, 512 * 1024);
			JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
			if (root == null || !root.has("account") || root.get("account").isJsonNull()) return null;
			JsonObject account = root.getAsJsonObject("account");
			JsonObject profile = root.has("profile") && root.get("profile").isJsonObject()
					? root.getAsJsonObject("profile")
					: new JsonObject();
			String nickname = string(profile, "nickname", "网易云用户");
			return new Profile(musicU, nickname, longOf(account, "id"));
		} catch (Exception e) {
			return null;
		}
	}

	private static String loginError(int code, JsonObject root) {
		String message = root.has("message") && !root.get("message").isJsonNull()
				? root.get("message").getAsString()
				: (root.has("msg") && !root.get("msg").isJsonNull() ? root.get("msg").getAsString() : "");
		return switch (code) {
			case 501 -> "账号不存在";
			case 502 -> "密码错误";
			case 400 -> message.isEmpty() ? "请求格式有误" : message;
			case 10004 -> "网易云风控拦截（" + message + "），请改用「粘贴 Cookie」方式";
			case 8810 -> "需要短信验证，请改用「粘贴 Cookie」方式";
			default -> (message.isEmpty() ? "登录失败" : message) + "（code " + code + "）";
		};
	}

	private static String extractMusicU(String setCookie) {
		if (setCookie == null) return null;
		for (String part : setCookie.split("\n")) {
			String trimmed = part.trim();
			int index = trimmed.indexOf("MUSIC_U=");
			if (index < 0) continue;
			String value = trimmed.substring(index + "MUSIC_U=".length());
			int end = value.indexOf(';');
			if (end >= 0) value = value.substring(0, end);
			value = value.trim();
			if (!value.isEmpty()) return value;
		}
		return null;
	}

	// ------------------------------------------------------------ 播放地址

	public String outerUrl(long songId) {
		return OUTER + songId + ".mp3";
	}

	/** 绑定账号后走 v1 接口，能拿到 VIP 歌曲的真实地址；拿不到返回 null */
	public String resolveUrl(long songId, String musicU) {
		Resolved resolved = resolveUrls(List.of(songId), musicU).get(songId);
		return resolved == null || !resolved.playable() ? null : resolved.url();
	}

	/**
	 * 批量解析播放地址（一次请求查多首），用于在搜索结果里直接标出能不能播。
	 *
	 * <p>命中缓存的 id 不再发出去；点歌时 {@link #resolveUrl} 也能直接复用搜索结果里拿到的地址。</p>
	 *
	 * @param musicU 绑定后的 MUSIC_U；匿名传 null
	 */
	public Map<Long, Resolved> resolveUrls(Collection<Long> ids, String musicU) {
		Map<Long, Resolved> result = new LinkedHashMap<>();
		if (ids == null || ids.isEmpty()) return result;

		String tag = cookieTag(musicU);
		LinkedHashSet<Long> missing = new LinkedHashSet<>();
		for (Long id : ids) {
			if (id == null || id <= 0) continue;
			Resolved cached = resolveCache.get(id + tag);
			if (cached != null) {
				result.put(id, cached);
			} else {
				missing.add(id);
			}
		}
		if (missing.isEmpty()) return result;

		StringBuilder list = new StringBuilder();
		for (Long id : missing) {
			if (list.length() > 0) list.append(',');
			list.append(id);
			if (list.length() > 900) break;
		}
		if (list.length() == 0) return result;
		try {
			String url = "https://music.163.com/api/song/enhance/player/url/v1?ids=%5B" + list
					+ "%5D&level=exhigh&encodeType=mp3";
			Response response = request(url, "GET", musicHeaders(musicU), 3, 512 * 1024);
			JsonObject root = parse(new String(response.body, StandardCharsets.UTF_8));
			if (root == null || !root.has("data") || !root.get("data").isJsonArray()) return result;
			for (JsonElement element : root.getAsJsonArray("data")) {
				if (!element.isJsonObject()) continue;
				JsonObject item = element.getAsJsonObject();
				long id = longOf(item, "id");
				if (id <= 0) continue;
				int code = item.has("code") ? item.get("code").getAsInt() : -1;
				String resolvedUrl = string(item, "url", null);
				int fee = item.has("fee") ? item.get("fee").getAsInt() : 0;
				long timeMs = longOf(item, "time");
				/* 试听片段的两种标志：
				   1) freeTrialInfo 非空 —— 网易云自己标了「这是试用段」；
				   2) 返回时长不到 60 秒 —— 正常歌曲不会这么短，试听段一般是 30~47 秒。
				   （免费/无版权歌曲这两个都不成立，time 就是整首时长。） */
				boolean trial = (item.has("freeTrialInfo") && !item.get("freeTrialInfo").isJsonNull())
						|| (timeMs > 0L && timeMs < 60_000L);
				Resolved resolved = new Resolved(id, code, resolvedUrl, fee, timeMs, trial);
				result.put(id, resolved);
				resolveCache.put(id + tag, resolved);
			}
		} catch (Exception e) {
			Si.LOGGER.debug("批量解析播放地址失败: {}", e.toString());
		}
		return result;
	}

	/** 缓存键里区分「有没有绑定账号」，避免匿名用户把 VIP 用户的结果覆盖掉 */
	private static String cookieTag(String musicU) {
		if (musicU == null || musicU.isBlank()) return "@anon";
		return "@" + Integer.toHexString(musicU.hashCode());
	}

	/** 探测地址是否真的能拿到音频，避免推给客户端一个 404。 */
	public Probe probe(String url) {
		if (url == null || url.isBlank()) {
			return new Probe(false, 0, null, 0, null, "地址为空");
		}
		Probe cached = probeCache.get(url);
		if (cached != null) return cached;
		try {
			Response response = request(url, "GET", Map.of(
					"User-Agent", UA,
					"Referer", "https://music.163.com/",
					"Range", "bytes=0-2047"
			), 5, 2048);
			String type = response.contentType == null ? "" : response.contentType.toLowerCase();
			boolean audio = type.startsWith("audio") || type.startsWith("video/mp2t")
					|| type.contains("octet-stream") || type.contains("mpegurl");
			boolean statusOk = response.status == 200 || response.status == 206;
			boolean hasBody = response.length > 0 || response.bytesRead > 0;
			boolean ok = statusOk && audio && hasBody;
			String error = null;
			if (!ok) {
				boolean notFoundPage = response.finalUrl != null && response.finalUrl.contains("/404");
				if (notFoundPage) {
					error = "这首歌在网易云上听不了（VIP 或无版权）";
				} else if (!statusOk) {
					error = "这首歌暂时取不到音频（HTTP " + response.status + "），可能已下架";
				} else if (!audio) {
					error = "这个地址不是音频文件，请检查直链";
				} else {
					error = "音频内容为空，可能已下架";
				}
			}
			Probe probe = new Probe(ok, response.status, type, response.length, response.finalUrl, error);
			// 只有拿到过 HTTP 响应的才缓存，网络抖动不要留下 3 分钟的坏结果
			if (probe.status() > 0) probeCache.put(url, probe);
			return probe;
		} catch (Exception e) {
			return new Probe(false, 0, null, 0, null, "无法访问音频地址: " + e.getMessage());
		}
	}

	// ---------------------------------------------------------------- HTTP

	private Map<String, String> musicHeaders(String musicU) {
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("User-Agent", UA);
		headers.put("Referer", "https://music.163.com/");
		headers.put("Accept", "application/json, text/plain, */*");
		headers.put("Cookie", musicU == null || musicU.isBlank()
				? BASE_COOKIE
				: "MUSIC_U=" + musicU + "; " + BASE_COOKIE);
		return headers;
	}

	private Response postForm(String url, String body, String musicU) throws IOException {
		Map<String, String> headers = musicHeaders(musicU);
		headers.put("Content-Type", "application/x-www-form-urlencoded");
		return request(url, "POST", headers, 3, 4 * 1024 * 1024, body);
	}

	private static JsonObject parse(String text) {
		try {
			JsonElement element = JsonParser.parseString(text);
			return element.isJsonObject() ? element.getAsJsonObject() : null;
		} catch (Exception e) {
			return null;
		}
	}

	private static long longOf(JsonObject object, String key) {
		if (object.has(key) && !object.get(key).isJsonNull()) {
			try {
				return object.get(key).getAsLong();
			} catch (Exception ignored) {
				return 0L;
			}
		}
		return 0L;
	}

	private static String escape(String text) {
		if (text == null) return "";
		return text.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	private record Response(int status, String contentType, long length, String finalUrl,
							byte[] body, int bytesRead, String setCookie) {
	}

	private Response request(String url, String method, Map<String, String> headers, int maxHops, int maxBytes)
			throws IOException {
		return request(url, method, headers, maxHops, maxBytes, null);
	}

	private Response request(String url, String method, Map<String, String> headers, int maxHops,
							 int maxBytes, String formBody) throws IOException {
		String current = url;
		for (int hop = 0; hop <= maxHops; hop++) {
			HttpURLConnection connection = (HttpURLConnection) URI.create(current).toURL().openConnection();
			connection.setInstanceFollowRedirects(false);
			connection.setConnectTimeout(timeoutMs);
			connection.setReadTimeout(timeoutMs);
			connection.setRequestMethod(method);
			headers.forEach(connection::setRequestProperty);
			if (formBody != null) {
				connection.setDoOutput(true);
				try (OutputStream out = connection.getOutputStream()) {
					out.write(formBody.getBytes(StandardCharsets.UTF_8));
				}
			}
			int status = connection.getResponseCode();
			if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
				String location = connection.getHeaderField("Location");
				connection.disconnect();
				if (location == null || location.isBlank()) {
					throw new IOException("重定向缺少 Location");
				}
				current = URI.create(current).resolve(location).toString();
				continue;
			}
			String contentType = connection.getContentType();
			long length = connection.getContentLengthLong();
			StringBuilder cookies = new StringBuilder();
			Map<String, List<String>> fields = connection.getHeaderFields();
			for (Map.Entry<String, List<String>> entry : fields.entrySet()) {
				if (entry.getKey() == null || !"set-cookie".equalsIgnoreCase(entry.getKey())) continue;
				for (String value : entry.getValue()) {
					if (cookies.length() > 0) cookies.append('\n');
					cookies.append(value);
				}
			}
			byte[] body = new byte[0];
			int read = 0;
			if (status >= 200 && status < 300) {
				try (InputStream in = connection.getInputStream()) {
					body = readLimited(in, maxBytes);
					read = body.length;
				} catch (IOException e) {
					// 有些 CDN 在 Range 请求下不给 body，忽略
				}
				// 读完千万别 disconnect()：那会直接关掉 socket，
				// 下次请求又得重新做一遍 TCP + TLS 握手。留着它，连接会回到 keep-alive 池。
			} else {
				// 错误响应不读 body，占着连接没意义，直接断掉
				connection.disconnect();
			}
			return new Response(status, contentType, length, current, body, read, cookies.toString());
		}
		throw new IOException("重定向次数过多");
	}

	private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
		byte[] buffer = new byte[8192];
		int total = 0;
		int n;
		while (total < maxBytes && (n = in.read(buffer, 0, Math.min(buffer.length, maxBytes - total))) > 0) {
			out.write(buffer, 0, n);
			total += n;
		}
		return out.toByteArray();
	}
}
