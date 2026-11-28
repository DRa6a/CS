# 点歌台 · 完整设计与功能文档

> 面向 Si / Cu 模组网页端的玩家向设计。静态站点，零依赖，位于项目根目录 `si-console/`。
> 接口逐条对照 `si/src/main/java/a6a/dr/si/web/WebServer.java`，字段与状态码以该实现为准。
> 文档版本：v3.7 · 2026-11-15

> **v3.7 变更**：
> 1. **站内切页不刷新**：新增前端路由（`SI.go`）。点导航只替换 `<main>` 再重新初始化，文档不重新加载——**本机播放的音乐不会因为换页断掉**，登录态、轮询、侧栏位置都留着；`history.pushState` + `popstate` 支持前进后退；`file://` 或取不到 HTML 时自动退回普通跳转。
> 2. **点歌人不在游戏里就一定在网页播**：`POST /api/request` 成功响应新增 `requesterOnline`。为 `false` 时即使服务端投递成功，前端也在这台设备上再放一遍，Toast 写成「已送到 N 位玩家的游戏里，这台设备也放一遍」。
> 3. **网页播放可以叉掉**：侧栏播放卡右上角新增 `✕`，`SI.webClear()` 停声、清空状态，等同「这首播完了」，不是暂停。
> 4. **聊天上滑加载更多**：`GET /api/chat?limit=&before=` 用消息 id 当游标，响应带 `hasMore`；时间线滚到顶部自动往前翻一页，并把滚动位置补回原处，画面不跳。
> 5. **设置页的「在不在服里」修正**：以前只显示「已连上」（那是网页连上 API），看着像在服里。现在按 `/api/me` 的 `user.online` 显示「在服里 / 不在服里」，并补一行说明 Cu 与点歌的关系，每 15 秒刷新。
> 6. **空状态在网格里居中**：`.grid > .empty` 加 `grid-column: 1 / -1`，「没找到歌单」不再挤在第一个格子里。
> 7. 页面级事件订阅改为 `SI.onScoped`，切页时统一摘掉，来回切不会累积失效回调。

> **v3.6 变更（「点歌了没反应」）**：
> 1. **服务端受理前先判断「有没有人能听」**：新增 `OnlineRegistry.countWithCu()`，全服点歌时若没有任何在线且装了 Cu 的玩家，直接回 `409 no_audience`，不再「先回 200、再在 `entries` 里悄悄变成 FAILED」。
> 2. **失败响应带 `code`**：`requester_offline` / `target_offline` / `target_no_cu` / `no_audience` / `broadcast_off`，前端只认 code，不猜中文文案。
> 3. **成功响应带 `listeners`**：Toast 改成「已点《x》· 已送到 N 位玩家的游戏里」，不再一律报喜。
> 4. **「放给谁听」不再给出无效选项**：点歌人不在服里时「只放给我自己听」禁用并注明原因；没装 Cu 的玩家禁用；没人能收歌时「让全服一起听」禁用。记住的目标失效时自动落到「全服」，不替用户挑某个具体玩家。
> 5. **面板下方常驻说明 `#requestHint`**：每 20 秒随 `/api/players` 重算，直接写清「现在点了声音会去哪」。
> 6. **本机试听要说清原因**：按 code 区分「你不在服务器里 / 现在没人能收歌 / 对方不在服里 / 对方没装 Cu」，播放失败时把 `st.error` 一并说出来，并自动展开侧栏。
> 7. `/api/players` 增加 `online` 与 `canHear` 两个字段。

> **v3.5 变更**：
> 1. **聊天与服务器动态彻底合并**——`chat.html` 不再左右分栏，改为**一条按时间归并的时间线**（含「今天 / 昨天 / 日期」分隔）。事件流只订阅 `join/quit/death/command`，`chat`/`web` 两类由 `/api/chat` 提供，避免同一句话出现两次。
> 2. **我喜欢的音乐改为真正的分页**：每页 10 首、桌面双列排布（高度约 320px，不再拉成一长条），带「第 X–Y 首」与上一页 / 下一页。
> 3. **样式设置持久化 + 消除加载闪烁**：主题在 `<head>` 内联脚本里于样式表之前落到 `<html data-theme>`，深色用户刷新不再闪一帧浅色；同时同步 `color-scheme` 与 `meta[theme-color]`，并支持多标签页同步。
> 4. **修复 `.wrap` 类名冲突**：页面容器 `.wrap` 与「可换行行」修饰类 `.row.wrap` 重名，导致每个 `.row.wrap` 都吃到了 `padding: 34px 28px 120px`（调试台按钮行被撑到 197px 高）。页面容器改为 `main.wrap`。
> 5. **播放器与侧栏不再重画**：播放中每 500ms 的进度事件只更新进度条与时间文本，不再重建整张卡片（封面不重载、音量条不被拽回）；队列内容未变时不重建 DOM。
> 6. **自动刷新开关真正生效**：`SI.poll` 读取 `state.autoRefresh`，关掉后只停请求、保留定时器；设置页新增开关。
> 7. 侧栏展开状态只在桌面恢复（手机上不再一进来就挡住内容），且恢复时不播放滑入动画。
> 8. 手机端聊天页把输入框留在首屏（时间线内部滚动），不再需要往下滚才能打字。
>
> **v3.4 变更**：彻底移除试听 / mock 演示层，进入网页必须先登录（服务器地址 + 游戏名 + 网页密码），登录失效或连不上时只提示重新登录，不再降级到演示数据；「我喜欢的音乐」改为服务端分页；聊天页改为「聊天 + 服务器动态」同屏双栏，不再用 tab 切换；侧栏只保留正在播放 + 播放列表；修正 ETag 304 导致轮询清空界面、聊天消息倒序、无版权歌曲在冷却结束后被重新启用等 bug。
> **v3.3 变更**：新增「登录门」——真实模式下没有 token 时全屏登录（服务器地址 / 游戏名 / 网页密码），登录态持久化；默认地址按当前访问主机自动指向 `:8765`。模组内置网页增加 `serveBuiltinPage` 开关，关闭后只保留 `/api/*`，页面交给本目录。
> **v3.2 变更**：新增「网页端音源开关」（见 6.1.1）——点歌主页与设置页均可选音源（跟随服务器 / 网易云 / 适配服务 / 自动），只透传 `source` 字段、不改服务端配置。
> **v3.1 变更**：移除「我的点歌」页面与导航项，点歌记录能力并入隐藏侧栏的「最近点歌」。
> **功能基准更正**：模组原先的网页是 `si/src/main/resources/assets/si/web/index.html`（15 个接口：登录/退出、播放对象、搜索、直链点歌、发消息、游戏内对话、最近点歌、账号设置与网易云三种绑定），**不是** `docs/index.html`（那是接口示例页）。已撤回误按示例页添加的 Token 工具、测试连接、事件多选、播放对象刷新；保留内置页确有的直链点歌与退出登录，并补齐清空搜索、网易云未绑定提示、消息字数计数。下文第 2/5/10/11 节中涉及「我的点歌」的描述以当前代码为准。

