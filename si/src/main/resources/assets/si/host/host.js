/* Si 点歌台宿主壳：登录、主题下载/缓存、沙箱 iframe、能力桥、恢复默认主题。
   主题代码永远不接触宿主 token / localStorage / DOM；所有接口调用都经过这里。 */
(function () {
  'use strict';

  var API_ORIGIN = location.origin;
  var TOKEN_KEY = 'si_host_token';
  var USER_KEY = 'si_host_user';
  var THEME_KEY = 'si_host_theme';
  var DEFAULT_URL = 'https://raw.githubusercontent.com/DRa6a/CS/main/themes/default/si-web.zip';
  var MAX_ZIP = 8 * 1024 * 1024;
  var MAX_FILES = 200;
  var TEXT_EXT = /\.(html|css|js|json|svg|txt|md)$/i;

  var $ = function (id) { return document.getElementById(id); };
  var token = '';
  var user = null;
  var server = null;
  var theme = null;
  var defaultThemeUrl = DEFAULT_URL;
  var themeStorage = {};
  var frameNonce = randomId();
  var frameReady = false;
  var loadTimer = null;
  var pendingRecover = false;
  var settingsCache = null;
  var confirmResolve = null;
  /* 诊断用：主题联调时能直接看到消息是否到达宿主 */
  window.__siDebug = { messages: 0, bridge: 0, results: 0, errors: [] };

  function randomId() {
    var bytes = new Uint8Array(12);
    crypto.getRandomValues(bytes);
    return Array.prototype.map.call(bytes, function (b) { return b.toString(16).padStart(2, '0'); }).join('');
  }
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function toast(text, type) {
    var el = $('toast');
    el.textContent = text;
    el.className = 'toast show' + (type ? ' ' + type : '');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(function () { el.className = 'toast'; }, 2800);
  }
  function setMsg(id, text, type) {
    var el = $(id);
    if (!el) return;
    el.textContent = text || '';
    el.className = 'msg' + (type ? ' ' + type : '');
  }

  // ---------------------------------------------------------------- HTTP
  async function rawApi(path, opts) {
    opts = opts || {};
    var headers = {};
    if (opts.auth !== false && token) headers.Authorization = 'Bearer ' + token;
    if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
    var res = await fetch(path, {
      method: opts.method || 'GET',
      headers: headers,
      body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
      cache: 'no-store',
      credentials: 'omit'
    });
    var data = null;
    try { data = await res.json(); } catch (e) { data = { ok: false, error: '响应不是 JSON（HTTP ' + res.status + '）' }; }
    return { ok: res.ok, status: res.status, data: data };
  }
  async function api(path, opts) {
    var r = await rawApi(path, opts);
    if (r.status === 401 && (!opts || opts.auth !== false)) showLogin();
    if (!r.ok) {
      var e = new Error((r.data && r.data.error) || ('HTTP ' + r.status));
      e.status = r.status;
      e.data = r.data;
      throw e;
    }
    return r.data;
  }

  // ---------------------------------------------------------------- 启动
  document.addEventListener('DOMContentLoaded', boot);

  async function boot() {
    bindUI();
    token = localStorage.getItem(TOKEN_KEY) || '';
    try { user = JSON.parse(localStorage.getItem(USER_KEY) || 'null'); } catch (e) { user = null; }
    pendingRecover = location.pathname === '/recover' || new URLSearchParams(location.search).has('recover');
    if (!token) { showLogin(); return; }
    try {
      var me = await api('/api/me');
      user = me.user || user;
      server = me.server || null;
      localStorage.setItem(USER_KEY, JSON.stringify(user || {}));
      showShell();
      renderTop();
      await loadHealth();
      await loadSettings();
      if (pendingRecover) await recoverTheme();
      else await startTheme();
    } catch (e) {
      if (e.status === 401) showLogin();
      else showFrameHint('加载失败：' + e.message + '（点右上角「主题」可重试）');
    }
  }

  async function loadHealth() {
    try {
      var h = await api('/api/health', { auth: false });
      if (h.themeDefaultUrl) defaultThemeUrl = h.themeDefaultUrl;
      if (h.name) $('serverName').textContent = h.name;
    } catch (e) { /* 保持默认地址 */ }
  }

  async function loadSettings() {
    try {
      var r = await api('/api/settings');
      settingsCache = r.settings || {};
      if (settingsCache.theme && settingsCache.theme.url) theme = settingsCache.theme;
    } catch (e) { /* 没有设置也能用默认主题 */ }
    if (!theme) {
      try { theme = JSON.parse(localStorage.getItem(THEME_KEY) || 'null'); } catch (e) { theme = null; }
    }
  }

  function renderTop() {
    if (server && server.name) $('serverName').textContent = server.name;
    var n = server && typeof server.online === 'number' ? server.online : 0;
    $('onlineText').textContent = n + ' 人在线';
  }

  function showShell() {
    $('loginGate').classList.add('hidden');
    $('shell').classList.remove('hidden');
  }
  function showLogin() {
    $('shell').classList.add('hidden');
    $('loginGate').classList.remove('hidden');
    $('loginName').value = (user && user.name) || localStorage.getItem('si_host_last_name') || '';
    setTimeout(function () { $('loginName').focus(); }, 30);
  }
  function showFrameHint(text) {
    var hint = $('frameHint');
    hint.textContent = text || '';
    hint.classList.toggle('hidden', !text);
  }

  function bindUI() {
    $('loginBtn').addEventListener('click', doLogin);
    $('loginPwd').addEventListener('keydown', function (e) { if (e.key === 'Enter') doLogin(); });
    $('logoutBtn').addEventListener('click', doLogout);
    $('themeBtn').addEventListener('click', function () { openPanel(''); });
    $('recoverBtn').addEventListener('click', function () { confirmThenRecover(); });
    $('panelClose').addEventListener('click', closePanel);
    $('themeDownload').addEventListener('click', function () { downloadFromInput(false); });
    $('themeRedownload').addEventListener('click', function () { downloadFromInput(true); });
    $('themeDefault').addEventListener('click', function () { confirmThenRecover(); });
    $('confirmYes').addEventListener('click', function () { finishConfirm(true); });
    $('confirmNo').addEventListener('click', function () { finishConfirm(false); });
    window.addEventListener('message', onMessage);
    setInterval(refreshMe, 30000);
  }

  async function doLogin() {
    var name = $('loginName').value.trim();
    var pwd = $('loginPwd').value;
    if (!name || !pwd) { setMsg('loginMsg', '把名字和密码都填一下', 'error'); return; }
    var btn = $('loginBtn');
    btn.disabled = true;
    btn.textContent = '登录中…';
    try {
      var d = await api('/api/login', { method: 'POST', auth: false, body: { username: name, password: pwd } });
      token = d.token || '';
      if (!token) throw new Error('服务器没有返回登录口令');
      user = d.user || null;
      server = d.server || null;
      localStorage.setItem(TOKEN_KEY, token);
      localStorage.setItem(USER_KEY, JSON.stringify(user || {}));
      localStorage.setItem('si_host_last_name', name);
      $('loginPwd').value = '';
      showShell();
      renderTop();
      await loadHealth();
      await loadSettings();
      if (pendingRecover) await recoverTheme();
      else await startTheme();
    } catch (e) {
      setMsg('loginMsg', e.message || '登录失败', 'error');
    } finally {
      btn.disabled = false;
      btn.textContent = '登录';
    }
  }

  async function doLogout() {
    try { await api('/api/logout', { method: 'POST' }); } catch (e) { /* 本地照样退出 */ }
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    token = '';
    user = null;
    location.href = '/';
  }

  async function refreshMe() {
    if (!token) return;
    try {
      var me = await api('/api/me');
      user = me.user || user;
      server = me.server || server;
      renderTop();
    } catch (e) { /* 401 已在 api 里处理 */ }
  }

  // ---------------------------------------------------------------- 主题缓存
  function cacheKey(cfg) {
    return String((cfg && cfg.id) || 'theme') + '@' + String((cfg && cfg.sha256) || '');
  }
  function openDb() {
    return new Promise(function (resolve, reject) {
      var req = indexedDB.open('si-theme-cache', 1);
      req.onupgradeneeded = function () {
        var db = req.result;
        if (!db.objectStoreNames.contains('themes')) db.createObjectStore('themes');
      };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error || new Error('无法打开主题缓存')); };
    });
  }
  async function cacheGet(key) {
    var db = await openDb();
    return new Promise(function (resolve, reject) {
      var tx = db.transaction('themes', 'readonly');
      var req = tx.objectStore('themes').get(key);
      req.onsuccess = function () { resolve(req.result || null); };
      req.onerror = function () { reject(req.error); };
    });
  }
  async function cachePut(key, value) {
    var db = await openDb();
    return new Promise(function (resolve, reject) {
      var tx = db.transaction('themes', 'readwrite');
      tx.objectStore('themes').put(value, key);
      tx.oncomplete = function () { resolve(); };
      tx.onerror = function () { reject(tx.error); };
    });
  }
  async function cacheClear() {
    var db = await openDb();
    return new Promise(function (resolve, reject) {
      var tx = db.transaction('themes', 'readwrite');
      tx.objectStore('themes').clear();
      tx.oncomplete = function () { resolve(); };
      tx.onerror = function () { reject(tx.error); };
    });
  }

  async function sha256Hex(buffer) {
    /* crypto.subtle 只在 HTTPS / localhost 可用；局域网 HTTP 部署时退回纯 JS 实现 */
    if (window.crypto && crypto.subtle && crypto.subtle.digest) {
      try {
        var digest = await crypto.subtle.digest('SHA-256', buffer);
        return Array.prototype.map.call(new Uint8Array(digest), function (b) {
          return b.toString(16).padStart(2, '0');
        }).join('');
      } catch (e) { /* 继续用 fallback */ }
    }
    return sha256Fallback(new Uint8Array(buffer));
  }

  function sha256Fallback(bytes) {
    var K = [
      0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
      0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
      0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
      0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
      0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
      0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
      0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
      0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    ];
    var H = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19];
    var l = bytes.length;
    var withOne = new Uint8Array(((l + 9 + 63) >> 6) << 6);
    withOne.set(bytes);
    withOne[l] = 0x80;
    var bitLen = l * 8;
    withOne[withOne.length - 4] = (bitLen >>> 24) & 0xff;
    withOne[withOne.length - 3] = (bitLen >>> 16) & 0xff;
    withOne[withOne.length - 2] = (bitLen >>> 8) & 0xff;
    withOne[withOne.length - 1] = bitLen & 0xff;
    var w = new Uint32Array(64);
    function rotr(x, n) { return (x >>> n) | (x << (32 - n)); }
    for (var off = 0; off < withOne.length; off += 64) {
      for (var i = 0; i < 16; i++) {
        var j = off + i * 4;
        w[i] = (withOne[j] << 24) | (withOne[j + 1] << 16) | (withOne[j + 2] << 8) | withOne[j + 3];
      }
      for (var i2 = 16; i2 < 64; i2++) {
        var s0 = rotr(w[i2 - 15], 7) ^ rotr(w[i2 - 15], 18) ^ (w[i2 - 15] >>> 3);
        var s1 = rotr(w[i2 - 2], 17) ^ rotr(w[i2 - 2], 19) ^ (w[i2 - 2] >>> 10);
        w[i2] = (w[i2 - 16] + s0 + w[i2 - 7] + s1) >>> 0;
      }
      var a = H[0], b = H[1], c = H[2], d = H[3], e = H[4], f = H[5], g = H[6], h = H[7];
      for (var i3 = 0; i3 < 64; i3++) {
        var S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        var ch = (e & f) ^ (~e & g);
        var t1 = (h + S1 + ch + K[i3] + w[i3]) >>> 0;
        var S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        var maj = (a & b) ^ (a & c) ^ (b & c);
        var t2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + t1) >>> 0;
        d = c; c = b; b = a; a = (t1 + t2) >>> 0;
      }
      H[0] = (H[0] + a) >>> 0; H[1] = (H[1] + b) >>> 0;
      H[2] = (H[2] + c) >>> 0; H[3] = (H[3] + d) >>> 0;
      H[4] = (H[4] + e) >>> 0; H[5] = (H[5] + f) >>> 0;
      H[6] = (H[6] + g) >>> 0; H[7] = (H[7] + h) >>> 0;
    }
    return H.map(function (x) { return x.toString(16).padStart(8, '0'); }).join('');
  }

  function mimeOf(name) {
    var ext = String(name).split('.').pop().toLowerCase();
    return {
      html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8',
      js: 'application/javascript; charset=utf-8', json: 'application/json; charset=utf-8',
      svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg',
      webp: 'image/webp', gif: 'image/gif', woff2: 'font/woff2', woff: 'font/woff'
    }[ext] || 'application/octet-stream';
  }
  function b64(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i += 0x8000) {
      out += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    }
    return btoa(out);
  }

  async function inflateRaw(bytes) {
    if (typeof DecompressionStream === 'undefined') throw new Error('浏览器不支持解压，请用较新的 Chrome/Edge');
    var stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
    return new Uint8Array(await new Response(stream).arrayBuffer());
  }

  async function unzip(buffer) {
    var u8 = new Uint8Array(buffer);
    var dv = new DataView(buffer);
    var eocd = -1;
    for (var i = u8.length - 22; i >= Math.max(0, u8.length - 65558); i--) {
      if (dv.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) throw new Error('不是有效的 zip 主题包');
    var count = dv.getUint16(eocd + 10, true);
    var cdOffset = dv.getUint32(eocd + 16, true);
    if (count > MAX_FILES) throw new Error('主题包文件太多');
    var files = {};
    var total = 0;
    var p = cdOffset;
    for (var n = 0; n < count; n++) {
      if (dv.getUint32(p, true) !== 0x02014b50) throw new Error('主题包目录损坏');
      var method = dv.getUint16(p + 10, true);
      var compSize = dv.getUint32(p + 20, true);
      var rawSize = dv.getUint32(p + 24, true);
      var nameLen = dv.getUint16(p + 28, true);
      var extraLen = dv.getUint16(p + 30, true);
      var commentLen = dv.getUint16(p + 32, true);
      var localOffset = dv.getUint32(p + 42, true);
      var name = new TextDecoder().decode(u8.subarray(p + 46, p + 46 + nameLen));
      p += 46 + nameLen + extraLen + commentLen;
      if (name.endsWith('/')) continue;
      if (name.indexOf('..') >= 0 || name.startsWith('/') || name.indexOf('\\') >= 0) {
        throw new Error('主题包含非法路径：' + name);
      }
      if (compSize === 0xFFFFFFFF || rawSize === 0xFFFFFFFF) throw new Error('暂不支持 zip64 主题包');
      total += rawSize;
      if (total > MAX_ZIP) throw new Error('主题解压后体积过大');
      if (dv.getUint32(localOffset, true) !== 0x04034b50) throw new Error('主题包条目损坏');
      var lNameLen = dv.getUint16(localOffset + 26, true);
      var lExtraLen = dv.getUint16(localOffset + 28, true);
      var start = localOffset + 30 + lNameLen + lExtraLen;
      var compressed = u8.subarray(start, start + compSize);
      var data;
      if (method === 0) data = compressed;
      else if (method === 8) data = await inflateRaw(compressed);
      else throw new Error('主题包使用了不支持的压缩方式');
      if (TEXT_EXT.test(name)) files[name] = { text: new TextDecoder().decode(data) };
      else files[name] = { dataUrl: 'data:' + mimeOf(name) + ';base64,' + b64(data) };
    }
    return files;
  }

  function parseManifest(files) {
    var raw = files['theme.json'] && files['theme.json'].text;
    if (!raw) throw new Error('主题包缺少 theme.json，已拒绝安装');
    var manifest;
    try { manifest = JSON.parse(raw); } catch (e) { throw new Error('theme.json 不是合法 JSON'); }
    if (!manifest || !/^[a-z0-9_-]{1,40}$/i.test(String(manifest.id || ''))) throw new Error('theme.json 的 id 不合法');
    var entry = String(manifest.entry || 'index.html');
    if (!files[entry]) throw new Error('主题入口不存在：' + entry);
    var perms = Array.isArray(manifest.permissions) ? manifest.permissions.filter(function (x) { return typeof x === 'string'; }) : [];
    return {
      id: String(manifest.id),
      name: String(manifest.name || manifest.id),
      version: String(manifest.version || ''),
      entry: entry,
      permissions: perms,
      minHost: Number(manifest.minHost || 1)
    };
  }

  // ---------------------------------------------------------------- 主题加载
  async function startTheme() {
    if (!theme || !theme.url) {
      theme = { id: 'default', name: '默认主题', url: defaultThemeUrl, sha256: '' };
    }
    var cached = await cacheGet(cacheKey(theme));
    if (cached) {
      theme = Object.assign({}, theme, cached.manifest, { url: theme.url, sha256: cached.sha256 });
      themeStorage = loadThemeStorage(theme.id);
      applyTheme(cached);
      return;
    }
    if (theme.id === 'default' && theme.url === defaultThemeUrl) {
      try {
        await downloadAndApply(defaultThemeUrl, '', { auto: true });
        return;
      } catch (e) {
        showFrameHint('默认主题下载失败：' + e.message);
      }
    }
    showFrameHint('当前浏览器还没有这个主题的缓存');
    openPanel('当前浏览器没有主题缓存，请点「重新下载」；换浏览器后需要重新下载一次。');
  }

  function applyTheme(rec) {
    try {
      // nonce 必须先生成：buildShim 会把它写进主题脚本，桥接消息靠它防重放
      frameNonce = randomId();
      frameReady = false;
      var html = buildSrcdoc(rec);
      showFrameHint('正在加载主题…');
      var frame = $('themeFrame');
      frame.srcdoc = html;
      clearTimeout(loadTimer);
      loadTimer = setTimeout(function () {
        if (!frameReady) showFrameHint('主题加载超时。点右上角「主题」重新选择，或「恢复默认」。');
      }, 12000);
      $('frameHint').classList.add('hidden');
    } catch (e) {
      showFrameHint('主题加载失败：' + e.message);
    }
  }

  /* 主题 HTML 里的引用常带 ?v=52 之类的缓存参数，查文件表前先去掉 */
  function cleanPath(path) {
    return String(path || '').split('?')[0].split('#')[0].replace(/^\.\//, '').replace(/^\//, '');
  }
  function fileText(files, path) {
    var f = files[cleanPath(path)];
    return f && typeof f.text === 'string' ? f.text : null;
  }
  function fileData(files, path) {
    var f = files[cleanPath(path)];
    return f && f.dataUrl ? f.dataUrl : null;
  }
  function safeScript(code) {
    return String(code).replace(/<\/script/gi, '<\\/script');
  }

  function buildStorageSnapshot() {
    var base = {
      baseUrl: API_ORIGIN,
      token: 'host-managed',
      username: (user && user.name) || '',
      user: user || null,
      server: server || null
    };
    var state = {};
    try { state = JSON.parse(themeStorage['si_console_state_v2'] || '{}'); } catch (e) { state = {}; }
    Object.assign(state, base);
    var snap = Object.assign({}, themeStorage);
    snap['si_console_state_v2'] = JSON.stringify(state);
    return snap;
  }

  function buildShim(rec) {
    var texts = {};
    Object.keys(rec.files).forEach(function (k) { if (rec.files[k].text != null) texts[k] = rec.files[k].text; });
    return '(function(){' +
      'var F=' + safeScript(JSON.stringify(texts)) + ';' +
      'var S=' + safeScript(JSON.stringify(buildStorageSnapshot())) + ';' +
      'window.SI_API_BASE=' + JSON.stringify(API_ORIGIN) + ';' +
      'window.__SI_NONCE__=' + JSON.stringify(frameNonce) + ';' +
      'window.__SI_THEME_FILES__=F;' +
      'var mem=Object.assign({},S);' +
      'function post(op,k,v){try{parent.postMessage({__si:1,type:"storage",op:op,key:k,value:v},"*")}catch(e){}}' +
      'var ls={' +
        'get length(){return Object.keys(mem).length},' +
        'key:function(i){return Object.keys(mem)[i]||null},' +
        'getItem:function(k){k=String(k);return Object.prototype.hasOwnProperty.call(mem,k)?mem[k]:null},' +
        'setItem:function(k,v){k=String(k);v=String(v);mem[k]=v;post("set",k,v)},' +
        'removeItem:function(k){k=String(k);delete mem[k];post("remove",k)},' +
        'clear:function(){mem={};post("clear")}' +
      '};' +
      'try{Object.defineProperty(window,"localStorage",{value:ls,configurable:true})}catch(e){}' +
      'try{Object.defineProperty(window,"sessionStorage",{value:ls,configurable:true})}catch(e){}' +
      'var of=window.fetch;' +
      'window.fetch=function(input,init){' +
        'var u=typeof input==="string"?input:(input&&input.url)||"";' +
        'var p=u.split("?")[0].split("#")[0].replace(/^\\.\\//,"").replace(/^\\//,"");' +
        'if(Object.prototype.hasOwnProperty.call(F,p)){' +
          'var t=F[p];var type=/json$/i.test(p)?"application/json":/css$/i.test(p)?"text/css":/html$/i.test(p)?"text/html":"text/plain";' +
          'return Promise.resolve(new Response(t,{status:200,headers:{"Content-Type":type+"; charset=utf-8"}}))' +
        '}' +
        'return of?of(input,init):Promise.reject(new Error("主题内网络已禁用"))' +
      '};' +
    '})();';
  }

  var BRIDGE_JS = '(function(){' +
    'if(!window.SI)return;' +
    'var seq=0,pending={},nonce=window.__SI_NONCE__;' +
    'function call(action,payload){return new Promise(function(resolve,reject){' +
      'var id=++seq;pending[id]={resolve:resolve,reject:reject};' +
      'parent.postMessage(Object.assign({__si:1,type:"bridge",id:id,nonce:nonce,action:action},payload||{}),"*");' +
      'setTimeout(function(){if(pending[id]){delete pending[id];reject(new Error("宿主无响应"))}},20000)' +
    '})}' +
    'window.addEventListener("message",function(ev){var d=ev.data;if(!d||d.__si!==1||d.type!=="bridge-result"||!pending[d.id])return;' +
      'var p=pending[d.id];delete pending[d.id];' +
      'if(d.ok)p.resolve(d.result);else{var e=new Error(d.error||"操作失败");e.status=d.status;e.data=d.data;p.reject(e)}' +
    '});' +
    'SI.api=function(path,opts){opts=opts||{};return call("api",{path:path,opts:{method:opts.method||"GET",body:opts.body,params:opts.params}}).then(function(r){' +
      'if(!r.ok){var E=SI.ApiError||Error;var e=new E(r.status||500,r.error||("HTTP "+r.status),r.data||null);throw e}' +
      'return r' +
    '})};' +
    'SI.login=function(){return Promise.reject(new Error("请在宿主页面登录"))};' +
    'SI.logout=function(){return call("logout").then(function(){location.reload()})};' +
    'SI.wsConnect=function(){};SI.wsActive=function(){return false};SI.wsStop=function(){};' +
    'if(SI.lockBaseUrl)SI.lockBaseUrl();' +
  '})();';

  function buildSrcdoc(rec) {
    var entry = rec.manifest.entry || 'index.html';
    var html = fileText(rec.files, entry);
    if (!html) throw new Error('主题入口不存在');
    var doc = new DOMParser().parseFromString(html, 'text/html');
    var csp = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
      "img-src " + API_ORIGIN + " data:; media-src https:; font-src data:; " +
      "connect-src 'none'; worker-src 'none'; form-action 'none'; base-uri 'none'";
    var meta = doc.createElement('meta');
    meta.setAttribute('http-equiv', 'Content-Security-Policy');
    meta.setAttribute('content', csp);
    doc.head.prepend(meta);

    var shim = doc.createElement('script');
    shim.textContent = buildShim(rec);
    doc.head.prepend(shim);

    var bridgeInserted = false;
    Array.prototype.slice.call(doc.querySelectorAll('link[rel="stylesheet"]')).forEach(function (link) {
      var href = link.getAttribute('href');
      var css = fileText(rec.files, href);
      if (css == null) { link.remove(); return; }
      var style = doc.createElement('style');
      style.textContent = String(css).replace(/<\/style/gi, '<\\/style');
      link.replaceWith(style);
    });
    Array.prototype.slice.call(doc.querySelectorAll('script[src]')).forEach(function (script) {
      var src = script.getAttribute('src');
      var code = fileText(rec.files, src);
      if (code == null) { script.remove(); return; }
      if (/config\.js(\?|$)/i.test(src)) {
        code = String(code).replace(/window\.SI_API_BASE\s*=\s*['"][^'"]*['"]\s*;?/,
          'window.SI_API_BASE=' + JSON.stringify(API_ORIGIN) + ';');
      }
      var inline = doc.createElement('script');
      inline.textContent = safeScript(code);
      script.replaceWith(inline);
      if (/core\.js(\?|$)/i.test(src)) {
        var bridge = doc.createElement('script');
        bridge.textContent = BRIDGE_JS;
        inline.after(bridge);
        bridgeInserted = true;
      }
    });
    if (!bridgeInserted) {
      var tail = doc.createElement('script');
      tail.textContent = BRIDGE_JS;
      doc.body.appendChild(tail);
    }
    Array.prototype.slice.call(doc.querySelectorAll('img[src]')).forEach(function (img) {
      var data = fileData(rec.files, img.getAttribute('src'));
      if (data) img.src = data;
    });
    Array.prototype.slice.call(doc.querySelectorAll('link[rel="icon"]')).forEach(function (link) {
      var data = fileData(rec.files, link.getAttribute('href'));
      if (data) link.href = data; else link.remove();
    });
    var ready = doc.createElement('script');
    ready.textContent = "parent.postMessage({__si:1,type:'ready'},'*');";
    doc.body.appendChild(ready);
    return '<!doctype html>' + doc.documentElement.outerHTML;
  }

  // ---------------------------------------------------------------- 下载/应用
  async function downloadFromInput(redownload) {
    var url = redownload && theme && theme.url ? theme.url : $('themeUrl').value.trim();
    if (!url) { setMsg('themeMsg', '先填主题包地址', 'error'); return; }
    var expected = redownload && theme ? (theme.sha256 || '') : '';
    try {
      setMsg('themeMsg', '正在下载…');
      await downloadAndApply(url, expected, {});
      setMsg('themeMsg', '已应用主题', 'ok');
      setTimeout(closePanel, 600);
    } catch (e) {
      setMsg('themeMsg', e.message || '下载失败', 'error');
    }
  }

  async function downloadAndApply(url, expectedSha, opts) {
    url = String(url || '').trim();
    if (!/^https:\/\//i.test(url) && !/^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?\//i.test(url)) {
      throw new Error('主题地址必须是 HTTPS（本机调试可用 http://127.0.0.1）');
    }
    var res = await fetch(url, { cache: 'no-store', credentials: 'omit' });
    if (!res.ok) throw new Error('下载失败：HTTP ' + res.status + '（主题站要允许跨域）');
    var buf = await res.arrayBuffer();
    if (buf.byteLength > MAX_ZIP) throw new Error('主题包超过 8MB');
    var hash = await sha256Hex(buf);
    if (expectedSha && hash !== expectedSha) {
      var trust = await confirmAction('主题包内容已变化',
        '地址没有变，但压缩包哈希与上次记录不一致。\n\n旧：' + expectedSha + '\n新：' + hash +
        '\n\n只有确认这是你信任的更新时才继续。');
      if (!trust) throw new Error('已取消');
    }
    var files = await unzip(buf);
    var manifest = parseManifest(files);
    var rec = { manifest: manifest, files: files, url: url, sha256: hash, savedAt: Date.now() };
    await cachePut(cacheKey({ id: manifest.id, sha256: hash }), rec);
    theme = Object.assign({}, manifest, { url: url, sha256: hash });
    localStorage.setItem(THEME_KEY, JSON.stringify(theme));
    await saveThemeToAccount(theme);
    themeStorage = loadThemeStorage(theme.id);
    applyTheme(rec);
    renderThemePanel();
    if (!opts.auto) toast('主题已应用：' + manifest.name, 'ok');
  }

  function loadThemeStorage(id) {
    try { return JSON.parse(localStorage.getItem('si_host_theme_state_' + id) || '{}') || {}; }
    catch (e) { return {}; }
  }
  function saveThemeStorage() {
    if (!theme) return;
    try { localStorage.setItem('si_host_theme_state_' + theme.id, JSON.stringify(themeStorage)); } catch (e) { /* 配额满就放弃 */ }
  }

  async function saveThemeToAccount(cfg) {
    try {
      var r = await api('/api/settings');
      var s = r.settings || {};
      s.theme = cfg;
      await api('/api/settings', { method: 'POST', body: s });
      settingsCache = s;
    } catch (e) { /* 同步失败不影响本机使用 */ }
  }

  // ---------------------------------------------------------------- 恢复
  function confirmThenRecover() {
    confirmAction('恢复默认主题', '会清除当前自定义主题和本机主题缓存，然后重新加载默认主题。\n账号里的主题地址也会被清空。').then(function (ok) {
      if (ok) recoverTheme();
    });
  }

  async function recoverTheme() {
    theme = null;
    localStorage.removeItem(THEME_KEY);
    try { await cacheClear(); } catch (e) { /* 缓存清不掉也继续 */ }
    try {
      var r = await api('/api/settings');
      var s = r.settings || {};
      delete s.theme;
      await api('/api/settings', { method: 'POST', body: s });
    } catch (e) { /* 忽略 */ }
    pendingRecover = false;
    showShell();
    showFrameHint('正在恢复默认主题…');
    theme = { id: 'default', name: '默认主题', url: defaultThemeUrl, sha256: '' };
    try {
      await downloadAndApply(defaultThemeUrl, '', { auto: true });
      showFrameHint('');
      toast('已恢复默认主题', 'ok');
    } catch (e) {
      showFrameHint('默认主题下载失败：' + e.message);
      openPanel('自定义主题已清除。默认主题下载失败：' + e.message);
    }
  }

  // ---------------------------------------------------------------- 面板
  function openPanel(message) {
    $('themePanel').classList.remove('hidden');
    $('themeUrl').value = (theme && theme.url) || defaultThemeUrl;
    renderThemePanel();
    setMsg('themeMsg', message || '');
  }
  function closePanel() { $('themePanel').classList.add('hidden'); }

  function permissionLabel(p) {
    return {
      'read:server': '读取服务器名 / 在线人数 / 自己的账号信息',
      'read:songs': '读取搜索、歌单、我喜欢的歌曲',
      'read:players': '读取在线玩家名单',
      'read:chat': '读取聊天和事件流（隐私敏感）',
      'read:playing': '读取点歌队列和正在播放',
      'ui:compose-chat': '打开聊天框预填内容（发送前由你确认）',
      'action:request-song': '请求点歌（每次由你确认）'
    }[p] || p;
  }

  function renderThemePanel() {
    if (!theme) {
      $('themeCurrent').textContent = '当前：未安装主题';
      $('themePerms').textContent = '—';
      return;
    }
    $('themeCurrent').innerHTML =
      '当前：<b>' + esc(theme.name || theme.id) + '</b>' +
      (theme.version ? ' · v' + esc(theme.version) : '') +
      '<br>地址：' + esc(theme.url || '') +
      (theme.sha256 ? '<br>SHA-256：' + esc(theme.sha256) : '');
    var perms = Array.isArray(theme.permissions) ? theme.permissions : [];
    $('themePerms').innerHTML = perms.length
      ? perms.map(function (p) { return '<div>· ' + esc(permissionLabel(p)) + '</div>'; }).join('')
      : '没有声明额外权限';
  }

  function confirmAction(title, text) {
    return new Promise(function (resolve) {
      if (confirmResolve) { confirmResolve(false); confirmResolve = null; }
      confirmResolve = resolve;
      $('confirmTitle').textContent = title;
      $('confirmText').textContent = text;
      $('confirmPanel').classList.remove('hidden');
    });
  }
  function finishConfirm(ok) {
    $('confirmPanel').classList.add('hidden');
    var r = confirmResolve;
    confirmResolve = null;
    if (r) r(ok);
  }

  // ---------------------------------------------------------------- 消息 / 能力桥
  async function onMessage(ev) {
    var frame = $('themeFrame');
    if (ev.source !== frame.contentWindow) return;
    var d = ev.data;
    if (!d || d.__si !== 1) return;
    window.__siDebug.messages++;
    if (d.type === 'bridge') window.__siDebug.bridge++;
    if (d.type === 'ready') {
      frameReady = true;
      clearTimeout(loadTimer);
      showFrameHint('');
      return;
    }
    if (d.type === 'storage') {
      if (d.op === 'set') themeStorage[String(d.key)] = String(d.value);
      else if (d.op === 'remove') delete themeStorage[String(d.key)];
      else if (d.op === 'clear') themeStorage = {};
      saveThemeStorage();
      return;
    }
    if (d.type !== 'bridge') return;
    try {
      if (d.nonce !== frameNonce) throw new Error('主题会话已失效');
      var result = await handleBridge(d);
      window.__siDebug.results++;
      frame.contentWindow.postMessage({ __si: 1, type: 'bridge-result', id: d.id, ok: true, result: result }, '*');
    } catch (e) {
      window.__siDebug.errors.push(String(e && e.message || e));
      frame.contentWindow.postMessage({
        __si: 1, type: 'bridge-result', id: d.id, ok: false,
        status: e.status || 400, error: e.message || '操作失败', data: e.data || null
      }, '*');
    }
  }

  function hasPerm(p) {
    return !!(theme && Array.isArray(theme.permissions) && theme.permissions.indexOf(p) >= 0);
  }

  function permissionFor(path, method) {
    if (path === '/api/logout') return null;
    if (path === '/api/settings') return 'read:server';
    if (method === 'POST' && path === '/api/request') return 'action:request-song';
    if (method === 'POST' && path === '/api/message') return 'ui:compose-chat';
    if (/^\/api\/(health|server|me)(\?|$)/.test(path)) return 'read:server';
    if (/^\/api\/netease\/status(\?|$)/.test(path)) return 'read:server';
    if (/^\/api\/(search|playlists|playlist|liked|resolve)(\?|$)/.test(path)) return 'read:songs';
    if (/^\/api\/(players|webplayers)(\?|$)/.test(path)) return 'read:players';
    if (/^\/api\/(chat|events)(\?|$)/.test(path)) return 'read:chat';
    if (/^\/api\/(entries|history|playing)(\?|$)/.test(path)) return 'read:playing';
    return null;
  }

  async function handleBridge(msg) {
    if (msg.action === 'logout') { await doLogout(); return { ok: true }; }
    if (msg.action !== 'api') throw new Error('不支持的主题操作');
    var path = String(msg.path || '');
    if (path.indexOf('/api/') !== 0 || path.indexOf('..') >= 0) throw new Error('非法接口');
    var opts = msg.opts || {};
    var method = String(opts.method || 'GET').toUpperCase();
    if (method !== 'GET' && method !== 'POST') throw new Error('不支持的请求方式');
    var perm = permissionFor(path, method);
    if (perm && !hasPerm(perm)) {
      var err = new Error('主题没有声明权限：' + permissionLabel(perm));
      err.status = 403;
      throw err;
    }
    if (!perm) {
      var denied = new Error('主题不能调用这个接口');
      denied.status = 403;
      throw denied;
    }

    if (method === 'POST' && path === '/api/settings') {
      var cur = await api('/api/settings');
      var s = cur.settings || {};
      s.themePrefs = opts.body || {};
      await api('/api/settings', { method: 'POST', body: s });
      return { ok: true, data: { ok: true, settings: s.themePrefs }, status: 200 };
    }
    if (method === 'GET' && path === '/api/settings') {
      var cur2 = await api('/api/settings');
      var prefs = (cur2.settings && cur2.settings.themePrefs) || {};
      return { ok: true, data: { ok: true, settings: prefs }, status: 200 };
    }
    if (method === 'POST' && path === '/api/request') {
      var b = opts.body || {};
      var ok1 = await confirmAction('主题请求点歌',
        '歌曲：' + (b.name || '未知歌曲') + (b.artist ? ' - ' + b.artist : '') +
        '\n目标：' + (b.target || 'self') + '\n\n确认后才会提交给服务器。');
      if (!ok1) { var e1 = new Error('用户取消'); e1.status = 403; throw e1; }
    }
    if (method === 'POST' && path === '/api/message') {
      var b2 = opts.body || {};
      var ok2 = await confirmAction('主题请求发送消息',
        '收件人：' + (b2.target || '全服') + '\n\n内容：\n' + (b2.text || '') +
        '\n\n确认后由宿主发送，主题不能自行群发。');
      if (!ok2) { var e2 = new Error('用户取消'); e2.status = 403; throw e2; }
    }
    if (method === 'POST' && path === '/api/logout') {
      await doLogout();
      return { ok: true, data: { ok: true }, status: 200 };
    }

    var url = path;
    if (opts.params && typeof opts.params === 'object') {
      var q = new URLSearchParams();
      Object.keys(opts.params).forEach(function (k) {
        var v = opts.params[k];
        if (v !== undefined && v !== null && v !== '') q.set(k, v);
      });
      var qs = q.toString();
      if (qs) url += (url.indexOf('?') >= 0 ? '&' : '?') + qs;
    }
    var r = await rawApi(url, { method: method, body: method === 'GET' ? undefined : (opts.body || {}) });
    return { ok: r.ok, data: r.data, status: r.status, error: (r.data && r.data.error) || '' };
  }
})();
