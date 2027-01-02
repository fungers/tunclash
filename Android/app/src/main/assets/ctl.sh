#!/system/bin/sh
# FhClash (Mihomo TProxy) runtime control — synced automatically from APK assets
DIR=/data/adb/mihomo_tproxy
BIN=$DIR/bin/mihomo
CFG=$DIR/data/config.yaml
PROBE_CFG=$DIR/data/probe.yaml
LOGF=$DIR/logs/core.log
PROBE_LOGF=$DIR/logs/probe.log
PIDF=$DIR/run/core.pid
PROBE_PIDF=$DIR/run/probe.pid
PROBE_PORT=19090
WATCH_PIDF=$DIR/run/netwatch.pid
START_LOCK=$DIR/run/start.lock
TUN=mihomo0

is_running() {
  [ -f "$PIDF" ] || return 1
  P=$(cat "$PIDF" 2>/dev/null)
  [ -n "$P" ] || return 1
  kill -0 "$P" 2>/dev/null || return 1
  # PID files survive reboots and PIDs get reused: make sure it is really mihomo
  tr '\0' ' ' < /proc/$P/cmdline 2>/dev/null | grep -q mihomo || return 1
  return 0
}

is_probe_running() {
  [ -f "$PROBE_PIDF" ] || return 1
  P=$(cat "$PROBE_PIDF" 2>/dev/null)
  [ -n "$P" ] || return 1
  kill -0 "$P" 2>/dev/null || return 1
  cmd=$(tr '\0' ' ' < "/proc/$P/cmdline" 2>/dev/null)
  case "$cmd" in
    *mihomo*probe.yaml*) return 0 ;;
    *) return 1 ;;
  esac
}

probe_secret() {
  sed -n 's/^secret:[[:space:]]*//p' "$PROBE_CFG" 2>/dev/null | head -n 1 | tr -d "\"'\r"
}

probe_http_ok() {
  method="$1"
  path="$2"
  body="$3"
  sec="$(probe_secret)"
  blen=$(printf '%s' "$body" | wc -c | tr -d ' ')
  if command -v curl >/dev/null 2>&1; then
    if [ "$blen" -gt 0 ]; then
      curl -fsS -m 2 -X "$method" -H "Authorization: Bearer $sec" -H "Content-Type: application/json" -d "$body" "http://127.0.0.1:$PROBE_PORT$path" >/dev/null 2>&1
    else
      curl -fsS -m 2 -X "$method" -H "Authorization: Bearer $sec" "http://127.0.0.1:$PROBE_PORT$path" >/dev/null 2>&1
    fi
    return $?
  fi
  resp=""
  if command -v nc >/dev/null 2>&1; then
    resp=$(printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$PROBE_PORT" "$sec" "$blen" "$body" | nc -w 2 127.0.0.1 "$PROBE_PORT" 2>/dev/null | head -n 1)
  elif command -v toybox >/dev/null 2>&1; then
    resp=$(printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$PROBE_PORT" "$sec" "$blen" "$body" | toybox nc -w 2 127.0.0.1 "$PROBE_PORT" 2>/dev/null | head -n 1)
  else
    return 1
  fi
  case "$resp" in
    *" 200"*|*" 204"*) return 0 ;;
    *) return 1 ;;
  esac
}

stop_probe() {
  if [ -f "$PROBE_PIDF" ]; then
    P=$(cat "$PROBE_PIDF" 2>/dev/null)
    if [ -n "$P" ]; then
      cmd=$(tr '\0' ' ' < "/proc/$P/cmdline" 2>/dev/null)
      case "$cmd" in
        *mihomo*probe.yaml*)
          kill -TERM "$P" 2>/dev/null
          i=0
          while kill -0 "$P" 2>/dev/null && [ $i -lt 15 ]; do sleep 0.1; i=$((i+1)); done
          kill -9 "$P" 2>/dev/null
          ;;
      esac
    fi
    rm -f "$PROBE_PIDF"
  fi
  return 0
}

start_probe() {
  if is_running; then
    stop_probe
    echo "main running"
    return 0
  fi
  if is_probe_running; then
    echo "probe running"
    return 0
  fi
  [ -f "$PROBE_CFG" ] || { echo "missing probe config"; return 1; }
  rm -f "$PROBE_PIDF"
  mkdir -p "$DIR/run" "$DIR/logs" "$DIR/data"
  : > "$PROBE_LOGF"
  cd "$DIR/data" || return 1
  nohup "$BIN" -d "$DIR/data" -f "$PROBE_CFG" > "$PROBE_LOGF" 2>&1 &
  echo $! > "$PROBE_PIDF"
  i=0
  ready=0
  while [ $i -lt 60 ]; do
    if grep -q "RESTful API listening" "$PROBE_LOGF" 2>/dev/null ||
       { [ $((i % 3)) -eq 2 ] && probe_http_ok GET /version ""; }; then
      ready=1
      break
    fi
    if ! kill -0 "$(cat "$PROBE_PIDF" 2>/dev/null)" 2>/dev/null; then
      rm -f "$PROBE_PIDF"
      echo "probe exit early"
      return 1
    fi
    sleep 0.08
    i=$((i+1))
  done
  if [ "$ready" != "1" ] || ! is_probe_running; then
    stop_probe
    echo "probe timeout"
    return 1
  fi
  up_if=$(default_uplink_iface)
  if [ -n "$up_if" ]; then
    probe_http_ok PATCH /configs "{\"interface-name\":\"$up_if\"}"
  fi
  echo "probe started"
  return 0
}

