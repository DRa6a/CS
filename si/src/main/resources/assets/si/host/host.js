/* 官方主题选择页：只读 /api/themes。
   /        → 直接用上次选的主题（没选过就用配置里的默认主题），不再每次让人挑
   /themes  → 主题清单，想换主题时来这里
   /recover → 清掉选择，回到清单重新挑 */
(function () {
  'use strict';

  var KEY = 'si_theme_id';
  /* 只有根路径自动进入；/themes、/recover 都停在清单页 */
  var AUTO = location.pathname === '/' || location.pathname === '';
  var $ = function (id) { return document.getElementById(id); };
  var esc = function (s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  };

  function open(id) {
    localStorage.setItem(KEY, id);
    location.href = '/theme/' + encodeURIComponent(id) + '/';
  }

  function readyTheme(list, id) {
    if (!id) return null;
    for (var i = 0; i < list.length; i++) {
      if (list[i].id === id && list[i].ready) return list[i];
    }
    return null;
  }

  /** 进站时用哪个主题：上次选的 → 配置里的默认 → 清单里第一个可用的 */
  function pickTheme(data) {
    var list = (data && data.themes) || [];
    var hit = readyTheme(list, localStorage.getItem(KEY));
    if (hit) return hit.id;
    hit = readyTheme(list, (data && data.default) || '');
    if (hit) return hit.id;
    for (var i = 0; i < list.length; i++) {
      if (list[i].ready) return list[i].id;
    }
    return null;
  }

  function render(data) {
    var list = (data && data.themes) || [];
    var selected = localStorage.getItem(KEY) || data.default || 'default';
    if (!list.length) {
      $('list').innerHTML = '<p class="dim">配置里还没有主题。</p>';
      return;
    }
    $('list').innerHTML = list.map(function (t) {
      var ok = !!t.ready;
      return '<div class="card' + (ok ? '' : ' disabled') + '">' +
        '<div class="grow"><h2>' + esc(t.name || t.id) + '</h2>' +
        '<div class="dim mono">' + esc(t.id) + (t.version ? ' · v' + esc(t.version) : '') + '</div>' +
        '<div class="small">' + esc(t.status || '') + '</div></div>' +
        '<button class="primary" data-id="' + esc(t.id) + '"' + (ok ? '' : ' disabled') + '>' +
        (t.id === selected ? '继续打开' : '使用') + '</button></div>';
    }).join('');
    Array.prototype.forEach.call($('list').querySelectorAll('button[data-id]'), function (btn) {
      btn.addEventListener('click', function () { open(btn.getAttribute('data-id')); });
    });
  }

  async function loadThemes() {
    var res = await fetch('/api/themes', { cache: 'no-store', credentials: 'omit' });
    return res.json();
  }

  async function refresh() {
    try {
      render(await loadThemes());
      $('msg').textContent = '';
    } catch (e) {
      $('msg').textContent = '读取主题列表失败：' + e.message;
    }
  }

  async function boot() {
    var data;
    try {
      data = await loadThemes();
    } catch (e) {
      $('msg').textContent = '读取主题列表失败：' + e.message;
      return;
    }
    if (AUTO) {
      var id = pickTheme(data);
      if (id) {
        localStorage.setItem(KEY, id);
        /* replace：别在后退栈里留一层「跳转中」 */
        location.replace('/theme/' + encodeURIComponent(id) + '/');
        return;
      }
      $('msg').textContent = '还没有可用的主题，检查 config/si/themes.json。';
    }
    render(data);
    setInterval(refresh, 5000);
  }

  $('recover').addEventListener('click', function () {
    localStorage.removeItem(KEY);
    if (location.pathname === '/recover') refresh();
    else location.href = '/recover';
  });

  /* /recover 是主题无法替换的内置页面：清掉选择后回到这里，用户可重新挑主题 */
  if (location.pathname === '/recover') {
    localStorage.removeItem(KEY);
    $('msg').textContent = '已恢复默认选择，请重新打开一个主题。';
  }

  boot();
})();
