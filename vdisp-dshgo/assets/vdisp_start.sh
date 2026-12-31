#!/system/bin/sh
# VDisp daemon 启动脚本（M1）
#
# 背景：Operit 的内置 Android system shell 的 env 极简（只有 HOME/PATH/TMPDIR），
# 直接跑 app_process 会报 "ANDROID_DATA environment variable unset"；
# 补了 ANDROID_DATA 之后还会因 BOOTCLASSPATH / DEX2OATBOOTCLASSPATH 为空而
# ART abort（Check failed: !location.empty()）。
# 所以这里从同机任意一个 shell(uid 2000) 进程的 /proc/<pid>/environ 抄一份完整环境。
#
# 用法：
#   vdisp_start.sh [--w=1080 --h=2400 --dpi=480 --name=vdisp --port=18500 --fport=18501]
# 前台运行；要常驻请用 setsid ... &（普通 nohup 在 android_shell 等环境命令结束后会被回收）

DEX="${VDISP_DEX:-/data/local/tmp/vdisp.dex}"
ENVFILE="${VDISP_ENVFILE:-/data/local/tmp/vdisp_env.sh}"

# 1) 环境变量：优先用已有快照，否则现场从 shell 进程抄
if [ ! -s "$ENVFILE" ]; then
  for p in /proc/[0-9]*; do
    pid="${p#/proc/}"
    [ -r "$p/environ" ] || continue
    uid=$(awk '/^Uid:/{print $2}' "$p/status" 2>/dev/null)
    [ "$uid" = "2000" ] || continue
    if tr '\0' '\n' < "$p/environ" 2>/dev/null | grep -q '^BOOTCLASSPATH='; then
      tr '\0' '\n' < "$p/environ" \
        | grep -E '^(ANDROID_ROOT|ANDROID_DATA|ANDROID_ART_ROOT|ANDROID_I18N_ROOT|ANDROID_TZDATA_ROOT|ANDROID_ASSETS|ANDROID_STORAGE|ASEC_MOUNTPOINT|BOOTCLASSPATH|DEX2OATBOOTCLASSPATH|STANDALONE_SYSTEMSERVER_JARS|SYSTEMSERVERCLASSPATH|EXTERNAL_STORAGE|DOWNLOAD_CACHE|MEMTAG_OPTIONS|PATH|TMPDIR)=' \
        | awk -F= '{k=$1; sub(/^[^=]*=/,""); printf "export %s=\x27%s\x27\n", k, $0}' \
        > "$ENVFILE"
      break
    fi
  done
fi

if [ -s "$ENVFILE" ]; then
  . "$ENVFILE"
else
  # 兜底：至少给上这些，能过 ART 初始化（若仍失败请用完整快照）
  export ANDROID_ROOT=/system
  export ANDROID_DATA=/data
  export ANDROID_ART_ROOT=/apex/com.android.art
  export ANDROID_I18N_ROOT=/apex/com.android.i18n
  export ANDROID_TZDATA_ROOT=/apex/com.android.tzdata
fi

export CLASSPATH="$DEX"
exec /system/bin/app_process /system/bin com.vdisp.Daemon "$@"
