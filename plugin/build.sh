#!/usr/bin/env bash
# 打包 ToolPkg 插件（骨架）：zip → build/vdisp_bridge.toolpkg
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/plugin/build"
mkdir -p "$OUT"
rm -f "$OUT/vdisp_bridge.toolpkg"
cd "$ROOT/plugin"
zip -q -r "$OUT/vdisp_bridge.toolpkg" manifest.json main.js packages
echo "[plugin] built: $OUT/vdisp_bridge.toolpkg"
