#!/usr/bin/env bash
# 构建 App APK（骨架）
# 依赖：aapt2 / apksigner / zipalign（build-tools 34）、android.jar（platform 35）、OpenJDK
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TC="${TC:-$HOME/vdisp/tc}"
AJAR="$TC/pf/android-35/android.jar"
BT="$TC/bt/android-14"
AAPT2="${AAPT2:-$(command -v aapt2 || true)}"
if [ -z "$AAPT2" ] && [ -x /usr/local/bin/aapt2 ]; then AAPT2=/usr/local/bin/aapt2; fi
if [ -z "$AAPT2" ]; then echo "[app] aapt2 not found"; exit 1; fi
OUT="$ROOT/app/build"
LIBS="$ROOT/app/libs"
SJARS="$LIBS/shizuku-api-13.0.0.jar:$LIBS/shizuku-provider-13.0.0.jar:$LIBS/shizuku-aidl-13.0.0.jar:$LIBS/shizuku-shared-13.0.0.jar"
KS="${KS:-$ROOT/app/keystore/debug.jks}"
KS_PASS="${KS_PASS:-android}"

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/res" "$ROOT/app/keystore"

# 0.1) 把 daemon 打进 APK assets（vdisp.dex + vdisp_start.sh）→ 换设备也能用，不依赖 /sdcard 固定目录
DEX_SRC="$ROOT/daemon/build/vdisp.dex"
if [ ! -f "$DEX_SRC" ]; then
  echo "[app] daemon dex not found: $DEX_SRC (run: bash daemon/build.sh)"; exit 1
fi
if [ ! -f "$ROOT/app/assets/vdisp_start.sh" ]; then
  echo "[app] missing $ROOT/app/assets/vdisp_start.sh"; exit 1
fi
mkdir -p "$ROOT/app/assets"
cp "$DEX_SRC" "$ROOT/app/assets/vdisp.dex"

# 0) debug keystore（仅当不存在时生成）
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias debug -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=VDisp Debug, O=VDisp, C=CN"
fi

# 1) 资源编译 + 链接（生成 R.java 与无 dex 的 APK）
"$AAPT2" compile --dir "$ROOT/app/res" -o "$OUT/res/res.zip"
"$AAPT2" link -o "$OUT/base.apk" -I "$AJAR" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  --java "$OUT/classes" \
  -A "$ROOT/app/assets" \
  --min-sdk-version 30 --target-sdk-version 35 \
  "$OUT/res/res.zip"

# 2) 编译 Java（包含 aapt2 生成的 R.java）
javac -source 8 -target 8 -nowarn \
  -bootclasspath "$AJAR" -classpath "$AJAR:$SJARS" \
  -d "$OUT/classes" \
  $(find "$ROOT/shared/src" "$ROOT/app/src" -name '*.java') $(find "$OUT/classes" -name 'R.java')

# 3) dex
"$BT/d8" --min-api 30 --lib "$AJAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') \
  "$LIBS/shizuku-api-13.0.0.jar" "$LIBS/shizuku-provider-13.0.0.jar" \
  "$LIBS/shizuku-aidl-13.0.0.jar" "$LIBS/shizuku-shared-13.0.0.jar"

# 4) 打包 + 对齐（可选）+ 签名
cd "$OUT/dex"
zip -q -u "$OUT/base.apk" classes.dex
cd "$ROOT"
SIGN_IN="$OUT/base.apk"
if "$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk" >/dev/null 2>&1; then
  SIGN_IN="$OUT/aligned.apk"
else
  echo "[app] zipalign unavailable (x86_64?), skipped"
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT/vdisp-app.apk" "$SIGN_IN"
echo "[app] built: $OUT/vdisp-app.apk"