cleanup_rules_family() {
  fam="$1"
  while ip "$fam" rule del pref 8990 2>/dev/null; do :; done
  guard=0
  while [ $guard -lt 80 ]; do
    guard=$((guard+1))
    pref=$(ip "$fam" rule show 2>/dev/null | sed -n 's/^\([0-9][0-9]*\):.*lookup 2022.*/\1/p' | head -n 1)
    [ -n "$pref" ] || break
    ip "$fam" rule del pref "$pref" 2>/dev/null || break
  done
  while ip "$fam" rule del pref 9000 2>/dev/null; do :; done
  while ip "$fam" rule del pref 9001 2>/dev/null; do :; done
  while ip "$fam" rule del pref 9002 2>/dev/null; do :; done
  while ip "$fam" rule del pref 9003 2>/dev/null; do :; done
  while ip "$fam" rule del pref 9010 2>/dev/null; do :; done
  ip "$fam" route flush table 2022 2>/dev/null
}

cleanup_rules() {
  # sing-tun allocates policy rules in BOTH IPv4 and IPv6 families (from pref 9000
  # upwards pointing at table 2022). Missing IPv6 cleanup leaves stale blackhole
  # rules after crashes/restarts/stops, causing IPv6-capable networks to stall.
  cleanup_rules_family -4
  cleanup_rules_family -6
  ip link set $TUN down 2>/dev/null
  ip link del $TUN 2>/dev/null
  return 0
}

# ---------- hotspot / tethering bypass ----------
# sing-tun installs "9002: not from all iif lo lookup 2022" (and v6 "9003: from all lookup 2022"),
# which intercepts BOTH:
#   1) outbound hotspot traffic arriving on the AP interface (iif wlan2/ap0/swlan0/rndis0), AND
#   2) inbound reply traffic returning from cellular/wifi (iif rmnet_dataX) destined for the
#      hotspot client's subnet (e.g. 10.206.12.0/24 or 240e:...::/64).
# Android randomizes hotspot subnets on every reboot/toggle, so we dynamically read the live
# tether interfaces and their current IPv4/IPv6 subnets from kernel routes and install pref 8990
# "goto 9010" rules (cleanly refreshed whenever the tether topology changes).

TETHER_SIG=""

list_tether_ifaces() {
  # 1) Active tether rules managed by Android Netd (e.g. "21000: from all iif wlan2 lookup rmnet_data4")
  ip -4 rule show 2>/dev/null | sed -n 's/^[0-9]*:.*iif \([^ ]*\) lookup .*/\1/p' | while read -r d; do
    case "$d" in
      ""|lo|"$TUN"|dummy*|rmnet*|ccmni*|v4-*) ;;
      *) echo "$d" ;;
    esac
  done
  # 2) Known tether/AP interfaces currently UP
  ip -o link show up 2>/dev/null | sed -n 's/^[0-9]*: \([^:@]*\).*/\1/p' | while read -r d; do
    case "$d" in
      ap[0-9]*|swlan*|softap*|rndis*|ncm*|bt-pan|wlan[1-9]*) echo "$d" ;;
    esac
  done
}

tether_subnets_v4() {
  dev="$1"
  {
    ip -4 route show table local_network dev "$dev" 2>/dev/null
    ip -4 route show dev "$dev" proto kernel 2>/dev/null
  } | awk '{print $1}' | grep -E '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+/[0-9]+$' | sort -u
}

tether_subnets_v6() {
  dev="$1"
  {
    ip -6 route show table local_network dev "$dev" 2>/dev/null
    ip -6 route show dev "$dev" proto kernel 2>/dev/null
  } | awk '{print $1}' | grep -E '^[0-9a-fA-F:]+/[0-9]+$' | grep -viE '^(fe80:|ff|::/)' | sort -u
}

sync_tether_bypass() {
  ip -4 rule show 2>/dev/null | grep -q '^9010:' || return 0
  # Fast-exit when no hotspot/AP interface is up and no previous tether rules exist.
  if [ -z "$TETHER_SIG" ] && ! ip -o link show up 2>/dev/null | grep -qE ': (ap[0-9]|swlan|softap|rndis|ncm|bt-pan|wlan[1-9])'; then
    return 0
  fi
  ifaces=$(list_tether_ifaces | sort -u)
  sig=""
  for dev in $ifaces; do
    [ -n "$dev" ] || continue
    s4=$(tether_subnets_v4 "$dev" | tr '\n' ',')
    s6=$(tether_subnets_v6 "$dev" | tr '\n' ',')
    sig="${sig}${dev}|${s4}|${s6};"
  done
  # Fast path: topology unchanged and rules still installed (check 8990 exists when ifaces non-empty).
  if [ "$sig" = "$TETHER_SIG" ]; then
    if [ -z "$ifaces" ] || ip -4 rule show 2>/dev/null | grep -q '^8990:'; then
      return 0
    fi
  fi
  # Refresh pref 8990 rules cleanly so stale randomized hotspot subnets never linger.
  while ip -4 rule del pref 8990 2>/dev/null; do :; done
  while ip -6 rule del pref 8990 2>/dev/null; do :; done
  has_v6_9010=0
  ip -6 rule show 2>/dev/null | grep -q '^9010:' && has_v6_9010=1
  for dev in $ifaces; do
    [ -n "$dev" ] || continue
    ip -4 rule add pref 8990 iif "$dev" goto 9010 2>/dev/null
    for net4 in $(tether_subnets_v4 "$dev"); do
      ip -4 rule add pref 8990 to "$net4" goto 9010 2>/dev/null
    done
    if [ "$has_v6_9010" = "1" ]; then
      ip -6 rule add pref 8990 iif "$dev" goto 9010 2>/dev/null
      for net6 in $(tether_subnets_v6 "$dev"); do
        ip -6 rule add pref 8990 to "$net6" goto 9010 2>/dev/null
      done
    fi
  done
  TETHER_SIG="$sig"
  return 0
}