---

## 1. 产品定位

**给谁用**：游戏里的普通玩家。他们只想「找首歌 → 点出去 → 知道什么时候轮到我」，不关心 Token、ETag、接口路径或服务器地址。

**不是给谁用**：服主和开发者的调试诉求仍然存在，但全部收敛到「设置 → 给服主 / 开发者」，不占主导航。

**三条设计原则**

| 原则 | 具体做法 |
|---|---|
| 进来零门槛（登录后） | 打开网页先登录；登录一次后 token 持久化，下次直接进入 |
| 报错说人话 | 不显示 HTTP 码，只说发生了什么、下一步怎么办 |
| 主次分明 | 点歌是主角；播放状态、连接、账号都收进侧栏或设置页 |

**设计演进**

| 版本 | 形态 | 问题 |
|---|---|---|
| v1 | 9 页深色薄荷绿控制台，按 API 清单拆页 | 首屏要填服务地址 / 账号 / Token，满屏技术黑话，把玩家当运维 |
| v2 | 5 个玩家页 + 隐藏高级页，粉色樱花玻璃 | 用户视角正确，但「正在听」和队列占据首页主位 |
| v3 | 点歌页为唯一主页面；正在听 + 播放列表收进右缘小箭头侧栏；聊天合并动态 | 当前版本 |
| v3.4 | 强制登录；移除演示层；收藏分页；聊天与动态同屏双栏；侧栏精简 | 信息仍然被切成两块 |
| v3.5 | 聊天与动静合并成一条时间线；收藏真分页（双列 10 首）；主题首屏不闪；修 `.wrap` 类名冲突 | 已归档 |
| v3.6 | 点歌受理前判断有没有听众；失败带 `code`、成功带 `listeners`；下拉框不给无效选项 | 已归档 |
| v3.7 | 站内切页不刷新；点歌人不在服里一定网页也播；播放可叉掉；聊天上滑翻历史；设置页在服状态修正 | 当前版本 |

---

## 2. 信息架构

### 2.1 页面清单

| 页面 | 文件 | `data-page` | 主导问题 |
|---|---|---|---|
| 点歌（首页） | `index.html` | `request` | 我要点哪首歌 |
| 聊天 | `chat.html` | `chat` | 服务器里在说什么 / 发生了什么 |
| 设置 | `settings.html` | `settings` | 连接、账号、外观 |
| 接口调试台（高级） | `api.html` | `api` | 排查接口问题（只从设置进入） |

**已合并 / 删除**：`discover.html`（找歌）并入点歌页；`events.html`（服务器动态）并入聊天页；`login.html`、`music.html`、`playlists.html`、`requests.html`、`account.html` 在 v2 已废弃。

### 2.2 导航（v3.7：站内切页不刷新）

- 桌面：顶部 3 个 tab —— 点歌 / 聊天 / 设置。
- 移动端：底部固定 3 项 tab bar；顶部只留品牌与连接状态。
- 顶栏右侧：连接状态胶囊（点击进设置）、主题切换、当前玩家头像。
- **切页不重新加载文档**：`shell.js` 拦截站内链接，`fetch` 目标 HTML → 取 `<main>` 内容替换 → 更新 `body[data-page]`、`title`、导航高亮 → 调 `SI.initPage(page)` → `history.pushState`。
  - 外壳（顶栏 / 底栏 / 侧栏 / 播放器）原地不动，**本机播放的音乐不会因为换页断掉**。
  - 切页前 `SI.clearScoped()` 摘掉上一页的事件订阅，`SI.pollKeys()` 里除 `side` / `header` 外的轮询全部停掉。
  - 记住每页的滚动位置，前进后退时恢复；手机切页自动收起抽屉。
  - `file://` 打开或取不到 HTML 时 `catch` 里退回 `location.href`，行为和以前一致。

### 2.3 隐藏侧栏（v3 新增）

- 右缘中部一个 30×66px 的小箭头按钮，点击呼出 350px 玻璃抽屉；再次点击、点遮罩或点抽屉右上角 ✕ 收起。
- 展开状态写入 `localStorage.si_side_open_v1`，跨页面保持；**只在桌面（≥1001px）恢复**，且以「已展开」的形态插入、不播滑入动画，避免刷新时抽屉自己滑一次。
- 抽屉内容：
  1. **此刻在放**：专辑封面、歌名、歌手、来源徽章、进度条、播放 / 暂停 / 停止 / 音量；本机播放时右上角还有一个 **✕**，点它等于「这首播完了」——停声、清空、卡片消失，不是暂停（`SI.webClear()`）。
  2. **播放列表**：排队中的点歌记录，带序号、封面、点歌人。
- 数据来源 `/api/entries`，每 6 秒刷新；本机播放器状态通过 `web-player` 事件实时注入。
- 本机开始播放时**自动展开一次**侧栏，让用户看到「已经在这台设备上放了」。
- 移动端抽屉宽度 `min(360px, 92vw)`，小箭头移到底栏上方，展开时自动隐藏（靠遮罩关闭）。

### 2.4 页面归属矩阵

| 功能 | 点歌 | 聊天 | 设置 | 侧栏 | 调试台 |
|---|:---:|:---:|:---:|:---:|:---:|
| 搜歌 / 点歌 | ● | | | | |
| 我喜欢的音乐（分页） | ● | | | | |
| 打开歌单 / 批量点歌 | ● | | | | |
| 聊天 + 服务器动静（同一时间线） | | ● | | | |
| 正在播放 / 播放列表 / 网页播放 | | | | ● | |
| 连接 / 账号 / 网易云 / 外观 / 改密码 | | | ● | | |
| 21 端点请求构造 / curl / 日志 | | | | | ● |

---

## 3. 视觉系统：粉色樱花 + 玻璃

### 3.1 色彩令牌

