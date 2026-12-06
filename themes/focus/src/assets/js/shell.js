/* ============================================================
   点歌台 · 页面外壳
   顶部 tab + 手机端底栏 + 右缘小箭头呼出的「正在听 / 播放列表」侧栏。
   真实模式：没有登录就全屏拦住，登录后各页面才开始请求接口。
   ============================================================ */
(function () {
  'use strict';
  var SI = window.SI;

  var ICON = {
    play:     '<path d="M8 5.5v13l11-6.5z"/>',
    pause:    '<path d="M9 5v14M15 5v14"/>',
    search:   '<circle cx="11" cy="11" r="7"/><path d="M20 20l-4-4"/>',
    heart:    '<path d="M20.8 5.6a5.2 5.2 0 0 0-7.4 0L12 7l-1.4-1.4a5.2 5.2 0 0 0-7.4 7.4L12 21l8.8-8a5.2 5.2 0 0 0 0-7.4z"/>',
    chat:     '<path d="M21 11.5a8.5 8.5 0 0 1-12.2 7.7L4 20l.8-4.8A8.5 8.5 0 1 1 21 11.5z"/>',
    settings: '<path d="M4 7h9M17 7h3M4 17h3M11 17h9"/><circle cx="15" cy="7" r="2"/><circle cx="9" cy="17" r="2"/>',
    plus:     '<path d="M12 5v14M5 12h14"/>',
    note:     '<circle cx="7" cy="18" r="3"/><circle cx="18" cy="16" r="3"/><path d="M10 18V5l11-2v13"/>',
    sakura:   '<path d="M12 2.8c1.9 0 3 1.9 2.6 3.8 1.9-1 4.3-.5 4.8 1.4.5 1.9-.9 3.4-2.8 3.9 1.9.5 3.3 2 2.8 3.9-.5 1.9-2.9 2.4-4.8 1.4.4 1.9-.7 3.8-2.6 3.8s-3-1.9-2.6-3.8c-1.9 1-4.3.5-4.8-1.4-.5-1.9.9-3.4 2.8-3.9-1.9-.5-3.3-2-2.8-3.9.5-1.9 2.9-2.4 4.8-1.4C9 4.7 10.1 2.8 12 2.8z"/><circle cx="12" cy="12" r="2.2"/>',
    users:    '<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20a6.5 6.5 0 0 1 13 0"/><path d="M16 5.2a3.5 3.5 0 0 1 0 6.6M17.5 14.5a6.5 6.5 0 0 1 4 5.5"/>',
    refresh:  '<path d="M20 11a8 8 0 1 0-2.3 6.3M20 5v6h-6"/>',
    download: '<path d="M12 3v12M7 11l5 5 5-5M4 20h16"/>',
    copy:     '<rect x="9" y="9" width="12" height="12" rx="2"/><path d="M15 9V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h4"/>',
    send:     '<path d="M21 3L3 10.5l7 2.5 2.5 7L21 3z"/><path d="M10 13L21 3"/>',
    sun:      '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>',
    moon:     '<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z"/>',
    qr:       '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><path d="M14 14h3v3h-3zM20 14h1M14 20h3M20 17v4"/>',
    shield:   '<path d="M12 3l8 3v6c0 5-3.4 8-8 9-4.6-1-8-4-8-9V6l8-3z"/><path d="M9 12l2 2 4-4"/>',
    check:    '<path d="M4 12.5l5 5L20 6.5"/>',
    clock:    '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>',
    sparkle:  '<path d="M12 2l1.8 6.2L20 10l-6.2 1.8L12 18l-1.8-6.2L4 10l6.2-1.8L12 2z"/>',
    list:     '<path d="M9 6h12M9 12h12M9 18h12"/><circle cx="4" cy="6" r="1"/><circle cx="4" cy="12" r="1"/><circle cx="4" cy="18" r="1"/>',
    external: '<path d="M14 4h6v6M20 4l-9 9M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5"/>',
    chevron:  '<path d="M9 6l6 6-6 6"/>',
    chevronLeft: '<path d="M15 6l-6 6 6 6"/>'
  };
  function svg(name) {
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">' + (ICON[name] || '') + '</svg>';
  }
  SI.icon = svg;

  /* 主导航：4 个玩家页。接口调试台只从设置进入。 */
  var NAV = [
    { page: 'request',  href: 'index.html',    label: '点歌', icon: 'search' },
    { page: 'chat',     href: 'chat.html',     label: '聊天', icon: 'chat' },
    { page: 'settings', href: 'settings.html', label: '设置', icon: 'settings' }
  ];
  var TITLES = { request: '点歌', chat: '聊天', settings: '设置', api: '接口调试台' };
  SI.navTitle = function (page) { return TITLES[page] || '点歌台'; };

  /* -------------------------------------------------- 自动接入
     服主把带 ?api=...&token=... 的链接发到群里，玩家点开就直接连上。
     没有 token 时先弹登录门。 */
  function autoConnect() {
    var api = SI.param('api'), token = SI.param('token'), user = SI.param('user');
    /* 服务器地址只认控制台链接里的 http(s) 地址；登录页不再提供输入框 */
    if (api && /^https?:\/\//i.test(api)) {
      var patch = { baseUrl: api.replace(/\/+$/, '') };
      if (token) patch.token = token;
      if (user) patch.username = user;
      SI.set(patch);
    }
    SI.lockBaseUrl();
  }

  /* -------------------------------------------------- 登录门
     真实模式下没有 token 时全屏拦住，只填游戏名 / 网页密码登录。
     服务器地址来自控制台链接（?api=）或页面部署配置，登录后不可修改。 */
  var authResolve;
  SI.authReady = new Promise(function (resolve) { authResolve = resolve; });

  function gateBusy(btn, on, label) {
    if (!btn) return;
    if (on) { btn.dataset.old = btn.innerHTML; btn.disabled = true; btn.innerHTML = label || '稍等…'; }
    else { btn.disabled = false; if (btn.dataset.old) btn.innerHTML = btn.dataset.old; }
  }

  function showAuthGate(message) {
    var root = SI.qs('#authRoot');
    if (!root) {
      root = document.createElement('div');
      root.id = 'authRoot';
      document.body.appendChild(root);
    }
    root.innerHTML =
      '<div class="auth-gate" id="authGate">' +
        '<div class="auth-card card solid">' +
          '<div class="auth-head">' +
            '<span class="brand-mark">' + svg('note') + '</span>' +
            '<div><h1>连接服务器</h1><p class="card-sub">用游戏名和网页密码登录</p></div>' +
          '</div>' +
          '<div class="small dim" style="margin-top:22px;word-break:break-all">服务器地址由控制台链接指定：' +
            SI.esc(SI.apiBase()) + '</div>' +
          '<div class="field" style="margin-top:14px"><label for="authName">游戏里的名字</label>' +
            '<input class="input" id="authName" placeholder="你的 Minecraft 名字" autocomplete="username">' +
          '</div>' +
          '<div class="field"><label for="authPwd">网页密码</label>' +
            '<input class="input" id="authPwd" type="password" placeholder="进服时在聊天框设置的密码" autocomplete="current-password">' +
          '</div>' +
          '<button class="btn btn-primary btn-block" id="authSubmit" style="margin-top:20px">登录并进入</button>' +
          '<div id="authMsg"></div>' +
        '</div>' +
      '</div>';

    var nameEl = SI.qs('#authName'), pwdEl = SI.qs('#authPwd');
    if (nameEl) nameEl.value = SI.state.username || '';
    if (pwdEl) pwdEl.value = '';
    if (message) SI.qs('#authMsg').innerHTML = '<div class="msg error">' + SI.esc(message) + '</div>';
    if (nameEl) nameEl.focus();

    function fail(text) {
      var el = SI.qs('#authMsg');
      if (el) el.innerHTML = '<div class="msg error">' + SI.esc(text) + '</div>';
    }

    async function submit() {
      var name = String(nameEl && nameEl.value || '').trim();
      var pwd = String(pwdEl && pwdEl.value || '');
      if (!name || !pwd) { fail('把名字和密码都填一下'); return; }
      var btn = SI.qs('#authSubmit');
      gateBusy(btn, true, '连接中…');
      try {
        await SI.login({ username: name, password: pwd });
        var msg = SI.qs('#authMsg');
        if (msg) msg.innerHTML = '<div class="msg info">连上了，正在进入…</div>';
        setTimeout(function () { location.reload(); }, 450);
      } catch (e) {
        gateBusy(btn, false);
        fail((SI.friendly ? SI.friendly(e) : (e && e.message)) || '登录失败');
      }
    }

    var submitBtn = SI.qs('#authSubmit');
    if (submitBtn) submitBtn.addEventListener('click', submit);
    if (pwdEl) pwdEl.addEventListener('keydown', function (e) { if (e.key === 'Enter') submit(); });
  }

  async function ensureAuth() {
    if (!SI.state.token) { showAuthGate(); authResolve('gate'); return; }
    try {
      var me = await SI.api('/api/me');
      var d = (me && me.data) || {};
      if (d.loggedIn || (d.user && d.user.name)) {
        authResolve('auth');
      } else {
        SI.set({ token: '' });
        showAuthGate('登录已经过期，重新登录一下');
        authResolve('gate');
      }
    } catch (e) {
      if (e.status === 401) {
        SI.set({ token: '' });
        showAuthGate('登录已经过期，重新登录一下');
      } else {
        /* 网络问题先别清 token，恢复后刷新页面还能直接进 */
        showAuthGate('暂时连不上服务器，检查地址后再试');
      }
      authResolve('gate');
    }
  }

  function renderShell() {
    var page = document.body.dataset.page;

    var header = SI.qs('#appHeader');
    if (header) {
      var tabs = NAV.map(function (it) {
        return '<a href="' + it.href + '" data-page="' + it.page + '" class="' +
          (it.page === page ? 'active' : '') + '">' + it.label + '</a>';
      }).join('');
      header.innerHTML =
        '<a class="brand" href="index.html" data-page="request">' +
          '<span class="brand-mark" id="sideToggle" role="button" tabindex="0" title="正在播放" aria-label="正在播放" aria-expanded="false">' + svg('note') + '</span>' +
          '<span><span class="brand-name" id="brandName">' +
            SI.esc((SI.state.server && SI.state.server.name) || '点歌台') +
          '</span><br><span class="brand-sub">清听 · 点歌台</span></span>' +
        '</a>' +
        '<nav class="top-tabs">' + tabs + '</nav>' +
        '<div class="header-right">' +
          '<span class="badge warn hidden" id="offlineBadge" title="服务器暂时连不上，显示的是本地缓存">离线模式</span>' +
          '<a class="status-pill" id="statusPill" href="settings.html" data-page="settings" title="查看连接状态">' +
            '<span class="status-dot"></span><span id="statusText">' +
              (SI.state.token ? '连接中…' : '未登录') + '</span>' +
          '</a>' +
          '<button class="icon-btn hide-sm" id="btnTheme" title="切换明暗">' + svg(SI.state.theme === 'light' ? 'moon' : 'sun') + '</button>' +
          '<span class="user-chip" id="userChip"></span>' +
        '</div>';

      var btn = SI.qs('#btnTheme');
      if (btn) btn.addEventListener('click', function () {
        SI.toggleTheme();
        this.innerHTML = svg(SI.state.theme === 'light' ? 'moon' : 'sun');
      });
    }

    var bottom = SI.qs('#bottomNav');
    if (bottom) {
      bottom.innerHTML = NAV.map(function (it) {
        return '<a href="' + it.href + '" data-page="' + it.page + '" class="' +
          (it.page === page ? 'active' : '') + '">' +
          svg(it.icon) + '<span>' + it.label + '</span></a>';
      }).join('');
    }
  }

  /* -------------------------------------------------- 离线提示 */
  function setOfflineMode(on) {
    var b = SI.qs('#offlineBadge');
    if (b) b.classList.toggle('hidden', !on);
    document.body.classList.toggle('offline-mode', !!on);
  }
  SI.setOfflineMode = setOfflineMode;

  /* -------------------------------------------------- 首屏加载动画
     进度：检查缓存 → 连接服务器 → 拉取数据 → 就绪；连接失败由重试面板承接。 */
  var loaderEl = null;
  function showLoader(step, pct) {
    if (!loaderEl) {
      /* HTML 里预置了静态加载层，直接接管它，避免脚本到位后闪一下再重建 */
      loaderEl = document.getElementById('bootStatic');
      if (!loaderEl) {
        loaderEl = document.createElement('div');
        document.body.appendChild(loaderEl);
      }
      loaderEl.id = 'bootLoader';
      loaderEl.className = 'boot-loader';
      loaderEl.innerHTML =
        '<div class="boot-card">' +
          '<div class="boot-logo">' + svg('note') + '</div>' +
          '<div class="boot-title">点歌台</div>' +
          '<div class="boot-bar"><div class="boot-fill"></div></div>' +
          '<div class="boot-pct">0%</div>' +
          '<div class="boot-step">正在准备…</div>' +
          '<div class="boot-error" hidden></div>' +
        '</div>';
    }
    loaderEl.hidden = false;
    loaderEl.classList.remove('done', 'failed');
    var fill = SI.qs('.boot-fill', loaderEl), pctEl = SI.qs('.boot-pct', loaderEl);
    var stepEl = SI.qs('.boot-step', loaderEl);
    if (fill) fill.style.width = Math.max(0, Math.min(100, pct)) + '%';
    if (pctEl) pctEl.textContent = Math.round(pct) + '%';
    if (stepEl) stepEl.textContent = step;
  }
  function hideLoader() {
    if (!loaderEl) return;
    loaderEl.classList.add('done');
    setTimeout(function () { if (loaderEl) loaderEl.hidden = true; }, 320);
  }
  /* 连接失败：留在加载层里给友好提示 + 重试，已缓存的页面和聊天都不清 */
  function loaderFail(message, retry) {
    if (!loaderEl) showLoader('连接失败', 55);
    loaderEl.hidden = false;
    loaderEl.classList.remove('done');
    loaderEl.classList.add('failed');
    var step = SI.qs('.boot-step', loaderEl), fill = SI.qs('.boot-fill', loaderEl);
    var pct = SI.qs('.boot-pct', loaderEl);
    if (step) step.textContent = '连接失败';
    if (fill) fill.style.width = '55%';
    if (pct) pct.textContent = '55%';
    var box = SI.qs('.boot-error', loaderEl);
    if (box) {
      box.hidden = false;
      box.innerHTML = '<p>' + SI.esc(message) + '</p>' +
        '<button class="btn btn-primary" id="bootRetry">重试连接</button>';
      var b = SI.qs('#bootRetry', box);
      if (b) b.addEventListener('click', function () {
        box.hidden = true;
        loaderEl.classList.remove('failed');
        showLoader('重新连接…', 55);
        retry();
      });
    }
  }
  SI.showLoader = showLoader;
  SI.hideLoader = hideLoader;
  SI.loaderFail = loaderFail;

  /** 只切高亮，不重建外壳（重建会丢掉顶栏上已绑的事件） */
  function setActiveNav(page) {
    SI.qsa('#appHeader .top-tabs a, #bottomNav a').forEach(function (a) {
      a.classList.toggle('active', a.dataset.page === page);
    });
  }

  /* -------------------------------------------------- 连接状态 */
  async function refreshHeader() {
    var pill = SI.qs('#statusPill'), text = SI.qs('#statusText'), chip = SI.qs('#userChip');
    try {
      var r = await SI.api('/api/me');
      var d = r.data || {};
      SI.state.user = d.user || null;
      SI.state.server = d.server || null;
      if (d.user && d.user.name && d.user.name !== SI.state.username) {
        SI.state.username = d.user.name;
        SI.save();
      }
      if (chip) chip.innerHTML = SI.avatar(SI.state.username || '?', d.user && d.user.avatar) +
        '<span>' + SI.esc(SI.state.username || '玩家') + '</span>';
      if (pill && text) {
        pill.className = 'status-pill good';
        text.textContent = ((d.server && d.server.online) || 0) + ' 人在线';
      }
      var brandName = SI.qs('#brandName');
      if (brandName) brandName.textContent = (d.server && d.server.name) || '点歌台';
      SI.emit('connected', d);
    } catch (e) {
      if (chip) chip.innerHTML = SI.avatar(SI.state.username || '?', null) +
        '<span>' + SI.esc(SI.state.username || '玩家') + '</span>';
      if (pill && text) {
        pill.className = 'status-pill bad';
        text.textContent = '还没连上服务器';
      }
      SI.emit('disconnected', e);
    }
  }
  SI.refreshHeader = refreshHeader;
  SI.on('avatars-refreshed', function () { refreshHeader(); });

  /* 播放给谁：玩家语言，不出现 target / broadcast 这类词。
     mode: 'request'（默认，点歌）/ 'chat'（发消息）/ 'default'（设置页默认值）。
     点歌模式下，收不到歌的选项直接禁用 —— 以前默认选「只放给我自己听」，
     人不在服里时服务端会拒绝，看起来就像点了没反应。 */
  SI.fillTargets = async function (select, mode) {
    if (!select) return null;
    var chat = mode === 'chat';
    var request = !chat;
    var fallback = chat ? (SI.state.chatTarget || '__all__') : (SI.state.target || 'self');
    var summary = { online: 0, canHear: 0, selfOnline: false, allowBroadcast: true, ok: false };

    function pickDefault() {
      var opts = Array.prototype.slice.call(select.options);
      var want = opts.filter(function (o) { return o.value === fallback; })[0];
      if (want && !want.disabled) { select.value = fallback; return; }
      /* 记着的目标现在不可用（比如「只放给我自己听」但我已经不在服里）：
         优先落到「全服」，别默认替用户挑一个具体玩家。 */
      var allEnabled = opts.filter(function (o) { return o.value === '__all__' && !o.disabled; })[0];
      if (allEnabled) { select.value = '__all__'; return; }
      var firstEnabled = opts.filter(function (o) { return !o.disabled; })[0];
      if (firstEnabled) { select.value = firstEnabled.value; return; }
      /* 全部不可用（现在没人能收歌）：仍然选中「全服」，
         配合下面的常驻说明，别让下拉框看起来是空的。 */
      var all = opts.filter(function (o) { return o.value === '__all__'; })[0];
      if (all) { select.value = '__all__'; return; }
      if (want) select.value = fallback;
    }

    try {
      var r = await SI.api('/api/players');
      var d = r.data || {};
      var players = d.players || [];
      summary.ok = true;
      summary.allowBroadcast = d.allowBroadcast !== false;
      summary.online = typeof d.online === 'number' ? d.online : players.length;
      summary.canHear = typeof d.canHear === 'number' ? d.canHear
        : players.filter(function (p) { return p.hasCu; }).length;
      summary.selfOnline = players.some(function (p) { return p.self; });

      var h = '';
      /* 「放给我自己」需要我在服里，否则服务端一定拒绝 */
      var selfOff = request && !summary.selfOnline;
      /* 选项只写对象本身：我自己 / 玩家名 / 全服。
         能不能收到用 disabled 表示，不在文字里堆解释。 */
      h += '<option value="self"' + (selfOff ? ' disabled' : '') + '>我自己</option>';

      players.forEach(function (p) {
        if (p.self) return;
        var mute = request && !p.hasCu;
        h += '<option value="' + SI.esc(p.name) + '"' + (mute ? ' disabled' : '') + '>' +
          SI.esc(p.name) + '</option>';
      });

      if (summary.allowBroadcast) {
        var deaf = request && summary.canHear === 0;
        h += '<option value="__all__"' + (deaf ? ' disabled' : '') + '>全服</option>';
      }
      select.innerHTML = h;
      pickDefault();
    } catch (e) {
      select.innerHTML = '<option value="self">我自己</option>' +
        '<option value="__all__">全服</option>';
      select.value = chat ? '__all__' : 'self';
    }
    select.onchange = function () {
      if (chat) SI.set({ chatTarget: select.value });
      else SI.set({ target: select.value });
      SI.emit('target', select.value);
    };
    /* 自定义下拉：原生 select 只当数据容器，界面由 .pick 绘制 */
    if (select.dataset && select.dataset.pick) {
      setupPick(select);
      if (select._pickRefresh) select._pickRefresh();
    }
    SI.emit('targets', summary);
    return summary;
  };

  /* ============================================================
     自定义选择器
     原生 <select> 在不同系统里长得完全不一样，这里统一成按钮 + 浮层。
     ============================================================ */
  function setupPick(select) {
    var pick = select.closest ? select.closest('.pick') : null;
    if (!pick) return;
    var btn = pick.querySelector('.pick-btn');
    var menu = pick.querySelector('.pick-menu');
    var valueEl = pick.querySelector('.pick-value');
    if (!btn || !menu || !valueEl) return;

    function sync() {
      var opt = select.options[select.selectedIndex];
      valueEl.textContent = opt ? opt.textContent : '';
    }
    function close() {
      pick.classList.remove('open');
      btn.setAttribute('aria-expanded', 'false');
      menu.classList.remove('open', 'drop-up');
      menu.removeAttribute('style');
      if (menu.parentNode && menu.parentNode !== pick) pick.appendChild(menu);
    }
    /* 浮层打开时挂到 body 上用 fixed 定位。
       main 自带 stacking context，留在卡片里的话 z-index 再高也压不过
       fixed 的底部导航；固定定位同时也不受任何父级 overflow 裁剪。 */
    function placeMenu() {
      var rect = btn.getBoundingClientRect();
      var vw = window.innerWidth || document.documentElement.clientWidth;
      var vh = window.innerHeight || document.documentElement.clientHeight;
      var nav = document.getElementById('bottomNav');
      var bottomLimit = vh;
      if (nav) {
        var nr = nav.getBoundingClientRect();
        if (window.getComputedStyle(nav).display !== 'none' && nr.height > 0) bottomLimit = nr.top;
      }
      var gap = 10, pad = 8, cap = 288;
      var block = pick.classList.contains('pick-block');
      var w = Math.min(block ? rect.width : 200, vw - pad * 2);
      var left = block ? rect.left : rect.right - w;
      left = Math.max(pad, Math.min(left, vw - pad - w));
      menu.style.maxHeight = '';
      menu.style.position = 'fixed';
      menu.style.zIndex = '90';
      menu.style.width = w + 'px';
      menu.style.left = left + 'px';
      menu.style.right = 'auto';
      menu.style.top = 'auto';
      menu.style.bottom = 'auto';
      var below = Math.max(0, bottomLimit - rect.bottom - gap);
      var above = Math.max(0, rect.top - gap);
      var natural = Math.min(cap, menu.scrollHeight || cap);
      if (below < natural && above > below) {
        /* 下方放不下就向上翻：用 bottom 锚定，菜单底边贴着按钮，
           高度按内容自然收缩，不会因为预留 288px 而在中间留一大块空档 */
        menu.classList.add('drop-up');
        menu.style.maxHeight = Math.min(cap, Math.max(120, above)) + 'px';
        menu.style.bottom = (vh - rect.top + gap) + 'px';
      } else {
        menu.classList.remove('drop-up');
        menu.style.maxHeight = Math.min(cap, Math.max(120, below)) + 'px';
        menu.style.top = (rect.bottom + gap) + 'px';
      }
    }
    function open() {
      pick.classList.add('open');
      btn.setAttribute('aria-expanded', 'true');
      if (menu.parentNode !== document.body) document.body.appendChild(menu);
      menu.classList.add('open');
      placeMenu();
      var active = menu.querySelector('.pick-item.active:not(:disabled)');
      if (active) menu.scrollTop = Math.max(0, active.offsetTop - menu.clientHeight / 2 + active.offsetHeight / 2);
    }
    function markActive() {
      Array.prototype.forEach.call(menu.querySelectorAll('.pick-item'), function (el) {
        var on = el.dataset.value === select.value;
        el.classList.toggle('active', on);
        el.setAttribute('aria-selected', on ? 'true' : 'false');
      });
      sync();
    }
    function choose(value) {
      select.value = value;
      select.dispatchEvent(new Event('change', { bubbles: true }));
      markActive();
      close();
      try { btn.focus({ preventScroll: true }); } catch (e) { btn.focus(); }
    }
    function rebuild() {
      menu.innerHTML = Array.prototype.map.call(select.options, function (o) {
        return '<button type="button" class="pick-item" role="option" data-value="' +
          SI.esc(o.value) + '" aria-selected="false"' + (o.disabled ? ' disabled' : '') + '>' +
          SI.esc(o.textContent) + '</button>';
      }).join('');
      markActive();
    }

    select._pickRefresh = rebuild;
    select._pickOpen = function () { return pick.classList.contains('open'); };
    if (select._pick) return;
    select._pick = true;
    select.addEventListener('change', markActive);

    btn.addEventListener('click', function (e) {
      e.stopPropagation();
      if (pick.classList.contains('open')) close();
      else open();
    });
    menu.addEventListener('click', function (e) {
      var item = e.target.closest ? e.target.closest('.pick-item') : null;
      if (!item || item.disabled) return;
      choose(item.dataset.value);
    });
    btn.addEventListener('keydown', function (e) {
      if (e.key === 'ArrowDown' || e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        open();
        var first = menu.querySelector('.pick-item.active:not(:disabled)') ||
          menu.querySelector('.pick-item:not(:disabled)');
        if (first) { try { first.focus({ preventScroll: true }); } catch (err) { first.focus(); } }
      } else if (e.key === 'Escape') {
        close();
      }
    });
    menu.addEventListener('keydown', function (e) {
      var items = Array.prototype.slice.call(menu.querySelectorAll('.pick-item:not(:disabled)'));
      var i = items.indexOf(document.activeElement);
      if (e.key === 'ArrowDown') { e.preventDefault(); (items[i + 1] || items[0]).focus(); }
      else if (e.key === 'ArrowUp') { e.preventDefault(); (items[i - 1] || items[items.length - 1]).focus(); }
      else if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        if (document.activeElement.classList.contains('pick-item')) choose(document.activeElement.dataset.value);
      } else if (e.key === 'Escape') { e.preventDefault(); close(); btn.focus(); }
    });
    document.addEventListener('click', function (e) {
      if (!pick.contains(e.target) && !menu.contains(e.target)) close();
    });
    /* 页面滚动后 fixed 浮层会和按钮脱位，直接收起；resize 时重新摆位 */
    window.addEventListener('scroll', function () {
      if (menu.classList.contains('open')) close();
    }, { passive: true });
    window.addEventListener('resize', function () {
      if (menu.classList.contains('open')) placeMenu();
    });
  }

  /* 把任意原生 <select> 原地升级成同款自绘下拉：
     原生只当数据容器，保留原有 id / change 监听，调用方不用改逻辑。 */
  SI.upgradeSelect = function (select) {
    if (!select) return;
    if (!select.closest('.pick')) {
      var wrap = document.createElement('div');
      wrap.className = 'pick pick-block';
      select.parentNode.insertBefore(wrap, select);
      wrap.appendChild(select);
      select.classList.remove('select');
      select.classList.add('pick-native');
      select.setAttribute('tabindex', '-1');
      select.setAttribute('aria-hidden', 'true');
      select.setAttribute('data-pick', 'auto');
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'pick-btn';
      btn.setAttribute('aria-haspopup', 'listbox');
      btn.setAttribute('aria-expanded', 'false');
      btn.innerHTML = '<span class="pick-value"></span>' + svg('chevron');
      var menu = document.createElement('div');
      menu.className = 'pick-menu';
      menu.setAttribute('role', 'listbox');
      wrap.appendChild(btn);
      wrap.appendChild(menu);
    }
    setupPick(select);
    if (select._pickRefresh) select._pickRefresh();
  };

  /* ============================================================
     隐藏侧栏：正在听 + 播放列表
     数据来源：/api/entries（服务器当前播放 + 排队），本机播放器状态来自 player.js。
     ============================================================ */
  var serverCur = null, autoOpened = false;
  /* 记住上一次渲染的「歌」和「队列」，内容没变就不重建 DOM，
     否则每 500ms 的播放进度事件都会让封面重新加载、音量条被拽回原位。 */
  var sideKey = '', sidePlaying = null, sideQueueSig = '';
  /* 播放历史缓存：按 startedAt 命名空间，重启服务器自动失效；写入节流 */
  var saveHistoryCache = SI.debounce(function (entries) {
    SI.cacheSet('history_cache', { entries: entries.slice(0, 60) });
  }, 1000);
  function restoreSideCache() {
    var cached = SI.cacheGet('history_cache');
    if (cached && cached.entries && cached.entries.length) applySideData({ entries: cached.entries });
  }
  SI.restoreSideCache = restoreSideCache;

  function setSideOpen(v) {
    var panel = SI.qs('#sidePanel'), mask = SI.qs('#sideMask'), toggle = SI.qs('#sideToggle');
    if (panel) panel.classList.toggle('open', v);
    if (mask) mask.classList.toggle('show', v);
    if (toggle) toggle.setAttribute('aria-expanded', v ? 'true' : 'false');
    document.body.classList.toggle('side-open', !!v);
    try { localStorage.setItem('si_side_open_v1', v ? '1' : '0'); } catch (e) {}
  }
  SI.sideOpen = setSideOpen;

  function renderSideShell() {
    var root = SI.qs('#sideRoot');
    if (!root) return;
    /* 恢复展开状态时直接以「已展开」的形态插入，不做滑入动画：
       否则每次刷新页面抽屉都会从右边滑进来一次，看着像闪屏。
       窄屏不恢复——手机上抽屉铺满屏幕，一进来就挡住内容。 */
    var restore = false;
    try {
      restore = localStorage.getItem('si_side_open_v1') === '1' &&
        window.matchMedia('(min-width: 1001px)').matches;
    } catch (e) { restore = false; }

    root.innerHTML =
      '<div class="side-mask' + (restore ? ' show' : '') + '" id="sideMask"></div>' +
      '<aside class="side-panel' + (restore ? ' open' : '') + '" id="sidePanel">' +
        '<div class="side-head"><div class="t">正在播放</div>' +
          '<span class="spacer"></span><button class="icon-btn" id="sideClose" title="收起">✕</button></div>' +
        '<div class="side-scroll">' +
          '<div id="sideNow"></div>' +
          '<div class="side-section"><div class="side-label">播放历史</div>' +
            '<div class="side-queue" id="sideQueue"></div></div>' +
        '</div>' +
      '</aside>';

    var toggle = SI.qs('#sideToggle'), panel = SI.qs('#sidePanel'), mask = SI.qs('#sideMask');
    if (restore) {
      document.body.classList.add('side-open');
      if (toggle) toggle.setAttribute('aria-expanded', 'true');
    }
    if (toggle) toggle.addEventListener('click', function (e) {
      /* 宽屏侧栏常驻；窄屏点 Logo 打开「正在播放」，不再多一个重复图标 */
      if (window.matchMedia && window.matchMedia('(min-width: 1180px)').matches) return;
      if (e) { e.preventDefault(); e.stopPropagation(); }
      setSideOpen(!(panel && panel.classList.contains('open')));
    });
    if (toggle) toggle.addEventListener('keydown', function (e) {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      e.preventDefault();
      setSideOpen(!(panel && panel.classList.contains('open')));
    });
    if (mask) mask.addEventListener('click', function () { setSideOpen(false); });
    var close = SI.qs('#sideClose');
    if (close) close.addEventListener('click', function () { setSideOpen(false); });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && panel && panel.classList.contains('open')) setSideOpen(false);
    });
  }

  /* 只更新进度条和时间，不重建整个卡片（播放中每 500ms 触发一次） */
  function updateSideProgress(wp) {
    var dur = wp.duration || 0, elapsed = wp.elapsed || 0;
    var fill = SI.qs('#sideSeek .progress-fill');
    if (fill) fill.style.width = (dur ? Math.min(100, elapsed / dur * 100) : 0).toFixed(1) + '%';
    var times = SI.qsa('#sideNow .progress-meta span');
    if (times.length === 2) {
      times[0].textContent = SI.fmtDur(elapsed);
      times[1].textContent = SI.fmtDur(dur);
    }
    if (sidePlaying !== wp.playing) {
      sidePlaying = wp.playing;
      var btn = SI.qs('#sidePlay');
      if (btn) btn.innerHTML = svg(wp.playing ? 'pause' : 'play');
    }
  }

  function renderSideNow() {
    var host = SI.qs('#sideNow');
    if (!host) return;
    var wp = SI.webPlayerState ? SI.webPlayerState() : { song: null, playing: false, volume: .7 };
    var useWeb = !!wp.song;
    var song = useWeb ? wp.song
      : (serverCur ? { name: serverCur.title, artist: serverCur.artist, cover: serverCur.cover } : null);

    if (!song) {
      if (sideKey !== '__empty__') {
        sideKey = '__empty__';
        host.innerHTML = '<div class="side-empty">现在没有歌在放</div>';
      }
      return;
    }

    /* 同一首歌：只推进度，不重画 */
    var key = (useWeb ? 'web|' : 'srv|') + (song.name || '') + '|' + (song.artist || '') +
      '|' + (useWeb ? (wp.error || '') : ((serverCur.mine ? 'me' : '') + '|' + (serverCur.player || '')));
    if (key === sideKey && SI.qs('.np-card', host)) {
      if (useWeb) updateSideProgress(wp);
      return;
    }
    sideKey = key;

    /* 客户端播放：只说「客户端播放中」+ 谁点的；进度/时间只有本机网页播放才有 */
    var tag = useWeb ? '<span class="badge hot">本机播放</span>' : '<span class="badge ok">客户端播放中</span>';
    var note = useWeb
      ? SI.esc(wp.error || wp.reason || wp.source || '')
      : (serverCur.mine ? '你点的' : SI.esc(serverCur.player || serverCur.requester || '有人') + ' 点的');

    var html = '<div class="np-card">' +
      (useWeb ? '<button class="icon-btn np-close" id="sideDismiss" title="关掉本机播放" aria-label="关掉本机播放">✕</button>' : '') +
      '<div class="np-top">' + SI.cover(song, '') +
        '<div class="grow"><div class="n">' + SI.esc(song.name) + '</div>' +
        '<div class="a">' + SI.esc(song.artist || '未知歌手') + '</div></div></div>' +
      '<div class="np-source row wrap" style="gap:8px">' + tag +
        (note ? '<span class="small dim">' + note + '</span>' : '') + '</div>';

    if (useWeb) {
      var dur = wp.duration || 0;
      var elapsed = wp.elapsed || 0;
      var pct = dur ? Math.min(100, elapsed / dur * 100).toFixed(1) : 0;
      html += '<div class="player-progress">' +
          '<div class="progress-track" id="sideSeek"><div class="progress-fill" style="width:' + pct + '%"></div></div>' +
          '<div class="progress-meta"><span>' + SI.fmtDur(elapsed) + '</span><span>' + SI.fmtDur(dur) + '</span></div>' +
        '</div>' +
        '<div class="player-ctrl">' +
          '<button class="btn btn-primary btn-round" id="sidePlay" title="播放 / 暂停">' +
            svg(wp.playing ? 'pause' : 'play') + '</button>' +
          '<span class="grow"></span>' +
          '<input type="range" class="vol" id="sideVol" min="0" max="100" value="' +
            Math.round((wp.volume || .7) * 100) + '" title="音量">' +
        '</div>';
      sidePlaying = !!wp.playing;
    } else {
      sidePlaying = null;
    }
    host.innerHTML = html + '</div>';

    if (useWeb) {
      var play = SI.qs('#sidePlay');
      if (play) play.addEventListener('click', function () { SI.webToggle(); });
      var dismiss = SI.qs('#sideDismiss');
      if (dismiss) dismiss.addEventListener('click', function () {
        /* 叉掉 = 这首放完了，不是暂停：直接清空，不再留着可以「继续播」的残影 */
        SI.webClear();
        SI.toast('播放已结束', 'ok', 1800);
      });
      var vol = SI.qs('#sideVol');
      if (vol) vol.addEventListener('input', function () { SI.webVolume(Number(this.value) / 100); });
      var seek = SI.qs('#sideSeek');
      if (seek) seek.addEventListener('click', function (e) {
        var box = this.getBoundingClientRect ? this.getBoundingClientRect() : { left: 0, width: 1 };
        SI.webSeek((e.clientX - box.left) / (box.width || 1));
      });
    }
  }

  /* 播放历史：已播完 / 正在播放（N 人 + 悬停头像）/ 排队中 */
  var currentEntries = [], playingClients = [], sidePlayingSig = '';
  function historyState(e) {
    var s = SI.entryState(e);
    if (s === 'QUEUED') return 'queued';
    if (s === 'PLAYING' || Number(e.playing) > 0) return 'playing';
    /* 失败 / 已离线以前都落进「已播完」，看着像这首放过了，其实一声都没响 */
    if (s === 'FAILED') return 'failed';
    if (s === 'OFFLINE') return 'offline';
    return 'done';
  }
  function fromTo(e) {
    var from = e.from || e.requester || e.player || '有人';
    var to = e.to || e.targetName || '全服';
    return SI.esc(from) + ' <span class="hist-arrow">→</span> ' + SI.esc(to);
  }
  function renderHistory(entries) {
    var host = SI.qs('#sideQueue');
    if (!host) return;
    var rows = entries.slice().sort(function (a, b) {
      return (b.requestedAt || b.at || 0) - (a.requestedAt || a.at || 0);
    }).slice(0, 40);
    var sig = rows.map(function (e) {
      return e.id + '|' + SI.entryState(e) + '|' + (e.playing || 0) +
        '|' + (e.from || '') + '|' + (e.to || '') + '|' + (e.targetName || '');
    }).join(',') + '|' + sidePlayingSig;
    if (sig === sideQueueSig) return;
    sideQueueSig = sig;
    host.innerHTML = rows.length ? rows.map(function (e) {
      var st = historyState(e);
      var clients = st === 'playing' ? playingClients.filter(function (c) {
        return (c.requestId && c.requestId === e.id) || (c.title && c.title === e.title);
      }) : [];
      var n = clients.length || Number(e.playing) || 1;
      var stateHtml;
      if (st === 'queued') {
        stateHtml = '<span class="badge info">排队中</span>';
      } else if (st === 'playing') {
        var avatars = clients.slice(0, 5).map(function (c) {
          return SI.avatar(c.name || c.requester || c.uuid || '?', c.avatar, 'hist-av');
        }).join('');
        stateHtml = '<span class="hist-playing" tabindex="0">' +
          '<span class="badge ok">' + n + ' 人正在播放</span>' +
          (avatars ? '<span class="hist-avatars">' + avatars + '</span>' : '') + '</span>';
      } else if (st === 'failed') {
        stateHtml = '<span class="badge danger"' +
          (e.message ? ' title="' + SI.esc(e.message) + '"' : '') + '>失败</span>';
      } else if (st === 'offline') {
        stateHtml = '<span class="badge warn">已离线</span>';
      } else {
        stateHtml = '<span class="badge">已播完</span>';
      }
      return '<div class="hist-item">' +
        SI.cover({ name: e.title, artist: e.artist, cover: e.cover }, 'sm') +
        '<div class="grow"><div class="n">' + SI.esc(e.title) + '</div>' +
        '<div class="m">' + SI.esc(e.artist || '') + '</div>' +
        '<div class="m dim">' + fromTo(e) + '</div></div>' +
        '<div class="hist-state">' + stateHtml + '</div></div>';
    }).join('') : '<div class="side-empty">还没有播放记录</div>';
  }
  function applyPlayingData(d) {
    var list = (d && d.clients) || [];
    var sig = list.map(function (c) {
      return (c.uuid || c.requestId || '') + '|' + (c.title || '') + '|' + (c.requester || '');
    }).join(',');
    playingClients = list;
    if (sig === sidePlayingSig) return;
    sidePlayingSig = sig;
    sideQueueSig = '';
    renderHistory(currentEntries);
  }
  SI.applyPlayingData = applyPlayingData;

  /* 播放历史的歌曲封面：
     老版本服务端的 /api/entries 不带封面，而 /api/search 带了。
     这里对没封面的条目用「歌名 + 歌手」回查一次搜索，命中后写进封面缓存，
     之后 reload 直接从缓存补，不会重复查。 */
  function normTitle(t) {
    return String(t || '').toLowerCase().replace(/[\s·・\-—_()（）\[\]【】]/g, '');
  }
  var coverQueue = [], coverQueued = Object.create(null), coverMissed = Object.create(null), coverTimer = 0;
  function applyResolvedCover(title, cover) {
    var want = normTitle(title);
    currentEntries.forEach(function (e) {
      if (!e.cover && normTitle(e.title) === want) e.cover = cover;
    });
    if (serverCur && !serverCur.cover && normTitle(serverCur.title) === want) serverCur.cover = cover;
    sideQueueSig = '';
    sideKey = '';
    renderHistory(currentEntries);
    renderSideNow();
    saveHistoryCache(currentEntries);
  }
  function pumpCoverQueue() {
    if (coverTimer || !coverQueue.length) return;
    coverTimer = setTimeout(function () {
      coverTimer = 0;
      var job = coverQueue.shift();
      SI.api('/api/search', { params: { q: (job.title + ' ' + job.artist).trim(), limit: 5 } })
        .then(function (r) {
          var songs = (r && r.data && r.data.songs) || [];
          var want = normTitle(job.title);
          var hit = songs.filter(function (s) {
            return s && s.cover && normTitle(s.name) === want;
          })[0] || (want.length >= 2 ? songs.filter(function (s) {
            var n = s && s.cover ? normTitle(s.name) : '';
            return n && (n.indexOf(want) === 0 || want.indexOf(n) === 0);
          })[0] : null);
          if (!hit) { coverMissed[job.key] = true; return; }
          SI.rememberCovers([hit]);
          applyResolvedCover(job.title, hit.cover);
        })
        .catch(function () { coverMissed[job.key] = true; })
        .then(function () {
          delete coverQueued[job.key];
          pumpCoverQueue();
        });
    }, 350);
  }
  function queueEntryCovers(entries) {
    var added = false;
    (entries || []).forEach(function (e) {
      if (!e || e.cover || !e.title) return;
      var cached = SI.coverFor(e.title, e.artist);
      if (cached) { e.cover = cached; return; }
      var key = normTitle(e.title) + '|' + String(e.artist || '').toLowerCase();
      if (coverQueued[key] || coverMissed[key]) return;
      coverQueued[key] = true;
      coverQueue.push({ title: e.title, artist: e.artist || '', key: key });
      added = true;
    });
    if (added) pumpCoverQueue();
  }

  function applySideData(d) {
    var entries = (d && d.entries) || [];
    currentEntries = entries;
    if (entries.length) saveHistoryCache(entries);
    serverCur = entries.filter(function (e) {
      return SI.entryState(e) === 'PLAYING' || Number(e.playing) > 0;
    }).sort(function (a, b) { return (b.requestedAt || 0) - (a.requestedAt || 0); })[0] || null;
    queueEntryCovers(entries);
    renderHistory(entries);
    renderSideNow();
  }

  async function loadSide() {
    try {
      var r = await SI.api('/api/entries');
      applySideData(r.data || {});
    } catch (e) {
      if (!serverCur) {
        var host = SI.qs('#sideNow');
        if (host) host.innerHTML = '<div class="side-empty">暂时读不到播放状态</div>';
        sideKey = '';
      }
    }
    /* WS 不可用时降级到 /api/playing 拉正在播放的客户端 */
    if (!SI.wsActive()) {
      SI.api('/api/playing').then(function (r) {
        applyPlayingData(r.data || {});
      }).catch(function () {});
    }
  }
  SI.loadSide = loadSide;
  /* WS 推送直接喂给同一套渲染逻辑 */
  SI.on('ws:entries', function (d) { applySideData(d); });
  SI.on('ws:playing', function (d) { applyPlayingData(d); SI.emit('playing-update', d); });
  SI.on('ws:players', function (d) {
    var pill = SI.qs('#statusPill'), text = SI.qs('#statusText');
    if (!pill || !text || !pill.classList.contains('good')) return;
    var n = (d && d.server && d.server.online) || (d && d.online) ||
      (d && d.players && d.players.length) || 0;
    text.textContent = n + ' 人在线';
  });
  SI.sideRefreshNow = renderSideNow;

  /* ============================================================
     站内切换：换页面不整页刷新
     四个页面共用同一套外壳（顶栏 / 底栏 / 侧栏 / 播放器），
     切页只替换 <main> 的内容再重新初始化，音频、轮询、登录态都留在原地——
     以前换页会重新加载文档，本机播放的音乐会直接断掉。
     拿不到 HTML（比如 file:// 直接打开）就退回普通跳转，行为和以前一致。
     ============================================================ */
  var PAGE_FILES = { request: 'index.html', chat: 'chat.html', settings: 'settings.html', api: 'api.html' };
  /* 这两个轮询属于外壳，切页时不能停 */
  var SHELL_POLLS = ['side', 'header'];
  var currentPage = null, navigating = false;
  var scrollTops = {};

  function pageOfFile(name) {
    name = String(name || '').split('?')[0].split('#')[0].split('/').pop();
    if (!name) return null;
    for (var k in PAGE_FILES) if (PAGE_FILES[k] === name) return k;
    return null;
  }

  async function loadPageHtml(page) {
    try {
      var res = await fetch(PAGE_FILES[page], { credentials: 'omit', cache: 'no-store' });
      if (!res.ok) throw new Error('HTTP ' + res.status);
      var text = await res.text();
      var doc = new DOMParser().parseFromString(text, 'text/html');
      var main = doc.querySelector('main.wrap');
      if (!main) throw new Error('页面结构不认识');
      var data = { html: main.innerHTML, title: doc.title };
      SI.pageCacheSet(page, data);
      setOfflineMode(false);
      return data;
    } catch (e) {
      var cached = SI.pageCacheGet(page);
      if (cached) { setOfflineMode(true); return cached; }
      throw e;
    }
  }

  function stopPagePolls() {
    SI.pollKeys().forEach(function (k) {
      if (SHELL_POLLS.indexOf(k) < 0) SI.stopPoll(k);
    });
  }

  /* 切页入场：只动透明度与位移，不改布局；动画结束就把类摘掉 */
  function animatePageEnter(main) {
    if (!main) return;
    if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    main.classList.remove('page-enter');
    void main.offsetWidth;
    main.classList.add('page-enter');
    clearTimeout(animatePageEnter.timer);
    animatePageEnter.timer = setTimeout(function () {
      main.classList.remove('page-enter');
    }, 760);
  }

  async function go(page, opts) {
    opts = opts || {};
    if (!PAGE_FILES[page] || page === currentPage || navigating) return;
    var main = SI.qs('main.wrap');
    /* 整页跳转也要带上 ?api=/token，否则会丢掉控制台指定的服务器 */
    if (!main) { location.href = PAGE_FILES[page] + (location.search || ''); return; }

    navigating = true;
    var prev = currentPage;
    try {
      var data = await loadPageHtml(page);
      scrollTops[prev] = window.scrollY || window.pageYOffset || 0;

      stopPagePolls();
      SI.clearScoped();
      SI.abortInflight();

      main.innerHTML = data.html;
      animatePageEnter(main);
      document.body.dataset.page = page;
      document.title = data.title || (SI.navTitle(page) + ' · 点歌台');
      setActiveNav(page);
      currentPage = page;

      if (opts.push !== false) {
        try { history.pushState({ page: page }, '', PAGE_FILES[page] + (location.search || '')); } catch (e) {}
      }
      /* 手机上切页时先把抽屉收起来，否则新页面一进来就被挡住 */
      if (window.matchMedia('(max-width: 1000px)').matches) setSideOpen(false);

      window.scrollTo(0, opts.restore ? (scrollTops[page] || 0) : 0);

      if (SI.initPage) {
        try { await SI.initPage(page); } catch (e) {}
      }
      SI.emit('page', page);
    } catch (e) {
      /* 取不到页面（file:// / 服务异常）：老老实实整页跳转 */
      location.href = PAGE_FILES[page] + (location.search || '');
      return;
    } finally {
      navigating = false;
    }
  }
  SI.go = go;

  document.addEventListener('click', function (e) {
    if (e.defaultPrevented || e.button !== 0) return;
    if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (!a || (a.target && a.target !== '_self') || a.hasAttribute('download')) return;
    var page = pageOfFile(a.getAttribute('href'));
    if (!page) return;
    e.preventDefault();
    go(page);
  });

  window.addEventListener('popstate', function () {
    go(pageOfFile(location.pathname) || 'request', { push: false, restore: true });
  });

  document.addEventListener('DOMContentLoaded', function () {
    SI.applyTheme();
    autoConnect();
    renderShell();
    renderSideShell();
    currentPage = document.body.dataset.page || pageOfFile(location.pathname) || 'request';

    /* 1) 检查本地缓存：聊天 / 页面壳由各 init 读，侧栏历史在这里先画出来 */
    showLoader('检查本地缓存…', 20);
    restoreSideCache();
    setTimeout(function () {
      /* 2) 连接服务器 */
      showLoader('连接服务器…', 55);
      healthCheck();
    }, 160);

    var bootState = 'loading', autoRetryTimer = null;
    function bootReady() {
      if (bootState === 'ready') return;
      bootState = 'ready';
      if (autoRetryTimer) { clearInterval(autoRetryTimer); autoRetryTimer = null; }
      /* 3) 拉取最新数据 */
      showLoader('拉取最新数据…', 85);
      setOfflineMode(false);
      SI.wsConnect();
      refreshHeader();
      /* 登录后把服务端的主题 / 字号 / 解析等偏好合并到本机 */
      SI.pullSettings();
      loadSide();
      /* 第 4 个参数是对应的 WS 推送类型：WS 活着时轮询空转，断开后自动接管 */
      SI.poll('side', function () { return loadSide(); }, 6000, 'entries');
      /* 顶栏的在线人数不用太勤，30 秒一次足够 */
      SI.poll('header', function () { return refreshHeader(); }, 30000);
      SI.on('ws:fallback', function (s) {
        if (s === 'closed') { loadSide(); refreshHeader(); }
      });
      /* 4) 就绪 */
      showLoader('就绪', 100);
      setTimeout(hideLoader, 240);
    }
    function bootOffline() {
      if (bootState === 'ready') return;
      bootState = 'offline';
      setOfflineMode(true);
      /* 页面 init 由 authReady 触发并读缓存；侧栏缓存读取在 loadSide 里做 */
      if (!autoRetryTimer) {
        /* 服务器恢复后自动继续启动流程 */
        autoRetryTimer = setInterval(function () {
          if (bootState === 'offline') healthCheck();
        }, 20000);
      }
    }
    function healthCheck() {
      SI.api('/api/health', { auth: false, etag: false }).then(function () {
        if (bootState === 'offline') bootReady();
        else ensureAuth();
      }).catch(function () {
        /* 不清缓存、不清页面：只留重试入口，已缓存内容继续可用 */
        loaderFail('连不上服务器 ' + SI.apiBase() +
          '。确认服务已启动、地址正确；已缓存的页面和聊天仍可查看。', healthCheck);
        bootOffline();
        authResolve('offline');
      });
    }

    SI.authReady.then(function (mode) {
      if (mode === 'gate') { hideLoader(); return; }      /* 登录门：收起加载层露出表单 */
      if (mode === 'offline') { bootOffline(); return; }  /* 离线：保留重试面板 */
      bootReady();
    });
    SI.on('web-player', function (s) {
      renderSideNow();
      if (s && s.playing && s.song && !autoOpened) { autoOpened = true; SI.sideOpen(true); }
    });
    SI.emit('ready');
  });
  window.addEventListener('pagehide', function () {
    /* 只停轮询，不主动 abort：让在途请求走 keepalive 自然结束，
       否则切页时控制台会刷出一排 net::ERR_ABORTED */
    SI.stopAllPolls();
    SI.wsStop();
  });
})();