# Warn (in the core log) when another TUN/VPN device is around: root TUN proxies
# fight over the same policy routing and the symptom is "开启代理就断网".
preflight_conflicts() {
  for dev in $(ip -o link show 2>/dev/null | sed -n 's/^[0-9]*: \([^:@]*\).*/\1/p'); do
    case "$dev" in
      mihomo0|tunl0|ip6tnl0|ip6_vti0|lo|dummy*|rmnet*|wlan*|eth*|usb*|rndis*|p2p*|swlan*|v4-*) ;;
      tun*|utun*|wg*|sing*) echo "level=warning msg=\"[preflight] detected foreign TUN device $dev; multiple transparent proxies may conflict\"" >> "$LOGF" ;;
    esac
  done
  vpn_rules=$(ip rule show 2>/dev/null | grep -c 'fwmark 0x0/0x20000 uidrange')
  if [ "${vpn_rules:-0}" -gt 0 ]; then
    echo "level=warning msg=\"[preflight] $vpn_rules VPN-like ip rule(s) present; mihomo interface auto-detect may misread them\"" >> "$LOGF"
  fi
  return 0
}

# App 固定监听本地 7890 / 9090。只匹配本地 TCP LISTEN，忽略远端端口和 TIME_WAIT。
port_conflicts() {
  local sockets
  if sockets=$(ss -tlnp 2>/dev/null) || sockets=$(netstat -tlnp 2>/dev/null); then
    printf '%s\n' "$sockets" | awk '
      $1 == "LISTEN" || ($1 ~ /^tcp6?$/ && $6 == "LISTEN") {
        if ($4 !~ /^(127[.]0[.]0[.]1|0[.]0[.]0[.]0|\*|\[::\]|::|\[::ffff:127[.]0[.]0[.]1\]):(7890|9090)$/) next
        port=$4; sub(/^.*:/, "", port)
        owner=$1 == "LISTEN" ? $6 : $7
        sub(/^users:[(][(]"/, "", owner); sub(/".*/, "", owner)
        if (owner == "" || owner == "-") owner="unknown"
        if (!seen[port]++) print port " (" owner ")"
      }'
  elif [ -r /proc/net/tcp ]; then
    awk '$4 == "0A" && $2 ~ /^(0100007F|0+|0+FFFF00000100007F):(1ED2|2382)$/ {
      print ($2 ~ /:1ED2$/ ? 7890 : 9090) " (unknown)"
    }' /proc/net/tcp /proc/net/tcp6 2>/dev/null
  else
    return 1
  fi
}

# IPv6 is handled at the TUN boundary. tun.ipv6 stays enabled so IPv6 does not
# leak, and when the config contains IP-CIDR6,::/0,REJECT (the user turned IPv6
# off) we reject only packets whose output interface is the proxy TUN. Telephony
# uses rmnet_dataX, never mihomo0, so IMS/VoLTE on an IPv6-only PDN is untouched.
# Older builds rejected IPv6 globally, which broke calls/SMS; cleanup_ipv6()
# removes those legacy rules.

ipv6_disabled() { grep -q 'IP-CIDR6,::/0,REJECT' "$CFG" 2>/dev/null; }

block_tun_ipv6() {
  command -v ip6tables >/dev/null 2>&1 || return 0
  ipv6_disabled || return 0
  ip6tables -C OUTPUT -o $TUN -j REJECT --reject-with icmp6-port-unreachable 2>/dev/null ||
    ip6tables -I OUTPUT 1 -o $TUN -j REJECT --reject-with icmp6-port-unreachable 2>/dev/null
}

cleanup_ipv6() {
  command -v ip6tables >/dev/null 2>&1 || return 0
  while ip6tables -D OUTPUT -o $TUN -j REJECT 2>/dev/null; do :; done
  while ip6tables -D OUTPUT -o $TUN -j REJECT --reject-with icmp6-port-unreachable 2>/dev/null; do :; done
}

# ---------- root-side network handoff watcher ----------
cfg_port() {
  p=$(sed -n 's/^external-controller:[[:space:]]*.*:\([0-9][0-9]*\).*/\1/p' "$CFG" 2>/dev/null | head -n 1)
  [ -n "$p" ] && echo "$p" || echo "9090"
}

cfg_secret() {
  sed -n 's/^secret:[[:space:]]*//p' "$CFG" 2>/dev/null | head -n 1 | tr -d "\"'\r"
}

raw_http() {
  method="$1"
  path="$2"
  body="$3"
  port="$(cfg_port)"
  sec="$(cfg_secret)"
  blen=$(printf '%s' "$body" | wc -c | tr -d ' ')
  if command -v curl >/dev/null 2>&1; then
    if [ "$blen" -gt 0 ]; then
      curl -sS -m 3 -X "$method" -H "Authorization: Bearer $sec" -H "Content-Type: application/json" -d "$body" "http://127.0.0.1:$port$path" 2>/dev/null
    else
      curl -sS -m 3 -X "$method" -H "Authorization: Bearer $sec" "http://127.0.0.1:$port$path" 2>/dev/null
    fi
  elif command -v nc >/dev/null 2>&1; then
    printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$port" "$sec" "$blen" "$body" | nc -w 3 127.0.0.1 "$port" 2>/dev/null
  elif command -v toybox >/dev/null 2>&1; then
    printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$port" "$sec" "$blen" "$body" | toybox nc -w 3 127.0.0.1 "$port" 2>/dev/null
  fi
}

# Returns 0 only when the Mihomo controller actually replied with HTTP 2xx.
raw_http_ok() {
  method="$1"
  path="$2"
  body="$3"
  port="$(cfg_port)"
  sec="$(cfg_secret)"
  blen=$(printf '%s' "$body" | wc -c | tr -d ' ')
  if command -v curl >/dev/null 2>&1; then
    if [ "$blen" -gt 0 ]; then
      curl -fsS -m 3 -X "$method" -H "Authorization: Bearer $sec" -H "Content-Type: application/json" -d "$body" "http://127.0.0.1:$port$path" >/dev/null 2>&1
    else
      curl -fsS -m 3 -X "$method" -H "Authorization: Bearer $sec" "http://127.0.0.1:$port$path" >/dev/null 2>&1
    fi
    return $?
  fi
  resp=""
  if command -v nc >/dev/null 2>&1; then
    resp=$(printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$port" "$sec" "$blen" "$body" | nc -w 3 127.0.0.1 "$port" 2>/dev/null | head -n 1)
  elif command -v toybox >/dev/null 2>&1; then
    resp=$(printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' \
      "$method" "$path" "$port" "$sec" "$blen" "$body" | toybox nc -w 3 127.0.0.1 "$port" 2>/dev/null | head -n 1)
  else
    return 1
  fi
  case "$resp" in
    *" 200"*|*" 204"*) return 0 ;;
    *) return 1 ;;
  esac
}

is_physical_iface() {
  case "$1" in
    wlan0|wifi*|rmnet*|v4-rmnet*|ccmni*|wwan*|pdp*|eth*|usb*|rndis*) return 0 ;;
    *) return 1 ;;
  esac
}