| 用途 | 樱花日（默认） | 樱花夜 |
|---|---|---|
| 背景 | `#FBEFF5`（叠加粉/紫径向渐变） | `#1E1321` |
| 玻璃卡片 | `rgba(255,255,255,.46)` | `rgba(255,255,255,.065)` |
| 实心卡 | `rgba(255,255,255,.60)` | `rgba(61,38,62,.66)` |
| 描边 / 高光 | `rgba(255,255,255,.86)` | `rgba(255,255,255,.16)` |
| 文字 | `#4B2B3D` | `#FCEFF6` |
| 次要文字 | `#8A6278` | `#C9A8BE` |
| 主色（樱花粉） | `#EE6E9E` | `#FF8FB8` |
| 辅色（柔紫） | `#BE79DC` | `#CF9AEE` |
| 花瓣粉 | `#FFC2D9` | — |
| 成功 / 警告 / 危险 | `#2C9E82` / `#BB7E2E` / `#D94875` | `#63D9B4` / `#F3BE76` / `#FF8EAA` |

### 3.2 玻璃规范

```
background: var(--surface);
border: 1px solid var(--line);
backdrop-filter: blur(24px) saturate(165%);
box-shadow: 0 16px 40px rgba(184,108,152,.16), inset 0 1px 0 rgba(255,255,255,.88);
border-radius: 22px;
```

顶栏、底栏、弹窗、Toast、输入框、按钮、chip 共用同一套玻璃语言；主按钮叠加 `linear-gradient(135deg, var(--primary), var(--primary-2))`。

### 3.3 字体与层级

| 层级 | 规格 |
|---|---|
| 页面标题 | 30px / 800 / 字距 -.035em |
| 区块标题 | 17px / 700 |
| 卡片标题 | 14px / 700 |
| 正文 | 14px / 400 |
| 元信息 | 11–12px / 次要文字色 |
| 接口 / 时长 / 时间 | 等宽字体 `ui-monospace` |

### 3.4 专辑封面（v3 新增）

- `SI.cover(source, cls)` 统一生成封面，返回带 `<img>` 的容器，加载失败 `onerror` 移除图片、露出渐变底与首字，绝不出现空白方块。
- **真实封面**：`/api/search`、`/api/playlist`、`/api/liked` 的歌曲都带 `cover` 字段，直接作为 `img.src`。
- **封面缓存**：`/api/entries` 不带 `cover`。前端把见过的封面按 `歌名|歌手` 写入 `localStorage.si_cover_cache_v1`，渲染队列 / 记录 / 侧栏时回填。
- **离线兜底**：缓存也没有时，按歌名哈希生成 SVG data URI 抽象封面（6 组粉紫渐变 + 花瓣几何 + 首字），完全离线可用。
- 出现位置：搜索结果、推荐卡片、歌单卡片与详情、我喜欢的、我的点歌、侧栏正在听、侧栏播放列表。

### 3.5 动效与可访问性

- 12 片 CSS 花瓣缓慢飘落，`pointer-events: none`，尊重 `prefers-reduced-motion`。
- 播放进度条、波形、脉冲点使用轻动画；卡片 hover 上浮 3px。
- 主题通过 `data-theme` 切换，`applyTheme()` 同步更新 `meta[theme-color]`。

---

## 4. 核心交互流程

### 4.1 接入（必须登录）

```
打开页面
  ├─ URL 带 ?api=&token=&user=  → 写入 baseUrl/token/username
  ├─ 本机有 token               → GET /api/me 校验；401 清 token 并重新弹登录门
  └─ 没有 token                 → 全屏登录门（地址 / 游戏名 / 网页密码）
                                 └─ 登录成功 → 写入 token，刷新页面
```

- **登录门是覆盖层，不是独立页面**：`shell.js` 注入，所有页面共用，没有跳转守卫。登录成功后 token 存在 `si_console_state_v2`，下次打开免登录。
- **默认地址**：页面从 `192.168.x.x:8080` 打开就连 `http://192.168.x.x:8765`；从 `localhost` / `file://` 打开就连 `http://127.0.0.1:8765`。
- 设置页保留「切换服务器 / 账号」表单（地址 + 游戏名 + 网页密码），与登录门共用 `SI.login()`。
- **不再有试听模式**：未登录、登录过期或连不上服务器时，页面主体不会发任何业务请求，只显示登录门与原因提示；网络恢复后重新登录即可。

### 4.2 点歌主流程

```
搜索 / 收藏 / 歌单 / 推荐  →  选歌  →  选「放给谁听」  →  点击 +
  → POST /api/request  →  成功：Toast（含「送到了几个人」）+ 冷却 + 刷新侧栏队列
  → 失败：按 code 分支（见 4.3 / 第 9 节）
```

- 冷却：成功后前端禁用所有点歌按钮 8 秒；`429` 额外再锁 2 秒；无版权（NONE）的按钮始终禁用。
- 歌单详情弹窗支持「连点前 3 首」，串行发送并间隔等待冷却。
- 打开歌单：粘贴网易云歌单链接或歌单号，用 `/(\d{5,})/` 提取 id 后调 `/api/playlist`。
- 我喜欢的音乐：`GET /api/liked?limit=10&offset=...`，需绑定网易云账号；未绑定时给出引导而不是报错；上一页 / 下一页由服务端分页。

**「放给谁听」下拉框是诚实的**（v3.6）：选项的可用性由 `GET /api/players` 的
`online` / `canHear` / `players[].hasCu` / `players[].self` 决定。

| 情况 | 选项表现 |
| --- | --- |
| 点歌人不在服里 | `只放给我自己听（你不在服里）` 禁用 |
| 目标玩家没装 Cu | `放给 X（没装 Cu，收不到）` 禁用 |
| 没人能收歌（`canHear === 0`） | `让全服一起听（现在没人能收到）` 禁用 |
| 记住的目标已不可用 | 自动落到「让全服一起听」，不替用户挑某个具体玩家 |

点歌面板下方还有一条常驻说明 `#requestHint`，每 20 秒随 `/api/players` 重算一次：

- `现在服务器里没有人。点歌会在这台设备上播放，进服后才能一起听`
- `服务器里有 N 人在线，但都没有装 Cu 模组，收不到歌；你点的歌会在这台设备上播放`
- `你不在服务器里：点歌会送到游戏里（N 人能听到），同时在这台设备上播放`
- `你在服务器里，N 位玩家能听到`

**成功提示说清楚投递结果**：`POST /api/request` 回 `listeners`（这条能传到几个人）和
`requesterOnline`（点歌人自己在不在游戏里），前端据此合成一句话，不重复弹两次：

| `requesterOnline` | Toast |
| --- | --- |
| `true` | `已点《x》· 已送到 N 位玩家的游戏里` |
| `false` | `已点《x》· 已送到 N 位玩家的游戏里，这台设备也放一遍` |
| `false` 且本机放不了 | `已点《x》· 已送到 N 位玩家的游戏里（<原因>，本机放不了）` |

