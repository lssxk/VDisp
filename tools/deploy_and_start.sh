#!/system/bin/sh
# Run as the Android shell (uid 2000) to deploy and start the daemon.
#
# Usage (adb shell):
#   sh deploy_and_start.sh        # push dex + start in background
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

case "$1" in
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

cp "$HERE/vdisp.dex" "$DEX_DST" || exit 1
cp "$HERE/vdisp_start.sh" "$START_DST" || exit 1
chmod 755 "$START_DST"

if is_daemon_pid "$(cat $PIDF 2>/dev/null)"; then
  echo "already running pid=$(cat $PIDF)"
  exit 0
fi

nohup "$START_DST" --w=1080 --h=2400 --dpi=480 > "$LOG" 2>&1 &
echo $! > "$PIDF"
sleep 3
echo "--- log ---"
tail -8 "$LOG"
echo "--- pid ---"
cat "$PIDF"
