# Si / Cu · Minecraft 网页点歌台

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![AI-assisted](https://img.shields.io/badge/development-AI--assisted-blueviolet)](#关于-ai-开发)

**仓库地址**：<https://github.com/DRa6a/CS>

```bash
git clone https://github.com/DRa6a/CS.git
```

> **开发方式：AI 辅助开发**
>
> 本项目的代码、调试与文档**主要由 AI 编程工具生成和迭代**，人类作者负责需求定义、方向决策与验收测试。
> 具体说明见文末[「关于 AI 开发」](#关于-ai-开发)。使用前请知悉这一点，自行评估代码质量与安全风险。

> **定位：定制模组**
>
> 这套模组是为具体服务器定制的，功能跟着实际需求长，不追求开箱即用的通用性。
> 当前版本两条主线：**网页点歌 → 推给指定玩家 → 客户端播放**，以及**网页发消息 → 出现在游戏聊天栏**。
> 后续会持续加功能，接口、配置项、数据格式都可能随需求调整，**不保证向后兼容**。
> 仓库以源码为准，`dist/` 里是当前可用版本的快照 jar。

两个 Fabric 模组：**Si** 跑在服务端（下载部署网页 + 账号 + 推送），**Cu** 跑在客户端（收请求、下载、解码、播放）。

> **2.1.3 主要变化**
>
> - 网页从「编译进 jar」改为**官方主题包**：`config/si/themes.json` 登记，服务端下载校验后经 `/theme/<id>/` 同源提供，改样式不用重编模组；保存配置即热重载。
> - 打开服务器地址直接进上次用的主题，换主题去 `/themes`；新增独立主题「清听 · 点歌台」。
> - 网页登录态落盘，重启服务端不再全员掉登录；主题只存一份 zip，解压结果进内存。
> - 修「整首歌没声音、瞬间播完」（音频尾部缓冲一个采样都没写进声卡）；播放失败不再静默按「已播完」上报。
> - `@提及` 修中文紧跟、闪烁幅度、候选上限与滚动、翻历史吞方向键；TAB 里网页玩家有皮肤头像。

> **2.0.0 主要变化**
>
> - 网页聊天支持 @ 补全、MC 颜色码渲染/右键染色、分页历史与本地缓存；点歌记录进入聊天时间线。
> - 同端口 `/ws` 实时通道替代纯轮询（保留轮询降级）；缓存统一按服务器启动时间戳失效。
> - 侧边栏改为播放历史，区分「排队中 / 播放中（人数与头像）/ 已播完」。
> - 点歌页搜索/收藏/歌单改为互斥标签；解析开关收归「设置 → 高级」，默认关闭。
> - Cu 支持自动/手动/不接收/白名单/黑名单；时间轴只保留卡片与只读进度，支持本地历史、复制链接、Ctrl 多选与 Del 删除。
> - TAB 列表显示网页在线玩家；`/si url` 可直接用浏览器打开点歌台。

| 模组 | 类型 | 作用 |
| --- | --- | --- |
| **Si** | `environment: server` | 内嵌 HTTP 服务；玩家网页登录、搜网易云、点歌；把请求推给目标玩家的客户端 |
| **Cu** | `environment: client` | 下载音频、解码 MP3/WAV、按队列播放；播放时自动压掉游戏背景音乐 |

- Minecraft **26.2** / Fabric Loader 0.19.5+ / Java **25** / Fabric API 0.161.0+26.2
- 服务端不用装 Cu，客户端不用装 Si，两者用 `si:*` 自定义数据包通信

---

## 一、流程

```
进服（没设过密码）
  └─ 聊天栏提示 → 玩家直接在聊天框输入密码 → 再输一次确认 → 账号建好

网页
  └─ 登录（游戏名 + 密码）
        ├─ 搜歌 → 选「对象」→ 点歌
        │     └─ 服务端探测音频可用 → si:play 推给目标客户端
        │           └─ Cu 下载/缓存 → 解码 → 播放（同时压掉背景音乐）
        │                 └─ si:status 回报 → 网页显示 排队中/播放中/已播完/已离线/失败
        └─ 写一句话 → 发给「对象」→ 直接出现在他的游戏聊天栏（也可发全服）
              └─ 网页右侧「游戏内对话」实时镜像：谁在游戏里说了什么都能看到，
                 网页发的那几条前面带 [Web] / WEB 标记
```

**点歌人不需要在游戏里**——可以在手机上登录网页，点给服务器里任意一位在线玩家。

---

## 二、安装

### 服务端
1. `si-2.0.0.jar` 放进 `mods/`
2. 启动一次生成 `config/si.json`，改端口 / `displayUrl`
3. **放行端口**（默认 8765，云服务器要开安全组）
4. 日志出现 `[Si] 点歌台已启动：http://…:8765` 即成功

### 客户端
1. `cu-2.0.0.jar` 放进 `mods/`（MP3 解码库已打进 jar）
2. 进服后按聊天栏提示设置密码

---

## 三、玩家怎么用

### 第一次进服
聊天栏出现：

```
[点歌台] 第一次来，先设置一个网页密码
  直接在聊天框输入密码（至少 6 位），再输一次确认
  输入的内容不会发给其他玩家；想先聊天请输入 /si cancel
  网页点歌地址 http://192.168.1.9:8765
```

直接打字发出去（不会广播、不会进聊天记录），连输两次就设置完成。
想中途退出输入 `/si cancel`，之后随时 `/si setup` 重来。

### 网页
1. 浏览器打开 `http://服务器地址:8765`
2. 用**游戏名 + 刚才的密码**登录（首页只有登录，没有注册）
3. 右上角齿轮 → 账号设置：改密码 / 绑定网易云账号
4. 顶部「对象」下拉选：
   - `我自己（名字）`
   - 其他在线玩家
   - `全服播放`（所有人一起听 / 一起收到消息）
5. 搜歌 → 点「点歌」；或者在右侧「发条消息」写一句话 → 「发送」
6. 消息会以 `[Web] <你的名字> 内容` 的形式出现在对方（或全服）的聊天栏里，最长 120 字，同一个人 3 秒内只能发一条
7. 右侧「游戏内对话」面板镜像游戏里的聊天：玩家说的和网页发的都在这里，按 `<名字> 内容` 显示，带 littleskin 头像，网页来源的挂一个 `WEB` 标签

搜索结果会先批量查一次播放地址，每条直接标出状态：能播的不标记、`VIP`（绑定账号后可播）、`无版权`（按钮置灰，点了也没用）。

### 绑定网易云（可选，为了 VIP 歌）
不绑定也能用，但只有免费歌能放。绑定后：

1. 右上角齿轮 → 「网易云账号」，**默认显示二维码**，用手机上的网易云 App 扫一扫 → 确认登录（推荐，不用输密码、不受风控影响）
2. 也可以点「用手机号」输账号密码；被风控拦了会提示
3. 还可以点「用 Cookie」：浏览器登录 `music.163.com` → F12 → Network → 点任意请求 → Request Headers 里的 `Cookie` 整段复制 → 粘贴保存
4. 绑定后歌曲列表里的 VIP 标记消失，点歌会走 v1 接口拿真实地址

> 注意：`MUSIC_U` 是 HttpOnly Cookie，`document.cookie` 读不到，DevTools 的 Application 面板里有时也看不到，所以优先用扫码或 Network 面板的请求头。

头像默认取 **LittleSkin**（`littleskin.cn/avatar/player/<游戏名>`），没上传过皮肤的会显示默认头像。

---

## 四、游戏内命令

| 命令 | 说明 |
| --- | --- |
| `/si url` | 查看网页地址 |
| `/si setup` | 重新进入密码设置（在聊天框输入） |
| `/si cancel` | 取消密码设置，恢复聊天 |
| `/si stop` | 停止自己客户端的播放 |
| `/si volume <0-100>` | 调整音量 |
| `/si status` | 在线人数 / 注册人数 / 网页地址 |
| `/si reset <玩家>` | 重置某玩家密码（控制台，或 `si.json` 的 `admins` 名单） |

> 在线人数的口径以服务端真实玩家列表为准：Carpet 等模组的假人退出时不一定走断线事件，Si 每 5 秒用 `PlayerList` 校准一次（补登记 / 清残留），网页和 `/si status` 读到的数不会再因为假人残留而虚高。正常玩家只做一次名字比对，不额外查权限。

---

## 五、配置

`config/si.json`

```json
{
  "enabled": true,
  "serveBuiltinPage": true,
  "pageDownloadUrl": "",
  "bindAddress": "0.0.0.0",
  "port": 8765,
  "displayUrl": "",
  "serverName": "我的世界服务器",
  "sessionHours": 12,
  "requestCooldownSeconds": 8,
  "allowBroadcast": true,
  "defaultVolume": 0.8,
  "historySize": 40,
  "searchTimeoutSeconds": 10,
  "admins": ["DRa6a"],
  "avatarUrl": "https://littleskin.cn/avatar/player/{name}?size=96",
  "neteaseLogin": true,
  "trustedOriginCheck": true,
  "corsOrigins": [],
  "trustedOrigins": [],
  "tokenAuth": true,
  "eventsEnabled": true,
  "eventTypes": ["chat", "web", "join", "quit", "death", "command"],
  "eventHistorySize": 400
}
```

`displayUrl` 是**显示给玩家的点歌台地址**——游戏内进服提示、`/si url`、`/si status`、网页副标题都读这个。
可以只写域名（`mc.example.com:8765`），会自动补 `http://`，游戏里那一行才能点开；结尾的 `/` 会自动去掉。
留空时显示的是自动探测到的内网地址（`http://192.168.x.x:8765`），远程玩家点不开。

> 老版本的 `publicUrl` 已合并到 `displayUrl`，首次加载会自动迁移并写回新格式。

- `avatarUrl`：玩家头像模板，支持 `{name}` `{uuid}`，默认取 **LittleSkin**（`littleskin.cn`）；留空则不显示头像，也可以换成 `https://mc-heads.net/avatar/{name}/96` 之类
- `neteaseLogin`：是否允许玩家在网页绑定自己的网易云账号（绑定后能播 VIP 歌）
- `serveBuiltinPage`：是否在配置端口上提供宿主壳（登录 / 主题管理 / 恢复页），API 始终提供
- `pageDownloadUrl`：首次生成 `config/si/themes.json` 时写进默认主题的下载地址；之后主题以配置文件为准
- `trustedOriginCheck`：**默认开启**，REST 和 WebSocket 都只接受来自 `displayUrl` 控制台地址的请求；关掉才退回旧版「按同源/白名单」行为。旧配置里的 `["*"]` 默认值会在升级时自动收敛为「只信任控制台地址」
- `corsOrigins`：允许哪些外部网页调用接口。默认空（只有控制台地址）；写具体来源如 `["https://me.github.io"]` 可放行外置页，`["*"]` 表示任意站点。本地双击打开的 html 来源是字符串 `null`，需要时把它写进列表
- `trustedOrigins`：允许连接 `/ws` 的额外来源，默认空（只有控制台地址），格式同上。鉴权仍走 token / Cookie，这里只挡跨站建连
- `tokenAuth`：允许 `Authorization: Bearer <token>` 鉴权。跨站页面带不上 HttpOnly Cookie，外部接入靠这个；关掉等于禁止外部网页接入
- `eventsEnabled`：事件流总开关，关掉后 `/api/events` 恒为空
- `eventTypes`：记录哪些事件，可选 `chat`（游戏聊天）、`web`（网页消息）、`join`（进服）、`quit`（离服）、`death`（死亡）、`command`（执行命令）。不想暴露玩家执行的命令，把 `command` 删掉就行
- `eventHistorySize`：事件环形缓冲保留多少条（50~5000，默认 400），只在内存里，重启清空
- `fallbackEnabled` / `fallbackUrlTemplate` / `fallbackJsonField`：备用音源，见下

### 官方主题包与热重载

模组 jar 里只有**主题选择页 / 恢复页**，网页本身是服务端部署的官方主题包。配置文件 `config/si/themes.json` 首次启动自动生成：

```json
{
  "default": "default",
  "themes": [
    {
      "id": "default",
      "name": "默认主题",
      "url": "https://raw.githubusercontent.com/DRa6a/CS/main/themes/default/si-web.zip",
      "sha256": "..."
    }
  ]
}
```

- **热重载**：保存 `themes.json` 后无需重启；主题选择页每 5 秒读一次 `/api/themes`，服务端发现文件变化就异步下载/部署新包，不阻塞游戏线程。
- 主题包下载后校验 SHA-256，**磁盘上只留一份**：`config/si/theme-pages/<id>.zip`（缓存）+ `<id>.json`（来源/哈希/版本），解压结果直接进内存，不再落一份展开的网页文件。通过 `/theme/<id>/` 以**同源页面**提供，主题可以使用全部网页功能（包括账号、网易云设置），没有沙箱/能力桥限制。
- 信任边界：只有管理员在配置里列出的官方主题才会加载。第三方主题请自行审核代码后再加入清单。早期沙箱方案的研究记录见 [`docs/theme-security.md`](docs/theme-security.md)。
- 下载失败但本地已有缓存时，沿用旧包继续提供（`/api/themes` 的状态会写「更新失败，沿用本地缓存：…」），不会因为一次网络抖动把主题整个挂掉。
- 打开 `/` **直接进上次用的主题**（没选过就用 `themes.json` 的 `default`），不再每次都停在选择页；想换主题去 `/themes`（主题设置页里也有入口）。
- `/recover` 是主题包无法替换的内置页面，用来清掉选择并回到清单重新挑。

```bash
# 改完 web/ 后重新打包默认主题
python tools/pack-theme.py default --name "默认主题" --repo DRa6a/CS --branch main
# 生成 themes/default/si-web.zip、si-web.zip.sha256、theme.json
```

`node tools/export-web.js <目标目录> [服务器地址]` 仍可把 `web/` 导出成普通静态站。

登录页不提供服务器地址输入框：服务器地址只由控制台链接的 `?api=<服务器地址>` 参数（或部署时写入的 `web/assets/js/config.js`）决定。`/si url` 和进服提示给出的就是带 `?api=` 的控制台链接。

### 备用音源（可选）

网易云拿不到地址时，按模板再试一次。默认关闭，填什么源由管理员决定，模组不内置任何第三方站点。

```json
"fallbackEnabled": true,
"fallbackUrlTemplate": "https://your-host/api/song?id={id}&name={name}&artist={artist}",
"fallbackJsonField": "data.url"
```

- 模板支持 `{id}` `{name}` `{artist}`，会自动 URL 编码
- 接口若**直接返回音频**（或 302 跳到音频），`fallbackJsonField` 留空
- 接口若返回 JSON，填装着地址的字段名，支持嵌套：`url` / `data.url` / `result.playUrl`
- 命中备用源时，网页提示会带「（备用源）」，服务端日志也会记一条

> 注意：备用源拿到的地址同样会做一次「是不是音频」的探测，探测不过就回落到原本的报错。

`config/cu.json`

```json
{
  "volume": 0.8,
  "maxCacheMb": 512,
  "downloadTimeoutSeconds": 20,
  "chatMessages": true,
  "autoPlayNext": true,
  "autoAccept": true,
  "onNewSong": "queue",
  "lyricsEnabled": true,
  "lyricsShowTranslation": true,
  "lyricsPosition": "bottom",
  "lyricsScale": 1.0,
  "lyricsOpacity": 0.85,
  "lyricsShowBackground": true,
  "mentionEnabled": true,
  "mentionHighlight": true,
  "mentionHighlightSeconds": 6.0,
  "mentionBlink": true,
  "mentionHighlightColor": "gold",
  "mentionSound": true,
  "mentionSoundVolume": 0.7,
  "mentionSoundId": "cu:mention",
  "mentionAvatar": "auto",
  "webAvatarUrl": "https://littleskin.cn/avatar/player/{name}?size=96"
}
```

- `autoAccept`：`true` 有人点歌直接播放/切歌；`false` 弹窗手动确认（一次一个，处理完自动弹下一个）
  - 当前**没在播**：播放 / 拒绝
  - 当前**正在播**：立即播放（打断当前这首）/ 排队 / 拒绝
- `onNewSong`：**正在播的时候又有人点歌怎么办**（只在 `autoAccept = true` 时生效）
  - `queue`（默认）：播完本首再放，新的进队列，网页上显示「排队中」
  - `cut`：立刻停掉当前这首，把新歌插到队首（别人已经排的歌不丢，这首放完接着放）——被打断的那首按「已播完」处理，不再单独保留「已切歌」状态
  - 手动同意模式下由确认框里的「播放 / 切歌」按钮决定，这个配置不参与
- `lyricsEnabled` / `lyricsShowTranslation`：歌词 HUD 与网易云官方翻译开关
- `lyricsPosition`：`bottom` / `center` / `top`；`lyricsScale` 字号 0.75~2.0；`lyricsOpacity` 透明度 0.2~1.0
- `lyricsShowBackground`：歌词半透明底（单行当前歌词，有翻译时两行，不滚动）
- `mentionEnabled`：聊天框输入 `@` 自动补全在线玩家名（带头像）
- `mentionHighlight`：**被 @ 时高亮**——消息里 `@你的名字` 会换成醒目颜色，从消息到达算起持续 `mentionHighlightSeconds` 秒（1~30）
- `mentionBlink`：高亮期间是否闪烁（同色相明暗脉动，不会改变字宽，整行不会抖）
- `mentionHighlightColor`：`gold` / `yellow` / `aqua` / `green` / `red` / `pink`
- `mentionSound` / `mentionSoundVolume`：被 @ 时响一声，音量 0~1
- `mentionSoundId`：提示音用哪个声音 id，默认 `cu:mention`。这个 id 对应模组自己的 `assets/cu/sounds.json`，**资源包覆盖它就能换提示音**（见下）
- `mentionAvatar`：聊天栏里 `@在线玩家` 时在该行左侧画被 @ 者的头像
  - `auto`（默认）：只在检测到「聊天头像」类模组（Chat Heads 等）时才画，避免和它重复
  - `always`：总是画；`off`：不画
- `webAvatarUrl`：**网页玩家**（没装 Cu 的人）在 TAB 列表 / @ 候选里的头像模板，`{name}` 换成玩家名，默认 LittleSkin（和网页端一致）
  - 头像异步拉取，缩进 64×64 皮肤头部的区域注册成动态纹理；拉不到就回退原版默认皮肤，不会卡主线程
  - 留空或模板里没有 `{name}` 会回退默认值；想换源写 `https://mc-heads.net/avatar/{name}/64` 这类即可

#### 换掉提示音（资源包）

提示音走模组自己的声音事件 `cu:mention`，定义在 jar 里的 `assets/cu/sounds.json`。资源包覆盖同名文件即可，不用改模组：

```json
{
  "mention": {
    "subtitle": "cu.subtitle.mention",
    "sounds": [{ "name": "yourpack:mention", "volume": 1.0, "pitch": 1.0 }]
  }
}
```

把上面的内容放进资源包的 `assets/cu/sounds.json`，再把自己的 `mention.ogg` 放到 `assets/yourpack/sounds/mention.ogg` 就行（路径按 `name` 写）。
也可以只改默认音效的音量/音高，或换成任意已注册的声音 id；不想动资源包的话，直接在 `cu.json` 里改 `mentionSoundId` 也能换。

### 客户端增强

客户端（Cu）的配置页通过 **ModMenu** 打开（模组列表里点「配置」）；没装 ModMenu 不影响播放。

- **点歌模式**：自动播放/切歌 或 手动同意（弹框按钮跟着「有没有在播」变：没在播是「播放 / 拒绝」，在播是「立即播放 / 排队 / 拒绝」）
- **新歌处理**：正在播的时候又有人点歌，可选「播完再放」或「立即切歌」（见 `onNewSong`）
- **状态口径**：网页上的「播放中 / 排队中 / 已播完 / 已离线」由各客户端回报聚合而成——全服播放时按接收者分别记状态，有人在播就是播放中（多人时显示人数），没人播但还有人排队就是排队中，全部有结局才算播完。被打断的歌按「已播完」收尾，不会一直挂在「播放中」
- **人走了怎么办**：听着歌退出服务器时客户端已经发不出状态回报，由服务端在玩家断线时补一个「已离线」终态——这条歌不会永远挂在「播放中 / 排队中」
- **歌曲时间轴（默认快捷键 `=`）**：按 `=` 打开 / 收起，改键在「选项 → 控制 → Cu · 点歌台」。横轴按播放顺序铺开「正在播放 + 整条待播队列」：
  - 拖动卡片松手即时重排队列（拖到队首 = 立刻改播那首；把正在播的往后拖 = 跳过它并放回新位置，不会丢歌）
  - 卡片右上角 `×` 移出队列，移掉正在播的就接着播下一首；被移出的歌会向网页回报「已播完」（排队中的等轮到它时再回报），不会一直挂在「播放中 / 排队中」
  - 「暂停 / 继续」按钮或界面里按空格暂停：停住声卡线路并冻结歌词计时，恢复时不丢缓冲；「定位当前」把正在播的卡片拉回视野中间，滚轮 / 空白处拖动可左右浏览
  - 打开界面、切歌、有人点歌或队列变动时，自动重建列表并把正在播放的卡片居中高亮，暂停状态与已播时长同步刷新；这个界面不会暂停单人游戏
- **歌词 HUD**：单行字幕（只显示当前歌词，有官方翻译时加一行），位置/字号/透明度/翻译可配，不滚动
- **歌词来源**：不占服务端带宽——Cu 直接从 Si 下发的音频直链里抠出网易云歌曲 id（`...?id=123.mp3`），在客户端自己拉 `/api/song/lyric`（原词 + 官方翻译）；直链没有 id 时按 歌名+歌手 搜一次，带缓存
- **@ 补全**：聊天框输入 `@` 弹出带头像的在线玩家候选，方向键切换、Tab/回车确认、鼠标点击插入（匹配逻辑复用 MojiDrop）
  - 候选上限 32 个，面板按屏幕剩余高度最多显示 12 行，超出用 ↑/↓ 滚动（右上角显示 `当前/总数`），不再只给前 8 个
  - 用 ↑/↓ 翻聊天历史时面板自动让位：历史消息里的 `@玩家` 不会再触发补全把方向键吃掉，重新打字或点输入框即恢复
- **被 @ 提醒**：消息里 `@你的名字` 会高亮一段时间（可闪烁）+ 提示音，时长/颜色/音量/声音 id 都能调，配置页里还有「试听」
  - 高亮是在聊天行真正的文本来源 `GuiMessage.Line#content()` 上改的，背景、文字、命中框三趟绘制共用一份，看到的就是点得到的
  - 只认整名：`@Alex` 不会命中 `@Alexander`，也不区分大小写；名字按 MC 用户名规则只取 ASCII 字母数字下划线，所以 `@Ony你好` 这种紧跟中文的写法也能命中
  - 提示音是模组自己的声音事件 `cu:mention`，资源包覆盖 `assets/cu/sounds.json` 就能换（见上文）
- **聊天行 @ 头像**：消息里 `@在线玩家` 时，那一行左侧画出被 @ 者的头像，文字自动右移；`auto` 模式下只在装了聊天头像模组时才画，避免和它叠两层
  - 头像和文字共用同一套坐标与缩放，命中框也跟着右移，不会出现「字挪了、点击区没挪」
- **TAB 列表里的网页玩家**：没装 Cu 的网页玩家也按 `webAvatarUrl` 拉皮肤站头像，加载中先显示默认皮肤；以前这里永远是 Steve
- **与 MojiDrop 共存**：两者都混入 `ChatScreen`，但注入点错开，不会互相覆盖
  - **@ 提人**：两边都实现了，MojiDrop 把候选写进原版建议槽、Cu 是自绘头像面板，同时开会叠出两套列表。Cu 的 `CommandSuggestionsMixin` 在自绘面板激活时压掉原版列表，只保留带头像的那一套
  - **颜文字补全**：MojiDrop 的逻辑，正常可用。但它在 `onEdited` 里判断「文本以空格结尾」就发请求，而 Cu 插入 `@名字 ` 恰好以空格结尾——Cu 的 `ChatScreenMixin` 用 `rewriting` 标记 + `priority 500` 抢先取消这次回调，避免选完玩家名又弹出一批颜文字候选
  - 想彻底交给 MojiDrop 管：把 `cu.json` 的 `mentionEnabled` 设为 `false`，Cu 面板不再出现，MojiDrop 的 @ 提人恢复原样



---

## 六、网页接口（开放 API）

部署网页和外部页面用的是**同一套 JSON 接口**，`/api/*` 全部对外开放，方便自己写前端。超过 1KB 的 JSON 响应在浏览器声明 `Accept-Encoding: gzip` 时会自动压缩；WebSocket 大快照帧由网页在 `/ws?c=gzip` 协商后压缩，老页面仍收明文。

### 鉴权

三种方式，任选其一：

| 方式 | 适用场景 |
| --- | --- |
| Cookie `si_session` | 同源部署网页自己用（HttpOnly + SameSite=Lax，跨站带不出去） |
| `Authorization: Bearer <token>` | **外部页面推荐**，token 来自登录响应 |
| `?token=<token>` | 没法加请求头的场景（`<img>`、简单调试），会出现在日志里，别长期用 |

登录拿 token：

```bash
curl -s http://127.0.0.1:8765/api/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"DRa6a","password":"你的网页密码"}'
# → {"ok":true,"token":"…","tokenType":"Bearer","expiresIn":43200,"user":{…},"server":{…}}
```

之后每个请求带上 `Authorization: Bearer <token>` 即可。token 有效期跟 `sessionHours` 一致（默认 12 小时）。令牌会落盘到 `config/si/sessions.json`，**服务端重启（改配置、换 jar、重开服）不会把人踢下线**，过期条目在读写时自动清掉。`POST /api/logout` 注销当前 token。

### 跨域（CORS）

外部页面和接口不同源时，浏览器会先发 `OPTIONS` 预检。服务端已经处理：

- `OPTIONS /api/*` 回 `204`，带 `Access-Control-Allow-Methods` / `Allow-Headers`（`Authorization, Content-Type, If-None-Match`）/ `Max-Age`
- 普通响应带 `Access-Control-Allow-Origin`。默认只允许 `displayUrl` 控制台地址，额外来源要写进 `si.json` 的 `corsOrigins` / `trustedOrigins`；`trustedOriginCheck: false` 才会退回旧行为
- 回显具体来源时会带 `Vary: Origin`；`*` 时按规范不回显凭据（所以外部接入必须用 token，不能用 Cookie）
- 公网页面访问内网地址时，Chrome 的私有网络限制也一并放行

### 示例页

仓库里的 [`docs/index.html`](docs/index.html) 是一个**零依赖单文件**示例：连接测试、登录取 token、在线玩家、搜歌点歌、直链点歌、记录轮询、发消息、游戏内对话、请求日志（含「复制为 curl」）。双击打开、丢到自己服务器、或部署到 GitHub Pages 都能用。

- 地址栏支持预填：`index.html?api=http://mc.example.com:8765`，页面内不再提供修改服务地址的输入框
- token、用户名存在浏览器 `localStorage`，换页面不用重新登录
- 想改成自己的样子，直接改 CSS/JS 就行——页面里每个请求都是独立的 `fetch`，没有框架依赖

**部署到 GitHub Pages 要注意两点**（跟静态托管本身无关，是浏览器的规矩）：

1. **混合内容**：Pages 是 HTTPS，如果点歌台还是 `http://`，浏览器会直接拦掉请求。要么给点歌台套一层 TLS（Nginx/Caddy 反代、Cloudflare Tunnel 都行），要么把页面放在 HTTP 环境里用。
2. **私有网络**：HTTPS 的公网页面访问 `192.168.x.x` 这类内网地址会被 Chrome 的 Private Network Access 拦。要么走公网域名，要么本机/内网打开页面。

Pages 开法：仓库 Settings → Pages → Source 选 `Deploy from a branch`，分支 `main`、目录 `/docs`，保存后访问 `https://<用户名>.github.io/CS/`。记得把 `https://<用户名>.github.io` 加进 `corsOrigins` 和 `trustedOrigins`，默认只信任控制台地址。

### 接口表

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/health` | 连通性探测，**不需要登录**，返回服务器名/在线数/支持的鉴权方式 |
| POST | `/api/login` | `{username, password}`，响应含 `token` |
| POST | `/api/logout` | 退出（注销当前 token） |
| GET | `/api/me` | 登录状态 + 服务器信息 |
| POST | `/api/password` | `{oldPassword, newPassword}` 改密码 |
| GET | `/api/netease/status` | 网易云绑定状态 |
| POST | `/api/netease/login` | `{phone, password}` 登录网易云 |
| POST | `/api/netease/qr` | 申请扫码登录的二维码（返回 base64 PNG） |
| GET | `/api/netease/qr/poll?key=` | 轮询扫码状态（WAITING/SCANNED/CONFIRMED/EXPIRED） |
| POST | `/api/netease/cookie` | `{musicU}` 用 Cookie 绑定（兜底） |
| POST | `/api/netease/logout` | 解除绑定 |
| GET | `/api/players` | 在线玩家（含是否装了 Cu） |
| GET | `/api/search?q=` | 搜索网易云 |
| GET | `/api/playlists?q=&limit=` | 搜歌单（`limit` 1~50，默认 20） |
| GET | `/api/playlist?id=&limit=` | 歌单详情，含前 `limit` 首（1~500，默认 100） |
| GET | `/api/liked?limit=&offset=` | 我喜欢的音乐，**需要先绑定网易云**（`limit` 1~200，默认 100） |
| POST | `/api/request` | `{id, name, artist, url, target}`，`target` 为玩家名或 `__all__` |
| GET | `/api/entries` | 最近点歌与状态 |
| POST | `/api/message` | `{target, text}` 发消息给玩家或全服，进游戏聊天栏 |
| GET | `/api/chat` | 游戏内对话（玩家发言 + 网页消息），带来源标记 |
| GET | `/api/events?since=&limit=&types=` | 事件流：聊天/进服/离服/死亡/命令，每条带时间戳 |

`target` 的取值：玩家名 / `__all__`（全服，需 `allowBroadcast`）/ `self` 或留空（自己）。

### 事件流

`/api/events` 把「聊天之外还发生了什么」也吐出来，一条一个事件：

```json
{
  "ok": true,
  "latest": 128,
  "enabled": true,
  "recorded": ["chat", "web", "join", "quit", "death", "command"],
  "events": [
    { "id": 128, "at": 1763175123000, "time": "11:12:03", "type": "quit",  "player": "Steve", "text": "离开了服务器" },
    { "id": 127, "at": 1763175099000, "time": "11:10:59", "type": "web",   "player": "DRa6a", "text": "这是网页发来的测试消息" },
    { "id": 126, "at": 1763174885000, "time": "11:08:45", "type": "death", "player": "Alex",  "text": "被 僵尸 击杀", "detail": "mob" },
    { "id": 125, "at": 1763174790000, "time": "11:06:30", "type": "command","player": "DRa6a","text": "/gamemode creative", "detail": "player" },
    { "id": 124, "at": 1763174642000, "time": "11:04:02", "type": "chat",  "player": "Alex",  "text": "有人来挖矿吗" }
  ]
}
```

- `at` 是毫秒时间戳，`time` 是服务端时区的 `HH:mm:ss`，前端想自己格式化就用 `at`
- `since` 只回 `id` 更大的事件，把响应里的 `latest` 存下来当下次的 `since`，轮询就只传增量
- `types` 用逗号分隔筛选，如 `?types=chat,death`；不传就是全部
- `detail`：命令的来源（`player` / `server`）、死亡的伤害类型 id（`mob` / `player` …），不一定有
- 哪些类型会被记录由 `si.json` 的 `eventTypes` 决定，关掉的类型不会出现，`recorded` 里能看到实际开启的

内置网页的「游戏内对话」还是只看聊天；事件流目前只走接口，想显示在页面上自己加一段就行。

### 歌单与我喜欢的

- `GET /api/playlists?q=周杰伦` → `{playlists:[{id,name,cover,trackCount,creator,playCount,description}]}`
- `GET /api/playlist?id=3778678` → `{playlist:{…}, songs:[…]}`，`songs` 的字段和 `/api/search` 完全一致（含 `state` 可播状态和 `url`），拿到就能直接 `POST /api/request`
- `GET /api/liked?limit=100&offset=0` → `{songs:[…], offset, limit}`，只对**已绑定网易云**的账号有效，没绑定返回 `400` 和中文提示

两个接口都有 5 分钟缓存（我喜欢的 1 分钟），刚点赞的歌曲稍等一下就能看到。

### 错误格式

失败时 HTTP 状态码和 JSON 一起给：

```json
{ "ok": false, "error": "玩家 Alex 不在线" }
```

`400` 参数不对 / 目标不在线、`401` 未登录或 token 过期、`403` 功能被关掉、`405` 方法不对、`429` 冷却中、`502` 网易云那边失败、`5xx` 服务端异常。

`/api/players`、`/api/entries`、`/api/chat` 带 `ETag`，内容没变回 `304`——轮询时把上一次的 `ETag` 塞进 `If-None-Match` 就能省流量。

---

## 七、实现要点

**账号**
- PBKDF2-HMAC-SHA256，16 字节随机盐，15 万次迭代，存 `config/si/accounts.json`
- 网页会话：24 字节随机 token，HttpOnly + SameSite=Lax Cookie，内存态，服务端重启失效
- 聊天框密码：`ServerMessageEvents.ALLOW_CHAT_MESSAGE` 在 `PlayerList.broadcastChatMessage` 头部拦截，广播和日志（都在该方法内部）都不会执行，所以密码不会进聊天记录也不会写进 `logs/latest.log`；5 分钟超时

**点歌**
- 点歌前对音频直链发 `Range: bytes=0-2047` 并跟随 302，校验 `Content-Type` 是音频，坏链接当场报错
- 目标玩家必须在线且装了 Cu；点歌人可以在线也可以是手机网页
- 冷却按账号算，默认 8 秒

**消息 / 游戏内对话**
- 网页发的消息走服务端线程（`server.executeIfPossible`）推到目标玩家的聊天栏，格式贴原版聊天：`[Web] <名字> 内容`
- 游戏里玩家说的话通过 `ServerMessageEvents.CHAT_MESSAGE` 记进同一张表（`ChatService` 环形缓冲，200 行），
  网页用它渲染「游戏内对话」；`source` 字段区分 `game` / `web`，网页上网页来的那几条带 `WEB` 标记
- 密码设置走的是 `ALLOW_CHAT_MESSAGE` 且返回 `false`，那条消息不会触发 `CHAT_MESSAGE`，**密码不会进聊天记录**
- 网页侧每条带 littleskin 头像（复用 `si.json` 的 `avatarUrl` 模板），显示成 `<名字> 内容`，自己的名字高亮
- 输入先过一遍清洗：换行/制表符变空格、去掉控制字符、压连续空格、超过 120 字截断
- 冷却 3 秒（按账号）；目标已离线时只记一行 `消息没能送达` 日志
- 聊天记录只在内存里，重启清空

**网易云账号**
- **扫码登录（推荐）**：`/api/login/qrcode/unikey` 拿 key，服务端用 zxing 生成二维码 PNG 内联返回，前端每 2 秒轮询 `/api/login/qrcode/client/login`，803 时从 `Set-Cookie` 取出 `MUSIC_U`
- 手机号登录走网易云 `weapi`：请求体做两次 AES-CBC + 一次 RSA 加密（纯 JDK 实现，无第三方库），换来 `MUSIC_U` Cookie
- 风控拦截时（`code 10004`/`8810`）提示改用扫码或粘贴 Cookie，`/api/nuser/account/get` 会先校验 Cookie 有效才保存
- 绑定后搜索带 Cookie，播放地址改走 `/api/song/enhance/player/url/v1`，能拿到 VIP 歌曲真实音频；没绑定就退回免费外链
- 登录态存 `config/si/netease.json`，只存 Cookie 不存密码

**客户端播放（卡顿相关）**
- 三个线程各司其职：`Cu-Audio` 解码+写声卡、`Cu-Download`（最低优先级）提前下下一首、渲染线程只从队列里取「发状态包 / 压背景音乐」这类微任务
- 下载与解码全程不碰渲染线程；缓存命中直接播
- 开播后立刻预取队列里的下一首，切歌不断档
- 播放时把 `MUSIC` 声道音量临时置 0 并停掉 `MusicManager`，播完恢复——**替代游戏背景音乐**
- 500ms 淡入防爆音；MP3 走 jlayer，WAV 走 JDK 内置解码
- 解码线程复用同一块 PCM 缓冲（原来是每帧 new 一次，约 38 帧/秒），播放时的垃圾产生量降到接近 0

**性能**
- 网页线程池按需扩容（4 → 8~64），搜歌 / 探测这类阻塞外网请求不会再把 3 秒一次的轮询接口一起堵住
- 静态资源启动时预压 gzip（`app.css` / `app.js` 各压到三分之一左右），带 ETag，内容没变直接 304
- `/api/entries`、`/api/players` 带 ETag：网页每 3 秒轮询，绝大多数请求只回 304 空响应；前端发现内容没变也不重绘列表
- 网易云接口三层 LRU 缓存：搜索 5 分钟、播放地址 3 分钟、可播探测 3 分钟——搜索结果里点歌能直接复用刚解析好的地址，省一次外网往返
- 客户端缓存目录 30 秒最多清理一次；预取表在每首播完时回收，不会越滚越大
- 前端边打字边搜只认最后一次响应，慢的旧请求回来直接丢弃
- 网页视觉层的 GPU 开销：极光光斑原来带 `scale()` 动画，带 `filter: blur()` 的元素一缩放就要每帧重算一次 72px 高斯模糊；改成纯 `translate3d` 后合成器直接搬运现成纹理。`backdrop-filter` 从 26px 降到 14px，`background-attachment: fixed` 的整页背景重绘改成固定定位的 `.aurora` 层（`contain: paint`），页面滚动的重绘面积从整页降到零
- 前端自带帧率探测：开页面后量 1.2 秒，平均低于 45fps 就给 `<html>` 挂 `perf-lite`，自动关掉毛玻璃和光斑动画（触屏设备与 `prefers-reduced-motion` 直接走这一档）
- 客户端每帧路径：歌词 HUD 只在「换行」时才构建 `FormattedCharSequence` 并量文字宽度，绘制时走 `text()` 而不是 `centeredText()`（后者每次调用都会重新取 visual order、重新测量宽度，等于每帧白算两遍）；缓存命中时每帧只剩两次纯文本绘制 + 一次 `fill`。`AudioEngine.tick()` 只轮询一个空队列——整条渲染线程路径没有 I/O、没有锁等待
- 音频输出线路跨歌曲复用：`SourceDataLine` 原来每首歌 `open`/`close` 一次，Windows 上要几十毫秒，还会反复申请/释放音频设备；现在格式不变就沿用同一条，停止播放只 `flush()` 丢弃缓冲，切歌更快也更不容易让游戏音频抖一下
- 歌词缓存改成 LRU，上限 64 首（原来是无上限 `ConcurrentHashMap`，长时间挂机听过几百首后内存只涨不降）；快速连切歌时，排队中的旧请求会在真正发起网络请求前直接返回，不再让后面的歌排在没人要的请求后面

**运行时占用（常驻开销）**
- 网页线程池核心线程也允许 60 秒回收，没人访问网页时线程数会归零，不白占栈内存
- 内网地址缓存 60 秒：`NetworkInterface.getNetworkInterfaces()` 是系统调用，实测一次约 **1.8ms**，原来每次刷新页面（`/api/me`）都要跑一遍
- 在线玩家按名字查改成小写索引表，`O(n)` 扫描 → `O(1)`，点歌路径上不再每次遍历在线列表
- 登录不再在请求里整份重写 `accounts.json`：`lastLogin` 只改内存，合并 2 秒后由后台线程落盘
- HTTP 请求成功路径不再 `disconnect()`（那会直接关 socket），连接留给 keep-alive 池复用
- 背景音乐压制从每 tick（20 次/秒）降到 5 次/秒，渲染线程上的固定开销更小
- 空闲时没有轮询线程：`Cu-Audio` / `Cu-Download` 都阻塞在队列上，不占 CPU

---

## 八、已知限制

- 网易云外链只对**免费歌曲**有效，VIP/独家会 404，模组会在点歌时就提示失败
- 网易云接口非官方公开 API，可能失效；网页有「用直链点歌」兜底，任何 http/https 音频都能播
- 网页是 http，公网建议用 Nginx/Caddy 反代加 TLS
- 音频输出是独占的 JavaSound 设备，和别的播放器同时放会互相干扰

---

## 九、构建

```bash
cd si && ./gradlew build     # si/build/libs/si-2.0.0.jar
cd cu && ./gradlew build     # cu/build/libs/cu-2.0.0.jar
```

需要 Gradle 9.8+（Loom 1.19 要求）。调试：`./gradlew runServer` / `./gradlew runClient`。

---

## 十、继续加功能

这是个会长期迭代的定制模组，加东西的位置基本固定：

| 想加什么 | 改哪里 |
| --- | --- |
| 新的网页接口 | `si/.../web/WebServer.java` 的 `handleApi` switch + 一个 `apiXxx` 方法 |
| 新的服务端 ↔ 客户端消息 | 两边各一份 `Packets.java`（`a6a/dr/si/net` 和 `a6a/dr/cu/net`）加 record + `StreamCodec`，再在 `register()` 里注册 |
| 新的游戏内指令 | `si/.../command/SiCommand.java` |
| 新的配置项 | `si/.../SiConfig.java` 加字段（`normalize()` 里补默认值），`/si.json` 自动出现 |
| 播放行为（淡入、循环、跳转…） | `cu/.../audio/AudioEngine.java` |
| 队列排序 / 移除 / 暂停 | `cu/.../audio/AudioEngine.java` 的 `tracks()` / `reorder()` / `remove()` / `setPaused()`，界面按 `revision()` 增量刷新 |
| 客户端快捷键 / 游戏内界面 | `cu/.../input/CuKeys.java`（注册）+ `cu/.../timeline/TimelineScreen.java`（时间轴） |
| 网页样式 / 交互 | `si/src/main/resources/assets/si/web/`（改完记得把 `index.html` 里的 `?v=` 版本号 +1，否则浏览器吃缓存） |

约定：

- 协议字段改动要**两边同时改**，否则客户端会解包失败（`readUtf` 长度对不上会直接抛异常）
- 网页资源是编译进 jar 的（`assets/si/web/`），改完必须重新 `build` 并重启服务端才生效
- 存档数据都在 `config/si/`：`accounts.json`（账号）、`netease.json`（网易云登录态）

---

## 关于 AI 开发

**本项目是 AI 辅助开发的产物。**

- **人类作者**：提出需求、确定技术方向、搭建测试环境、实际运行验收、决定取舍
- **AI 工具**：承担绝大部分具体编码——两个模组的 Java 实现、内嵌网页的前后端、构建脚本调整、问题排查与本文档撰写，均由 AI 编程工具（WorkBuddy 等）生成并按反馈反复迭代

因此请注意：

- 代码以「能跑、能维护」为目标，**未经过传统意义上的逐行人工评审**，可能存在未被发现的问题
- 涉及账号、密码、Cookie（网易云登录态）的部分请自行审查后再用于公网环境
- 遇到问题时，欢迎直接看源码——注释密度较高，大部分设计取舍都写在注释和本文档里

如果这一点不符合你的使用场景（例如需要严格审计的商业项目），请谨慎采用。

---

## 许可

**MIT License** —— 完整条款见 [LICENSE](LICENSE)。

```
Copyright (c) 2026 DRa6a
```

可以自由使用、修改、分发，包括商用；保留版权声明和许可声明即可，作者不为使用后果负责。