**为什么 `false` 也要放**：点歌人在游戏外时，服务端投递成功只说明「别人听到了」，
自己还是听不到。v3.7 起只要 `requesterOnline === false`，前端无条件在这台设备上再放一遍。

### 4.3 没人能收歌 → 本机播放或明确提示

**触发条件**：`POST /api/request` 失败且带 `code`，或错误信息命中离线类关键词。
服务端返回的 `code` 是唯一可靠的判断依据，前端不再靠猜中文文案。

| `code` | HTTP | 含义 |
| --- | --- | --- |
| `requester_offline` | 400 | 点歌人不在服务器里（选的是「只放给我自己听」） |
| `target_offline` | 400 | 指定玩家不在线 |
| `target_no_cu` | 400 | 指定玩家没装 Cu 模组 |
| `no_audience` | 409 | 全服点歌，但没有任何在线玩家能收歌 |
| `broadcast_off` | 403 | 服务器关了 `allowBroadcast`，却选了全服 |

**决策树**

```
点歌请求被拒（命中上表 code 或离线关键词）
  ├─ song.url 为 http(s) → HTMLAudioElement 播放直链
  │     Toast「你不在服务器里，已在这台设备上播放」/「现在没人能收歌，已在这台设备上播放」
  │     （按 code 给出具体原因，停留 4 秒）
  │     侧栏自动展开，显示「本机播放中」
  ├─ 播放失败 → 把真实原因也说出来（`<st.error>`）
  └─ 没有直链 → 提示「…（这首没有可用直链）」
```

**为什么改成这样**：以前「全服点歌但没人在线」会先回 200、前端弹「已点《x》」，
投递失败后在 `entries` 里悄悄变成 `FAILED / 没有可播放的客户端`。
用户看到的是「点成功了、游戏里没声音」，这就是「点歌没反应」的主要来源。
现在服务端在受理前就用 `OnlineRegistry.countWithCu()` 判断有没有听众，没人就直接 409。

**播放器**：只播放真实音频直链。没有直链、直链 403 或加载失败时明确显示「这首没有可播放的直链」/ 播放失败原因，不再用合成音源假装播放。

**播放器能力**：`SI.webPlay` / `webToggle` / `webStop` / `webSeek` / `webVolume` / `webPlayerState`，侧栏控件直接绑定。

### 4.4 聊天与服务器动态：一条时间线

聊天和「谁进服 / 谁死了 / 谁执行了命令」都是服务器信息的一部分，所以**不再分两块展示**，而是按时间戳归并到同一条流里。

```
/api/chat    → 气泡（有头像、mine、source=web 徽章）
/api/events?types=join,quit,death,command → 细行（时间 + 玩家 + 类型徽章 + 内容）
        ↓ 按 at 升序归并（同毫秒按 key 稳定排序）
   一条时间线：今天 / 昨天 / 日期 分隔 → 气泡与细行交错，最新在底部
```

- **不去重就会重复**：`EventLog` 里同样记了 `chat` / `web` 两类事件，所以事件流只订阅 `join/quit/death/command`；聊天一律以 `/api/chat` 为准（它还带 `mine` 与头像）。
- 顶部只有一个筛选下拉：全部 / 只看聊天 / 只看动静，选区写入 `state.feedFilter`，刷新后保持。
- **上滑加载更多（v3.7）**：滚到顶部 48px 内自动调 `GET /api/chat?limit=60&before=<最早那条的 id>`，
  把更早的 60 条拼到前面；用 `scrollHeight` 差值把滚动位置补回原处，画面不跳。
  `#feedMore` 那行既是提示也是重试按钮（`hasMore` 为假时隐藏）。
  - 轮询的 `loadChat()` 只把新消息接到尾部，**不会覆盖已经翻出来的历史**。
  - 缓冲区上限 500 条（`FEED_MAX`），翻到头就不再请求。
- 滚动：只在用户本来就在底部时自动跟到底；向上翻历史时新消息不会把视口顶回去。
- 渲染：内容签名（筛选 + 条数 + 首尾 key）没变就不重画，6 秒轮询不会让头像反复重建。
- 轮询：聊天与事件各 6 秒；事件走 `since` 增量，只拉新增；页面隐藏或关掉自动刷新时暂停请求。
- 手机端时间线内部滚动，输入框固定在首屏，不用往下翻才能打字。

### 4.5 主题与偏好

- 默认「樱花日」浅色；设置里切「樱花夜」深梅紫。`state.theme` 存 `si_console_state_v2`。
- **首屏不闪**：每个页面 `<head>` 里有一段内联脚本，在样式表之前把 `data-theme`、`color-scheme`、`meta[theme-color]` 一次性写好；`core.js` 的 `applyTheme()` 只做后续同步。
- 多标签页同步：监听 `storage`，另一个页面切了主题，这边立刻跟上。
- 持久化项：主题、默认播放对象、聊天发送对象、点歌音源、聊天筛选、自动刷新开关、侧栏展开状态、封面缓存。
- 关掉「自动刷新」后，`SI.poll` 只保留定时器不发请求，手动「刷新」按钮仍然可用；重新打开即刻恢复。

---

## 5. 功能清单（逐页）

### 点歌 `index.html`
大字搜索框（输入防抖 480ms / 回车即搜 / 支持 `?q=` 深链）、搜索结果（可滚动列表：封面 + 时长 + 可播状态 + 点歌按钮）、放给谁听（**按在线情况禁用收不到的选项**，见 4.2）、面板下方常驻说明 `#requestHint`、音源（跟随服务器 / 网易云 / 适配服务 / 自动，见 6.1.1）、我喜欢的音乐（**服务端分页，每页 10 首、双列排布**，带「第 X–Y 首」与上一页 / 下一页）、打开歌单（链接 / id / 搜索 / 卡片墙 / 详情弹窗 / 连点前 3 首）、直链点歌。

### 聊天 `chat.html`
一张卡片里一条时间线：服务器信息（在线人数 + 条数 + 筛选 + 发送对象 + 刷新 + 导出）+ 合并后的聊天与动静 + 底部输入框。不再有左右分栏。

### 设置 `settings.html`
当前连接（头像 / 名字 / 服务器 / 在线人数 / **「在服里 · 不在服里」状态** / 退出登录）、切换服务器与账号、网易云三种绑定方式（扫码 / 手机号 / MUSIC_U）与解绑、修改网页密码、外观与偏好（明暗、自动刷新、默认播放对象）、版本号。

### 侧栏（全站）
正在播放（封面 / 进度 / 来源 / 播放控件 / 音量 / 点击进度跳转）、播放列表（排队中的点歌）、6 秒刷新、展开状态持久化、本机开始播放时自动展开一次。服务器播放时不伪造进度。

