#!/usr/bin/env python3
"""把仓库根目录 web/ 打包成服务端可下载的 si-web.zip。

用法：python tools/pack-web.py [输出路径]   （默认 dist/si-web.zip）
打包后在 dist/ 下会同时生成 si-web.zip.sha256，服务端开服时可用它做
「不下载整包就能判断版本是否变化」的哈希探测。
"""
from __future__ import annotations

import hashlib
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "web"
OUT = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT / "dist" / "si-web.zip"

if not (SRC / "index.html").is_file():
    raise SystemExit(f"找不到网页源码：{SRC}/index.html")

OUT.parent.mkdir(parents=True, exist_ok=True)
files = sorted(p for p in SRC.rglob("*") if p.is_file())
with ZipFile(OUT, "w", ZIP_DEFLATED, compresslevel=9) as zf:
    for path in files:
        zf.write(path, path.relative_to(SRC).as_posix())

digest = hashlib.sha256(OUT.read_bytes()).hexdigest()
Path(str(OUT) + ".sha256").write_text(digest + "\n", encoding="utf-8")
print(f"[pack-web] {OUT}  {len(files)} 个文件  {OUT.stat().st_size} 字节")
print(f"[pack-web] SHA-256={digest}（已写入 {OUT}.sha256）")
