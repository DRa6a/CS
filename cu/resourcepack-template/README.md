# Cu 提示音覆盖模板

这是一个可直接复制使用的 Minecraft 资源包模板，用来替换 Cu 客户端「被 @」时的提示音。

## 使用方法

1. 把本目录复制到别处（例如 `.minecraft/resourcepacks/cu-mention/`）。
2. 用任意音频编辑软件制作一个短音效，**必须导出为 `.ogg`（Ogg Vorbis）**。
   游戏只加载 `assets/cu/sounds/<名字>.ogg`，放 `.wav` 会报
   `File cu:sounds/mention.ogg does not exist`，提示音就是空的。
3. 用你的音频文件替换 `assets/cu/sounds/mention.ogg`，`assets/cu/sounds.json` 里的
   `"name": "cu:mention"` 保持原名不变即可。
4. 把整个文件夹打包成 zip（zip 第一层就要能看到 `pack.mcmeta`），在游戏「选项 → 资源包」中启用。

`pack.mcmeta` 的 `pack_format: 64` 对应 Minecraft 26.2；若用于其它版本，按该版本的资源包格式号修改即可。

## 说明

- 游戏内也可以到「点歌台 · 设置 → 聊天 @ 增强」里修改「提示音 id」指向其它已注册音效（含原版音效）。
- 本目录下的 `mention.ogg` 与模组内置的是同一份，已做峰值归一化（-0.2 dBFS）。
- `RPReplay_Final1795932435.ogg` 是这份提示音的原始录音，保留作素材；游戏只会加载
  `mention.ogg`，换音时替换后者即可。