### 接口调试台 `api.html`
21 条端点清单、参数与 JSON 请求体构造、发请求、HTTP 状态与耗时、原始响应、复制为 curl、复制响应、最近 12 条请求日志。

---

## 6. 接口映射（21 条）

来源：`WebServer.java` 的 `handleApi` 路由表（第 313–333 行）。

| 分组 | 方法 | 路径 | 用途 | 前端使用位置 |
|---|---|---|---|---|
| 系统 | GET | `/api/health` | 连通性探测，无需登录 | 设置 → 接入 |
| 系统 | POST | `/api/login` | 玩家名 + 密码换 token | 设置 → 接入 |
| 系统 | POST | `/api/logout` | 注销会话 | 调试台 |
| 系统 | GET | `/api/me` | 登录态 + 用户 + 服务器 | 顶栏 / 设置 / 聊天 |
| 系统 | POST | `/api/password` | 修改网页密码 | 设置 |
| 网易云 | GET | `/api/netease/status` | 绑定状态 | 设置 |
| 网易云 | POST | `/api/netease/qr` | 申请扫码二维码 | 设置 |
| 网易云 | GET | `/api/netease/qr/poll` | 轮询扫码状态 | 设置 |
| 网易云 | POST | `/api/netease/login` | 手机号登录 | 设置 |
| 网易云 | POST | `/api/netease/cookie` | MUSIC_U 绑定 | 设置 |
| 网易云 | POST | `/api/netease/logout` | 解除绑定 | 设置 |
| 玩家 / 音乐 | GET | `/api/players` | 在线玩家（ETag） | 放给谁 / 发给谁 |
| 玩家 / 音乐 | GET | `/api/search` | 搜索歌曲 | 点歌 / 推荐 |
| 玩家 / 音乐 | GET | `/api/playlists` | 搜索歌单 | 点歌 |
| 玩家 / 音乐 | GET | `/api/playlist` | 歌单详情 | 点歌 → 歌单弹窗 |
| 玩家 / 音乐 | GET | `/api/liked` | 我喜欢的音乐（需绑定） | 点歌 → 我的收藏 |
| 点歌 / 消息 | POST | `/api/request` | 点歌，推给目标客户端（请求体可带 `source` 选择音源） | 全站点歌按钮 |
| 点歌 / 消息 | GET | `/api/entries` | 最近点歌与状态（ETag） | 侧栏 / 我的点歌 |
| 点歌 / 消息 | POST | `/api/message` | 发消息进游戏聊天栏 | 聊天 |
| 点歌 / 消息 | GET | `/api/chat` | 游戏内对话，`limit` / `before` 游标翻历史（ETag） | 聊天 |
| 点歌 / 消息 | GET | `/api/events` | 事件流，支持 `since` 增量 | 聊天 → 动态 |

### 关键响应字段

| 接口 | 字段 |
|---|---|
| `/api/health` | `ok, apiVersion, name, url, online, tokenAuth, allowBroadcast, auth[], musicSource, externalMusicEnabled` |
| `/api/login` | `ok, loggedIn, token, tokenType, expiresIn, user, netease, server` |
| `/api/me` | `loggedIn, user{name,online,hasCu,avatar,createdAt}, netease{enabled,bound,nickname}, server{name,url,online,allowBroadcast}` |
| `/api/players` | `players[{name,hasCu,self}], allowBroadcast, online, canHear`（`canHear` = 装了 Cu、真能收歌的在线人数） |
| `/api/search` / `playlist` / `liked` | `songs[{id,name,artist,album,duration,cover,fee,state,url}], neteaseBound` |
| `/api/playlists` | `playlists[{id,name,cover,trackCount,creator,playCount,description}], neteaseBound` |
| `/api/request` | `ok, requestId, title, broadcast, target, source, listeners, requesterOnline, sourceNote?`（`source` 为实际使用的音源：`netease` / `external` / `fallback` / `direct`；`listeners` = 这条能传到几个人） |
| `/api/entries` | `entries[{id,player,target,title,artist,state,message,playing,listeners,broadcast,requestedAt,mine}], online` |
| `/api/message` | `ok, id, text, target, broadcast, at` |
| `/api/chat` | `messages[{id,name,text,source,at,mine,avatar}], maxLength, hasMore`（参数 `limit` 1–200 默认 80、`before` 消息 id 游标） |
| `/api/events` | `events[{id,at,time,type,player,text,detail}], latest, enabled, recorded[]` |
| `/api/netease/qr/poll` | `ok, status(WAITING/SCANNED/CONFIRMED), message, nickname, netease` |

### 协议细节

- 鉴权：`Authorization: Bearer <token>`；`health` / `login` 免鉴权。
- 缓存：`players` / `entries` / `chat` 走 `sendJsonCacheable`，前端带 `If-None-Match`，`304` 视为「内容没变化」。
- 状态码：`200` / `304` / `400`（参数、离线、无版权、未绑定）/ `401` / `403`（关了全服广播）/ `409`（没人能收歌）/ `429`（冷却）/ `502`（上游失败）。
- **错误码 `code`**：失败响应里带 `code`（`requester_offline` / `target_offline` / `target_no_cu` / `no_audience` / `broadcast_off`），前端只认它，不猜中文文案。
- 冷却：`config.requestCooldownSeconds`，点歌与喊话各有独立冷却键。
- **字段坑 1**：`/api/entries.playing` 在真实接口是 **int（正在播放的客户端数）**，不是布尔。前端统一用 `Number(e.playing) > 0 || state === 'PLAYING'` 判断。
- **字段坑 2**：`/api/netease/qr/poll` 的 `status` 是业务字符串（WAITING / SCANNED / CONFIRMED），只有**数字型** `status` 才当 HTTP 状态码。
- **字段坑 3**：`/api/entries` 不含 `cover`，靠前端封面缓存回填（见 3.4）。

---

## 6.1 适配服务（可选音源）

`/api/request` 的取地址默认走网易云。为支持「按方案文档适配的第三方服务」作为替代音源，后端新增一套**独立、无鉴权**的解析层（`ExternalSource`），只负责把歌曲 id 换成可播放直链——**不接收也不发送网易云 cookie**，绑定账号与否都不影响它。

**两种切换方式（两者都支持）**

1. **配置默认**（`si.json` 的 `musicSource`）：`netease`（默认）/ `external` / `auto`（适配服务优先、拿不到回退网易云）。
2. **点歌请求体覆盖**：`POST /api/request` 的 JSON 带上 `source` 字段（`netease` / `external` / `auto`），单次请求临时覆盖默认值。前端两处控件（点歌主页「音源」+ 设置页「点歌音源」）即为此提供 UI（见 6.1.1）。

