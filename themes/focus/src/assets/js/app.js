/* ============================================================
   点歌台 · 页面控制器
   body[data-page] 决定初始化哪个页面。
   原则：玩家说的话不是接口字段；报错要告诉用户「怎么办」，不是 HTTP 码。
   ============================================================ */
(function () {
  'use strict';
  var SI = window.SI;
  var $ = SI.qs, $$ = SI.qsa, esc = SI.esc;

  /* ------------------------------------------------------ 公共工具 */
  function setHTML(sel, html) { var el = $(sel); if (el) el.innerHTML = html; }
  function empty(title, sub, icon) {
    return '<div class="empty"><span class="big">' + (icon || '♫') + '</span>' + esc(title) +
      (sub ? '<p>' + esc(sub) + '</p>' : '') + '</div>';
  }
  function badge(text, cls) { return '<span class="badge ' + (cls || '') + '">' + esc(text) + '</span>'; }
  function busy(btn, on, label) {
    if (!btn) return;
    if (on) { btn.dataset.old = btn.innerHTML; btn.disabled = true; btn.innerHTML = label || '稍等…'; }
    else { btn.disabled = false; if (btn.dataset.old) btn.innerHTML = btn.dataset.old; }
  }
  function showMsg(sel, text, kind) {
    var el = $(sel); if (!el) return;
    el.innerHTML = text ? '<div class="msg ' + (kind || 'info') + '">' + esc(text) + '</div>' : '';
  }
  function targetValue(sel) { var el = $(sel); return el ? el.value : (SI.state.target || 'self'); }

  /* 把接口/HTTP 的错误翻译成玩家听得懂、且知道下一步怎么办的话 */
  var ERROR_MAP = [
    [/发得太快|3000 -/, '刚发过一句，缓两秒再说'],
    [/太快|冷却|429/, '刚点过一首，等几秒再点'],
    [/无版权|NONE/, '这首暂时播不了，换一首试试'],
    [/玩家 .* 不在线|离线/, '对方现在不在服务器里，换个人或让全服一起听'],
    [/不在服务器里/, '你现在不在服务器里'],
    [/没有安装 Cu|Cu 模组/, '对方客户端没有安装 Cu'],
    [/绑定|MUSIC_U|我喜欢的音乐/, '先去「设置 → 网易云账号」绑定'],
    [/音频地址|http\/https/, '这首歌没有可播放的地址'],
    [/401|请先登录|口令|token/i, '登录已经过期，重新登录一下'],
    [/连不上|网络错误|Failed to fetch/, '连不上服务器，检查网络或服务器地址'],
    [/响应不是 JSON/, '服务器返回的内容不对，确认填的是点歌台地址'],
    [/密码/, '密码不对，再检查一下']
  ];
  function friendly(e) {
    if (e && e.status === 0) return '连不上服务器，检查网络或服务器地址';
    var m = (e && e.message) ? String(e.message) : '出了点小状况';
    for (var i = 0; i < ERROR_MAP.length; i++) if (ERROR_MAP[i][0].test(m)) return ERROR_MAP[i][1];
    return m;
  }
  SI.friendly = friendly;

  /* 发聊天：内部保留 target 参数，服务端私聊能力仍在，只是网页 UI 不再暴露目标下拉。
     网页一律发全服；脚本/调试仍可通过 SI.sendChatMessage(text, target) 指定目标。 */
  async function sendChatMessage(text, target) {
    var body = { target: target || '__all__', text: String(text || '').trim() };
    if (!body.text) return false;
    await SI.api('/api/message', { method: 'POST', body: body });
    return true;
  }
  SI.sendChatMessage = sendChatMessage;

  var OFFLINE_RE = /不在线|离线|不在服务器里|没有安装 Cu|Cu 模组|没有能收歌/;

  /* 服务端用 code 说清「为什么没点成」，前端不靠猜中文文案。
     这些情况都可以退化成「在这台设备上试听」，用户体验上比干等着强。 */
  var PREVIEW_CODES = {
    requester_offline: '你不在服务器里，已在这台设备上播放',
    no_audience:       '现在没人能收歌，已在这台设备上播放',
    target_offline:    '对方不在服里，已在这台设备上播放',
    target_no_cu:      '对方没装 Cu，已在这台设备上播放'
  };

  /* ------------------------------------------------------ 歌曲组件（带专辑封面） */
  var SONG_HINT = {
    OK:      null,
    TRIAL:   { label: '会员 · 仅试听', cls: 'warn' },
    LOGIN:   { label: '会员 · 绑定后能听', cls: 'warn' },
    NONE:    { label: '暂时听不了',        cls: 'danger' },
    UNKNOWN: null
  };
  function songRow(s, opts) {
    opts = opts || {};
    var hint = SONG_HINT[s.state] || null;
    var off = s.state === 'NONE';
    return '<div class="song-row">' +
      SI.cover(s, 'sm') +
      '<div class="grow"><div class="title">' + esc(s.name) + '</div>' +
      '<div class="meta">' + esc(s.artist) + (s.album ? ' · ' + esc(s.album) : '') + '</div></div>' +
      '<span class="dur">' + SI.fmtDur(s.duration) + '</span>' +
      (hint ? '<span class="badge ' + hint.cls + '">' + hint.label + '</span>' : '') +
      '<button class="btn btn-request" data-song="' + esc(JSON.stringify(s)) + '"' +
        (off ? ' disabled data-perm="1"' : '') + ' title="点这首歌">' + SI.icon('plus') + '</button>' +
      '</div>';
  }
  function songCard(s) {
    var off = s.state === 'NONE';
    return '<div class="song-card">' + SI.cover(s, 'card-cover') +
      '<div class="name">' + esc(s.name) + '</div>' +
      '<div class="sub">' + esc(s.artist) + ' · ' + SI.fmtDur(s.duration) + '</div>' +
      '<button class="play-fab btn-request" data-song="' + esc(JSON.stringify(s)) + '"' +
        (off ? ' disabled data-perm="1"' : '') + ' title="点这首歌">' + SI.icon('play') + '</button>' +
      '</div>';
  }
  function bindRequestButtons(root, getTarget) {
    if (!root || root.dataset.bound) return;
    root.dataset.bound = '1';
    root.addEventListener('click', function (e) {
      var btn = e.target.closest('.btn-request');
      if (!btn || btn.disabled || !root.contains(btn)) return;
      var song;
      try { song = JSON.parse(btn.getAttribute('data-song')); } catch (err) { return; }
      busy(btn, true, '…');
      SI.requestSong(song, getTarget()).then(function () { busy(btn, false); });
    });
  }

  /* ------------------------------------------------------ 点歌 + 冷却 + 离线网页播放 */
  SI.cooldownUntil = 0;
  SI.startCooldown = function (sec) {
    SI.cooldownUntil = Math.max(SI.cooldownUntil, Date.now() + sec * 1000);
    (function tick() {
      var left = Math.max(0, Math.ceil((SI.cooldownUntil - Date.now()) / 1000));
      $$('.btn-request').forEach(function (b) {
        if (b.dataset.perm === '1') return; /* 本来就点不了（无版权）的按钮保持禁用 */
        b.disabled = left > 0;
      });
      if (left > 0) setTimeout(tick, 350);
    })();
  };
  /* 本机播放：只负责「放起来没有」，提示语交给调用方拼，
     这样「游戏里投递成功 + 自己也要听」能合成一条消息，而不是弹两次。 */
  /* 本机试听：列表给的地址可能只是 30 秒试听，先按需解析一次再播。
     解析走的是服务端同一套音源顺序（external → netease），解析不到才退回试听。 */
  async function startLocal(song) {
    if (!song || (!song.url && !song.id)) return { ok: false, why: '这首没有可用直链' };
    var r = await SI.webResolve(song);
    if (!/^https?:\/\//i.test(r.url || '')) return { ok: false, why: '这首没有可用直链' };
    SI.webPlay(Object.assign({}, song, { url: r.url }), '本机播放' + (r.source ? ' · ' + r.source : ''));
    var st = SI.webPlayerState ? SI.webPlayerState() : null;
    if (st && st.error) return { ok: false, why: st.error };
    /* 侧栏会在开始播放时自动弹出，这里补一次，确保用户看见「正在放什么」 */
    if (SI.sideOpen) SI.sideOpen(true);
    return { ok: true, trial: !!r.trial };
  }

  SI.requestSong = async function (song, target) {
    if (Date.now() < SI.cooldownUntil) { SI.toast('刚点过一首，等几秒再点～', 'warn'); return false; }
    try {
      var body = { id: Number(song.id) || 0, name: song.name || '', artist: song.artist || '',
                cover: song.cover || '', url: song.url || '', target: target || 'self',
                /* 时长给 Cu 画只读进度条；解析前的链接服务端会按 id 还原 */
                duration: Number(song.duration) || 0 };
      /* 解析默认关闭：开启后才按 parseBase 决定 external / auto，否则跟随服务器 */
      body.source = SI.state.parseEnabled
        ? (SI.state.parseBase ? 'external' : 'auto')
        : 'server';
      var r = await SI.api('/api/request', { method: 'POST', body: body });
      var d = (r && r.data) || {};
      var listeners = typeof d.listeners === 'number' ? d.listeners : 0;
      var title = d.title || song.name;

      /* 服务端回 listeners：说清楚这条到底传到了几个人耳朵里，
         避免「已点《x》」报喜、游戏里却没声音。 */
      var where = d.broadcast
        ? '已送到 ' + (listeners > 0 ? listeners : 1) + ' 位玩家的游戏里'
        : '已送到 ' + (d.target || '对方') + ' 的游戏里';

      /* 点歌人自己不在游戏里：不管服务端投递成不成功，都在这台设备上放一遍。
         以前只有失败时才本机播放，于是「别人听到了、自己没听到」也像没点成。 */
      if (d.requesterOnline === false) {
        var local = await startLocal(song);
        SI.toast(local.ok
          ? '已点《' + title + '》· ' + where + '，这台设备也放一遍'
          : '已点《' + title + '》· ' + where + '（' + local.why + '，本机放不了）',
          local.ok ? 'ok' : 'warn', 4200);
      } else {
        SI.toast('已点《' + title + '》· ' + where, 'ok', 3600);
      }
      SI.startCooldown(8);
      SI.emit('song-requested', song);
      if (SI.loadSide) SI.loadSide();
      return true;
    } catch (e) {
      var code = (e && e.data && e.data.code) || '';
      /* 服务器没人能收歌 / 我不在服里 / 对方没装 Cu：
         能拿到直链就退化成在这台设备上播放，并且明确告诉用户「游戏里没响」。 */
      if (PREVIEW_CODES[code] || OFFLINE_RE.test(e.message || '')) {
        var note = PREVIEW_CODES[code] || '对方不在服务器里，已在这台设备上播放';
        var res = await startLocal(song);
        if (res.ok) {
          SI.toast(note, 'ok', 4000);
          SI.startCooldown(8);
          SI.emit('song-requested', song);
          return true;
        }
        SI.toast(note.replace(/，已在这台设备上(试听|播放)$/, '') + '（' + res.why + '）', 'warn', 5200);
        return false;
      }
      SI.toast(friendly(e), 'error');
      if (e.status === 429) SI.startCooldown(2);
      return false;
    }
  };

  /* ------------------------------------------------------ modal */
  var DISCLAIMER_HTML =
    '<button class="icon-btn close" data-close style="float:right">✕</button>' +
    '<h3>免责声明</h3>' +
    '<div class="disclaimer-body">' +
      '<p>本点歌台为开源项目，由使用者自行部署、配置与运营。使用前请仔细阅读：</p>' +
      '<p><b>1. 关于 Cookie 与会员歌曲</b><br>' +
        '绑定网易云账号后，服务器会在本地保存 Cookie，用于代你搜索和获取歌曲信息。' +
        '若把包含 Cookie 的链接或口令分发给服务器成员，使他人借此播放你账号有权限的 VIP / 会员歌曲，' +
        '可能违反网易云音乐用户协议及相关规定，并可能导致账号受限。请勿扩散此类链接。</p>' +
      '<p><b>2. 关于解析服务</b><br>' +
        '「解析策略」是实验功能，对接的第三方适配服务可能未经授权解析受版权保护的内容，' +
        '其合法性与可用性由该服务及使用者自行承担。本项目不对解析结果或第三方服务行为作任何保证。</p>' +
      '<p><b>3. 责任范围</b><br>' +
        '你应对自己部署、分享、使用本点歌台的行为负责。因分发带 Cookie 的链接、开启解析或播放受版权保护内容' +
        '而产生的账号风险、法律责任或第三方索赔，由使用者自行承担，与本项目作者及贡献者无关。</p>' +
      '<p>继续使用即表示你已阅读并同意本声明。</p>' +
    '</div>' +
    '<div class="row" style="justify-content:flex-end;margin-top:18px">' +
      '<button class="btn btn-primary" data-close>我知道了</button></div>';

  function openModal(html) {
    var host = $('#modalHost'); if (!host) return;
    host.innerHTML = '<div class="modal-mask"><div class="modal">' + html + '</div></div>';
    SI.qsa('.modal-mask').forEach(function (mask) {
      mask.addEventListener('click', function (e) { if (e.target === mask) closeModal(); });
    });
    $$('.modal [data-close]').forEach(function (x) { x.addEventListener('click', closeModal); });
  }
  function closeModal() { var h = $('#modalHost'); if (h) h.innerHTML = ''; }
  SI.openModal = openModal; SI.closeModal = closeModal;

  /* ============================================================ 点歌（首页） */
  var playlistCache = [];
  function parsePlaylistId(text) {
    var m = String(text || '').match(/(\d{5,})/);
    return m ? Number(m[1]) : 0;
  }
  /* 有的服务端版本不给歌单封面：用歌单里的歌曲封面补上，
     渲染仍走 SI.cover，和搜索结果用的是同一套逻辑 */
  function fillPlaylistCover(p) {
    if (!p || p.cover || p._coverBusy) return;
    p._coverBusy = true;
    SI.api('/api/playlist', { params: { id: p.id, limit: 30 } }).then(function (r) {
      var songs = (r && r.data && r.data.songs) || [];
      /* 第一首不一定有封面（本地/上传曲目），找第一张真封面 */
      var cover = '';
      for (var i = 0; i < songs.length; i++) {
        if (songs[i] && songs[i].cover) { cover = songs[i].cover; break; }
      }
      if (!cover) return;
      p.cover = cover;
      SI.rememberCovers(songs);
      var card = document.querySelector('#playlistGrid [data-playlist="' + p.id + '"]');
      var box = card && card.querySelector('.cover');
      if (box) box.outerHTML = SI.cover(p, 'card-cover');
      else if (playlistCache.indexOf(p) >= 0) renderPlaylistGrid(playlistCache);
    }).catch(function () {}).then(function () { p._coverBusy = false; });
  }
  function renderPlaylistGrid(list) {
    setHTML('#playlistGrid', list.length ? list.map(function (p) {
      return '<div class="card playlist-card" data-playlist="' + esc(p.id) + '">' +
        SI.cover(p, 'card-cover') +
        '<div class="name">' + esc(p.name) + '</div>' +
        '<div class="desc">' + esc(p.description ||
          ((p.trackCount || 0) + ' 首 · ' + (p.creator || '—'))) + '</div>' +
        '<div class="row" style="margin-top:10px;gap:6px">' +
        (p._pinned ? badge('歌单号命中', 'hot') : badge((p.trackCount || 0) + ' 首')) +
        '<span class="small dim">' + (p.playCount ? SI.fmtNum(p.playCount) + ' 次播放' : '') +
        '</span></div></div>';
    }).join('') : empty('没找到歌单', '', '♫'));
    list.forEach(fillPlaylistCover);
  }

  /**
   * 一个框同时当「搜歌单」和「打开歌单号」用：
   * 有关键词就搜，能解析出歌单号就顺带把那个歌单取出来置顶——
   * 和网易云里「输数字先出歌单」的手感一致。
   */
  var playlistSeq = 0;
  async function loadPlaylists(q) {
    var query = String(q || '').trim();
    var seq = ++playlistSeq;
    var id = parsePlaylistId(query);
    var jobs = [SI.api('/api/playlists', { params: { q: query, limit: 20 } })
      .catch(function () { return { data: {} }; })];
    if (id) {
      jobs.push(SI.api('/api/playlist', { params: { id: id, limit: 1 } })
        .catch(function () { return null; }));
    }
    var res = await Promise.all(jobs);
    if (seq !== playlistSeq) return; /* 又改了输入，这次结果作废 */
    var list = (res[0] && res[0].data && res[0].data.playlists) || [];
    var pinned = res[1] && res[1].data && res[1].data.playlist;
    var merged = [];
    if (pinned) merged.push(Object.assign({}, pinned, { _pinned: true }));
    list.forEach(function (p) {
      if (!pinned || Number(p.id) !== Number(pinned.id)) merged.push(p);
    });
    playlistCache = merged;
    renderPlaylistGrid(merged);
  }
  async function openPlaylist(id) {
    var r = await SI.api('/api/playlist', { params: { id: id, limit: 100 } });
    var pl = r.data.playlist || {}, songs = r.data.songs || [];
    /* 歌单本身没有封面时，退到第一首歌的封面 */
    if (!pl.cover && songs[0] && songs[0].cover) pl.cover = songs[0].cover;
    SI.rememberCovers(songs);
    openModal(
      '<button class="icon-btn close" data-close style="float:right">✕</button>' +
      '<div class="row" style="gap:14px;align-items:flex-start">' +
        '<div style="width:88px;flex:none">' + SI.cover(pl, 'card-cover') + '</div>' +
        '<div class="grow"><h3>' + esc(pl.name || '歌单') + '</h3>' +
        '<p class="card-sub">' + esc(pl.description || '') + '</p>' +
        '<div class="row wrap" style="margin-top:10px;gap:6px">' + badge(songs.length + ' 首') +
        '<span class="small dim">by ' + esc(pl.creator || '—') + '</span></div></div>' +
      '</div>' +
      '<div class="row" style="gap:8px;margin:16px 0 12px">' +
        '<button class="btn btn-primary btn-sm" id="btnBatch">连点前 3 首</button>' +
        '<button class="btn btn-sm btn-ghost" data-close>先看看</button></div>' +
      '<div class="list-scroll" id="modalSongs">' + songs.map(function (s) { return songRow(s); }).join('') + '</div>'
    );
    var host = $('#modalSongs');
    bindRequestButtons(host, function () { return targetValue('#requestTarget'); });
    var batch = $('#btnBatch');
    if (batch) batch.addEventListener('click', async function () {
      var picks = songs.filter(function (s) { return s.state !== 'NONE'; }).slice(0, 3);
      busy(batch, true, '正在点…');
      for (var i = 0; i < picks.length; i++) {
        await SI.requestSong(picks[i], targetValue('#requestTarget'));
        if (i < picks.length - 1) await SI.sleep(9000);
      }
      busy(batch, false);
    });
  }

  /* 选中色块跟着当前 tab 走：位置和尺寸取自按钮本身，切换时滑过去 */
  function moveTabSlider(animate) {
    var host = $('#requestTabs');
    if (!host) return;
    var chip = host.querySelector('.chip.active');
    var slider = host.querySelector('.chip-slider');
    if (!chip || !slider) return;
    var hr = host.getBoundingClientRect(), cr = chip.getBoundingClientRect();
    if (!cr.width) return;
    if (!animate) slider.style.transition = 'none';
    slider.style.width = cr.width + 'px';
    slider.style.height = cr.height + 'px';
    slider.style.transform = 'translate3d(' +
      (cr.left - hr.left + host.scrollLeft) + 'px,' +
      (cr.top - hr.top + host.scrollTop) + 'px,0)';
    host.classList.add('slider-ready');
    if (!animate) {
      void slider.offsetWidth;
      slider.style.transition = '';
    }
  }

  function activateRequestTab(name) {
    $$('#requestTabs [data-tab]').forEach(function (b) {
      b.classList.toggle('active', b.dataset.tab === name);
    });
    $$('.tab-content').forEach(function (p) {
      p.classList.toggle('hidden', p.dataset.content !== name);
    });
    try { localStorage.setItem('si_request_tab_v1', name); } catch (e) {}
    moveTabSlider(true);
    /* 通知页面：切到「我喜欢的」时自己把收藏拉出来，不用再点一次按钮 */
    SI.emit('request-tab', name);
  }

  async function initRequest() {
    var input = $('#searchInput'), results = $('#searchResults');
    /* 三块内容互斥切换，DOM 不重建：搜索词、收藏分页、歌单列表都不会丢 */
    var tabs = $('#requestTabs');
    if (tabs) tabs.addEventListener('click', function (e) {
      var b = e.target.closest ? e.target.closest('[data-tab]') : null;
      if (b) activateRequestTab(b.dataset.tab);
    });
    var savedTab = '';
    try { savedTab = localStorage.getItem('si_request_tab_v1') || ''; } catch (e) {}
    if (savedTab) activateRequestTab(savedTab);
    /* 字号/字体加载完按钮宽度会变，重新量一次；窗口缩放同理 */
    requestAnimationFrame(function () { moveTabSlider(false); });
    window.addEventListener('resize', SI.debounce(function () { moveTabSlider(false); }, 100));
    if (document.fonts && document.fonts.ready) {
      document.fonts.ready.then(function () { moveTabSlider(false); }).catch(function () {});
    }
    SI.fillTargets($('#requestTarget'));
    /* 谁在线是会变的：定期重算下拉框，但别在用户正拉着下拉框时重建 DOM */
    SI.poll('requestTargets', function () {
      var sel = $('#requestTarget');
      if (!sel || document.activeElement === sel || (sel._pickOpen && sel._pickOpen())) return;
      SI.fillTargets(sel);
    }, 20000);
    bindRequestButtons(results, function () { return targetValue('#requestTarget'); });

    /* 内置网页的「用直链点歌」：音频地址 + 可选歌名 */
    var btnRaw = $('#btnRaw');
    if (btnRaw) btnRaw.addEventListener('click', async function () {
      var url = $('#rawUrl').value.trim(), name = $('#rawName').value.trim();
      if (!url) { SI.toast('先填音频地址', 'warn'); return; }
      busy(btnRaw, true, '点歌中…');
      await SI.requestSong({ id: 0, name: name || '自定义音频', artist: '直链', url: url, state: 'OK' },
        targetValue('#requestTarget'));
      busy(btnRaw, false);
    });

    /* 输入时每停一下就搜一次，旧请求可能比新的晚回来。
       用序号丢弃过期结果，避免连续打字时反复重建整页封面造成卡顿。 */
    var searchSeq = 0;
    async function doSearch(q) {
      q = String(q || '').trim();
      var seq = ++searchSeq;
      if (!q) { results.innerHTML = empty('输入歌名或歌手开始搜索', '', '♫'); setHTML('#searchMeta', ''); return; }
      results.innerHTML = '<div class="empty"><span class="big">♫</span>正在找…</div>';
      try {
        var params = { q: q };
        /* 登录状态下服务端可用绑定的网易云 cookie 搜索，前端不碰 cookie */
        if (SI.isAuthed()) params.withCookie = 'true';
        var r = await SI.api('/api/search', { params: params });
        if (seq !== searchSeq) return; /* 用户又改了词，这次结果作废 */
        var songs = (r.data && r.data.songs) || [];
        SI.rememberCovers(songs);
        /* 首屏只铺 30 首：一次插入几百行 + 几百张外链封面是滚动卡顿的大头 */
        var shown = songs.slice(0, 30);
        setHTML('#searchMeta', songs.length
          ? songs.length + ' 首' + (songs.length > shown.length ? ' · 显示前 ' + shown.length + ' 首' : '') : '');
        results.innerHTML = shown.length ? shown.map(function (s) { return songRow(s); }).join('')
          : empty('没找到「' + q + '」', '', '🔍');
      } catch (e) {
        if (seq !== searchSeq) return;
        results.innerHTML = empty(friendly(e), '', '!');
        setHTML('#searchMeta', '');
      }
    }
    $('#btnSearch').addEventListener('click', function () { doSearch(input.value); });
    input.addEventListener('keydown', function (e) { if (e.key === 'Enter') doSearch(input.value); });
    input.addEventListener('input', SI.debounce(function () { if (input.value.trim()) doSearch(input.value); }, 600));
    /* 键盘优先：/ 聚焦搜索，Esc 清空并退出输入 */
    document.addEventListener('keydown', function (e) {
      var el = document.activeElement;
      var typing = el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.isContentEditable);
      if (e.key === '/' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        activateRequestTab('search');
        input.focus();
      } else if (e.key === 'Escape' && el === input && input.value) {
        input.value = ''; input.blur();
        var meta = $('#searchMeta');
        if (meta) meta.innerHTML = '';
      }
    });
    var fromUrl = SI.param('q');
    if (fromUrl) { activateRequestTab('search'); input.value = fromUrl; doSearch(fromUrl); }

    /* 我喜欢的音乐：服务端分页，每页 10 首、双列排布，
       不再一次把上百首铺成一整屏；上一页 / 下一页由 offset 驱动。 */
    var likedPage = 0, likedPageSize = 10, likedBusy = false;
    function renderLikedPager(count) {
      var host = $('#likedPager');
      if (!host) return;
      var hasPrev = likedPage > 0;
      var hasNext = count >= likedPageSize;
      host.innerHTML =
        '<button class="btn btn-sm btn-ghost" data-liked-prev' + (hasPrev ? '' : ' disabled') + '>‹ 上一页</button>' +
        '<span class="pager-page">第 ' + (likedPage + 1) + ' 页</span>' +
        '<button class="btn btn-sm btn-ghost" data-liked-next' + (hasNext ? '' : ' disabled') + '>下一页 ›</button>';
    }
    async function loadLiked(page) {
      if (likedBusy) return;
      likedBusy = true;
      var ok = false;
      likedPage = Math.max(0, Number(page) || 0);
      var btn = $('#btnLiked');
      busy(btn, true, '读取中…');
      setHTML('#likedPager', '');
      setHTML('#likedMeta', '正在读取第 ' + (likedPage + 1) + ' 页…');
      try {
        var r = await SI.api('/api/liked', {
          params: { limit: likedPageSize, offset: likedPage * likedPageSize }
        });
        var songs = (r.data && r.data.songs) || [];
        SI.rememberCovers(songs);
        setHTML('#likedResults', songs.length ? songs.map(function (s) { return songRow(s); }).join('')
          : empty(likedPage ? '这一页没有歌了，回上一页看看' : '收藏里还没有歌', '', '♥'));
        bindRequestButtons($('#likedResults'), function () { return targetValue('#requestTarget'); });
        var from = likedPage * likedPageSize + 1;
        setHTML('#likedMeta', songs.length
          ? '第 ' + from + '–' + (from + songs.length - 1) + ' 首'
          : '');
        renderLikedPager(songs.length);
        ok = true;
      } catch (e) {
        setHTML('#likedResults', empty(friendly(e), '', '🔑'));
        setHTML('#likedMeta', '');
        setHTML('#likedPager', '');
      }
      busy(btn, false);
      /* 读成功之后按钮就是「刷新」，再点不会让人以为要重新打开 */
      if (ok && btn) btn.textContent = '刷新收藏';
      likedBusy = false;
    }
    if ($('#btnLiked')) $('#btnLiked').addEventListener('click', function () { loadLiked(likedPage); });
    /* 切到这个分栏就自动读第一页；按钮变成「刷新收藏」 */
    var likedAutoLoaded = false;
    function autoLoadLiked() {
      if (likedAutoLoaded) return;
      likedAutoLoaded = true;
      loadLiked(0).catch(function () {});
    }
    SI.onScoped('request-tab', function (name) { if (name === 'liked') autoLoadLiked(); });
    if (savedTab === 'liked') autoLoadLiked();
    var likedPager = $('#likedPager');
    if (likedPager) likedPager.addEventListener('click', function (e) {
      if (likedBusy) return;
      if (e.target.closest('[data-liked-prev]') && likedPage > 0) loadLiked(likedPage - 1);
      else if (e.target.closest('[data-liked-next]')) loadLiked(likedPage + 1);
      var sec = $('#likedSection');
      if (sec && sec.scrollIntoView) sec.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    });

    /* 打开歌单：卡片点开，或粘贴歌单链接 / id 直接打开 */
    $('#playlistGrid').addEventListener('click', function (e) {
      var card = e.target.closest('[data-playlist]');
      if (!card) return;
      openPlaylist(card.dataset.playlist).catch(function (err) { SI.toast(friendly(err), 'error'); });
    });
    var plQuery = $('#playlistQuery');
    function doPlaylistSearch() {
      loadPlaylists(plQuery ? plQuery.value : '').catch(function (e) {
        SI.toast(friendly(e), 'error');
      });
    }
    if ($('#btnPlaylistSearch')) $('#btnPlaylistSearch').addEventListener('click', doPlaylistSearch);
    if (plQuery) {
      plQuery.addEventListener('keydown', function (e) { if (e.key === 'Enter') doPlaylistSearch(); });
      plQuery.addEventListener('input', SI.debounce(function () {
        if (plQuery.value.trim()) doPlaylistSearch();
      }, 420));
    }
    loadPlaylists('').catch(function (e) { setHTML('#playlistGrid', empty(friendly(e), '', '!')); });
  }

  /* ------------------------------------------------------ @ 补全浮层（零依赖）
     候选 = 游戏内在线玩家 + 网页在线玩家（后者标注「网页」，重名时以客户端为准）。
     输入 @ 后弹出，↑↓ / Tab / Enter 选中，鼠标点击也行；插入点固定在光标处并补一个空格。 */
  function attachMention(input) {
    var api = {
      refresh: function () { return Promise.resolve(); },
      isOpen: function () { return false; },
      close: function () {}
    };
    if (!input) return api;
    var popup = document.createElement('div');
    popup.className = 'mention-popup';
    popup.hidden = true;
    document.body.appendChild(popup);

    var list = [], hits = [], active = 0, atStart = -1;

    api.refresh = function () {
      return Promise.all([
        SI.api('/api/players').catch(function () { return null; }),
        SI.api('/api/webplayers').catch(function () { return null; })
      ]).then(function (rs) {
        var map = {};
        var game = (rs[0] && rs[0].data && rs[0].data.players) || [];
        var web = (rs[1] && rs[1].data && rs[1].data.players) || [];
        game.forEach(function (p) {
          if (p && p.name) map[p.name] = { name: p.name, web: false };
        });
        web.forEach(function (p) {
          if (p && p.name && !map[p.name]) map[p.name] = { name: p.name, web: true };
        });
        list = Object.keys(map).map(function (k) { return map[k]; });
      });
    };
    api.close = function () { popup.hidden = true; };
    api.isOpen = function () { return !popup.hidden; };

    function place() {
      var r = input.getBoundingClientRect();
      var w = 250, h = popup.offsetHeight || 180;
      popup.style.left = Math.max(8, Math.min(r.left, window.innerWidth - w - 8)) + 'px';
      popup.style.top = Math.max(8, r.top - h - 8) + 'px';
    }
    function mark() {
      $$('.mp-item', popup).forEach(function (el, i) { el.classList.toggle('active', i === active); });
      var cur = $('.mp-item.active', popup);
      if (cur && cur.scrollIntoView) cur.scrollIntoView({ block: 'nearest' });
    }
    function render() {
      var q = (popup.dataset.q || '').toLowerCase();
      hits = list.filter(function (p) {
        return !q || String(p.name).toLowerCase().indexOf(q) >= 0;
      }).slice(0, 8);
      if (!hits.length) { popup.hidden = true; return; }
      if (active >= hits.length) active = 0;
      popup.innerHTML = hits.map(function (p, i) {
        return '<div class="mp-item' + (i === active ? ' active' : '') + '" data-mi="' + i + '">' +
          '<span class="avatar" style="width:22px;height:22px;font-size:10px">' +
          esc(SI.initial(p.name)) + '</span><span class="grow">' + esc(p.name) + '</span>' +
          (p.web ? '<span class="badge info">网页</span>' : '') + '</div>';
      }).join('');
      place();
      popup.hidden = false;
    }
    function update() {
      var pos = input.selectionStart;
      var before = input.value.slice(0, pos);
      var m = before.match(/(^|[\s(（])@([^\s@()（）]*)$/);
      if (!m) { popup.hidden = true; return; }
      atStart = pos - m[2].length - 1;
      popup.dataset.q = m[2];
      active = 0;
      render();
    }
    function pick(i) {
      var p = hits[i];
      if (!p) return;
      var pos = input.selectionStart;
      var v = input.value.slice(0, atStart) + '@' + p.name + ' ' + input.value.slice(pos);
      input.value = v;
      var caret = Math.min(atStart + p.name.length + 2, input.value.length);
      try { input.setSelectionRange(caret, caret); } catch (e) {}
      popup.hidden = true;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.focus();
    }

    input.addEventListener('input', update);
    input.addEventListener('click', update);
    input.addEventListener('keyup', function (e) {
      if (e.key === 'ArrowLeft' || e.key === 'ArrowRight' || e.key === 'Home' || e.key === 'End') update();
    });
    input.addEventListener('keydown', function (e) {
      if (popup.hidden) return;
      if (e.key === 'ArrowDown') {
        e.preventDefault(); e.stopImmediatePropagation();
        active = (active + 1) % (hits.length || 1); mark();
      } else if (e.key === 'ArrowUp') {
        e.preventDefault(); e.stopImmediatePropagation();
        active = (active - 1 + (hits.length || 1)) % (hits.length || 1); mark();
      } else if (e.key === 'Tab' || e.key === 'Enter') {
        e.preventDefault(); e.stopImmediatePropagation(); pick(active);
      } else if (e.key === 'Escape') {
        e.preventDefault(); e.stopImmediatePropagation(); popup.hidden = true;
      }
    });
    popup.addEventListener('mousedown', function (e) {
      var it = e.target.closest ? e.target.closest('[data-mi]') : null;
      if (it) { e.preventDefault(); pick(Number(it.dataset.mi)); }
    });
    input.addEventListener('blur', function () { setTimeout(function () { popup.hidden = true; }, 180); });
    window.addEventListener('resize', function () { if (!popup.hidden) place(); });
    return api;
  }

  /* ------------------------------------------------------ 右键染色（零依赖）
     选中输入框文字后右键 → 选颜色 → 包成 §x…§r 写回；色码原样发游戏也能显示。 */
  var colorPanel = null, colorPick = null;
  function closeColorPanel() {
    if (colorPanel) colorPanel.hidden = true;
    colorPick = null;
  }
  function showColorPanel(x, y, pick) {
    if (!colorPanel) {
      colorPanel = document.createElement('div');
      colorPanel.className = 'mc-color-panel';
      colorPanel.hidden = true;
      document.body.appendChild(colorPanel);
      colorPanel.addEventListener('mousedown', function (e) {
        var b = e.target.closest ? e.target.closest('[data-mc]') : null;
        if (!b) return;
        e.preventDefault();
        var fn = colorPick;
        closeColorPanel();
        if (fn) fn(b.dataset.mc);
      });
      document.addEventListener('mousedown', function (e) {
        if (colorPanel && !colorPanel.hidden && !colorPanel.contains(e.target)) closeColorPanel();
      });
      document.addEventListener('keydown', function (e) { if (e.key === 'Escape') closeColorPanel(); });
    }
    colorPick = pick;
    colorPanel.innerHTML = Object.keys(SI.MC_COLORS).map(function (c) {
      return '<button class="mc-swatch" data-mc="' + c + '" title="颜色 ' + c +
        '" style="background:' + SI.MC_COLORS[c] + '"></button>';
    }).join('') + '<div class="mc-hint">选中文字后右键可染色，游戏内同样显示</div>';
    colorPanel.style.left = Math.max(8, Math.min(x, window.innerWidth - 240)) + 'px';
    colorPanel.style.top = Math.max(8, Math.min(y, window.innerHeight - 150)) + 'px';
    colorPanel.hidden = false;
  }

  /* ============================================================
     聊天板块：游戏内对话 + 服务器动静，合并成一条时间线
     两个接口的数据按时间戳归并，不再左右分栏。
     注意：/api/events 里也有 chat / web 两类（和 /api/chat 重复），
     所以事件流只订阅 join / quit / death / command，避免同一句话出现两次。
     ============================================================ */
  var EVENT_LABEL = { join: '进服', quit: '离服', death: '死亡', command: '命令' };
  var EVENT_CLS = { join: 'ok', quit: '', death: 'danger', command: 'warn' };
  var EVENT_TYPES = 'join,quit,death,command';
  /* 渲染上限。翻历史时会往里加更早的消息，所以别设太小，
     否则刚翻上去的内容又被截掉了。 */
  var FEED_MAX = 300;

  var chatBuf = [], eventBuf = [], entryBuf = [], eventSeq = 0, feedSig = '';
  /* 已渲染的条目 key 与最后一个日期：用来判断能不能只追加、不整块重画 */
  var feedKeys = [], feedDay = '';
  /* 点歌记录上限；同一首歌的「网页点歌」既有聊天行又有点歌记录，按这个窗口去重 */
  var ENTRY_MAX = 80, SONG_DUP_MS = 120000;
  /* 上滑翻历史的状态 */
  var chatHasMore = false, chatOlderBusy = false, chatHistory = false;
  /* 最近聊天页缓存：写入节流，别每来一条消息都落盘 */
  var saveChatCache = SI.debounce(function () {
    SI.cacheSet('chat_cache', { messages: chatBuf.slice(-60), hasMore: !!chatHasMore });
  }, 900);

  function feedItems() {
    var items = [], songLines = [];
    chatBuf.forEach(function (m) {
      items.push({ kind: 'chat', key: 'c' + m.id, at: Number(m.at) || 0, msg: m });
      if (m.source === 'song') {
        var p = songMessageParts(m);
        songLines.push({ name: m.name || '', title: p.title, at: Number(m.at) || 0 });
      }
    });
    /* 点歌记录：游戏内点歌不会写进聊天流，只能从 /api/entries 补进时间线。
       网页点歌两边都有，按「点歌人 + 歌名 + 时间窗」去重，避免同一首出现两行。 */
    entryBuf.forEach(function (r) {
      var at = Number(r.requestedAt) || 0;
      var from = String(r.from || r.player || '').toLowerCase();
      var dup = songLines.some(function (s) {
        return s.title === (r.title || '') && String(s.name).toLowerCase() === from &&
          Math.abs(s.at - at) < SONG_DUP_MS;
      });
      if (!dup) items.push({ kind: 'song', key: 'r' + r.id, at: at, entry: r });
    });
    eventBuf.forEach(function (e) {
      items.push({ kind: 'event', key: 'e' + e.id, at: Number(e.at) || 0, ev: e });
    });
    items.sort(function (a, b) {
      if (a.at !== b.at) return a.at - b.at;
      return a.key < b.key ? -1 : (a.key > b.key ? 1 : 0);
    });
    return items.length > FEED_MAX ? items.slice(items.length - FEED_MAX) : items;
  }

  function dayKey(at) {
    var d = new Date(Number(at) || 0);
    return d.getFullYear() + '-' + d.getMonth() + '-' + d.getDate();
  }
  function dayLabel(at) {
    var now = Date.now();
    if (dayKey(at) === dayKey(now)) return '今天';
    if (dayKey(at) === dayKey(now - 86400000)) return '昨天';
    var d = new Date(Number(at) || 0);
    return (d.getMonth() + 1) + ' 月 ' + d.getDate() + ' 日';
  }

  /* 点歌记录：文本形如「点歌《title》 - artist」，链接可能在消息上，也可能在 detail 里 */
  function songMessageParts(m) {
    var text = String(m.text || '');
    var mm = text.match(/《([^》]+)》\s*[-—–]?\s*(.*)$/);
    var title = mm ? mm[1] : text.replace(/^点歌\s*/, '');
    var artist = mm ? String(mm[2] || '').trim() : '';
    var detail = m.detail;
    if (typeof detail === 'string') { try { detail = JSON.parse(detail); } catch (e) { detail = null; } }
    var url = m.originalUrl || (detail && detail.originalUrl) || '';
    return { title: title || text, artist: artist, url: url };
  }

  /* 只生成第 from 条之后的 HTML；startDay 是上一条已渲染条目的日期，
     增量追加时避免同一天里重复插「今天」分隔条。 */
  function buildFeed(items, from, startDay) {
    var out = '', lastDay = startDay || '';
    for (var i = from || 0; i < items.length; i++) {
      var it = items[i];
      var day = dayKey(it.at);
      if (day !== lastDay) {
        lastDay = day;
        out += '<div class="feed-day">' + esc(dayLabel(it.at)) + '</div>';
      }
      if (it.kind === 'chat') {
        var m = it.msg;
        if (m.source === 'song') {
          /* 点歌也是「做了什么」：和进服/离服同一行样式，只是徽章和内容不同 */
          var parts = songMessageParts(m);
          var name = parts.url
            ? '<a class="song-link" href="' + esc(parts.url) + '" target="_blank" rel="noopener">' +
              esc(parts.title) + '</a>'
            : esc(parts.title);
          out += '<div class="feed-event">' +
            '<span class="feed-dot ok"></span>' +
            '<span class="feed-t">' + esc(SI.fmtTime(m.at)) + '</span>' +
            '<span class="feed-who">' + esc(m.name) + '</span>' +
            badge('点歌', 'hot') +
            '<span class="feed-what">' + name +
              (parts.artist ? ' - ' + esc(parts.artist) : '') + '</span></div>';
        } else {
          out += '<div class="chat-msg' + (m.mine ? ' mine' : '') + '">' +
            SI.avatar(m.name, m.avatar) +
            '<div class="body"><div class="who">' + esc(m.name) +
              (m.source === 'web' ? ' ' + badge('网页', 'info') : '') +
              ' · ' + esc(SI.fmtTime(m.at)) + '</div>' +
            '<div class="bubble">' + SI.mcText(m.text) + '</div></div></div>';
        }
      } else if (it.kind === 'song') {
        /* 来自 /api/entries 的点歌记录：游戏内点的歌也会出现在时间线里 */
        var r = it.entry;
        var rurl = String(r.originalUrl || '');
        var rname = /^https?:\/\//i.test(rurl)
          ? '<a class="song-link" href="' + esc(rurl) + '" target="_blank" rel="noopener">' +
            esc(r.title || '') + '</a>'
          : esc(r.title || '');
        out += '<div class="feed-event">' +
          '<span class="feed-dot ok"></span>' +
          '<span class="feed-t">' + esc(SI.fmtTime(it.at)) + '</span>' +
          '<span class="feed-who">' + esc(r.from || r.player || '有人') + '</span>' +
          badge('点歌', 'hot') +
          '<span class="feed-what">' + rname +
            (r.artist ? ' - ' + esc(r.artist) : '') + '</span></div>';
      } else {
        var e = it.ev;
        var cls = EVENT_CLS[e.type] || '';
        out += '<div class="feed-event">' +
          '<span class="feed-dot ' + cls + '"></span>' +
          '<span class="feed-t">' + esc(e.time || SI.fmtTime(e.at)) + '</span>' +
          '<span class="feed-who">' + esc(e.player || '系统') + '</span>' +
          badge(EVENT_LABEL[e.type] || e.type, cls) +
          '<span class="feed-what">' + esc(e.text || '') +
            (e.detail ? ' · ' + esc(e.detail) : '') + '</span></div>';
      }
    }
    return { html: out, lastDay: lastDay };
  }

  /**
   * 只有内容真的变了才重画：6 秒一次的轮询不会让头像、封面反复重建，
   * 也不会把正在看历史的滚动位置顶回去。
   * 新消息只往后追加，已经渲染的行不动，所以不会整块闪一下；
   * 新行带一次弹性入场，配合平滑贴底，看起来才顺。
   */
  function samePrefix(prev, next) {
    if (!prev.length || next.length <= prev.length) return false;
    for (var i = 0; i < prev.length; i++) if (prev[i] !== next[i]) return false;
    return true;
  }
  function motionOK() {
    return !(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
  }
  function animateNewRows(host, from) {
    if (!motionOK()) return;
    var kids = host.children, shown = 0;
    for (var i = from; i < kids.length; i++) {
      var el = kids[i];
      el.classList.add('feed-enter');
      el.style.animationDelay = Math.min(shown * 42, 168) + 'ms';
      shown++;
      (function (node) {
        node.addEventListener('animationend', function () {
          node.classList.remove('feed-enter');
          node.style.animationDelay = '';
        }, { once: true });
      })(el);
    }
  }
  function renderFeed(force) {
    var host = $('#feedList');
    if (!host) return;
    var items = feedItems();
    var keys = items.map(function (x) { return x.key; });
    var sig = items.length + '|' +
      (items.length ? keys[0] + '|' + keys[items.length - 1] : '');
    if (!force && sig === feedSig) return;
    feedSig = sig;

    var nearBottom = host.scrollHeight - host.scrollTop - host.clientHeight < 80;
    var fromBottom = host.scrollHeight - host.scrollTop;

    if (!force && samePrefix(feedKeys, keys)) {
      /* 常见情况：只来了新消息。追加 HTML，老节点和图片都不重建。 */
      var chunk = buildFeed(items, feedKeys.length, feedDay);
      var start = host.childElementCount;
      host.insertAdjacentHTML('beforeend', chunk.html);
      feedDay = chunk.lastDay;
      animateNewRows(host, start);
      if (nearBottom) {
        if (motionOK() && host.scrollTo) host.scrollTo({ top: host.scrollHeight, behavior: 'smooth' });
        else host.scrollTop = host.scrollHeight;
      } else {
        host.scrollTop = host.scrollHeight - fromBottom;
      }
    } else if (items.length) {
      var built = buildFeed(items, 0, '');
      host.innerHTML = built.html;
      feedDay = built.lastDay;
      /* 聊天页第一次出内容时给整屏一个轻入场；翻历史重绘不重放 */
      if (!feedKeys.length) animateNewRows(host, 0);
      host.scrollTop = nearBottom ? host.scrollHeight : host.scrollHeight - fromBottom;
    } else {
      feedDay = '';
      host.innerHTML = empty('这里还很安静', '', '✉');
    }
    feedKeys = keys;
  }

  async function loadChat(incoming) {
    /* 可传入 WS 推来的数据；没有才发 REST。首次和翻页都只取 pageSize 条，不拉全量。 */
    if (!incoming) {
      var r = await SI.api('/api/chat', { params: { limit: SI.state.chatPageSize || 20 } });
      incoming = r.data || {};
    }
    var d = incoming || {};
    var incoming = (d.messages || []).slice();
    var seen = {};
    chatBuf.forEach(function (m) { seen[m.id] = 1; });
    var fresh = incoming.filter(function (m) { return !seen[m.id]; });
    if (fresh.length) {
      /* 只把新来的接在后面，已经翻出来的历史不能被覆盖掉 */
      chatBuf = chatBuf.concat(fresh).sort(byAt);
      if (chatBuf.length > FEED_MAX) chatBuf = chatBuf.slice(chatBuf.length - FEED_MAX);
    } else if (!chatBuf.length) {
      chatBuf = incoming.sort(byAt);
    }
    /* 翻过历史之后，能不能继续往上翻由 loadOlder 说了算 */
    if (!chatHistory) chatHasMore = !!d.hasMore;
    setFeedMore('');
    renderFeed();
    saveChatCache();
  }

  function setFeedMore(text, busy) {
    var el = $('#feedMore');
    if (!el) return;
    if (!text) {
      el.hidden = !chatHasMore;
      el.className = 'feed-more';
      el.textContent = chatHasMore ? '上滑加载更早的消息' : '';
      return;
    }
    el.hidden = false;
    el.className = 'feed-more' + (busy ? ' busy' : '');
    el.textContent = text;
  }

  /** 往上翻：用消息 id 当游标，翻页期间来新消息也不会重复或跳行 */
  async function loadOlder() {
    if (chatOlderBusy || !chatHasMore || !chatBuf.length) return;
    var host = $('#feedList');
    if (!host) return;
    chatOlderBusy = true;
    chatHistory = true;
    var prevHeight = host.scrollHeight, prevTop = host.scrollTop;
    setFeedMore('正在读取更早的消息…', true);
    try {
      var r = await SI.api('/api/chat', {
        params: { limit: SI.state.chatPageSize || 20, before: chatBuf[0].id }
      });
      var d = r.data || {};
      chatHasMore = !!d.hasMore;
      var older = d.messages || [];
      var seen = {};
      chatBuf.forEach(function (m) { seen[m.id] = 1; });
      var add = older.filter(function (m) { return !seen[m.id]; });
      if (add.length) {
        chatBuf = add.concat(chatBuf).sort(byAt);
        if (chatBuf.length > FEED_MAX) chatBuf = chatBuf.slice(chatBuf.length - FEED_MAX);
        feedSig = '';
        renderFeed(true);
        /* 新内容加在上面，把滚动位置往下补回原处，画面不会跳 */
        host.scrollTop = host.scrollHeight - prevHeight + prevTop;
      }
      saveChatCache();
      chatOlderBusy = false;
      setFeedMore('');
    } catch (e) {
      chatOlderBusy = false;
      setFeedMore('更早的消息没读上来，点这里重试', false);
    }
  }

  function byAt(a, b) { return (Number(a.at) || 0) - (Number(b.at) || 0); }

  async function loadEvents(incoming, incremental) {
    if (!incoming) {
      var r = await SI.api('/api/events', {
        params: { since: incremental ? eventSeq : 0, limit: 200, types: EVENT_TYPES }
      });
      incoming = r.data || {};
    }
    var d = incoming || {};
    eventSeq = Number(d.latest) || eventSeq;
    /* WS 推来的快照没走 types 参数，可能带 chat / web / request：
       这些已经在聊天流里显示过，再画一遍就成了带 chat 徽章的怪消息。 */
    var rows = (d.events || []).filter(function (e) { return !!EVENT_LABEL[e.type]; });
    if (incremental) {
      var seen = {};
      eventBuf.forEach(function (e) { seen[e.id] = 1; });
      rows.forEach(function (e) { if (!seen[e.id]) eventBuf.push(e); });
      eventBuf.sort(byAt);
      if (eventBuf.length > FEED_MAX) eventBuf = eventBuf.slice(eventBuf.length - FEED_MAX);
    } else {
      eventBuf = rows.slice().sort(byAt);
    }
    renderFeed();
  }

  /* 点歌记录：/api/entries 里既有网页点歌也有游戏内点歌，补进时间线 */
  async function loadFeedEntries(incoming) {
    var d = incoming;
    if (!d) {
      var r = await SI.api('/api/entries');
      d = r.data || {};
    }
    var rows = ((d && d.entries) || []).slice().sort(function (a, b) {
      return (Number(a.requestedAt) || 0) - (Number(b.requestedAt) || 0);
    });
    if (rows.length > ENTRY_MAX) rows = rows.slice(rows.length - ENTRY_MAX);
    entryBuf = rows;
    renderFeed();
  }

  async function initChat() {
    if (!$('#feedList')) return;
    /* 站内切页时容器是新的，缓存里的签名会让 renderFeed 以为「没变化」而不画 */
    feedSig = '';
    /* 服务器启动时间没变就先用本地缓存渲染，联网结果回来后再校正 */
    if (!chatBuf.length) {
      var cachedChat = SI.cacheGet('chat_cache');
      if (cachedChat && cachedChat.messages && cachedChat.messages.length) {
        chatBuf = cachedChat.messages.slice().sort(byAt);
        chatHasMore = !!cachedChat.hasMore;
        chatHistory = false;
        renderFeed(true);
      }
    }
    var input = $('#chatInput');
    var maxLen = 120;
    function count() {
      setHTML('#msgCount', (input ? input.value.length : 0) + ' / ' + maxLen);
    }
    if (input) input.addEventListener('input', count);
    count();

    /* @ 补全：候选进页面时拉一次，之后 WS 推来在线玩家列表时再刷新 */
    var mention = attachMention(input);
    mention.refresh().catch(function () {});
    SI.onScoped('ws:players', function () { mention.refresh().catch(function () {}); });

    if (input) input.addEventListener('contextmenu', function (e) {
      var a = input.selectionStart, b = input.selectionEnd;
      if (a == null || b == null || a === b) return; /* 没选中文字时保留浏览器默认菜单 */
      var sel = input.value.slice(a, b);
      e.preventDefault();
      showColorPanel(e.clientX, e.clientY, function (code) {
        input.value = input.value.slice(0, a) + '§' + code + sel + '§r' + input.value.slice(b);
        var caret = Math.min(a + sel.length + 4, input.value.length);
        try { input.setSelectionRange(caret, caret); } catch (err) {}
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.focus();
      });
    });

    async function send() {
      if (!input) return;
      var text = input.value.trim();
      if (!text) return;
      var btn = $('#btnSend'); busy(btn, true, '发送中…');
      try {
        /* 网页聊天统一发全服；私聊目标只在内部函数里保留，UI 不暴露 */
        await sendChatMessage(text);
        input.value = '';
        count();
        await loadChat();
        loadEvents(null, true).catch(function () {});
      } catch (e) { SI.toast(friendly(e), 'error'); }
      busy(btn, false);
    }
    if ($('#btnSend')) $('#btnSend').addEventListener('click', send);
    if (input) input.addEventListener('keydown', function (e) {
      /* @ 浮层打开时，Enter 是「选中候选」而不是「发送消息」 */
      if (mention.isOpen()) return;
      if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
    });
    /* 上滑到顶附近就自动往前翻一页 */
    var feedHost = $('#feedList');
    if (feedHost) {
      feedHost.addEventListener('scroll', function () {
        if (this.scrollTop < 48) loadOlder();
      });
    }

    function setOnline(d) {
      /* /api/me 是 server.online；WS 的 players 快照把 online 放在根上 */
      var n = d && d.server && typeof d.server.online === 'number' ? d.server.online
        : (d && typeof d.online === 'number' ? d.online : 0);
      setHTML('#onlineHint', n + ' 人在线');
    }
    SI.onScoped('connected', setOnline);
    /* 有人进服/离服时 WS 会推 players，在线人数立即更新，不用等 30 秒轮询 */
    SI.onScoped('ws:players', setOnline);
    try {
      var me = await SI.api('/api/me');
      setOnline(me.data);
    } catch (e) { setHTML('#onlineHint', ''); }

    try { await loadChat(); } catch (e) { setHTML('#feedList', empty(friendly(e), '', '!')); }
    try { await loadEvents(null, false); } catch (e) {
      if (!$('#feedList') || !$('#feedList').children.length) setHTML('#feedList', empty(friendly(e), '', '!'));
    }
    /* 时间线里的点歌行：补齐别人在游戏里点的歌 */
    loadFeedEntries().catch(function () {});

    /* WS 活着时这两个轮询空转，推送直接走下面的订阅；断开后自动接管 */
    SI.poll('chat', function () { return loadChat(); }, 6000, 'chat');
    SI.poll('events', function () { return loadEvents(null, true); }, 6000, 'events');
    SI.poll('feed-entries', function () { return loadFeedEntries(); }, 6000, 'entries');
    SI.onScoped('ws:chat', function (d) { loadChat(d).catch(function () {}); });
    SI.onScoped('ws:events', function (d) { loadEvents(d, true).catch(function () {}); });
    SI.onScoped('ws:entries', function (d) { loadFeedEntries(d).catch(function () {}); });
    SI.onScoped('ws:fallback', function (s) {
      if (s === 'closed') {
        loadChat().catch(function () {});
        loadEvents(null, true).catch(function () {});
        loadFeedEntries().catch(function () {});
      }
    });
  }

  /* ============================================================ 设置 */
  /* 主题包切换：读服务器 /api/themes，选中后跳到 /theme/<id>/settings.html。
     和内置主题选择页共用 si_theme_id，来回切也能记住上次的选择。 */
  function initThemePicker() {
    var host = $('#themeList');
    if (!host) return;
    var current = (location.pathname.match(/^\/theme\/([^/]+)\//) || [])[1] ||
      localStorage.getItem('si_theme_id') || '';
    var mark = function (name) { setHTML('#themeCurrent', esc(name || '未知')); };

    SI.api('/api/themes').then(function (r) {
      var data = (r && r.data) || {};
      var list = data.themes || [];
      if (!current) current = data.default || '';
      if (!list.length) {
        host.innerHTML = '<p class="card-sub">服务器还没有配置主题包。</p>';
        mark('无');
        return;
      }
      host.innerHTML = list.map(function (t) {
        var on = t.id === current;
        var bad = !t.ready;
        return '<button class="theme-pick' + (on ? ' active' : '') + '" data-theme-id="' + esc(t.id) + '"' +
          (bad ? ' disabled' : '') + '>' +
          '<span class="tp-text"><span class="tp-name">' + esc(t.name || t.id) +
            (on ? '<span class="tp-on">当前</span>' : '') + '</span>' +
          '<span class="tp-meta">' + esc(t.id) + (t.version ? ' · v' + esc(t.version) : '') +
            (bad ? ' · ' + esc(t.status || '还没准备好') : '') + '</span></span>' +
          '<span class="tp-go">' + (on ? '✓' : '切换') + '</span></button>';
      }).join('');
      var hit = list.filter(function (t) { return t.id === current; })[0];
      mark(hit ? hit.name : current);
      $$('[data-theme-id]', host).forEach(function (btn) {
        btn.addEventListener('click', function () {
          var id = btn.getAttribute('data-theme-id');
          if (!id || id === current) return;
          localStorage.setItem('si_theme_id', id);
          location.href = '/theme/' + encodeURIComponent(id) + '/settings.html' + (location.search || '');
        });
      });
    }).catch(function () {
      host.innerHTML = '<p class="card-sub">读取不到主题列表：服务器可能是旧版，或没配置 config/si/themes.json。</p>';
      mark('不可用');
    });
  }

  async function refreshConn() {
    var badgeEl = $('#connState');
    try {
      var r = await SI.api('/api/me');
      var d = r.data || {}, s = d.server || {}, u = d.user || {};
      setHTML('#myAvatar', SI.avatar(u.name || SI.state.username, u.avatar, 'lg'));
      setHTML('#myName', esc(u.name || SI.state.username || '玩家'));
      setHTML('#myServer', esc(s.name || '未命名服务器'));
      setHTML('#onlineCount', esc(s.online || 0));

      /* 「连上服务器」说的是网页连上了 API，跟「人有没有在游戏里」是两件事。
         以前只显示「已连上」，看起来像在服里，其实人根本没进游戏。 */
      var inGame = !!u.online;
      if (badgeEl) {
        badgeEl.className = 'badge ' + (inGame ? 'ok' : 'warn');
        badgeEl.textContent = inGame ? '在服里' : '不在服里';
      }
      setHTML('#myPresence', inGame
        ? (u.hasCu
            ? '你正在服务器里，客户端装了 Cu，点歌能听到'
            : '你正在服务器里，但客户端没装 Cu，点歌听不到')
        : '你现在不在服务器里，点歌会在网页上播放');
      /* 15 秒一次轮询，状态没变就别反复写 localStorage */
      var prevUser = SI.state.user || {};
      if (prevUser.online !== u.online || prevUser.hasCu !== u.hasCu) {
        SI.state.user = u;
        SI.save();
      }
    } catch (e) {
      if (badgeEl) { badgeEl.className = 'badge danger'; badgeEl.textContent = '没连上'; }
      setHTML('#myServer', friendly(e));
      setHTML('#myPresence', '');
    }
    setHTML('#versionText', SI.version + ' / Si API v1');
    var st = $('#neteaseState');
    if (st) {
      try {
        var n = await SI.api('/api/netease/status');
        var ne = (n.data && n.data.netease) || {};
        st.textContent = ne.bound ? ('已绑定 · ' + (ne.nickname || '网易云账号')) : '未绑定';
      } catch (err) { st.textContent = '暂时读不到'; }
    }
  }
  async function initSettings() {
    $$('[data-netease]').forEach(function (chip) {
      chip.addEventListener('click', function () {
        $$('[data-netease]').forEach(function (c) { c.classList.remove('active'); });
        chip.classList.add('active');
        ['qr', 'phone', 'cookie'].forEach(function (k) {
          var pane = $('#pane-' + k); if (pane) pane.classList.toggle('hidden', k !== chip.dataset.netease);
        });
        showMsg('#neteaseResult', '');
      });
    });

    var btnDisclaimer = $('#btnDisclaimer');
    if (btnDisclaimer) btnDisclaimer.addEventListener('click', function (e) {
      e.preventDefault();
      openModal(DISCLAIMER_HTML);
    });

    var theme = $('#themeToggle');
    if (theme) {
      theme.checked = SI.state.theme === 'light';
      theme.addEventListener('change', function () {
        SI.setTheme(this.checked ? 'light' : 'dark');
      });
      /* 顶栏切了主题、或在另一个标签页改了，这边的开关跟着动 */
      SI.onScoped('theme', function (t) { theme.checked = t === 'light'; });
    }
    initThemePicker();
    var auto = $('#autoRefreshToggle');
    if (auto) {
      auto.checked = SI.state.autoRefresh !== false;
      auto.addEventListener('change', function () {
        SI.set({ autoRefresh: !!this.checked });
        SI.toast(this.checked ? '已开启自动刷新' : '已暂停自动刷新', this.checked ? 'ok' : 'warn');
      });
    }
    var localCache = $('#localCacheToggle');
    if (localCache) {
      localCache.checked = SI.state.localCache !== false;
      localCache.addEventListener('change', function () {
        SI.set({ localCache: !!this.checked });
        SI.toast(this.checked ? '本地缓存已开启' : '本地缓存已关闭', this.checked ? 'ok' : 'warn');
      });
    }
    /* 聊天记录导出挪到设置页：这里直接拉一份最新的聊天与事件再落盘 */
    var exportFeed = $('#btnExportFeed');
    if (exportFeed) exportFeed.addEventListener('click', async function () {
      var btn = this;
      busy(btn, true, '导出中…');
      try {
        var res = await Promise.all([
          SI.api('/api/chat', { params: { limit: 200 } }),
          SI.api('/api/events', { params: { since: 0, limit: 200, types: EVENT_TYPES } })
        ]);
        var payload = {
          exportedAt: new Date().toISOString(),
          messages: (res[0] && res[0].data && res[0].data.messages) || [],
          events: ((res[1] && res[1].data && res[1].data.events) || []).filter(function (e) {
            return !!EVENT_LABEL[e.type];
          })
        };
        var stamp = new Date().toISOString().slice(0, 10);
        SI.download('si-chat-' + stamp + '.json', JSON.stringify(payload, null, 2));
        SI.toast('聊天记录已导出', 'ok');
      } catch (e) {
        SI.toast(friendly(e), 'error');
      }
      busy(btn, false);
    });
    var fontScale = $('#fontScale');
    if (fontScale) {
      fontScale.value = String(SI.state.fontScale || 1);
      fontScale.addEventListener('change', function () {
        SI.set({ fontScale: Number(this.value) || 1 });
        SI.applyFontScale();
      });
    }
    var pageSize = $('#chatPageSize');
    if (pageSize) {
      pageSize.value = String(SI.state.chatPageSize || 20);
      pageSize.addEventListener('change', function () {
        SI.set({ chatPageSize: Number(this.value) || 20 });
        SI.toast('历史聊天改为每次加载 ' + this.value + ' 条', 'ok', 1800);
      });
    }
    SI.fillTargets($('#defaultTarget'));

    var btnAvatars = $('#btnRefreshAvatars');
    if (btnAvatars) btnAvatars.addEventListener('click', function () {
      SI.refreshAvatars();
      refreshConn();
      SI.toast('头像与封面缓存已刷新', 'ok');
    });

    var btnClearCache = $('#btnClearCache');
    if (btnClearCache) btnClearCache.addEventListener('click', function () {
      SI.clearSiteCache();
      SI.toast('网页缓存已清除，登录信息保留', 'ok');
    });

    var btnLogout = $('#btnLogout');
    if (btnLogout) btnLogout.addEventListener('click', async function () {
      await SI.logout();
      location.href = 'index.html' + (location.search || '');
    });

    var currentApi = $('#currentApiBase');
    if (currentApi) currentApi.textContent = SI.apiBase();
    var loginName = $('#loginName'), loginPwd = $('#loginPwd');
    if (loginName) loginName.value = SI.state.username || '';
    var btnConnect = $('#btnConnect');
    if (btnConnect) btnConnect.addEventListener('click', async function () {
      var btn = this;
      var name = loginName.value.trim(), pwd = loginPwd.value;
      if (!name || !pwd) { showMsg('#connectResult', '把名字和密码都填一下', 'error'); return; }
      busy(btn, true, '连接中…');
      try {
        await SI.login({ username: name, password: pwd });
        location.href = 'index.html' + (location.search || '');
      } catch (e) {
        showMsg('#connectResult', friendly(e), 'error');
        busy(btn, false);
      }
    });

    var btnQr = $('#btnQr');
    if (btnQr) btnQr.addEventListener('click', async function () {
      var btn = this; busy(btn, true, '生成中…');
      try {
        var r = await SI.api('/api/netease/qr', { method: 'POST' });
        $('#qrImg').src = r.data.image;
        $('#qrBox').classList.remove('hidden');
        setHTML('#qrStatus', '用网易云 App 扫码');
        var key = r.data.key;
        SI.poll('qr', async function () {
          var p = await SI.api('/api/netease/qr/poll', { params: { key: key } });
          var s = p.data.status;
          if (s === 'SCANNED') setHTML('#qrStatus', '已扫码，请在手机上确认');
          if (s === 'CONFIRMED') {
            SI.stopPoll('qr');
            setHTML('#qrStatus', '绑定成功');
            refreshConn();
          }
        }, 1600);
      } catch (e) { showMsg('#neteaseResult', friendly(e), 'error'); }
      busy(btn, false);
    });
    var btnPhone = $('#btnPhone');
    if (btnPhone) btnPhone.addEventListener('click', async function () {
      var btn = this; busy(btn, true, '绑定中…');
      try {
        await SI.api('/api/netease/login', { method: 'POST', body: { phone: $('#phoneNum').value.trim(), password: $('#phonePwd').value } });
        showMsg('#neteaseResult', '绑定成功', 'ok'); refreshConn();
      } catch (e) { showMsg('#neteaseResult', friendly(e), 'error'); }
      busy(btn, false);
    });
    var btnCookie = $('#btnCookie');
    if (btnCookie) btnCookie.addEventListener('click', async function () {
      var btn = this; busy(btn, true, '绑定中…');
      try {
        await SI.api('/api/netease/cookie', { method: 'POST', body: { musicU: $('#musicU').value.trim() } });
        showMsg('#neteaseResult', '绑定成功', 'ok'); refreshConn();
      } catch (e) { showMsg('#neteaseResult', friendly(e), 'error'); }
      busy(btn, false);
    });
    var btnUnbind = $('#btnUnbind');
    if (btnUnbind) btnUnbind.addEventListener('click', async function () {
      try {
        await SI.api('/api/netease/logout', { method: 'POST' });
        refreshConn();
      } catch (e) { SI.toast(friendly(e), 'error'); }
    });
    var btnPassword = $('#btnPassword');
    if (btnPassword) btnPassword.addEventListener('click', async function () {
      var btn = this; busy(btn, true, '保存中…');
      try {
        await SI.api('/api/password', { method: 'POST', body: { oldPassword: $('#oldPwd').value, newPassword: $('#newPwd').value } });
        showMsg('#passwordResult', '密码已更新', 'ok');
        $('#oldPwd').value = ''; $('#newPwd').value = '';
      } catch (e) { showMsg('#passwordResult', friendly(e), 'error'); }
      busy(btn, false);
    });

    /* 高级：解析策略。搜索不走解析，只有点歌时才按这里的配置选 source */
    var parseToggle = $('#parseEnabledToggle');
    if (parseToggle) {
      parseToggle.checked = !!SI.state.parseEnabled;
      parseToggle.addEventListener('change', function () {
        SI.set({ parseEnabled: !!this.checked });
      });
    }
    var parseBase = $('#parseBase');
    function renderParseDefault() {
      var hint = $('#parseDefaultHint');
      if (hint) hint.textContent = '服务器默认：' +
        (SI.parseDefault.base || '未配置（自动模式）');
    }
    renderParseDefault();
    SI.onScoped('parse-config', renderParseDefault);
    if (parseBase) {
      parseBase.value = SI.state.parseBase || '';
      parseBase.addEventListener('input', SI.debounce(function () {
        SI.set({ parseBase: parseBase.value.trim() });
      }, 500));
    }
    var btnResetParse = $('#btnResetParseBase');
    if (btnResetParse) btnResetParse.addEventListener('click', function () {
      var v = SI.parseDefault.base || '';
      if (parseBase) parseBase.value = v;
      SI.set({ parseBase: v });
      SI.toast(v ? '已恢复服务器默认解析地址' : '服务器未配置默认地址，已留空', 'ok');
    });
    var parseMode = $('#parseMode');
    if (parseMode) {
      parseMode.value = SI.state.parseMode || 'auto';
      parseMode.addEventListener('change', function () { SI.set({ parseMode: this.value }); });
    }

    /* 设置页剩下的原生下拉也换成同款自绘样式，避免系统控件突兀 */
    $$('.select').forEach(function (s) { if (SI.upgradeSelect) SI.upgradeSelect(s); });

    refreshConn();
    /* 在不在服里是会变的：进服 / 退服后这里要跟着变，不用手动刷新 */
    SI.poll('conn', function () { return refreshConn(); }, 15000);
    SI.onScoped('ws:players', function (d) {
      setHTML('#onlineCount', esc(d && typeof d.online === 'number' ? d.online : 0));
    });
  }

  /* ============================================================ 接口调试台（高级） */
  var currentEp = null;
  function renderEpList() {
    setHTML('#epCount', SI.ENDPOINTS.length + ' 个');
    setHTML('#epList', SI.ENDPOINTS.map(function (ep, i) {
      return '<div class="ep-item ' + (currentEp === ep ? 'active' : '') + '" data-ep="' + i + '">' +
        '<span class="ep-method">' + ep.method + '</span><span class="p">' + esc(ep.path) + '</span></div>';
    }).join(''));
  }
  function selectEp(i) {
    currentEp = SI.ENDPOINTS[i];
    renderEpList();
    setHTML('#epTitle', esc(currentEp.desc));
    setHTML('#epMethod', esc(currentEp.method));
    setHTML('#epDesc', esc(currentEp.path) + (currentEp.auth ? ' · 需要连接' : ' · 无需连接'));
    var ps = currentEp.params || [];
    setHTML('#epParams', ps.length
      ? '<label class="small muted" style="font-weight:700">地址参数</label>' + ps.map(function (p) {
          return '<div class="field"><label>' + esc(p.k) + '</label><input class="input mono" data-param="' +
            esc(p.k) + '" value="' + esc(p.v) + '"></div>';
        }).join('')
      : '<p class="small dim">这个接口不用填参数</p>');
    $('#epBody').value = currentEp.body ? JSON.stringify(currentEp.body, null, 2) : '';
    setHTML('#apiMeta', '—');
    setHTML('#apiResult', '等待请求…');
  }
  function renderLog() {
    var rows = SI.log.slice(0, 12);
    setHTML('#logList', rows.length ? rows.map(function (l) {
      return '<div class="row" style="padding:8px 2px;border-bottom:1px solid var(--line-soft);font-size:11.5px">' +
        badge(String(l.status), l.status < 400 ? 'ok' : 'danger') +
        '<span class="mono grow" style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap">' +
        esc(l.method) + ' ' + esc(l.url) + '</span>' +
        '<span class="dim mono">' + esc(String(l.ms)) + 'ms</span></div>';
    }).join('') : empty('还没有请求', '', '◷'));
  }
  function curlCommand() {
    if (!currentEp) return '';
    var base = SI.apiBase();
    var usp = new URLSearchParams();
    $$('#epParams [data-param]').forEach(function (i) { if (i.value !== '') usp.set(i.dataset.param, i.value); });
    var qs = usp.toString();
    var cmd = 'curl -X ' + currentEp.method + ' "' + base + currentEp.path + (qs ? '?' + qs : '') + '"';
    if (currentEp.auth && SI.state.token) cmd += ' \\\n  -H "Authorization: Bearer ' + SI.state.token + '"';
    var raw = $('#epBody').value.trim();
    if (raw) { try { cmd += ' \\\n  -H "Content-Type: application/json" -d \'' + JSON.stringify(JSON.parse(raw)) + '\''; } catch (e) {} }
    return cmd;
  }
  async function initApi() {
    renderEpList(); renderLog();
    selectEp(0);
    $('#epList').addEventListener('click', function (e) {
      var it = e.target.closest('[data-ep]'); if (it) selectEp(Number(it.dataset.ep));
    });
    $('#btnSendApi').addEventListener('click', async function () {
      if (!currentEp) return;
      var btn = this, params = {}, body;
      $$('#epParams [data-param]').forEach(function (i) { if (i.value !== '') params[i.dataset.param] = i.value; });
      var raw = $('#epBody').value.trim();
      if (raw) { try { body = JSON.parse(raw); } catch (e) { SI.toast('请求内容不是合法的 JSON', 'error'); return; } }
      busy(btn, true, '请求中…');
      try {
        var r = await SI.api(currentEp.path, { method: currentEp.method, params: params, body: body, auth: currentEp.auth });
        setHTML('#apiMeta', 'HTTP ' + r.status + ' · ' + r.ms + 'ms' + (r.notModified ? ' · 内容没变化' : ''));
        setHTML('#apiResult', esc(JSON.stringify(r.data, null, 2)));
      } catch (e) {
        setHTML('#apiMeta', 'HTTP ' + (e.status || 0) + ' · ' + friendly(e));
        setHTML('#apiResult', esc(JSON.stringify(e.data || { error: e.message }, null, 2)));
      }
      busy(btn, false); renderLog();
    });
    $('#btnCurl').addEventListener('click', function () { SI.copy(curlCommand()); });
    $('#btnCopyResp').addEventListener('click', function () { SI.copy($('#apiResult').textContent); });
    $('#btnClearLog').addEventListener('click', function () { SI.log.length = 0; renderLog(); });
    SI.onScoped('request', renderLog);
  }

  /* ============================================================ 分发 */
  var PAGES = {
    request: initRequest, chat: initChat,
    settings: initSettings, api: initApi
  };
  /** 初始化某个页面。切页时由 shell 的站内路由调用，首次加载由 boot 调用。 */
  function initPage(page) {
    var fn = PAGES[page];
    if (!fn) return Promise.resolve();
    return Promise.resolve(SI.authReady || null).then(fn);
  }
  SI.initPage = initPage;

  function boot() {
    initPage(document.body.dataset.page).catch(function (e) {
      if (!e || e.status === 0) return;
      SI.toast(friendly(e), 'error');
    });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
