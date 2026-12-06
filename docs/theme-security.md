# 网页主题包安全设计（研究稿）

> **现状更新**：用户认为沙箱/能力桥限制过多，已改为「官方主题」模式。本文保留作为威胁模型研究记录。
> 当前实现：主题只来自 `config/si/themes.json` 清单，由服务端下载、校验 SHA-256 后同源部署到
> `/theme/<id>/`，主题以完整同源网页运行，不再使用沙箱 iframe / 能力桥。信任边界变成
> 「管理员配置的官方主题」，配置文件内容由服务器管理员控制。

## 1. 结论先行

**推荐方案：宿主壳 + 沙箱 iframe + 能力桥（Capability Bridge）。**

- 主题包是完整的前端页面，但永远运行在 `sandbox="allow-scripts"` 的 iframe 里。
- iframe 没有同源权限：读不到宿主 DOM、localStorage、Cookie，也拿不到登录 token。
- 主题需要的数据和操作，全部通过 `postMessage` 向宿主申请；宿主按「权限清单 + 用户确认 + 频率限制」执行。
- 主题代码里禁止直接联网（CSP `connect-src 'none'`），图片只允许宿主同源代理和 `data:`，从根上堵住「把数据塞进 URL 外传」。
- 宿主壳和 `/recover` 恢复页由模组内置/服务端提供，**不属于任何主题包**，主题包无法替换。

这套模型能做到「主题能加 UI 和新交互」，但**不能做到「主题能任意写后端逻辑」**——后者等于把账号交给陌生人，不建议。

## 2. 威胁模型

假设主题包是恶意的，它可能尝试：

| 攻击 | 后果 | 主要防线 |
| --- | --- | --- |
| 读取 `localStorage` / Cookie / token | 盗号、冒充用户 | iframe 无同源权限，token 永不进 iframe |
| 直接调 `/api/message` 批量发消息 | 刷屏、骚扰、冒充 | iframe 禁止联网；发消息必须宿主确认 |
| 直接调 `/api/request` 刷点歌 | 塞满队列、浪费带宽 | 能力桥 + 宿主确认 + 服务端冷却 |
| 读取聊天记录/玩家列表后外传 | 隐私泄露 | 读权限需声明；CSP 禁止外联；图片域名白名单 |
| 往宿主 DOM 注入 HTML/脚本 | XSS、持久化控制 | 主题只在自己的 iframe 里渲染；宿主只接收结构化数据 |
| 伪造宿主弹窗钓鱼 | 骗取密码/token | 确认框由宿主绘制，主题无法仿造宿主 chrome |
| 死循环/超大 DOM | 页面卡死 | 心跳超时 + 恢复页；无法完全抢占 JS，属于残余风险 |
| 供应链投毒（下载地址被换包） | 任意代码执行 | URL + SHA-256 固定；换包必须重新确认 |
| 主题包内 zip 路径穿越 | 覆盖浏览器缓存文件 | 浏览器端解压前校验路径，只写 IndexedDB 虚拟文件表 |

**不在防御范围**：浏览器 0day、用户主动把权限交给恶意主题、主题宿主站（GitHub/jsDelivr）被攻破且哈希也被同步替换。

## 3. 架构

```
┌────────────────────────────── 宿主壳（模组内置，不可被主题替换） ──────────────────────────────┐
│  顶栏：服务器名 / 在线人数 / 主题管理 / 「安全模式」按钮                                      │
│  ┌──────────────────────── 沙箱 iframe（opaque origin） ────────────────────────┐             │
│  │  主题 HTML/CSS/JS（由宿主把包内资源内联成 srcdoc）                            │             │
│  │  - 无 Cookie / localStorage / 父页面 DOM                                      │             │
│  │  - CSP: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline' │        │
│  │         img-src <服务器源> data:; connect-src 'none'; worker-src 'none'         │        │
│  └──────────────────────────────────┬───────────────────────────────────────────┘             │
│                                     │ postMessage（结构化消息 + nonce）                        │
│                     ┌───────────────▼────────────────┐                                         │
│                     │ 能力桥：校验来源/消息 schema/权限 │                                         │
│                     │ 读数据、弹宿主确认、限流、审计     │                                         │
│                     └───────────────┬────────────────┘                                         │
│                                     │ 宿主自己带 token 调 /api/*                              │
└─────────────────────────────────────┼──────────────────────────────────────────────────────────┘
                                      │ HTTPS
                                  Si 服务端 /api/*
```

