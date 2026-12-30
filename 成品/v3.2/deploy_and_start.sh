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

case "$1" in
  stop)
    if [ -f "$PIDF" ]; then kill "$(cat $PIDF)" 2>/dev/null; fi
    echo stopped
    exit 0
    ;;
  status)
    if [ -f "$PIDF" ]; then
      p="$(cat $PIDF)"
      if [ -d "/proc/$p" ]; then echo "running pid=$p"; else echo "not running (stale pid=$p)"; fi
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

if [ -f "$PIDF" ] && [ -d "/proc/$(cat $PIDF)" ]; then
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