iface_ipv4() {
  [ -n "$1" ] || return 0
  ip -4 addr show dev "$1" scope global 2>/dev/null | sed -n 's/.*inet \([^/ ]*\).*/\1/p' | head -n 1
}

iface_ipv6() {
  [ -n "$1" ] || return 0
  ip -6 addr show dev "$1" scope global 2>/dev/null | sed -n 's/.*inet6 \([^/ ]*\).*/\1/p' | head -n 1
}

iface_has_ip() {
  [ -n "$(iface_ipv4 "$1")" ] || [ -n "$(iface_ipv6 "$1")" ]
}

iface_ip_sig() {
  [ -n "$1" ] || return 0
  # 内核以固定宽度十六进制列出地址，按全局 /64 前缀去重，忽略临时地址轮换。
  local prefixes="" addr idx plen scope flags dev
  if [ -r /proc/net/if_inet6 ]; then
    prefixes=$(while read -r addr idx plen scope flags dev; do
      [ "$dev" = "$1" ] && [ "$scope" = 00 ] && printf '%.16s\n' "$addr"
    done < /proc/net/if_inet6 | sort -u)
  elif [ -n "$(iface_ipv6 "$1")" ]; then
    prefixes=ipv6
  fi
  printf '%s|%s' "$(iface_ipv4 "$1")" "$prefixes"
}

# True iff $1 is an UP, non-restricted, internet-capable physical uplink.
# Explicitly rejects Android restricted PDNs (VoLTE/IMS/MMS/XCAP marked 0xc*/0xd*
# such as rmnet_data0/1/2) so a brief cellular handoff never pins mihomo to an
# IMS interface that has no internet access.
is_valid_uplink() {
  d="$1"
  r="$2"
  is_physical_iface "$d" || return 1
  ip link show dev "$d" 2>/dev/null | grep -q 'UP' || return 1
  if printf '%s\n' "$r" | grep -qE "fwmark 0x[cd][0-9a-f]*/.* lookup ${d}($|[[:space:]])"; then
    return 1
  fi
  if ip -4 route show table "$d" 2>/dev/null | grep -q '^default '; then
    [ -n "$(iface_ipv4 "$d")" ] && return 0
  fi
  if ip -6 route show table "$d" 2>/dev/null | grep -q '^default '; then
    [ -n "$(iface_ipv6 "$d")" ] && return 0
  fi
  return 1
}

# Pure POSIX/Toybox uplink detection (works across Android 10..17 where Netd's
# default rule pref may be 31000, 29000, or 22000, with or without fwmark/iif lo).
# Never falls back to `11000: oif <dev> uidrange 0-0` or restricted `0xc*/0xd*` rules;
# returns empty during the sub-second handoff window so netwatch waits for the real uplink.
default_uplink_iface() {
  rules="$(ip -4 rule show 2>/dev/null)"
  # 1) Android 13+ Netd default network rule at pref 31000
  iface=$(printf '%s\n' "$rules" | sed -n 's/^31000:.*lookup \([^ ]*\).*/\1/p' | head -n 1)
  if is_valid_uplink "$iface" "$rules"; then
    echo "$iface"
    return 0
  fi

  # 2) Non-restricted default-network rules (fwmark 0x0/0xffff, pref 23000, or plain from all)
  cand=""
  best=""
  old_ifs="$IFS"
  IFS='
'
  for line in $rules; do
    case "$line" in
      *"lookup 2022"*|*"lookup local"*|*"lookup main"*|*"lookup default"*|*"lookup local_network"*) continue ;;
      *"oif "*|*"uidrange"*) continue ;;
      *"fwmark 0x0/0xffff"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if is_valid_uplink "$tbl" "$rules"; then best="$tbl"; break; fi
        ;;
      23000:*"fwmark 0x"*"/0x1ffff"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if [ -z "$cand" ] && is_valid_uplink "$tbl" "$rules"; then cand="$tbl"; fi
        ;;
      *"fwmark"*|*"iif "*) continue ;;
      *"from all"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if is_valid_uplink "$tbl" "$rules"; then best="$tbl"; break; fi
        ;;
    esac
  done
  IFS="$old_ifs"

  if [ -n "$best" ]; then
    echo "$best"
    return 0
  fi
  if [ -n "$cand" ]; then
    echo "$cand"
    return 0
  fi
  echo ""
}

iface_label() {
  case "$1" in
    wlan*|wifi*) echo "Wi-Fi" ;;
    rmnet*|v4-rmnet*|ccmni*|wwan*|pdp*) echo "蜂窝网络" ;;
    eth*|usb*|rndis*) echo "以太网" ;;
    *) echo "新网络" ;;
  esac
}

is_app_foreground() {
  dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity=|mResumedActivity:' | head -n 2 | grep -q 'com.mihomo.tproxy'
}

notify_handoff() {
  [ -f "$DIR/no_net_notify" ] && return 0
  is_app_foreground && return 0
  label="$(iface_label "$1")"
  case "$label" in
    Wi-Fi) msg="已切换至 Wi-Fi · 已秒速重连" ;;
    *) msg="已切换至${label} · 已秒速重连" ;;
  esac
  if pm path com.mihomo.tproxy >/dev/null 2>&1; then
    am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 --es message "$msg" >/dev/null 2>&1
  elif command -v cmd >/dev/null 2>&1; then
    cmd notification post -t "FhClash" tunclash_net "$msg" >/dev/null 2>&1
  fi
}