**相关配置项（`si.json`）**

| 配置项 | 说明 | 默认 |
|---|---|---|
| `externalMusicEnabled` | 是否启用适配服务（解析层） | `false` |
| `externalParseBase` | 解析服务基址，支持 `{id}` `{br}` 占位，如 `https://host/api/url?id={id}&br={br}` 或 `https://host/song/` | 空 |
| `externalProxyBase` | 代理转发层基址（跨域 / 防盗链兜底），可空 | 空 |
| `externalParseMode` | 解析返回形态：`302` / `text` / `json` | `302` |
| `externalParseJsonField` | `mode=json` 时取音频地址的字段，支持 `a.b.c`，如 `data.url` | `url` |
| `externalBitrate` | 音质参数，如 `320` | `320` |
| `externalForceProxy` | 是否强制所有解析结果都走代理转发层 | `false` |
| `externalTimeoutSeconds` | 解析超时（秒） | `10` |
| `musicSource` | 音源选择器（见上） | `netease` |

**解析语义（兼容方案文档三种返回形态）**

- `302`：跟随重定向取终态 URL，不读 body（避免下载整首）；首跳直接 200 且 body 像地址时也按地址处理。
- `text`：响应体即音频地址。
- `json`：从响应里取 `externalParseJsonField` 指定的字段（支持嵌套）。
- 统一处理 `@` 前缀、协议相对 `//` 补 `https`、强制 `https`（规避混合内容）；`externalForceProxy=true` 时把结果包进 `proxyBase?url=<encoded>`。
- 解析结果按歌曲 id 缓存 3 分钟。

> 元数据（搜索 / 歌单 / 我喜欢）仍走网易云；本适配服务只覆盖「id → 直链」这一段，与文档里「仅解析」的范围一致。

### 6.1.1 网页端音源开关（只影响本次点歌，不改服务端配置）

点歌最终走哪套解析，完全由这次 `/api/request` 请求体里的 `source` 字段决定。网页提供两处控件来填这个字段——**它们只写入本地 `SI.state.musicSource`，由 `requestSong` 透传为请求体 `source`，不读、也不写服务端 `si.json` 配置（即「不影响 API 服务」与真实地址）。**

**控件一 · 点歌主页（玩家向，`index.html`）**

- 位置：「放给谁听」右侧，同排一栏。
- 控件：`#requestSource` 下拉，4 个选项：

| 显示 | value | 行为 |
|---|---|---|
| 跟随服务器 | `server` | 不带 `source`，用服务端 `musicSource` 默认值 |
| 网易云 | `netease` | 强制本次点歌走网易云解析（带 cookie，支持 VIP） |
| 适配服务 | `external` | 强制本次点歌走适配服务解析（无 cookie） |
| 自动（优先适配） | `auto` | 适配服务优先，失败回退网易云 |

- 选区写入 `SI.state.musicSource`（`si_console_state_v2`），跨页面保持；刷新后仍是上次选择。

**控件二 · 设置页（服主 / 开发者，`settings.html`）**

- 位置：设置 → 给服主 / 开发者 → 「点歌音源（覆盖服务器默认）」`#musicSource`，同样 4 选项。
- 与主页控件驱动**同一个** `SI.state.musicSource`，两处互相同步；选「跟随服务器」即放弃覆盖、用服务器配置。
- 说明文案提示：服务器默认在 `si.json.musicSource` 设置。

**透传逻辑（`app.js` 的 `SI.requestSong`）**

```js
var src = SI.state.musicSource;
if (src && src !== 'server') body.source = src;   // 仅非『跟随服务器』时带 source
```

即只有用户显式选了「网易云 / 适配服务 / 自动」才会在请求里带 `source`；选「跟随服务器」时不带，由服务端按 `musicSource` 决定。响应 `source` 字段回显实际用的音源（`netease` / `external` / `fallback` / `direct`），可在调试台核对。

> 两个控件都不发送 cookie、不连接适配服务、不读取 `si.json`；适配服务的开关与地址只在服务端 `si.json`（见上表），前端无感知。切换到「适配服务 / 自动」后，若 `externalMusicEnabled=false`，服务端会忽略该选择并回退网易云，响应 `source` 仍会体现真实走向。

## 7. 接口缺口：能否查看「某个登录玩家在听什么」

### 7.1 结论

**当前后端没有这个能力。** 逐行核对结果：

| 接口 | 现有字段 | 能否回答「玩家 A 在听哪首」 |
|---|---|---|
| `GET /api/players` | `name, hasCu, self` | ❌ 只有在线状态和是否装 Cu，无播放信息 |
| `GET /api/entries` | `state, playing(int), listeners(int), target, broadcast, player, mine` | ⚠️ 只能知道「哪首歌正在被几个客户端播放、点给谁」，无法反查玩家 |
| `RequestLog.Entry`（内部） | `listeners: Map<UUID,String>` | ⚠️ 内部存了每个接收客户端的 UUID 与状态，但接口只回 `listeners.size()`，不回映射 |

所以侧栏的「正在听」在 v3 中定义为**服务器当前正在播放的歌**（取 `entries` 里 `state === PLAYING` 或 `playing > 0` 的最新一条），而不是「某位玩家的个人播放状态」。侧栏标注为「服务器正在播」而非「某某正在听」，避免误导。

### 7.2 建议新增接口（供后端实现）

**方案 A：新增 `GET /api/now-playing`（推荐）**

```json
{
  "ok": true,
  "server": {
    "entryId": "a1b2c3d4e5",
    "title": "七里香",
    "artist": "周杰伦",
    "cover": "https://...",
    "startedAt": 1763180000000,
    "durationMs": 298000,
    "broadcast": true
  },
  "players": [
    {
      "name": "Alex",
      "hasCu": true,
      "listening": true,
      "entryId": "a1b2c3d4e5",
      "title": "七里香",
      "artist": "周杰伦",
      "state": "PLAYING",
      "since": 1763180000000
    },
    { "name": "Xiaomi", "hasCu": false, "listening": false }
  ],
  "latest": 42
}
```

要点：
- `players[].entryId` 让前端能把玩家与点歌记录关联，展示「谁点的、谁在听」。
- `since` 使用单调序号，配合 `?since=` 做增量，语义与 `/api/events` 一致。
- `cover` 直接给出，省掉前端封面缓存回填。
- 建议同样走 `sendJsonCacheable` + ETag。

**方案 B（改动更小）：扩展 `/api/players`**

在每个 player 上增加 `nowPlaying: {entryId,title,artist,state} | null`。优点是不新增路由；缺点是每次拉在线列表都要带播放信息，且与点歌记录重复。