### 3.1 主题包格式

```
theme.zip
├── theme.json          # id / name / version / entry / permissions
├── index.html
└── assets/...
```

`theme.json` 示例：

```json
{
  "id": "default",
  "name": "默认主题",
  "version": "2.1.3",
  "entry": "index.html",
  "permissions": ["read:server", "read:songs", "read:players"],
  "minHost": 1
}
```

权限只声明「想读什么 / 想做什么」，安装时由宿主列出中文说明，用户确认后才生效。未声明的能力一律拒绝。

### 3.2 浏览器端下载与缓存

1. 主题 URL、SHA-256、名称、权限存在用户设置里（`/api/settings` 的 `theme` 字段，随账号同步）。
2. 当前浏览器用 `fetch(url)` 直接下载 zip（要求 HTTPS + CORS；GitHub Raw / jsDelivr 都支持）。
3. 用 `crypto.subtle.digest('SHA-256')` 校验；不一致直接拒绝，并提示「主题包已变化，是否重新信任」。
4. 用浏览器端 ZIP 解析（`DecompressionStream('deflate-raw')` 或精简解析器）读出文件表，限制：
   - 总解压体积 ≤ 8MB、文件数 ≤ 200；
   - 拒绝绝对路径、`..`、符号链接；
   - 只接受 `html/css/js/json/svg/png/jpg/webp/woff2`。
5. 文件存 IndexedDB（按 `theme.id + sha256` 分桶），不写磁盘、不经过服务器。
6. 换浏览器/清缓存后：设置里仍有 URL，但本地无包 → 显示「重新下载主题」按钮，不自动执行。

### 3.3 沙箱与资源内联

- iframe 属性：`sandbox="allow-scripts"`，**不加** `allow-same-origin`、`allow-top-navigation`、`allow-popups`、`allow-forms`、`allow-modals`、`allow-downloads`。
- 宿主读取主题 HTML 后，把相对路径的 CSS/JS/图片改写为内联内容或 `data:` URL，再写入 `srcdoc`。这样主题不需要 blob 子资源，也不会因为 opaque origin 加载失败。
- 主题 HTML 里的外部 `<script src>`、`<link href>`、`@import`、`url(http...)` 一律拒绝或剥离；只允许宿主注入的内联资源。
- CSP 由宿主写入 `srcdoc` 的 `<meta http-equiv="Content-Security-Policy">`：
  ```
  default-src 'none';
  script-src 'unsafe-inline';
  style-src 'unsafe-inline';
  img-src <服务器源> data:;
  font-src data:;
  connect-src 'none';
  worker-src 'none';
  form-action 'none';
  base-uri 'none';
  ```
  说明：`script-src 'unsafe-inline'` 是主题 JS 能跑的前提；安全性来自「opaque origin + 无网络 + 无父页面访问」，不是靠禁止 inline。

### 3.4 能力桥

宿主只暴露有限能力，消息格式固定，例如：

```js
// 主题 → 宿主
{ id: 17, type: 'read', resource: 'players' }
{ id: 18, type: 'action', action: 'compose-chat', payload: { target: '__all__', text: '...' } }

// 宿主 → 主题
{ id: 17, ok: true, data: [...] }
{ id: 18, ok: false, error: '用户取消' }
```

校验点：

- `event.source === iframe.contentWindow`，且 `event.origin` 为 `null`（opaque）；
- 每个 iframe 实例一个随机 `nonce`，消息必须带对；
- `type/resource/action` 必须在白名单；
- payload 做 schema 校验、长度上限、类型校验；
- 同一 `id` 只处理一次，防止重放；
- 主题切换/重载时销毁旧 nonce，旧 iframe 的消息全部丢弃。

### 3.5 权限清单（建议默认值）

