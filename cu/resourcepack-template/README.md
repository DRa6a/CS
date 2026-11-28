# Cu 提示音覆盖模板

这是一个可直接复制使用的 Minecraft 资源包模板，用来替换 Cu 客户端「被 @」时的提示音。

## 使用方法

1. 把本目录复制到别处（例如 `.minecraft/resourcepacks/cu-mention/`）。
2. 用任意音频编辑软件制作一个短音效，导出为 `.wav` 或 `.ogg`。
3. 用你的音频文件替换 `assets/cu/sounds/mention.wav`。如果换成 ogg，请把 `assets/cu/sounds.json`
   里的 `"name": "cu:mention"` 保持原名不变（文件名需与 sounds.json 中的名字一致，扩展名可换）。
4. 把整个文件夹打包成 zip（zip 第一层就要能看到 `pack.mcmeta`），在游戏「选项 → 资源包」中启用。

`pack.mcmeta` 的 `pack_format: 64` 对应 Minecraft 26.2；若用于其它版本，按该版本的资源包格式号修改即可。

## 说明

- 游戏内也可以到「点歌台 · 设置 → 聊天 @ 增强」里修改「提示音 id」指向其它已注册音效（含原版音效）。
- 本目录下的 wav 与模组内置的是同一份：0.22 秒的 A 大调三和弦，快速起音 + 指数衰减。
