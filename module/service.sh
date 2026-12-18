#!/system/bin/sh
# Magisk/KernelSU module late-start hook. Wait for Android boot completion and
# an active physical network before starting the core, then retry bounded times.
DIR=/data/adb/mihomo_tproxy
CTL=$DIR/ctl.sh

[ -f "$DIR/auto_start" ] || exit 0
[ -f "$CTL" ] || exit 0

# 1) Wait for Android boot_completed (up to 60s) so Netd & connectivity are up.
n=0
while [ $n -lt 60 ]; do
  [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && break
  sleep 1
  n=$((n+1))
done
sleep 2

# 2) Wait for any physical uplink route (up to 30s; Android 8..17 compatible).
n=0
while [ $n -lt 30 ]; do
  if ip -4 rule show 2>/dev/null | grep -qE '^(31000|22000):.*lookup|lookup (wlan0|wifi|rmnet|v4-rmnet|ccmni|wwan|pdp|eth|usb|rndis)'; then
    break
  fi
  sleep 1
  n=$((n+1))
done

# 3) Already running (e.g. started by the App)? Nothing to do.
if sh "$CTL" status 2>/dev/null | grep -q running; then
  exit 0
fi

# 4) Bounded start retries; if every attempt fails, clean up routing so the phone stays online.
n=0
while [ $n -lt 3 ]; do
  sh "$CTL" start
  sleep 2
  if sh "$CTL" status 2>/dev/null | grep -q running; then
    exit 0
  fi
  sleep $((3 * (n + 1)))
  n=$((n+1))
done

sh "$CTL" cleanup >/dev/null 2>&1
exit 1
