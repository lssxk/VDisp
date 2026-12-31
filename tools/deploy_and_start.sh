#!/system/bin/sh
# Run as the Android shell (uid 2000) to deploy and start the daemon.
#
# Usage (adb shell):
#   sh deploy_and_start.sh        # push dex + start in background (+ try enable a11y)
#   sh deploy_and_start.sh a11y   # 尝试用 shell 自动开启 App 无障碍服务（受限设置放行 + 合并写 settings）
#   sh deploy_and_start.sh stop   # stop
#   sh deploy_and_start.sh status # show status
#
# Put vdisp.dex and vdisp_start.sh next to this script first
# (e.g. adb push daemon/build/vdisp.dex app/assets/vdisp_start.sh /data/local/tmp/).

HERE="$(cd "$(dirname "$0")" && pwd)"
DEX_DST=/data/local/tmp/vdisp.dex
START_DST=/data/local/tmp/vdisp_start.sh
LOG=/data/local/tmp/vdisp.log
PIDF=/data/local/tmp/vdisp.pid

# v3.2.3：pid 会被系统循环复用（只看 /proc/<pid> 存在会把无关进程误判为 daemon，kill 也会误杀）。
# “daemon 在跑”必须同时校验 /proc/<pid>/cmdline 里是 com.vdisp.Daemon。
is_daemon_pid() {
  [ -n "$1" ] && [ -d "/proc/$1" ] && tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q 'com.vdisp.Daemon'
}

# v3.2.4：尝试用 shell（uid 2000）自动给 App 开启无障碍服务（参考 CodexGo SolRomAdapter 的做法）：
#   1) cmd appops set <pkg> ACCESS_RESTRICTED_SETTINGS allow —— Android 13+「受限设置」放行
#   2) settings get 现有 enabled_accessibility_services，和本服务合并（保留用户已有的服务，不覆盖）
#   3) settings put ... 并回读校验；被 ROM 拦截则提示手动开启
A11Y_PKG=com.vdisp.app
A11Y_COMP="$A11Y_PKG/$A11Y_PKG.VdAccessibilityService"
try_grant_a11y() {
  cmd appops set "$A11Y_PKG" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1
  cur="$(settings get secure enabled_accessibility_services 2>/dev/null)"
  [ "$cur" = "null" ] && cur=""
  merged=""
  oldifs="$IFS"; IFS=':'
  for s in $cur; do
    [ -z "$s" ] && continue
    case "$s" in "$A11Y_PKG/"*) continue ;; esac
    if [ -z "$merged" ]; then merged="$s"; else merged="$merged:$s"; fi
  done
  IFS="$oldifs"
  if [ -z "$merged" ]; then merged="$A11Y_COMP"; else merged="$merged:$A11Y_COMP"; fi
  settings put secure enabled_accessibility_services "$merged" 2>/dev/null
  settings put secure accessibility_enabled 1 2>/dev/null
  sleep 1
  now="$(settings get secure enabled_accessibility_services 2>/dev/null)"
  case "$now" in
    *"$A11Y_PKG/"*)
      echo "a11y: enabled ($A11Y_COMP)"
      return 0
      ;;
  esac
  echo "a11y: auto-grant blocked by system (now=$now)"
  echo "  请在 系统设置 → 无障碍 → 已下载的服务 → VDisp 无障碍输入 手动开启；"
  echo "  部分 ROM（如 vivo/小米）需先在开发者选项开启「USB 调试（安全设置）」后重试。"
  return 1
}

case "$1" in
  a11y)
    try_grant_a11y
    exit $?
    ;;
  stop)
    if [ -f "$PIDF" ]; then
      p="$(cat $PIDF)"
      if is_daemon_pid "$p"; then kill "$p" 2>/dev/null; fi
      rm -f "$PIDF"
    fi
    echo stopped
    exit 0
    ;;
  status)
    if [ -f "$PIDF" ]; then
      p="$(cat $PIDF)"
      if is_daemon_pid "$p"; then echo "running pid=$p"; else echo "not running (stale pid=$p)"; fi
    else
      echo "no pid file"
    fi
    cat /data/local/tmp/vdisp_state.json 2>/dev/null
    echo
    exit 0
    ;;
esac

# v3.2.6：dex / 启动脚本默认使用已安装 APK 携带的（assets/vdisp.dex、assets/vdisp_start.sh）；
# 解不出来时用脚本同目录的文件兜底。
APK="$(pm path com.vdisp.app 2>/dev/null | head -1 | sed 's/^package://')"
FROM_APK=0
if [ -n "$APK" ] && [ -s "$APK" ]; then
  if unzip -p "$APK" assets/vdisp.dex > "$DEX_DST.new" 2>/dev/null && [ -s "$DEX_DST.new" ]; then
    mv -f "$DEX_DST.new" "$DEX_DST" && FROM_APK=1
    unzip -p "$APK" assets/vdisp_start.sh > "$START_DST.new" 2>/dev/null \
      && [ -s "$START_DST.new" ] && mv -f "$START_DST.new" "$START_DST"
  fi
fi
if [ "$FROM_APK" != "1" ]; then
  cp "$HERE/vdisp.dex" "$DEX_DST" || exit 1
fi
[ -s "$START_DST" ] || cp "$HERE/vdisp_start.sh" "$START_DST" || exit 1
chmod 755 "$START_DST"

if is_daemon_pid "$(cat $PIDF 2>/dev/null)"; then
  echo "already running pid=$(cat $PIDF)"
  exit 0
fi

setsid "$START_DST" --w=1080 --h=2400 --dpi=480 > "$LOG" 2>&1 < /dev/null &
echo $! > "$PIDF"
sleep 3
echo "--- log ---"
tail -8 "$LOG"
echo "--- pid ---"
cat "$PIDF"
echo "--- a11y ---"
try_grant_a11y || true