# 两端按出口和地址去重。锁目录内用进程号标记本次操作，超时接管后旧请求无法解锁。
HANDOFF=$DIR/run/handoff
claim_handoff() {
  local side="$1" key="$2" now age stamp
  now=$(date +%s)
  if ! mkdir "$HANDOFF" 2>/dev/null; then
    stamp=$(stat -c %Y "$HANDOFF" 2>/dev/null) || return 1
    age=$((now - stamp))
    [ "$age" -ge 30 ] || [ "$age" -lt 0 ] || return 1
    rm -f "$HANDOFF"/owner.*
    rmdir "$HANDOFF" 2>/dev/null && mkdir "$HANDOFF" 2>/dev/null || return 1
  fi
  if [ -f "$HANDOFF.done" ]; then
    stamp=$(stat -c %Y "$HANDOFF.done" 2>/dev/null)
    age=$((now - stamp))
    if [ "$age" -ge 0 ] && [ "$age" -le 5 ] && [ "$(cat "$HANDOFF.done")" = "$side|$key" ]; then
      rm -f "$HANDOFF.done"
      rmdir "$HANDOFF"
      return 2
    fi
    rm -f "$HANDOFF.done"
  fi
  printf '%s' "$key" > "$HANDOFF/owner.$$" || return 1
}

finish_handoff() {
  local file="$HANDOFF/owner.$1"
  [ -f "$file" ] || return 1
  if [ -n "$2" ]; then printf '%s' "$2|$(cat "$file")" > "$HANDOFF.done"; fi
  rm -f "$file"
  rmdir "$HANDOFF" 2>/dev/null || true
}

rebind_uplink() {
  target_if="$1"
  live_cfg="$2"
  [ -n "$target_if" ] || return 1
  live_mode="$(printf '%s' "$live_cfg" | sed -n 's/.*"mode":"\([^"]*\)".*/\1/p')"
  # Reset persistent QUIC/UDP outbound pools (Hysteria2/TUIC/AnyTLS/WireGuard) via a
  # light force=false reload (~40ms, keeps TUN & routes intact) so they don't stall 30s.
  if [ "$live_mode" != "direct" ] && grep -qiE 'type:[[:space:]]*(hysteria2?|tuic|anytls|wireguard)' "$CFG" 2>/dev/null; then
    raw_http PUT "/configs?force=false" "{\"path\":\"$CFG\"}" >/dev/null
  fi
  case "$live_mode" in
    rule|global|direct)
      raw_http_ok PATCH /configs "{\"interface-name\":\"$target_if\",\"mode\":\"$live_mode\"}" || return 1
      ;;
    *)
      raw_http_ok PATCH /configs "{\"interface-name\":\"$target_if\"}" || return 1
      ;;
  esac
  raw_http DELETE /connections "" >/dev/null
  raw_http POST /cache/dns/flush "" >/dev/null
  return 0
}

watcher_matches() {
  local cmd
  case "$1" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "/proc/$1/cmdline" ] || return 1
  cmd=$(tr '\000' ' ' < "/proc/$1/cmdline" 2>/dev/null)
  case "$cmd" in
    *"$DIR/ctl.sh netwatch"*|*"ctl.sh netwatch"*) return 0 ;;
  esac
  return 1
}

remove_pidfile_if_matches() {
  local cur
  cur=$(cat "$1" 2>/dev/null)
  [ "$cur" = "$2" ] && rm -f "$1"
  return 0
}

stop_netwatch() {
  if [ -f "$WATCH_PIDF" ]; then
    WP=$(cat "$WATCH_PIDF" 2>/dev/null)
    if watcher_matches "$WP"; then
      kill -TERM "$WP" 2>/dev/null
      i=0
      while kill -0 "$WP" 2>/dev/null && [ $i -lt 20 ]; do sleep 0.1; i=$((i+1)); done
      if watcher_matches "$WP"; then kill -9 "$WP" 2>/dev/null; fi
    fi
    remove_pidfile_if_matches "$WATCH_PIDF" "$WP"
  fi
  return 0
}

# 守护循环用内建命令检查进程，兼容进程名被修改的设备时再核对命令行。
watch_core_alive() {
  local pid name
  IFS= read -r pid < "$PIDF" 2>/dev/null || { is_running; return; }
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  kill -0 "$pid" 2>/dev/null || return 1
  if IFS= read -r name < "/proc/$pid/comm" 2>/dev/null && [ "$name" = mihomo ]; then
    return 0
  fi
  is_running
}

# 稳定时只比较路由规则和当前网卡地址，完整检查仍负责排除 IMS 等受限出口。
watch_uplink() {
  local snapshot
  snapshot=$(ip -4 rule show 2>/dev/null; ip -o addr show dev "$prev_if" scope global 2>/dev/null)
  if [ -n "$prev_if" ] && [ -n "$snapshot" ] && [ "$snapshot" = "$last_snapshot" ] &&
     [ "$missing" -eq 0 ] && [ $((tick % 5)) -ne 0 ]; then
    cur_if=$prev_if
    cur_ip=$prev_ip
    return
  fi
  last_snapshot=""
  cur_if=$(default_uplink_iface)
  cur_ip=$(iface_ip_sig "$cur_if")
  if [ -n "$cur_if" ] && [ "$cur_if" = "$prev_if" ] && [ "$cur_ip" = "$prev_ip" ]; then
    last_snapshot=$snapshot
  fi
}

# 只看本轮新增的 TUN 拨号记录。多地址重试在同一行，只算一次。
tun_timeout_batch() {
  awk '
    /198[.]18[.]0[.]1:[0-9]+ --> / {
      if (/level=info/ && / using / && !/ using DIRECT/) healthy=1
      if (/level=(warning|error)/ && / dial / && !/ dial DIRECT / &&
          (index($0, "i/o timeout") || /context deadline exceeded/)) {
        split($0, parts, " --> ")
        split(parts[2], fields, " ")
        sub(/:[0-9]+$/, "", fields[1])
        if (!seen[fields[1]]++) hosts++
        failures++
      }
    }
    END { if (!healthy && failures >= 3) print (hosts >= 2 ? 2 : 1); else print 0 }
  '
}

