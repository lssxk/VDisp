#!/usr/bin/env bash
# 一键构建三者（骨架）
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
bash "$ROOT/daemon/build.sh"
bash "$ROOT/plugin/build.sh"
bash "$ROOT/app/build.sh"
echo "[all] done"
