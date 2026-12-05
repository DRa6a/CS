#!/usr/bin/env python3
"""把 web/ 打包成一个可直接用于 pageDownloadUrl 的主题包。

用法：
  python tools/pack-theme.py default --name "默认主题" \
      --repo DRa6a/CS --branch main

产物（themes/<id>/）：
  si-web.zip          网页压缩包
  si-web.zip.sha256   压缩包 SHA-256（服务端用它做「不下载整包」探测）
  theme.json          主题元数据（id/名称/版本/下载地址/哈希）
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
from datetime import date
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "web"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("theme_id", help="主题 id，例如 default")
    parser.add_argument("--name", default="", help="显示名称")
    parser.add_argument("--version", default="", help="主题版本，默认读 gradle.properties")
    parser.add_argument("--author", default="DRa6a")
    parser.add_argument("--description", default="")
    parser.add_argument("--repo", default="DRa6a/CS", help="GitHub owner/repo")
    parser.add_argument("--branch", default="main")
    args = parser.parse_args()

    if not (SRC / "index.html").is_file():
        raise SystemExit(f"找不到网页源码：{SRC}/index.html")

    version = args.version
    if not version:
        props = ROOT / "si" / "gradle.properties"
        for line in props.read_text(encoding="utf-8").splitlines():
            if line.startswith("version=") or line.startswith("mod_version="):
                version = line.split("=", 1)[1].strip()
                break

    out_dir = ROOT / "themes" / args.theme_id
    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / "si-web.zip"
    files = sorted(p for p in SRC.rglob("*") if p.is_file())
    with ZipFile(zip_path, "w", ZIP_DEFLATED, compresslevel=9) as zf:
        for path in files:
            zf.write(path, path.relative_to(SRC).as_posix())

    digest = hashlib.sha256(zip_path.read_bytes()).hexdigest()
    (out_dir / "si-web.zip.sha256").write_text(digest + "\n", encoding="utf-8")

    base = f"https://raw.githubusercontent.com/{args.repo}/{args.branch}/themes/{args.theme_id}"
    meta = {
        "id": args.theme_id,
        "name": args.name or args.theme_id,
        "version": version,
        "author": args.author,
        "description": args.description,
        "entry": "index.html",
        "files": len(files),
        "size": zip_path.stat().st_size,
        "sha256": digest,
        "download": base + "/si-web.zip",
        "checksum": base + "/si-web.zip.sha256",
        "updatedAt": date.today().isoformat(),
    }
    (out_dir / "theme.json").write_text(
        json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"[pack-theme] {zip_path}  {len(files)} 个文件  {meta['size']} 字节")
    print(f"[pack-theme] SHA-256={digest}")
    print(f"[pack-theme] download={meta['download']}")


if __name__ == "__main__":
    main()
