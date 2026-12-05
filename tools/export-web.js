/**
 * 把内嵌网页导出到外部静态托管目录（GitHub Pages 仓库等）。
 *
 * 用法：
 *   node tools/export-web.js <目标目录> [服务器地址]
 *
 * 例：
 *   node tools/export-web.js ../si-pages https://zjt.rainplay.cn:14312
 *
 * 做三件事：
 *   1. 把仓库根目录 web/ 下的网页源码整份拷过去（不删除目标目录里已有的其它
 *      文件，比如 DESIGN.md、README、CNAME）；
 *   2. 按第二个参数重写 assets/js/config.js —— 这是唯一按环境变化的文件；
 *   3. 打印清单与提示。
 *
 * 网页源码不再打进模组 jar：服务端从 pageDownloadUrl 下载 zip 并部署到
 * config/si/web-pages/。web/ 这份源码可用 tools/pack-web.py 打成 zip 后自行托管。
 * 为什么只改 config.js：部署页和 Pages 版共用同一份 JS，靠 config.js 注入服务器
 * 地址，代码就不会分叉；以后改前端只需要重新导出一次。
 */
'use strict';

const fs = require('fs');
const path = require('path');

const SRC = path.resolve(__dirname, '..', 'web');

function fail(message) {
  console.error('[export-web] ' + message);
  process.exit(1);
}

const target = process.argv[2];
if (!target) fail('缺少目标目录。用法：node tools/export-web.js <目标目录> [服务器地址]');

const targetDir = path.resolve(process.cwd(), target);
if (targetDir === SRC) fail('目标目录不能是源目录本身');
if (!fs.existsSync(SRC)) fail('找不到源目录：' + SRC);
if (!fs.existsSync(targetDir)) fail('目标目录不存在：' + targetDir + '（先 clone/建好 Pages 仓库）');

/** 递归拷贝，覆盖同名文件 */
function copyDir(from, to) {
  fs.mkdirSync(to, { recursive: true });
  for (const entry of fs.readdirSync(from, { withFileTypes: true })) {
    const s = path.join(from, entry.name);
    const d = path.join(to, entry.name);
    if (entry.isDirectory()) copyDir(s, d);
    else fs.copyFileSync(s, d);
  }
}

copyDir(SRC, targetDir);

const apiBase = (process.argv[3] || '').trim().replace(/\/+$/, '');
if (apiBase && !/^https?:\/\//i.test(apiBase)) fail('服务器地址要带 http:// 或 https://：' + apiBase);

const configPath = path.join(targetDir, 'assets', 'js', 'config.js');
if (apiBase) {
  const https = /^https:/i.test(apiBase);
  fs.writeFileSync(configPath, [
    '/* 由 tools/export-web.js 生成：外部托管时指向自有服务器。',
    '   注意：GitHub Pages 是 https，这里必须是 https 地址，http 会被浏览器按混合内容拦截。 */',
    'window.SI_API_BASE = ' + JSON.stringify(apiBase) + ';',
    ''
  ].join('\n'), 'utf8');
  console.log('[export-web] config.js → ' + apiBase + (https ? '' : '  ⚠ 非 https，Pages 上会被拦截'));
} else {
  console.log('[export-web] 未指定服务器地址，config.js 保持留空（按页面推导）');
}

const html = fs.readdirSync(targetDir).filter((f) => f.endsWith('.html'));
console.log('[export-web] 目标目录：' + targetDir);
console.log('[export-web] 页面：' + html.join(', '));
console.log('[export-web] 完成。检查 config.js 后提交即可。');