### 7.3 前端兼容策略

前端已经把「正在听」的数据获取收敛到 `shell.js` 的 `loadSide()` 一处。后端任一方案落地后，只需：

1. 在 `SI.ENDPOINTS` 增加新端点（调试台自动可见）；
2. `loadSide()` 优先读新接口，读不到（404 / 未实现）时**静默回退**到 `/api/entries` 推断；
3. 侧栏文案由「服务器正在播」升级为「N 人正在听」并可展开逐玩家列表。

当前实现不会因为该接口缺失而报错或显示空白。

---

## 8. 数据模型与状态

| 存储 | 键 | 内容 |
|---|---|---|
| 会话偏好 | `si_console_state_v2` | `baseUrl, token, username, user, server, theme, target, chatTarget, autoRefresh, feedFilter, musicSource` |
| 封面缓存 | `si_cover_cache_v1` | `{ "歌名\|歌手": "封面 URL" }` |
| 侧栏展开 | `si_side_open_v1` | `"1"` / `"0"` |

**接口客户端**：`core.js` 的 `SI.api()` 走 `fetch` + Bearer + `If-None-Match`，统一返回 `{ok, data, status, ms, notModified}`，失败抛 `ApiError`。`304` 时用同一 URL 上一次的响应体回填 `data`，轮询不会把聊天 / 侧栏清空。请求日志保留最近 60 条供调试台使用。

**站内切页**由 `shell.js` 接管，只换 `<main>`；页面级订阅（`SI.onScoped`）与轮询（除 `side` / `header` 外）在切页时统一清掉。

**页面隐藏时暂停轮询；`pagehide` 时只停止轮询，GET 请求带 `keepalive` 自然结束**，不在切页时主动 abort，避免控制台出现 `ERR_ABORTED`。每个请求结束后会从在途列表移除，不会随轮询越积越多。

---

## 9. 错误处理与人话映射

`SI.friendly()` 把接口错误翻译成玩家语言，界面上不出现 HTTP 码、Token、ETag、`since`、`requestId` 等词。

| 原始错误 | 界面提示 |
|---|---|
| `点歌太快了，请 N 秒后再试` (429) | 刚点过一首，等几秒再点 |
| `发得太快了，请 N 秒后再试` (429) | 刚发过一句，缓两秒再说 |
| `《X》无版权，无法播放` (400) | 这首暂时播不了，换一首试试 |
| `requester_offline` / `target_offline` / `target_no_cu` | 有直链则本机试听并说明原因；没有则提示换人或让全服一起听（见 4.3） |
| `no_audience` (409) | 现在没人能收歌，已在这台设备上试听 |
| `broadcast_off` (403) | 服务器没开放全服点歌，选一位在线玩家 |
| `先在账号设置绑定 / MUSIC_U`(400) | 先去「设置 → 网易云账号」绑定 |
| `请先登录` (401) | 登录已经过期，重新登录一下 |
| 网络失败 / `status: 0` | 连不上服务器，检查网络或服务器地址 |
| 密码错误 | 密码不对，再检查一下 |
| 歌单 / 搜索上游失败 (502) | 服务器返回的内容不对，确认填的是点歌台地址 |

**点歌记录状态文案**：`QUEUED → 排队中`、`PLAYING → 正在放`、`DONE → 放完了`、`OFFLINE → 人不在线，没放成`、`FAILED → 没能播放`。`SKIPPED` 状态已移除，旧数据按「已播完」显示。

**歌曲可播状态**：`OK`（不打扰，不显示徽章）、`LOGIN → 会员 · 绑定后能听`、`NONE → 暂时听不了`（按钮禁用）。

---

## 10. 文件清单

```
si-console/
├── DESIGN.md                  本文档
├── index.html                 点歌（首页）
├── chat.html                  聊天 + 服务器动态（同一时间线）
├── settings.html              设置
├── api.html                   接口调试台（高级）
└── assets/
    ├── css/app.css            视觉系统：樱花玻璃令牌、玻璃组件、时间线、侧栏、封面、响应式
    └── js/
        ├── core.js            状态 / API 客户端 / 端点目录 / 封面系统 / 工具
        ├── player.js          本机网页播放器（只播真实音频直链）
        ├── shell.js           站内路由 / 登录门 / 顶栏 / 底栏 / 自动接入 / 隐藏侧栏 / 播放对象下拉
        └── app.js             4 个页面控制器 / 点歌 / 人话报错 / 离线本机播放
```

加载顺序固定：`core.js → player.js → shell.js → app.js`（classic script，可直接 `file://` 打开）。

---

## 11. 验证记录

**v3.7 本轮（真实 Si 服务 :8765 + 真实静态站 :8080 + 真实 Chromium，1280×900）**

| 项目 | 结果 |
|---|---|
| `node --check` 4 个 JS / `./gradlew compileJava` | 全部通过 |
| 站内切页 | 点歌 → 聊天 → 设置 → 点歌：URL / `title` / `body[data-page]` / 导航高亮都跟着变，`window.__aliveMark` 始终存活（**文档没重新加载**），0 运行时异常 |
| 前进后退 | `history.back()` 回到 settings，页面与高亮正确恢复 |
| 播放跨页 | 本机播《天下》→ 切到聊天页：`playing=true`、`elapsed` 继续增长（252ms → 2251ms）、侧栏卡片与 ✕ 仍在 |
| 叉掉 | 点 ✕ → `song=null`、`playing=false`、`elapsed=0`、`.np-card` 消失、侧栏显示「现在没有歌在放」 |
| 聊天上滑 | 造 300 条历史：首屏 90 个节点 → 上滑后 150 个，请求 `?limit=60&before=221`，`#feedMore` 显示「上滑加载更早的消息」，滚动位置 4931px 未被顶回顶部 |
| 聊天游标（真接口） | `?limit=4` → id 5–8 `hasMore=true`；`?limit=4&before=5` → id 1–4 `hasMore=false`；`?before=1` → 空数组，不再 500 |
| 点歌人不在服里 | mock `requesterOnline:false` → 服务端成功 + 本机同时开播，Toast「已送到 2 位玩家的游戏里，这台设备也放一遍」 |
| 点歌人在服里 | mock `requesterOnline:true` → 只投递游戏，本机不播（`localSong=null`） |
| 设置页状态 | 徽章「不在服里」+「你现在不在服务器里，点歌会在网页上播放」；0 人在线 |
| 没找到歌单 | 空状态宽 1124px = 网格宽，左右间隙 0/0，文字中心偏移 0px（修复前只占第一个格子） |

