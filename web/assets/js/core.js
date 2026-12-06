/* ============================================================
   Si Console · core
   状态、API 客户端、通用工具。所有页面共用，classic script（可 file:// 直接打开）。
   ============================================================ */
(function () {
  'use strict';

  var KEY = 'si_console_state_v2';

  /* 外部托管时的服务器地址（assets/js/config.js 里填）。空字符串表示按页面推导。 */
  function configuredBaseUrl() {
    var v = (typeof window !== 'undefined' && window.SI_API_BASE) || '';
    return String(v).trim().replace(/\/+$/, '');
  }
  var CONFIG_BASE = configuredBaseUrl();

  /* 页面从哪台机器打开，就默认连哪台机器的 Si 服务。
     内置网页本来就是 Si 自己发出来的，接口和页面同一个源 —— 直接用 location.origin。
     旧实现固定拼 :8765，一旦端口映射（比如对外 14312 → 内网 8765）或反代改端口，
     页面能打开、登录却连不上，因为请求被发到了没映射的 8765。
     双击本地文件（file://）时才退回本机默认端口。 */
  function defaultBaseUrl() {
    var proto = location.protocol;
    if (proto === 'http:' || proto === 'https:') return location.origin;
    return 'http://127.0.0.1:8765';
  }
  var DEFAULTS = {
    baseUrl: CONFIG_BASE || defaultBaseUrl(),
    token: '',
    username: '',
    user: null,
    server: null,
    theme: 'light',
    /* 界面字号缩放：1 / 1.1 / 1.2 */
    fontScale: 1,
    target: 'self',
    /* 聊天页单独记住发送对象，默认全服，不跟点歌对象互相影响 */
    chatTarget: '__all__',
    autoRefresh: true,
    /* 聊天板块的筛选：all / chat / event */
    feedFilter: 'all',
    /* 历史聊天每页条数：10 / 20 / 50 / 100 */
    chatPageSize: 20,
    /* 是否使用本地缓存（聊天 / 页面 / 封面），默认开启 */
    localCache: true,
    /* 服务器启动时间：本地缓存的命名空间，重启后旧缓存自动失效 */
    serverStartedAt: 0,
    /* 解析策略：默认关闭，地址默认由 /api/me.server.parse.base 填充 */
    parseEnabled: false,
    parseBase: '',
    parseMode: 'auto'
  };

  function load() {
    try {
      var raw = localStorage.getItem(KEY);
      var saved = raw ? JSON.parse(raw) : {};
      var out = {};
      Object.keys(DEFAULTS).forEach(function (k) {
        out[k] = Object.prototype.hasOwnProperty.call(saved, k) ? saved[k] : DEFAULTS[k];
      });
      /* 部署配置优先：config.js 写了地址就以它为准，避免浏览器里上次留下的
         旧地址把公开页面指到别的服务器上去 */
      if (CONFIG_BASE) out.baseUrl = CONFIG_BASE;
      return out;
    } catch (e) { return Object.assign({}, DEFAULTS); }
  }

  var state = load();
  var etags = {};
  /* 304 时浏览器拿不到内容，这里按 URL 留一份上一次的响应体，轮询才不会把界面清空 */
  var bodyCache = {};
  var etagKeys = [], bodyKeys = [];
  function rememberEtag(url, tag) {
    if (!(url in etags)) {
      etagKeys.push(url);
      if (etagKeys.length > 80) delete etags[etagKeys.shift()];
    }
    etags[url] = tag;
  }
  function rememberBody(url, data) {
    if (!(url in bodyCache)) {
      bodyKeys.push(url);
      if (bodyKeys.length > 80) delete bodyCache[bodyKeys.shift()];
    }
    bodyCache[url] = data;
  }
  var polls = {};
  var requestLog = [];

  var SI = {
    state: state,
    log: requestLog,
    version: '2.0.0'
  };
  window.SI = SI;

  /* 需要跨设备同步到 /api/settings 的字段 */
  var SYNC_KEYS = ['theme', 'fontScale', 'feedFilter', 'chatPageSize', 'localCache',
    'parseEnabled', 'parseBase', 'parseMode'];
  var suppressSync = false;
  /* 服务器地址只能由控制台链接 / 部署配置决定，页面登录后不可再改 */
  var baseUrlLocked = false;
  /* /api/me.server.parse 的服务器默认值（不随设置同步上传） */
  SI.parseDefault = { enabled: false, base: '', mode: 'auto', proxyBase: '' };

  SI.save = function () {
    try { localStorage.setItem(KEY, JSON.stringify(state)); } catch (e) {}
  };
  SI.set = function (patch) {
    if (baseUrlLocked && patch && Object.prototype.hasOwnProperty.call(patch, 'baseUrl')
        && patch.baseUrl !== state.baseUrl) {
      patch = Object.assign({}, patch);
      delete patch.baseUrl;
    }
    Object.assign(state, patch);
    SI.save();
    /* 改了同步字段就 800ms 防抖上传；拉取时由 suppressSync 避免回传 */
    if (!suppressSync && SYNC_KEYS.some(function (k) {
      return Object.prototype.hasOwnProperty.call(patch, k);
    })) SI.pushSettings();
  };
  SI.reset = function () {
    var keep = baseUrlLocked ? state.baseUrl : null;
    Object.assign(state, DEFAULTS);
    if (keep) state.baseUrl = keep;
    SI.save();
  };
  SI.lockBaseUrl = function () { baseUrlLocked = true; };
  SI.baseUrlLocked = function () { return baseUrlLocked; };
  SI.apiBase = function () { return String(state.baseUrl || '').replace(/\/+$/, ''); };

  /* ------------------------------------------------------ startedAt 命名空间缓存
     服务器重启 → startedAt 变化 → 旧缓存的 key 不再命中，自动丢弃。
     localCache 关闭时读写都跳过；清缓存不影响登录态。 */
  function safeServer() {
    return String(SI.apiBase() || 'server').replace(/[^a-z0-9]/gi, '_').slice(-40);
  }
  SI.currentStartedAt = function () {
    return Number(state.serverStartedAt) || Number(state.server && state.server.startedAt) || 0;
  };
  SI.cacheKey = function (name) {
    return 'si_' + name + '_v1_' + (SI.currentStartedAt() || 'na') + '_' + safeServer();
  };
  SI.cacheGet = function (name) {
    if (state.localCache === false) return null;
    try {
      var raw = localStorage.getItem(SI.cacheKey(name));
      if (!raw) return null;
      var d = JSON.parse(raw);
      if (!d || !d.startedAt || d.startedAt !== SI.currentStartedAt()) return null;
      return d.data;
    } catch (e) { return null; }
  };
  SI.cacheSet = function (name, data) {
    if (state.localCache === false) return;
    try {
      localStorage.setItem(SI.cacheKey(name),
        JSON.stringify({ startedAt: SI.currentStartedAt(), data: data }));
    } catch (e) {}
  };
  SI.noteStartedAt = function (v) {
    var n = Number(v) || 0;
    if (!n || n === SI.currentStartedAt()) return;
    var old = SI.currentStartedAt();
    if (old && old !== n) {
      for (var i = localStorage.length - 1; i >= 0; i--) {
        var k = localStorage.key(i);
        if (k && k.indexOf('_v1_' + old + '_') >= 0) {
          try { localStorage.removeItem(k); } catch (e) {}
        }
      }
    }
    SI.set({ serverStartedAt: n });
    SI.emit('server-restart', n);
  };
  /* 整站页面壳缓存：离线时点歌 / 聊天 / 设置仍可打开 */
  SI.pageCacheGet = function (page) {
    var all = SI.cacheGet('page_cache');
    return (all && all.pages && all.pages[page]) || null;
  };
  SI.pageCacheSet = function (page, data) {
    var all = SI.cacheGet('page_cache') || { pages: {} };
    all.pages = all.pages || {};
    all.pages[page] = { html: data.html, title: data.title };
    SI.cacheSet('page_cache', all);
  };
  /* 清掉所有带版本号的本地缓存（聊天 / 页面 / 历史 / 封面等），登录信息保留 */
  SI.clearSiteCache = function () {
    var keys = [];
    for (var i = 0; i < localStorage.length; i++) {
      var k = localStorage.key(i);
      if (k && (/^si_.*_v1_/.test(k) || /^si_.*_v1$/.test(k))) keys.push(k);
    }
    keys.forEach(function (k) { try { localStorage.removeItem(k); } catch (e) {} });
    coverCache = {};
  };

  /* ------------------------------------------------------ errors */
  function ApiError(status, message, data) {
    this.name = 'ApiError';
    this.status = status;
    this.message = message;
    this.data = data || null;
  }
  ApiError.prototype = Object.create(Error.prototype);
  SI.ApiError = ApiError;

  /* ------------------------------------------------------ api client */
  /** 正在进行的请求，切换页面时取消掉写请求；GET 留给 keepalive 自然结束。 */
  var inflight = [];
  SI.abortInflight = function () {
    inflight = inflight.filter(function (item) {
      /* GET 幂等且结果只用于旧页面：强行 abort 会让控制台刷 net::ERR_ABORTED */
      if (item.method === 'GET') return true;
      try { item.controller.abort(); } catch (e) {}
      return false;
    });
  };

  /**
   * 调 Si 的 /api/* 接口：fetch + Bearer + ETag。
   * 返回 { ok, data, status, ms, notModified }，失败抛 ApiError。
   */
  SI.api = async function (path, opts) {
    opts = opts || {};
    var method = opts.method || 'GET';
    var body = opts.body;
    var params = opts.params || {};
    var auth = opts.auth !== false;
    var url = path;

    var usp = new URLSearchParams();
    Object.keys(params).forEach(function (k) {
      var v = params[k];
      if (v !== undefined && v !== null && v !== '') usp.set(k, v);
    });
    var qs = usp.toString();
    if (qs) url += (url.indexOf('?') >= 0 ? '&' : '?') + qs;

    var started = performance.now();
    var headers = {};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (auth && state.token) headers['Authorization'] = 'Bearer ' + state.token;
    if (method === 'GET' && opts.etag !== false && etags[url]) headers['If-None-Match'] = etags[url];

    var controller = new AbortController();
    var slot = { controller: controller, method: method };
    inflight.push(slot);
    var res;
    try {
      res = await fetch(SI.apiBase() + url, {
        method: method,
        headers: headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        credentials: 'omit',
        signal: controller.signal,
        /* GET 轮询在切页时继续跑完，避免控制台出现 net::ERR_ABORTED */
        keepalive: method === 'GET'
      });
      inflight = inflight.filter(function (c) { return c !== slot; });
    } catch (e) {
      inflight = inflight.filter(function (c) { return c !== slot; });
      if (e && e.name === 'AbortError') throw new ApiError(0, '请求已取消');
      throw new ApiError(0, '连不上 ' + SI.apiBase() + '，确认服务已启动、端口和 CORS 正常');
    }

    var result;
    if (res.status === 304) {
      result = { ok: true, data: bodyCache[url] || null, status: 304, ms: Math.round(performance.now() - started), notModified: true };
    } else {
      var tag = res.headers.get('ETag');
      if (tag) rememberEtag(url, tag);
      var data = null;
      try { data = await res.json(); }
      catch (e) { data = { ok: false, error: '响应不是 JSON（HTTP ' + res.status + '）' }; }
      if (res.ok && method === 'GET') rememberBody(url, data);
      result = { ok: res.ok, data: data, status: res.status, ms: Math.round(performance.now() - started) };
    }

    /* 任何接口带回 startedAt 都更新命名空间：服务器一重启，本地缓存立刻失效 */
    var rd = result.data || {};
    if (rd.server && rd.server.startedAt) SI.noteStartedAt(rd.server.startedAt);
    else if (rd.startedAt) SI.noteStartedAt(rd.startedAt);
    if (rd.server && rd.server.parse) SI.noteParseConfig(rd.server.parse);

    requestLog.unshift({
      at: Date.now(), method: method, url: url, status: result.status,
      ms: result.ms, request: body === undefined ? null : body, response: result.data
    });
    if (requestLog.length > 60) requestLog.length = 60;
    SI.emit('request', requestLog[0]);

    if (!result.ok) {
      var msg = (result.data && result.data.error) || ('HTTP ' + result.status);
      throw new ApiError(result.status, msg, result.data);
    }
    return result;
  };

  /* ------------------------------------------------------ 登录 / 退出 */
  SI.isAuthed = function () { return !!state.token; };

  /**
   * 登录真实服务器：探活 → /api/login 换 token → 写入本地状态。
   * 失败时恢复调用前的连接状态，方便设置页和登录门共用。
   */
  SI.login = async function (opts) {
    opts = opts || {};
    var url = String(opts.url || SI.apiBase() || defaultBaseUrl()).replace(/\/+$/, '');
    var name = String(opts.username || '').trim();
    var password = String(opts.password || '');
    var prev = {
      baseUrl: state.baseUrl, token: state.token, username: state.username,
      user: state.user, server: state.server
    };
    SI.set({ baseUrl: url, token: '', username: name });
    try {
      await SI.api('/api/health', { auth: false });
      var r = await SI.api('/api/login', { method: 'POST', auth: false,
        body: { username: name, password: password } });
      var d = r.data || {};
      if (!d.token) throw new ApiError(401, '服务器没有返回登录口令');
      SI.set({
        token: d.token,
        username: (d.user && d.user.name) || name,
        user: d.user || null,
        server: d.server || null
      });
      return d;
    } catch (e) {
      SI.set(prev);
      throw e;
    }
  };

  SI.logout = async function () {
    if (SI.isAuthed()) {
      try { await SI.api('/api/logout', { method: 'POST' }); } catch (e) {}
    }
    SI.set({ token: '', user: null, server: null });
  };

  /* ------------------------------------------------------ tiny event bus */
  var listeners = {};
  SI.on = function (evt, fn) { (listeners[evt] = listeners[evt] || []).push(fn); };
  SI.off = function (evt, fn) {
    var list = listeners[evt];
    if (!list) return;
    var i = list.indexOf(fn);
    if (i >= 0) list.splice(i, 1);
  };
  SI.emit = function (evt, payload) { (listeners[evt] || []).forEach(function (f) { try { f(payload); } catch (e) {} }); };

  /* 页面级订阅：切页时统一摘掉，不然来回切几次就会挂一堆已失效的回调 */
  var scopedListeners = [];
  SI.onScoped = function (evt, fn) { SI.on(evt, fn); scopedListeners.push([evt, fn]); };
  SI.clearScoped = function () {
    scopedListeners.forEach(function (p) { SI.off(p[0], p[1]); });
    scopedListeners = [];
  };

  /* ------------------------------------------------------ WebSocket 实时通道
     连接后先收 hello（带 startedAt），随后 entries/chat/playing/players/events 推送。
     断线指数退避 1s→30s 重连；WS 不可用时轮询自动接管，两者不会并行发同一类请求。 */
  var ws = null, wsRetry = 0, wsTimer = null, wsStopped = false, wsConnecting = false;
  var wsQueue = Promise.resolve();
  var WS_OPEN = 1, WS_CONNECTING = 0;

  /* 服务端对大于 2KB 的快照帧做 gzip + Base64；老服务端仍发明文，这里两者都兼容 */
  async function parseWsFrame(raw) {
    var d = JSON.parse(raw);
    if (d && d.gz && typeof DecompressionStream !== 'undefined') {
      var binary = atob(d.gz);
      var bytes = new Uint8Array(binary.length);
      for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
      var stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
      d = JSON.parse(await new Response(stream).text());
    }
    return d;
  }

  function wsUrl() {
    var base = SI.apiBase();
    if (!base) return '';
    try {
      var u = new URL(base, location.href);
      u.protocol = u.protocol === 'https:' ? 'wss:' : 'ws:';
      u.pathname = '/ws'; u.search = ''; u.hash = '';
      /* token 为空时同源 WebSocket 会自动带 Cookie，无需手动拼 */
      if (state.token) u.searchParams.set('token', state.token);
      /* 声明浏览器能解压 gzip 帧；服务端只对大帧压缩，老网页收不到压缩帧 */
      if (typeof DecompressionStream !== 'undefined') u.searchParams.set('c', 'gzip');
      return u.toString();
    } catch (e) {
      var proto = /^https:/i.test(base) ? 'wss:' : 'ws:';
      return base.replace(/^https?:/i, proto) + '/ws' +
        (state.token ? '?token=' + encodeURIComponent(state.token) : '');
    }
  }
  SI.wsUrl = wsUrl;
  SI.wsActive = function () { return !!(ws && ws.readyState === WS_OPEN); };

  function scheduleWsReconnect() {
    if (wsStopped || wsTimer) return;
    var delay = Math.min(30000, 1000 * Math.pow(2, wsRetry));
    wsRetry++;
    wsTimer = setTimeout(function () { wsTimer = null; SI.wsConnect(); }, delay);
  }
  SI.wsConnect = function () {
    if (wsStopped) wsStopped = false;
    if (typeof WebSocket === 'undefined') return;
    if (ws && (ws.readyState === WS_OPEN || ws.readyState === WS_CONNECTING)) return;
    var url = wsUrl();
    if (!url) return;
    try { ws = new WebSocket(url); }
    catch (e) { wsConnecting = false; scheduleWsReconnect(); return; }
    wsConnecting = true;
    SI.emit('ws:status', 'connecting');
    ws.onopen = function () {
      wsRetry = 0; wsConnecting = false;
      SI.emit('ws:status', 'open');
    };
    /* 解压是异步的，用队列保证推送顺序不被打乱 */
    ws.onmessage = function (ev) {
      wsQueue = wsQueue.then(function () { return parseWsFrame(ev.data); })
        .then(function (d) {
          if (!d || !d.type) return;
          if (d.type === 'hello') {
            if (d.startedAt) SI.noteStartedAt(d.startedAt);
            if (d.serverTime) SI.emit('ws:serverTime', d.serverTime);
          }
          SI.emit('ws:' + d.type, d.data);
        }).catch(function () {});
    };
    ws.onerror = function () { /* onclose 里统一处理重连 */ };
    ws.onclose = function () {
      if (ws === this) ws = null;
      wsConnecting = false;
      SI.emit('ws:status', 'closed');
      scheduleWsReconnect();
    };
  };
  SI.wsStop = function () {
    wsStopped = true;
    if (wsTimer) { clearTimeout(wsTimer); wsTimer = null; }
    if (ws) { try { ws.close(); } catch (e) {} ws = null; }
    wsConnecting = false; wsRetry = 0;
  };
  /* 连上 / 断开时通知页面立刻补一次数据，不必等下一轮轮询 */
  SI.on('ws:status', function (s) {
    if (s === 'open' || s === 'closed') SI.emit('ws:fallback', s);
  });

  /* ------------------------------------------------------ polling */
  /**
   * 轮询。用户在设置里关掉「自动刷新」后，这里只保留定时器、不再发请求，
   * 重新打开时下一次 tick 会自动恢复，不用刷新页面。
   */
  SI.poll = function (key, fn, ms, wsType) {
    SI.stopPoll(key);
    var alive = true, timer = null;
    var tick = async function () {
      if (!alive) return;
      if (document.hidden || state.autoRefresh === false) { timer = setTimeout(tick, ms); return; }
      /* WS 连着时这类数据由推送负责，轮询只空转检查，避免重复并行请求 */
      if (wsType) {
        if (SI.wsActive()) { timer = setTimeout(tick, ms); return; }
        if (wsConnecting) { timer = setTimeout(tick, 1500); return; }
      }
      try { await fn(); } catch (e) {}
      if (alive) timer = setTimeout(tick, ms);
    };
    polls[key] = { stop: function () { alive = false; if (timer) clearTimeout(timer); } };
    tick();
  };
  SI.stopPoll = function (key) { if (polls[key] && polls[key].stop) polls[key].stop(); delete polls[key]; };
  SI.stopAllPolls = function () { Object.keys(polls).forEach(SI.stopPoll); };
  SI.pollKeys = function () { return Object.keys(polls); };

  /* ------------------------------------------------------ utils */
  SI.qs = function (sel, root) { return (root || document).querySelector(sel); };
  SI.qsa = function (sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); };
  SI.esc = function (s) {
    return String(s === undefined || s === null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  };
  /* ------------------------------------------------------ MC 特殊色
     §0-9a-f / &0-9a-f 转彩色 span；§l 粗体、§o 斜体、§r 重置。
     游戏内色码原样发给服务端，网页只负责「看得懂」。 */
  SI.MC_COLORS = {
    '0': '#000000', '1': '#0000AA', '2': '#00AA00', '3': '#00AAAA',
    '4': '#AA0000', '5': '#AA00AA', '6': '#FFAA00', '7': '#AAAAAA',
    '8': '#555555', '9': '#5555FF', 'a': '#55FF55', 'b': '#55FFFF',
    'c': '#FF5555', 'd': '#FF55FF', 'e': '#FFFF55', 'f': '#FFFFFF'
  };
  SI.mcText = function (text) {
    var s = String(text === undefined || text === null ? '' : text);
    var out = '', plain = '', color = '', bold = false, italic = false;
    function flush() {
      if (!plain) return;
      var style = '';
      if (color) style += 'color:' + color + ';';
      if (bold) style += 'font-weight:700;';
      if (italic) style += 'font-style:italic;';
      out += style ? '<span style="' + style + '">' + SI.esc(plain) + '</span>' : SI.esc(plain);
      plain = '';
    }
    var re = /[§&]([0-9a-fA-Flor])/g, m, last = 0;
    while ((m = re.exec(s))) {
      plain += s.slice(last, m.index);
      flush();
      var c = m[1].toLowerCase();
      if ('0123456789abcdef'.indexOf(c) >= 0) {
        color = SI.MC_COLORS[c]; bold = false; italic = false;
      } else if (c === 'r') {
        color = ''; bold = false; italic = false;
      } else if (c === 'l') bold = true;
      else if (c === 'o') italic = true;
      last = m.index + m[0].length;
    }
    plain += s.slice(last);
    flush();
    return out;
  };

  SI.fmtDur = function (ms) {
    if (!ms || ms < 0) return '—';
    var t = Math.floor(ms / 1000), m = Math.floor(t / 60), s = t % 60;
    return m + ':' + (s < 10 ? '0' : '') + s;
  };
  SI.fmtTime = function (at, withDate) {
    if (!at) return '—';
    var d = new Date(at), p = function (n) { return n < 10 ? '0' + n : '' + n; };
    var t = p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
    return withDate ? (d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + t) : t;
  };
  SI.ago = function (at) {
    if (!at) return '—';
    var s = Math.max(0, Math.floor((Date.now() - at) / 1000));
    if (s < 60) return s + ' 秒前';
    if (s < 3600) return Math.floor(s / 60) + ' 分钟前';
    if (s < 86400) return Math.floor(s / 3600) + ' 小时前';
    return Math.floor(s / 86400) + ' 天前';
  };
  SI.fmtNum = function (n) {
    n = Number(n) || 0;
    if (n >= 100000000) return (n / 100000000).toFixed(1) + ' 亿';
    if (n >= 10000) return (n / 10000).toFixed(1) + ' 万';
    return String(n);
  };
  SI.copy = function (text) {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text).then(function () { SI.toast('已复制到剪贴板'); });
    }
    var ta = document.createElement('textarea');
    ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
    document.body.appendChild(ta); ta.select();
    try { document.execCommand('copy'); SI.toast('已复制到剪贴板'); }
    catch (e) { SI.toast('复制失败，请手动选中', 'error'); }
    document.body.removeChild(ta);
    return Promise.resolve();
  };
  SI.download = function (name, text) {
    var blob = new Blob([text], { type: 'application/json;charset=utf-8' });
    var a = document.createElement('a');
    a.href = URL.createObjectURL(blob); a.download = name;
    document.body.appendChild(a); a.click(); document.body.removeChild(a);
    setTimeout(function () { URL.revokeObjectURL(a.href); }, 1000);
  };
  SI.debounce = function (fn, ms) {
    var t; return function () {
      var args = arguments, self = this;
      clearTimeout(t); t = setTimeout(function () { fn.apply(self, args); }, ms);
    };
  };
  /* ------------------------------------------------------ 跨设备设置同步
     登录后 GET /api/settings 合并到本机（服务端为空则上传本机全量）；
     之后修改同步字段 800ms 防抖 POST 全量。 */
  function settingsPayload() {
    var out = {};
    SYNC_KEYS.forEach(function (k) { out[k] = state[k]; });
    return out;
  }
  SI.pushSettings = SI.debounce(function () {
    if (!state.token) return;
    SI.api('/api/settings', { method: 'POST', body: settingsPayload() }).catch(function () {});
  }, 800);
  SI.pullSettings = async function () {
    if (!state.token) return;
    try {
      var r = await SI.api('/api/settings');
      var remote = (r.data && r.data.settings) || {};
      var has = SYNC_KEYS.some(function (k) {
        return remote[k] !== undefined && remote[k] !== null && remote[k] !== '';
      });
      if (!has) {
        await SI.api('/api/settings', { method: 'POST', body: settingsPayload() });
        return;
      }
      var patch = {};
      SYNC_KEYS.forEach(function (k) {
        if (remote[k] !== undefined && remote[k] !== null && remote[k] !== '') patch[k] = remote[k];
      });
      suppressSync = true;
      SI.set(patch);
      suppressSync = false;
      SI.applyTheme();
      SI.applyFontScale();
      SI.emit('settings-pulled', patch);
    } catch (e) {}
  };
  /* 服务器解析配置：作为网页「恢复默认」的值；本机没填过时自动带入 */
  SI.noteParseConfig = function (p) {
    if (!p) return;
    SI.parseDefault = {
      enabled: !!p.enabled,
      base: String(p.base || ''),
      mode: String(p.mode || 'auto'),
      proxyBase: String(p.proxyBase || '')
    };
    if (!state.parseBase && SI.parseDefault.base) {
      suppressSync = true;
      state.parseBase = SI.parseDefault.base;
      SI.save();
      suppressSync = false;
    }
    SI.emit('parse-config', SI.parseDefault);
  };

  SI.sleep = function (ms) { return new Promise(function (r) { setTimeout(r, ms); }); };
  SI.param = function (name) { return new URLSearchParams(location.search).get(name); };
  SI.initial = function (name) { return (String(name || '?').trim()[0] || '?').toUpperCase(); };
  SI.hue = function (name) {
    var h = 0, s = String(name || 'x');
    for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360;
    return h;
  };
  /* 图片只失败一次就不再重试：网易封面 / 外站头像带第三方 Referer 时通常被防盗链拦掉，
     onerror 反复触发 + DOM 重建会让整页一直在重试同一批坏图，这是滚动卡顿的主要来源。 */
  var failedImages = Object.create(null);
  /* 失败分两档：先换备用地址再试一次（代理 ↔ 直连互为备份），
     备用也失败才彻底放弃，避免整页反复重试同一批坏图。 */
  SI.imageFailed = function (img) {
    if (!img) return;
    var backup = img.getAttribute('data-backup');
    if (backup) {
      img.removeAttribute('data-backup');
      img.src = backup;
      return;
    }
    try { failedImages[img.dataset.origin || img.src] = true; } catch (e) {}
    if (img.parentNode) img.parentNode.removeChild(img);
  };
  function imageAttrs(url, origin) {
    return ' src="' + SI.esc(url) + '" decoding="async" referrerpolicy="no-referrer"' +
      (origin ? ' data-origin="' + SI.esc(origin) + '"' : '') +
      ' onerror="SI.imageFailed(this)"';
  }
  /* 外站图片一律走服务端同源代理：网易封面有防盗链，皮肤站在部分浏览器里
     还会被 OpaqueResponseBlocking 拦掉，直连就是空白。 */
  /* 网易封面原图常有几 MB，列表里只值几十 KB：CDN 的 param 参数直接要缩略图。
     老缓存里存的可能是原图地址，这里也补一刀。 */
  SI.thumb = function (url, size) {
    if (!url) return url;
    if (url.indexOf('music.126.net') < 0 || url.indexOf('param=') >= 0) return url;
    var s = size || 200;
    return url + (url.indexOf('?') >= 0 ? '&' : '?') + 'param=' + s + 'y' + s;
  };
  SI.imageProxy = function (url) {
    if (!url) return '';
    if (url.indexOf('data:') === 0 || url.indexOf('/') === 0) return url;
    return SI.apiBase() + '/api/image?url=' + encodeURIComponent(url);
  };
  SI.avatarProxy = function (name, size) {
    return SI.apiBase() + '/api/avatar?name=' + encodeURIComponent(name || '?') +
      '&size=' + (size || 96);
  };

  /* --------------------------------------------------- 封面直连（省服务端带宽）
     以前所有封面都过 /api/image：服务器要先从网易 CDN 下载，再转发给浏览器，
     一份图吃掉「一次下行 + 一次上行」。公网部署时这部分是上行带宽的大头。
     这里改成直连 CDN（<img> 不受 CORS 限制），只在被防盗链/浏览器策略挡掉时
     才退回同源代理，所以功能不会缺图。 */
  /* 封面取图策略：
     - 默认**服务端同源代理**（服务器缓存 + 统一 Referer，最稳，外站防盗链/跨站策略都挡不住）；
     - 代理失败才退回 CDN 直连（`data-direct`），多一层保底，避免整片空白；
     - 想让封面全部走直连（省服务器上行）就在 config.js 里写
       window.SI_DIRECT_COVERS = true，这时顺序反过来：直连优先、代理兜底。 */
  SI.directCovers = (function () {
    if (typeof window !== 'undefined' && typeof window.SI_DIRECT_COVERS === 'boolean') {
      return window.SI_DIRECT_COVERS;
    }
    return false;
  })();

  /* https 页面上的 http 外站图属于混合内容，会被直接拦掉；先升级成 https 再试 */
  function toPageScheme(url) {
    var s = String(url || '');
    if (location.protocol !== 'https:' || s.indexOf('http://') !== 0) return s;
    return 'https://' + s.slice(7);
  }

  /* 封面专用属性：主地址 + 一份备用地址（由 imageFailed 消费）。
     默认「代理优先、直连兜底」；SI_DIRECT_COVERS=true 时反过来。 */
  SI.coverAttrs = function (url) {
    var real = toPageScheme(url);
    var usable = /^https?:\/\//i.test(real);
    if (!usable) {
      return ' src="' + SI.esc(SI.imageProxy(real)) + '" decoding="async"' +
        ' data-origin="' + SI.esc(url) + '" onerror="SI.imageFailed(this)"';
    }
    var directUrl = real;
    var proxyUrl = SI.imageProxy(real);
    var primary = SI.directCovers ? directUrl : proxyUrl;
    var backup = SI.directCovers ? proxyUrl : directUrl;
    return ' src="' + SI.esc(primary) + '" decoding="async" referrerpolicy="no-referrer"' +
      ' data-backup="' + SI.esc(backup) + '"' +
      ' data-origin="' + SI.esc(url) + '"' +
      ' onerror="SI.imageFailed(this)"';
  };

  /* 头像缓存版本：点「刷新头像缓存」后换版本号，给 URL 加参数强制重新加载 */
  SI.AVATAR_VERSION_KEY = 'si_avatar_version_v1';
  function avatarUrl(url) {
    if (!url) return '';
    var v = '';
    try { v = localStorage.getItem(SI.AVATAR_VERSION_KEY) || ''; } catch (e) {}
    if (!v) return url;
    return url + (url.indexOf('?') >= 0 ? '&' : '?') + '_av=' + encodeURIComponent(v);
  }
  SI.refreshAvatars = function () {
    try { localStorage.removeItem('si_cover_cache_v1'); } catch (e) {}
    coverCache = {};
    failedImages = Object.create(null);
    try { localStorage.setItem(SI.AVATAR_VERSION_KEY, String(Date.now())); } catch (e) {}
    SI.emit('avatars-refreshed');
  };

  SI.avatar = function (name, url, cls) {
    var h = SI.hue(name);
    var h1 = 300 + (h % 56), h2 = (h1 + 42) % 360;
    var bg = 'linear-gradient(140deg, hsl(' + h1 + ',54%,56%), hsl(' + h2 + ',52%,46%))';
    var letter = '<span style="position:absolute;inset:0;display:grid;place-items:center">' + SI.esc(SI.initial(name)) + '</span>';
    /* 头像统一问服务端要（内部会按配置模板取，取不到再回退正版皮肤站），
       这样正版号和离线号都有机会出图，也不会被跨站策略拦。 */
    var src = name ? SI.avatarProxy(name, 96) : '';
    var key = 'avatar:' + name;
    var img = (!src || failedImages[key]) ? '' :
      '<img' + imageAttrs(src, key) + ' alt="' + SI.esc(name) +
      '" style="position:absolute;inset:0;width:100%;height:100%;object-fit:cover">';
    return '<span class="avatar ' + (cls || '') + '" style="background:' + bg + ';position:relative;overflow:hidden">' + letter + img + '</span>';
  };
  /* ------------------------------------------------------ 专辑封面
     /api/search、/api/playlist、/api/liked 的歌曲带 cover（真实封面 URL）；
     /api/entries 不带，所以把见过的封面按「歌名|歌手」缓存下来回填。
     缓存也没有时，用离线 SVG 生成一张抽象专辑封面，绝不出现空白方块。 */
  var COVER_KEY = 'si_cover_cache_v1';
  var coverCache = {};
  try { coverCache = JSON.parse(localStorage.getItem(COVER_KEY) || '{}') || {}; } catch (e) { coverCache = {}; }

  SI.rememberCovers = function (songs) {
    (songs || []).forEach(function (s) {
      if (s && s.cover && (s.name || s.title)) {
        coverCache[String(s.name || s.title) + '|' + String(s.artist || '')] = s.cover;
      }
    });
    try { localStorage.setItem(COVER_KEY, JSON.stringify(coverCache)); } catch (e) {}
  };
  SI.coverFor = function (title, artist) {
    return coverCache[String(title || '') + '|' + String(artist || '')] ||
           coverCache[String(title || '') + '|'] || '';
  };
  var PALETTES = [
    ['#FFD6E7', '#C9A7EE'], ['#FFC9D8', '#B9A4F0'], ['#FFE0EA', '#D3A7DC'],
    ['#F9C9E0', '#A9B4F2'], ['#FFD2C9', '#D7A8E8'], ['#F7CBE6', '#BBA0ED']
  ];
  /* 同一首歌的占位封面每次重绘都会重新拼 SVG + encodeURIComponent，
     列表滚动时这是纯浪费；按歌名缓存一份 data URI。 */
  var svgCache = Object.create(null), svgCacheSize = 0;
  function svgCover(name) {
    var cacheKey = String(name || '?');
    if (svgCache[cacheKey]) return svgCache[cacheKey];
    var h = SI.hue(name + 'cover');
    var p = PALETTES[h % PALETTES.length];
    var svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200">' +
      '<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">' +
      '<stop offset="0" stop-color="' + p[0] + '"/><stop offset="1" stop-color="' + p[1] + '"/>' +
      '</linearGradient></defs>' +
      '<rect width="200" height="200" fill="url(#g)"/>' +
      '<circle cx="152" cy="46" r="64" fill="#ffffff" fill-opacity=".26"/>' +
      '<circle cx="38" cy="172" r="48" fill="#ffffff" fill-opacity=".18"/>' +
      '<path d="M56 34c15 0 24 15 19 30-5 13-20 19-33 12-12-7-14-24-3-34 5-5 11-8 17-8z" fill="#ffffff" fill-opacity=".22"/>' +
      '<path d="M138 132c13 0 21 12 17 25-4 11-17 16-28 10-10-6-12-20-2-28 4-5 9-7 13-7z" fill="#ffffff" fill-opacity=".16"/>' +
      '<text x="100" y="128" text-anchor="middle" font-size="64" font-weight="800" ' +
      'font-family="PingFang SC,Microsoft YaHei,sans-serif" fill="#6B3450" fill-opacity=".68">' +
      SI.esc(SI.initial(name)) + '</text></svg>';
    var uri = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg);
    if (svgCacheSize < 600) { /* 上限防止长时间挂机把歌名全存下来 */
      svgCache[cacheKey] = uri;
      svgCacheSize++;
    }
    return uri;
  }
  SI.svgCover = svgCover;

  /**
   * source 可以是歌名字符串，也可以是 {name|title, artist, cover}。
   * 优先用真实封面；没有则用封面缓存；再没有则用离线 SVG 封面。
   */
  SI.cover = function (source, cls) {
    var obj = typeof source === 'string' ? null : (source || {});
    var name = obj ? (obj.name || obj.title || '?') : (source || '?');
    var artist = obj ? (obj.artist || '') : '';
    var url = obj ? (obj.cover || SI.coverFor(name, artist)) : SI.coverFor(name, '');
    var real = (!url || failedImages[url]) ? '' : SI.thumb(url, 200);
    var h = SI.hue(name + 'cover'), p = PALETTES[h % PALETTES.length];
    var bg = 'linear-gradient(145deg,' + p[0] + ',' + p[1] + ')';
    var img = real
      /* 直连 CDN 缩略图；失败自动退回服务端同源代理（见 SI.imageFailed） */
      ? '<img' + SI.coverAttrs(real) + ' alt="' + SI.esc(name) + ' 专辑封面" loading="lazy">'
      : '<img src="' + SI.esc(svgCover(name)) + '" alt="' + SI.esc(name) + ' 专辑封面" loading="lazy">';
    return '<div class="cover ' + (cls || '') + '" style="background:' + bg + '">' +
      '<span class="cover-fallback">' + SI.esc(SI.initial(name)) + '</span>' + img + '</div>';
  };

  /* ------------------------------------------------------ toast */
  /* ms 可选：需要用户读清楚的原因（比如「为什么点了没声音」）用长一点的停留 */
  SI.toast = function (message, type, ms) {
    var host = SI.qs('#toast-host');
    if (!host) return;
    var el = document.createElement('div');
    el.className = 'toast ' + (type || '');
    el.textContent = message;
    host.appendChild(el);
    var life = ms || (type === 'error' ? 4200 : 2800);
    setTimeout(function () {
      el.style.transition = '.25s'; el.style.opacity = '0'; el.style.transform = 'translateY(8px)';
      setTimeout(function () { if (el.parentNode) el.parentNode.removeChild(el); }, 260);
    }, life);
  };

  /* ------------------------------------------------------ domain maps */
  SI.ENTRY_STATE = {
    QUEUED:  { label: '排队中', cls: 'info' },
    PLAYING: { label: '播放中', cls: 'ok' },
    DONE:    { label: '已播完', cls: 'ok' },
    OFFLINE: { label: '已离线', cls: 'warn' },
    FAILED:  { label: '失败',   cls: 'danger' }
  };
  /* 旧数据里可能还有 SKIPPED：统一按「已播完」看，不再展示「被切掉」 */
  SI.entryState = function (e) {
    var s = String((e && e.state) || '');
    return s === 'SKIPPED' ? 'DONE' : s;
  };
  SI.SONG_STATE = {
    OK:      { label: '可播放', cls: 'ok' },
    LOGIN:   { label: 'VIP · 需绑定', cls: 'warn' },
    NONE:    { label: '无版权', cls: 'danger' },
    UNKNOWN: { label: '未知', cls: '' }
  };
  SI.EVENT_TYPE = {
    chat:    { label: '聊天',   cls: 'info' },
    web:     { label: '网页',   cls: 'ok' },
    join:    { label: '进服',   cls: 'ok' },
    quit:    { label: '离服',   cls: '' },
    death:   { label: '死亡',   cls: 'danger' },
    command: { label: '命令',   cls: 'warn' }
  };

  /* ------------------------------------------------------ endpoint catalog（API 调试台用） */
  SI.ENDPOINTS = [
    { group: '系统 / 账号', method: 'GET',  path: '/api/health',            desc: '连通性探测，无需登录', params: [], auth: false },
    { group: '系统 / 账号', method: 'POST', path: '/api/login',             desc: '玩家名 + 密码，换 token', params: [], body: { username: 'DRa6a', password: '' }, auth: false },
    { group: '系统 / 账号', method: 'POST', path: '/api/logout',            desc: '注销当前会话', params: [], auth: true },
    { group: '系统 / 账号', method: 'GET',  path: '/api/me',                desc: '登录状态 + 服务器信息', params: [], auth: true },
    { group: '系统 / 账号', method: 'POST', path: '/api/password',          desc: '修改网页密码', params: [], body: { oldPassword: '', newPassword: '' }, auth: true },
    { group: '网易云',      method: 'GET',  path: '/api/netease/status',    desc: '绑定状态', params: [], auth: true },
    { group: '网易云',      method: 'POST', path: '/api/netease/qr',        desc: '申请扫码登录二维码', params: [], auth: true },
    { group: '网易云',      method: 'GET',  path: '/api/netease/qr/poll',   desc: '轮询扫码状态', params: [{ k: 'key', v: '' }], auth: true },
    { group: '网易云',      method: 'POST', path: '/api/netease/login',     desc: '手机号登录', params: [], body: { phone: '', password: '' }, auth: true },
    { group: '网易云',      method: 'POST', path: '/api/netease/cookie',    desc: '用 MUSIC_U 绑定', params: [], body: { musicU: '' }, auth: true },
    { group: '网易云',      method: 'POST', path: '/api/netease/logout',    desc: '解除绑定', params: [], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/players',           desc: '在线玩家（带 ETag）', params: [], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/webplayers',        desc: '网页在线玩家', params: [], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/playing',           desc: '各客户端正在播放的歌曲', params: [], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/search',            desc: '搜索网易云（已绑定 cookie 时可带 withCookie）', params: [{ k: 'q', v: '周杰伦' }, { k: 'withCookie', v: 'true' }], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/settings',          desc: '读取跨设备同步的设置', params: [], auth: true },
    { group: '玩家 / 音乐', method: 'POST', path: '/api/settings',          desc: '整体替换同步设置', params: [], body: { theme: 'light', fontScale: 1, feedFilter: 'all', chatPageSize: 20, localCache: true, parseEnabled: false, parseBase: '', parseMode: 'auto' }, auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/playlists',         desc: '搜索歌单', params: [{ k: 'q', v: '华语' }, { k: 'limit', v: '20' }], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/playlist',          desc: '歌单详情', params: [{ k: 'id', v: '3778678' }, { k: 'limit', v: '100' }], auth: true },
    { group: '玩家 / 音乐', method: 'GET',  path: '/api/liked',             desc: '我喜欢的音乐（需绑定）', params: [{ k: 'limit', v: '100' }, { k: 'offset', v: '0' }], auth: true },
    { group: '点歌 / 消息', method: 'POST', path: '/api/request',           desc: '点歌，推给目标客户端（可选 source 选择音源）', params: [], body: { id: 0, name: '', artist: '', url: 'https://example.com/song.mp3', target: 'self', source: 'auto' }, auth: true },
    { group: '点歌 / 消息', method: 'GET',  path: '/api/entries',           desc: '最近点歌与状态（ETag）', params: [], auth: true },
    { group: '点歌 / 消息', method: 'POST', path: '/api/message',           desc: '发消息进游戏聊天栏', params: [], body: { target: 'self', text: '大家好' }, auth: true },
    { group: '点歌 / 消息', method: 'GET',  path: '/api/chat',              desc: '游戏内对话（ETag）', params: [], auth: true },
    { group: '点歌 / 消息', method: 'GET',  path: '/api/events',            desc: '事件流，支持增量 since', params: [{ k: 'since', v: '0' }, { k: 'limit', v: '100' }, { k: 'types', v: '' }], auth: true }
  ];

  /* ------------------------------------------------------ theme */
  /* 主题色与 <head> 里的内联脚本保持一致：那段脚本先落地一次，避免深色用户看到浅色闪帧 */
  SI.THEME_COLOR = { light: '#FBEFF5', dark: '#1E1321' };

  SI.applyTheme = function () {
    var t = state.theme === 'dark' ? 'dark' : 'light';
    var root = document.documentElement;
    if (root.getAttribute('data-theme') !== t) root.setAttribute('data-theme', t);
    /* 让滚动条、原生控件、输入框也跟着变深，否则深色页面里会闪出白色部件 */
    root.style.colorScheme = t;
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', SI.THEME_COLOR[t]);
  };
  SI.toggleTheme = function () {
    SI.set({ theme: state.theme === 'light' ? 'dark' : 'light' });
    SI.applyTheme(); SI.emit('theme', state.theme);
  };
  SI.setTheme = function (t) {
    SI.set({ theme: t === 'dark' ? 'dark' : 'light' });
    SI.applyTheme(); SI.emit('theme', state.theme);
  };
  SI.applyFontScale = function () {
    var v = Number(state.fontScale) || 1;
    try { document.documentElement.style.zoom = v === 1 ? '' : String(v); } catch (e) {}
  };
  SI.applyTheme();
  SI.applyFontScale();

  /* 另一个标签页改了外观，这边跟着变，不用手动刷新 */
  window.addEventListener('storage', function (e) {
    if (e.key !== KEY) return;
    var next = load();
    var changed = next.theme !== state.theme;
    Object.keys(next).forEach(function (k) { state[k] = next[k]; });
    if (changed) { SI.applyTheme(); SI.emit('theme', state.theme); }
    SI.applyFontScale();
  });
})();