watch_timeouts() {
  local size added batch now unused cfg
  size=$(stat -c %s "$LOGF" 2>/dev/null)
  IFS=' ' read -r now unused < /proc/uptime || return
  now=${now%%.*}
  added=$((${size:-0} - log_offset))
  log_offset=${size:-0}
  # 首次启动、休眠唤醒、日志截断和切网后重新采样，避免重放旧故障。
  if [ "$last_sample" -eq 0 ] || [ "$added" -le 0 ] || [ $((now - last_sample)) -gt 12 ] || [ "$now" -lt "$retry_after" ] ||
     [ -f "$DIR/run/paused" ] || [ -f "$DIR/run/clean_stop" ]; then
    last_sample=$now
    last_batch=0
    return
  fi
  last_sample=$now
  [ "$added" -le 32768 ] || added=32768
  batch=$(tail -c "$added" "$LOGF" 2>/dev/null | tun_timeout_batch)
  case "$last_batch:$batch" in
    1:2|2:1|2:2) ;;
    *) last_batch=$batch; return ;;
  esac
  last_batch=0
  retry_after=$((now + 300))
  cfg=$(raw_http GET /configs "")
  case "$cfg" in *'"mode":"rule"'*|*'"mode":"global"'*) ;; *) return ;; esac
  case "$cfg" in *"\"interface-name\":\"$cur_if\""*) ;; *) return ;; esac
  [ ! -d "$HANDOFF" ] && [ ! -f "$DIR/run/paused" ] && [ ! -f "$DIR/run/clean_stop" ] || return
  # 外部故障也会引发超时，只清理 DNS 缓存，让后续拨号重新解析。
  if raw_http_ok POST /cache/dns/flush ""; then
    echo "level=warning msg=\"[netwatch] repeated TUN timeouts on $cur_if; DNS cache flushed\"" >> "$LOGF"
  else
    echo "level=warning msg=\"[netwatch] repeated TUN timeouts on $cur_if; DNS flush failed\"" >> "$LOGF"
  fi
}

netwatch_loop() {
  # Exit immediately on planned stop/restart so we never run crash-cleanup against a newly started core.
  trap '' HUP
  trap 'remove_pidfile_if_matches "$WATCH_PIDF" "$$"; exit 0' TERM INT
  sleep 2
  prev_if="$(default_uplink_iface)"
  prev_ip="$(iface_ip_sig "$prev_if")"
  last_snapshot=""
  missing=0
  log_offset=0
  last_sample=0
  last_batch=0
  retry_after=0
  tick=0
  while watch_core_alive; do
    sleep 1
    tick=$((tick+1))
    # Keep hotspot bypass rules fresh even if the user enables Hotspot AFTER starting the proxy.
    if [ $((tick % 2)) -eq 0 ]; then
      sync_tether_bypass
    fi
    if [ $((tick % 60)) -eq 0 ]; then
      log_size=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
      case "$log_size" in ''|*[!0-9]*) log_size=0 ;; esac
      if [ "$log_size" -gt 10485760 ]; then
        cp -f "$LOGF" "$LOGF.old" 2>/dev/null
        : > "$LOGF"
        echo "level=info msg=\"[log] rotated core.log at $log_size bytes\"" >> "$LOGF"
      fi
    fi

    watch_uplink
    if [ -z "$cur_if" ]; then
      [ "$missing" -ge 4 ] || missing=$((missing + 1))
      last_sample=0
      last_batch=0
      continue
    fi
    # 四次连续采样覆盖至少三秒，过滤短暂的规则重建窗口。
    [ "$missing" -ge 4 ] || missing=0
    if [ "$missing" -ge 4 ] || [ "$cur_if" != "$prev_if" ] || [ "$cur_ip" != "$prev_ip" ]; then
      last_sample=0
      last_batch=0
      last_snapshot=""
      sleep 1
      cur_if="$(default_uplink_iface)"
      cur_ip="$(iface_ip_sig "$cur_if")"
      [ -n "$cur_if" ] || continue
      if [ "$missing" -eq 0 ] && [ "$cur_if" = "$prev_if" ] && [ "$cur_ip" = "$prev_ip" ]; then continue; fi
      claim_handoff root "$cur_if|$cur_ip"
      claim=$?
      if [ "$claim" = 2 ]; then
        missing=0
        prev_if="$cur_if"
        prev_ip="$cur_ip"
        continue
      fi
      [ "$claim" = 0 ] || continue
      same_if=0
      [ "$cur_if" = "$prev_if" ] && same_if=1
      live_cfg="$(raw_http GET /configs "")"
      if [ "$missing" -ge 4 ] && [ "$cur_if" = "$prev_if" ] && [ "$cur_ip" = "$prev_ip" ]; then
        if [ -f "$DIR/run/paused" ] || [ -f "$DIR/run/clean_stop" ]; then
          missing=0
          finish_handoff "$$"
          continue
        fi
        if [ -z "$live_cfg" ]; then
          finish_handoff "$$"
          continue
        fi
        echo "level=info msg=\"[netwatch] uplink restored on $cur_if with unchanged address\"" >> "$LOGF"
      fi
      if [ "$same_if" = "1" ] || ! printf '%s' "$live_cfg" | grep -q "\"interface-name\":\"$cur_if\""; then
        if rebind_uplink "$cur_if" "$live_cfg"; then
          finish_handoff "$$" app
          missing=0
          prev_if="$cur_if"
          prev_ip="$cur_ip"
          echo "level=info msg=\"[netwatch] rebound outbound interface => $cur_if, flushed stale connections & DNS\"" >> "$LOGF"
          [ "$same_if" = "0" ] && notify_handoff "$cur_if"
        else
          finish_handoff "$$"
          echo "level=warning msg=\"[netwatch] failed to rebind outbound interface => $cur_if; will retry\"" >> "$LOGF"
        fi
      else
        finish_handoff "$$"
        missing=0
        prev_if="$cur_if"
        prev_ip="$cur_ip"
      fi
    elif [ $((tick % 10)) -eq 0 ]; then
      # Periodic self-heal: if Mihomo lost its interface binding (e.g. cold boot
      # before network was ready, or a config reload cleared interface-name), pin it.
      live_cfg="$(raw_http GET /configs "")"
      if [ -n "$live_cfg" ] && ! printf '%s' "$live_cfg" | grep -q "\"interface-name\":\"$cur_if\""; then
        claim_handoff root "$cur_if|$cur_ip" || continue
        if rebind_uplink "$cur_if" "$live_cfg"; then
          finish_handoff "$$" app
          prev_if="$cur_if"
          prev_ip="$cur_ip"
          echo "level=info msg=\"[netwatch] self-healed outbound interface => $cur_if\"" >> "$LOGF"
        else
          finish_handoff "$$"
        fi
      fi
    fi
    if [ $((tick % 5)) -eq 0 ]; then
      watch_timeouts
    fi
  done
  # Double-check after a short beat so a transient /proc read never tears down a live core.
  sleep 0.5
  if is_running || [ -f "$DIR/run/clean_stop" ]; then
    exit 0
  fi
  cleanup_ipv6
  cleanup_rules
  echo "level=warning msg=\"[netwatch] core exited unexpectedly; restored direct networking\"" >> "$LOGF"
  if pm path com.mihomo.tproxy >/dev/null 2>&1; then
    am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 \
      --es message "内核已退出 · 已恢复直连，请重新开启代理" --ez critical true >/dev/null 2>&1
  elif command -v cmd >/dev/null 2>&1; then
    cmd notification post -t "FhClash" tunclash_net "内核已退出 · 已恢复直连" >/dev/null 2>&1
  fi
  remove_pidfile_if_matches "$WATCH_PIDF" "$$"
}