**历史：v3.6（真实 Si 服务 :8765 + 真实静态站 :8080 + 真实 Chromium，1280×900）**

| 项目 | 结果 |
|---|---|
| `./gradlew compileJava` | BUILD SUCCESSFUL |
| 0 人在线 · 选「只放给我自己听」 | `400 {"code":"requester_offline","error":"你现在不在服务器里。可以选「让全服一起听」，或者直接在网页上试听"}` |
| 0 人在线 · 选「让全服一起听」 | `409 {"code":"no_audience", ...}`（改前：`200` + `entries` 里 `FAILED / 没有可播放的客户端`） |
| `/api/players` | 返回 `online` 与 `canHear`；0 人时 `{"players":[],"online":0,"canHear":0}` |
| 下拉框（0 人在线） | `self` 禁用 →「只放给我自己听（你不在服里）」；`__all__` 禁用 →「让全服一起听（现在没人能收到）」；默认值落到 `__all__`，不显示空选择 |
| 常驻说明（0 人在线） | 「现在服务器里没有人。点歌只会在这台设备上试听，进服后才能听到」，`class="hint-line warn"`，亮色 `#BB7E2E` / 暗色 `#F3BE76` |
| 点击点歌（0 人在线） | Toast「现在没人能收歌，已在这台设备上试听」，音频真的开始播（`playing=true`），侧栏自动展开 |
| 1 人在线（`UYYJH` 装了 Cu） | `canHear=1`；`self` 仍禁用、`UYYJH` 与 `__all__` 可用；默认落到 `__all__`；说明文案「你当前不在服务器里。选「让全服一起听」可以放给 1 位玩家」 |
| 点击点歌（1 人在线） | `200 {"listeners":1,"source":"external"}`，Toast「已点《天下》· 已送到 1 位玩家的游戏里」，`entries` 状态 `QUEUED` |
| 控制台 | 0 运行时异常 |

**历史：v3.5（真实 Chromium + mock 接口，1280×900 / 390×844 两档）**

| 项目 | 结果 |
|---|---|
| `node --check` 4 个 JS | 全部通过 |
| 时间线归并 | 9 条（5 聊天 + 4 动静）按时间正序交错，日分隔正常，**同文气泡重复数 0** |
| 时间线筛选 | 只看聊天 5 气泡 / 0 事件；只看动静 0 气泡 / 4 事件；选区写入 `feedFilter` 并持久化 |
| 聊天发送 | 输入计数 4/120、发送后清空、滚动保持底部、无 JS 报错 |
| 收藏分页 | 第 1 页 10 行 / 双列 / 卡片高 320px（改前约 800px）；meta「第 1–10 首」；上一页禁用、下一页可用；翻页后数据与分页状态正确 |
| 主题持久化 | 切深色 → 刷新 → `data-theme=dark`、`body` 深色底、`color-scheme=dark`、`meta[theme-color]=#1E1321`、开关状态一致 |
| 自动刷新开关 | 关闭后写入 `autoRefresh=false`，刷新后仍为关闭；`SI.poll` 停止发请求 |
| `.wrap` 类名冲突 | 修复前调试台按钮行高 197px（吃到页面容器的 `34px/120px` 内边距），修复后 43px |
| 侧栏不重画 | 播放中连续进度事件下 `.np-card` 节点未被替换，音量条保持可拖动 |
| 登录门 | 清空 localStorage 后刷新：只显示登录门、`#feedList` 为空、顶栏「未登录」、不发业务请求 |
| 移动端聊天 | 390×844 下页面不可滚（`scrollHeight == innerHeight`），输入框底 700px、底栏顶 778px，输入框在首屏 |
| 控制台 | 4 个页面 0 运行时异常（仅 favicon 404 与 password-not-in-form 提示） |

**历史（v3.4 及以前）**

| 项目 | 结果 |
|---|---|
| 端到端接口回归 | 42 / 42 通过：21 条端点全覆盖、冷却 429、无版权 400、扫码 WAITING→SCANNED→CONFIRMED、`since` 增量、人话报错、离线分支 |
| 轮询稳定性 | `/api/chat`、`/api/entries`、`/api/events` 返回 304 时沿用上一次数据，界面不被清空 |
| 离线自动网页播放 | 点歌返回成功、播放器启动、原因正确、侧栏显示「本机播放中」、可停止 |
| 内置网页开关 | `serveBuiltinPage=false` 后 `:8765/` 与 `/app.css` 返回 404，`/api/health` 正常 |
| `entries.playing` 字段语义 | 已对齐真实接口（int），前端两种写法都兼容 |

---

## 12. 部署与接入注意事项

- **纯静态**：任意静态服务器 / GitHub Pages / Nginx 均可托管，无构建步骤、无依赖、无后端改造。
- **内置网页已关闭**：`si.json` 设 `serveBuiltinPage: false` 后，模组只提供 `:8765/api/*`，根路径返回 404；`displayUrl` 指向本目录的静态地址（如 `http://192.168.68.151:8080`）。
- **本地启动**：`si-console/` 用 `python -m http.server 8080` 托管，Si 服务保持在 `:8765`；页面会按访问主机自动拼出 API 地址。
- **推荐接入方式**：服主把 `https://<站点>/index.html?api=http://<服务器>:8765&token=<token>&user=<玩家名>` 发到群里，玩家点开即连，不需要理解任何配置。
- **混合内容限制**：HTTPS 页面访问内网 HTTP 接口会被浏览器拦截。需要同网 HTTP 打开，或给 Si 服务做一层 HTTPS 反代。
- **CORS**：真实服务端需配置 `corsOrigins` 允许站点来源；`credentials: 'omit'`，鉴权只走 Bearer header。
- **音频直链**：网易云外链可能 403 或需要 Cookie；网页播放器只播真实直链，播不了会明确显示原因，不会用假音源掩盖。
- **已提交 git**：`si-console/` 已随适配服务音源功能一并提交并推送（`si.json` 运行时配置含真实服务地址，已被 `.gitignore` 排除，不在版本库中）。

---

## 13. 后续建议

1. **优先补第 7 节的逐玩家播放状态接口**，侧栏才能真正回答「谁在听什么」。
2. 让 `/api/entries` 直接返回 `cover`，可逐步移除前端封面缓存。
3. 若需要「网页端也计入听众」，建议后端新增 `POST /api/listen` 回报网页播放状态，使 `playing` 统计包含网页客户端。
4. 专辑封面可加一层本地缩略图缓存（IndexedDB），减少重复外链请求。
5. 花瓣数量、玻璃模糊强度、主色可抽成设计变量，便于换季主题（如「夏夜」「初雪」）。
