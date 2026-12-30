#!/usr/bin/env bash
# 构建 daemon dex（v2）
# 依赖：~/vdisp/tc/pf/android-35/android.jar, ~/vdisp/tc/bt/android-14/d8, OpenJDK
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TC="${TC:-$HOME/vdisp/tc}"
AJAR="$TC/pf/android-35/android.jar"
D8="$TC/bt/android-14/d8"
OUT="$ROOT/daemon/build"

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"

javac -source 8 -target 8 -nowarn \
  -bootclasspath "$AJAR" -classpath "$AJAR" \
  -d "$OUT/classes" \
  $(find "$ROOT/shared/src" "$ROOT/daemon/src" -name '*.java')

"$D8" --min-api 30 --lib "$AJAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

cp "$OUT/dex/classes.dex" "$OUT/vdisp.dex"
echo "[daemon] built: $OUT/vdisp.dex"