start_netwatch() {
  local next tries
  mkdir -p "$DIR/run" 2>/dev/null || return 1
  # 新进程等 PID 文件交接后才工作，启动失败时保留旧守护。
  if command -v nohup >/dev/null 2>&1; then
    nohup sh "$DIR/ctl.sh" netwatch </dev/null >/dev/null 2>&1 &
  else
    sh "$DIR/ctl.sh" netwatch </dev/null >/dev/null 2>&1 &
  fi
  next=$!
  tries=0
  while [ "$tries" -lt 15 ]; do
    if watcher_matches "$next"; then break; fi
    kill -0 "$next" 2>/dev/null || break
    sleep 0.1
    tries=$((tries + 1))
  done
  if ! watcher_matches "$next" || ! printf '%s\n' "$next" > "$WATCH_PIDF.next"; then
    if watcher_matches "$next"; then kill -TERM "$next" 2>/dev/null; fi
    rm -f "$WATCH_PIDF.next"
    return 1
  fi
  stop_netwatch
  if ! mv -f "$WATCH_PIDF.next" "$WATCH_PIDF"; then
    if watcher_matches "$next"; then kill -TERM "$next" 2>/dev/null; fi
    rm -f "$WATCH_PIDF.next"
    return 1
  fi
  if [ "$1" != hot ]; then
    rm -f "$HANDOFF.done" "$HANDOFF"/owner.*
    rmdir "$HANDOFF" 2>/dev/null || true
  fi
  return 0
}

activate_script() {
  local ctl="$DIR/ctl.sh"
  acquire_start_lock || return 1
  trap 'release_start_lock' EXIT
  if [ -f "$ctl" ]; then cp -p "$ctl" "$ctl.prev" || return 1; fi
  mv -f "$ctl.next" "$ctl" || return 1
  if is_running && [ ! -f "$DIR/run/clean_stop" ] && ! start_netwatch hot; then
    mv -f "$ctl.prev" "$ctl" || return 1
    echo 'watcher update failed'
    return 1
  fi
  rm -f "$ctl.prev"
  echo 'script activated'
}

# Wait until mihomo has FINISHED initializing the TUN adapter ("Tun adapter listening"
# in core.log, plus mihomo0 & lookup 2022 present) before sending PATCH /configs:
# patching while sing-tun is mid-init causes mihomo to tear down mihomo0 permanently.
wait_tun_ready() {
  quiet_log=0
  grep -qiE '^log-level:[[:space:]]*(warning|error|silent)' "$CFG" 2>/dev/null && quiet_log=1
  w=0
  while [ $w -lt 100 ]; do
    if ip link show "$TUN" >/dev/null 2>&1 &&
       ip -4 rule show 2>/dev/null | grep -q 'lookup 2022'; then
      if grep -q "Tun adapter listening" "$LOGF" 2>/dev/null; then
        sleep 0.3
        return 0
      elif [ "$quiet_log" = "1" ] && [ $w -ge 8 ]; then
        sleep 0.3
        return 0
      fi
    fi
    if ! is_running; then return 1; fi
    sleep 0.1
    w=$((w+1))
  done
  return 1
}

pin_uplink() {
  up_if=$(default_uplink_iface)
  if [ -n "$up_if" ]; then
    raw_http_ok PATCH /configs "{\"interface-name\":\"$up_if\"}" &&
      echo "level=info msg=\"[start] pinned outbound interface => $up_if\"" >> "$LOGF"
  fi
  return 0
}

