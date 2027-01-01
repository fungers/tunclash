#!/bin/sh
# 在独立目录模拟网络事件，所有影响设备状态的操作均替换为计数器。
script=$1
set --
. "$script" >/dev/null || exit 1
DIR=$(mktemp -d) || exit 1
trap 'rm -rf "$DIR"' EXIT
mkdir "$DIR/run" || exit 1
LOGF=$DIR/log
HANDOFF=$DIR/run/handoff
fail() { echo "FAILED: $*" >&2; exit 1; }
sleep() { :; }
sync_tether_bypass() { :; }
ip() { echo "snapshot $tick"; }
raw_http() { echo '{"mode":"rule","interface-name":"wlan0"}'; }
raw_http_ok() {
  [ "$1 $2" = 'POST /cache/dns/flush' ] || fail unexpected-request
  flushed=$((flushed+1))
}
notify_handoff() { fail unexpected-notification; }
claim_handoff() { return "$claim_result"; }
finish_handoff() { :; }
rebind_uplink() { rebound=$((rebound+1)); }
iface_ip_sig() { echo same; }
default_uplink_iface() {
  if [ "$tick" -eq 0 ] || [ "$tick" -gt "$lost" ]; then echo wlan0; fi
}
is_running() { fail unexpected-core-check; }
watch_core_alive() {
  if [ "$tick" -ge 7 ]; then
    [ "$rebound" -eq "$expected" ] || fail "lost=$lost claim=$claim_result rebound=$rebound expected=$expected"
    exit 0
  fi
  return 0
}
check_handoff() {
  (tick=0; lost=$1; claim_result=$2; expected=$3; rebound=0; netwatch_loop) || exit 1
}
check_handoff 0 0 0
check_handoff 1 0 0
check_handoff 3 0 0
check_handoff 4 0 1
check_handoff 4 2 0
check_handoff 4 1 0
touch "$DIR/run/paused"
check_handoff 4 0 0
rm "$DIR/run/paused"

# 两轮不同目标超时才允许刷新。已有记录、单站超时、冷却期间都应忽略。
append_timeout() {
  echo "level=warning msg=\"[TCP] dial test 198.18.0.1:1234 --> $1:443 error: i/o timeout\"" >> "$LOGF"
}
batch_of_three() {
  append_timeout a
  append_timeout a
  append_timeout "$1"
  watch_timeouts
}
flushed=0; cur_if=wlan0; last_sample=0; log_offset=0; last_batch=0; retry_after=0
batch_of_three b
batch_of_three a
batch_of_three a
[ "$flushed" = 0 ] || fail single-host
batch_of_three b
[ "$flushed" = 1 ] || fail multi-host
batch_of_three b
batch_of_three b
[ "$flushed" = 1 ] || fail cooldown
retry_after=0
batch_of_three b
echo 'level=info msg="[TCP] 198.18.0.1:1234 --> c:443 using proxy"' >> "$LOGF"
batch_of_three b
[ "$flushed" = 1 ] || fail healthy
echo 'netwatch tests passed'
