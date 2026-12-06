/* 官方主题选择页：只读 /api/themes，选择后同源跳转到 /theme/<id>/。 */
(function () {
  'use strict';

  var KEY = 'si_theme_id';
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

  function render(data) {
    var list = (data && data.themes) || [];
    var selected = localStorage.getItem(KEY) || data.default || 'default';
    if (!list.length) {
      $('list').innerHTML = '<p class="dim">配置里还没有主题。</p>';
      return;
    }
    $('list').innerHTML = list.map(function (t) {
      var ready = !!t.ready;
      return '<div class="card' + (ready ? '' : ' disabled') + '">' +
        '<div class="grow"><h2>' + esc(t.name || t.id) + '</h2>' +
        '<div class="dim mono">' + esc(t.id) + (t.version ? ' · v' + esc(t.version) : '') + '</div>' +
        '<div class="small">' + esc(t.status || '') + '</div></div>' +
        '<button class="primary" data-id="' + esc(t.id) + '"' + (ready ? '' : ' disabled') + '>' +
        (t.id === selected ? '继续打开' : '使用') + '</button></div>';
    }).join('');
    Array.prototype.forEach.call($('list').querySelectorAll('button[data-id]'), function (btn) {
      btn.addEventListener('click', function () { open(btn.getAttribute('data-id')); });
    });
  }

  async function refresh() {
    try {
      var res = await fetch('/api/themes', { cache: 'no-store', credentials: 'omit' });
      var data = await res.json();
      render(data);
      $('msg').textContent = '';
    } catch (e) {
      $('msg').textContent = '读取主题列表失败：' + e.message;
    }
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

  refresh();
  setInterval(refresh, 5000);
})();