acquire_start_lock() {
  mkdir -p "$DIR/run" 2>/dev/null
  if [ -d "$START_LOCK" ]; then
    lock_mtime=$(stat -c %Y "$START_LOCK" 2>/dev/null)
    now_ts=$(date +%s 2>/dev/null)
    case "$lock_mtime" in ''|*[!0-9]*) lock_mtime=0 ;; esac
    case "$now_ts" in ''|*[!0-9]*) now_ts=0 ;; esac
    if [ "$now_ts" -gt 0 ] && [ $((now_ts - lock_mtime)) -gt 45 ]; then
      rmdir "$START_LOCK" 2>/dev/null
    fi
  fi
  tries=0
  while ! mkdir "$START_LOCK" 2>/dev/null; do
    tries=$((tries+1))
    [ $tries -ge 30 ] && return 1
    sleep 0.5
  done
  return 0
}

release_start_lock() {
  rmdir "$START_LOCK" 2>/dev/null || true
}

clear_stopped_alert() {
  am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 \
    --ez clear_stopped true >/dev/null 2>&1 || true
}

start() {
  acquire_start_lock || { echo "start busy"; return 1; }
  trap 'release_start_lock' EXIT INT TERM
  if is_running; then
    release_start_lock
    trap - EXIT INT TERM
    clear_stopped_alert
    echo "already running"
    return 0
  fi
  rm -f "$PIDF"
  conflicts=$(port_conflicts)
  if [ -n "$conflicts" ]; then
    echo "port_conflict:$(printf '%s' "$conflicts" | tr '\n' ' ')"
    return 1
  fi
  stop_probe
  stop_netwatch
  cleanup_ipv6
  cleanup_rules
  mkdir -p $DIR/run $DIR/logs $DIR/data
  if [ -f "$LOGF" ]; then mv -f "$LOGF" "$LOGF.old"; fi
  preflight_conflicts
  cd $DIR/data || { release_start_lock; trap - EXIT INT TERM; return 1; }
  nohup $BIN -d $DIR/data -f $CFG >> $LOGF 2>&1 &
  echo $! > $PIDF
  i=0
  api_ready=0
  while [ $i -lt 120 ]; do
    if grep -q "RESTful API listening" "$LOGF" 2>/dev/null ||
       { [ $((i % 4)) -eq 3 ] && raw_http GET /version "" | grep -q '"version"'; }; then
      api_ready=1
      break
    fi
    if ! kill -0 "$(cat "$PIDF" 2>/dev/null)" 2>/dev/null; then
      cleanup_ipv6
      cleanup_rules
      rm -f "$PIDF"
      release_start_lock
      trap - EXIT INT TERM
      echo "exit early"
      return 1
    fi
    sleep 0.1
    i=$((i+1))
  done
  if [ "$api_ready" != "1" ] || ! is_running; then
    P=$(cat "$PIDF" 2>/dev/null)
    if [ -n "$P" ] && tr '\0' ' ' < "/proc/$P/cmdline" 2>/dev/null | grep -q mihomo; then
      kill -TERM "$P" 2>/dev/null
      sleep 0.2
      kill -9 "$P" 2>/dev/null
    fi
    cleanup_ipv6
    cleanup_rules
    rm -f "$PIDF"
    release_start_lock
    trap - EXIT INT TERM
    echo "start timeout"
    return 1
  fi
  # Wait for mihomo0 + table 2022 rules BEFORE patching interface-name or applying bypass rules.
  wait_tun_ready
  block_tun_ipv6
  sync_tether_bypass
  pin_uplink
  rm -f "$DIR/run/clean_stop"
  start_netwatch || echo 'watcher start failed'
  clear_stopped_alert
  release_start_lock
  trap - EXIT INT TERM
  echo started
  return 0
}

stop() {
  acquire_start_lock || { echo "stop busy"; return 1; }
  # 先标记主动停止，避免 App 轮询和后台守护误报异常退出。
  touch "$DIR/run/clean_stop"
  stop_probe
  stop_netwatch
  if [ -f "$PIDF" ]; then
    P=$(cat "$PIDF" 2>/dev/null)
    kill -TERM $P 2>/dev/null
    i=0
    while kill -0 $P 2>/dev/null && [ $i -lt 40 ]; do sleep 0.1; i=$((i+1)); done
    kill -9 $P 2>/dev/null
    rm -f $PIDF
  fi
  pkill -TERM -f "$BIN" 2>/dev/null
  sleep 0.3
  pkill -9 -f "$BIN" 2>/dev/null
  cleanup_ipv6
  cleanup_rules
  release_start_lock
  clear_stopped_alert
  echo stopped
}

case "$1" in
  claim-handoff)
    claim_handoff app "$2|$(iface_ip_sig "$2")"
    case "$?" in
      0) echo "$$" ;;
      2) echo handled ;;
      *) echo busy ;;
    esac ;;
  finish-handoff) finish_handoff "$2" "$3" ;;
  start) start ;;
  stop) stop ;;
  restart) stop && sleep 0.5 && start ;;
  status) if is_running; then echo running; else echo stopped; fi ;;
  check-ports)
    if is_running; then echo running
    elif conflicts=$(port_conflicts); then
      if [ -n "$conflicts" ]; then printf '%s\n' "$conflicts"; else echo available; fi
    else echo unknown; fi ;;
  start-probe) start_probe ;;
  stop-probe) stop_probe; echo "probe stopped" ;;
  probe-status) if is_probe_running; then echo running; else echo stopped; fi ;;
  cleanup)
    acquire_start_lock || exit 1
    trap 'release_start_lock' EXIT
    is_running && exit 1
    stop_probe; stop_netwatch; cleanup_ipv6; cleanup_rules; echo cleaned ;;
  sync-ipv6) cleanup_ipv6; block_tun_ipv6; echo synced ;;
  sync-tether) sync_tether_bypass; echo synced ;;
  activate-script) activate_script ;;
  netwatch)
    trap '' HUP
    tries=0
    while [ "$(cat "$WATCH_PIDF" 2>/dev/null)" != "$$" ]; do
      [ "$tries" -lt 50 ] || exit 1
      tries=$((tries + 1))
      sleep 0.1
    done
    netwatch_loop ;;
  *) echo "usage: $0 start|stop|restart|status|cleanup|sync-ipv6|sync-tether" ;;
esac