| 能力 | 说明 | 默认 |
| --- | --- | --- |
| `read:server` | 服务器名、在线人数、启动时间 | 允许 |
| `read:songs` | 搜索/歌单/喜欢的歌曲列表 | 安装时确认 |
| `read:players` | 在线玩家名单 | 安装时确认 |
| `read:chat` | 聊天/事件流 | 安装时确认（隐私敏感） |
| `read:playing` | 正在播放 | 安装时确认 |
| `ui:compose-chat` | 打开宿主聊天输入框并预填，用户自己点发送 | 允许（不直接发送） |
| `action:request-song` | 点歌 | 每次宿主确认 + 服务端冷却 |
| `action:send-chat` | 直接发消息 | **默认禁止**；如开启，每次宿主确认 + 限流 |
| `action:settings` | 改主题/设置 | 仅宿主 UI，不开放给主题 |

**关于「批量发信息」的结论：主题默认只能 `compose-chat`（预填），不能直接发送。** 这样恶意主题最多把输入框填满，用户能看到内容并决定是否发送。若将来确实要开放 `send-chat`，必须满足：宿主确认框显示完整收件人和正文、每次确认、每 10 秒最多 1 条、每小时最多 20 条，并写入审计日志。

### 3.6 恢复默认主题（不可被主题替换）

- 宿主壳右上角固定「安全模式」按钮，z-index 高于 iframe，主题无法覆盖。
- 服务端提供 `GET /recover`，返回一个极小的内置 HTML（不依赖主题文件），功能：
  1. 清除当前浏览器的主题缓存和 `theme` 设置；
  2. 调 `/api/settings` 把账号里的 `theme` 清空；
  3. 跳回 `/`，宿主壳显示「选择主题 / 恢复默认主题」。
- 宿主启动时如果 iframe 10 秒内没有心跳，或主题加载失败，自动显示恢复面板，不白屏。
- 默认主题本身也是一个主题包；即使默认主题下载失败，`/recover` 仍可用（它不依赖任何主题）。

## 4. 备选方案对比

| 方案 | 能加新功能 | 安全性 | 工作量 | 结论 |
| --- | --- | --- | --- | --- |
| A. 仅 CSS/模板变量 | 很弱 | 高 | 小 | 适合只换配色，不满足「加功能」 |
| B. 沙箱 iframe + 能力桥 | 强（受能力约束） | 高 | 大 | **推荐** |
| C. 同源完整 JS 替换 | 最强 | 低（可偷 token、刷接口） | 中 | 不建议 |
| D. 独立域名托管主题 | 强 | 中（需 CORS/跨域 token 方案） | 大 | 部署复杂，仍要能力桥 |

## 5. 残余风险

1. **社会工程**：宿主确认框能防「偷偷发」，防不了用户被骗后自己点确认；文案必须写清收件人/正文。
2. **浏览器 0day / 沙箱逃逸**：任何 Web 方案都无法完全避免。
3. **CPU/内存耗尽**：iframe 死循环可能拖慢标签页；心跳只能事后恢复，不能抢占 JS。
4. **图片像素追踪**：即使禁止外联，主题仍可通过加载服务器图片暴露「某人打开了主题」；可通过图片代理缓存和日志最小化降低。
5. **主题源站被攻破**：SHA-256 固定后，换包会被发现；但用户可能习惯性点「仍然信任」。建议换哈希时用醒目警告。
6. **设置被篡改**：用户自己的 `/api/settings` 可改，恶意主题 URL 只影响该用户；服务端不执行主题代码，风险可控。

## 6. 实施拆分（确认后）

1. 宿主壳 + `/recover`（内置，不依赖主题）
2. 主题包下载、SHA-256、IndexedDB 缓存、ZIP 解析
3. iframe 内联 + CSP + 心跳
4. 能力桥 + 权限清单 + 宿主确认框 + 限流
5. 主题管理 UI（安装/切换/更新/删除/恢复默认）
6. `theme` 写入 `/api/settings`，跨浏览器同步 URL
7. 默认主题包适配（现有 `web/` 改成主题格式）
8. 安全测试：恶意主题样例（偷 token、批量发消息、外联、路径穿越、死循环）

## 7. 需要确认的决策

1. 是否接受「沙箱 iframe + 能力桥」作为主题运行模型？
2. 主题默认是否**完全禁止直接发消息**，只允许预填聊天框？
3. 主题来源是否允许任意 HTTPS 地址（配合 SHA-256 固定 + 安装警告），还是只允许白名单域名？
4. 是否接受宿主壳/恢复页由模组内置（这是唯一能保证「主题包无法替换恢复入口」的方式）？
