#!/system/bin/sh
# FhClash (Mihomo TProxy) runtime control — synced automatically from APK assets
DIR=/data/adb/mihomo_tproxy
BIN=$DIR/bin/mihomo
CFG=$DIR/data/config.yaml
START_CFG=$DIR/data/.start.yaml
RELOAD_CFG=$DIR/data/.reload.yaml
PROBE_CFG=$DIR/data/probe.yaml
LOGF=$DIR/logs/core.log
PROBE_LOGF=$DIR/logs/probe.log
PIDF=$DIR/run/core.pid
PROBE_PIDF=$DIR/run/probe.pid
PROBE_PORT=19090
WATCH_PIDF=$DIR/run/netwatch.pid
LAST_UPLINK_FILE=$DIR/run/last_uplink
START_LOCK=$DIR/run/start.lock
SELF_MARK=0x1000000
SELF_MARK_DEC=16777216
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
  while ip "$fam" rule del pref 8920 2>/dev/null; do :; done
  while ip "$fam" rule del pref 8930 2>/dev/null; do :; done
  while ip "$fam" rule del pref 8990 2>/dev/null; do :; done
  while ip "$fam" rule del pref 8995 2>/dev/null; do :; done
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
  rm -f "$LAST_UPLINK_FILE" "$START_CFG" "$RELOAD_CFG" 2>/dev/null
  return 0
}

# Kernel-level anti-loopback shield for mihomo's own sockets (routing-mark: 16777216 = 0x1000000).
# Ensures mihomo's outbound dials and DNS queries skip table 2022 even without SO_BINDTODEVICE,
# allowing zero-millisecond kernel default-route following (pref 8920 -> Android Netd pref 31000/22000)
# and preventing loopback storms / Fake-IP self-poisoning during offline or airplane mode.
sync_self_bypass() {
  sb_r4="$1"
  sb_r6="$2"
  is_running || {
    while ip -4 rule del pref 8920 2>/dev/null; do :; done
    while ip -6 rule del pref 8920 2>/dev/null; do :; done
    while ip -4 rule del pref 8995 2>/dev/null; do :; done
    return 0
  }
  [ -n "$sb_r4" ] || sb_r4="$(ip -4 rule show 2>/dev/null)"
  if printf '%s\n' "$sb_r4" | grep -q '^9010:'; then
    if ! printf '%s\n' "$sb_r4" | grep -q '^8920:'; then
      ip -4 rule add pref 8920 fwmark "$SELF_MARK/$SELF_MARK" goto 9010 2>/dev/null
    fi
    # Route any lingering fake-ip (198.18.0.0/16) packets from shared netd cache back into
    # mihomo0 even for excluded/unselected UIDs during mode transitions.
    if ! printf '%s\n' "$sb_r4" | grep -q '^8995:'; then
      ip -4 rule add pref 8995 to 198.18.0.0/16 lookup 2022 2>/dev/null
    fi
  fi
  [ -n "$sb_r6" ] || sb_r6="$(ip -6 rule show 2>/dev/null)"
  if printf '%s\n' "$sb_r6" | grep -q '^9010:'; then
    if ! printf '%s\n' "$sb_r6" | grep -q '^8920:'; then
      ip -6 rule add pref 8920 fwmark "$SELF_MARK/$SELF_MARK" goto 9010 2>/dev/null
    fi
  fi
  return 0
}

has_self_bypass() {
  hb_r4="$1"
  hb_r6="$2"
  [ -n "$hb_r4" ] || hb_r4="$(ip -4 rule show 2>/dev/null)"
  printf '%s\n' "$hb_r4" | grep -q '^8920:' || return 1
  if [ -n "$hb_r6" ]; then
    if printf '%s\n' "$hb_r6" | grep -q '^9010:'; then
      printf '%s\n' "$hb_r6" | grep -q '^8920:' || return 1
    fi
  fi
  return 0
}

has_kernel_default_routing() {
  kd_r4="$1"
  kd_r6="$2"
  if printf '%s\n%s\n' "$kd_r4" "$kd_r6" | grep -Eq '^(31000|22000):.*fwmark 0x0/0xffff.*lookup'; then
    return 0
  fi
  if ip -4 route show table main 2>/dev/null | grep -q '^default '; then
    return 0
  fi
  if ip -6 route show table main 2>/dev/null | grep -q '^default '; then
    return 0
  fi
  return 1
}

# True when mihomo carries routing-mark 16777216, kernel pref 8920 bypass is installed,
# and Android Netd (pref 31000 on Android 12+, pref 22000 on Android 8-11) or main default
# routing is available. In this mode interface-name stays empty so outbound sockets follow
# kernel default-network swaps in 0ms without stale SO_BINDTODEVICE ENETUNREACH storms.
mark_routing_ready() {
  mr_cfg="$1"
  mr_r4="$2"
  mr_r6="$3"
  printf '%s' "$mr_cfg" | grep -Eq "\"routing-mark\":[[:space:]]*$SELF_MARK_DEC([^0-9]|$)" || return 1
  has_self_bypass "$mr_r4" "$mr_r6" || return 1
  has_kernel_default_routing "$mr_r4" "$mr_r6" || return 1
  return 0
}

# ---------- lightweight hotspot / tethering direct bypass ----------
# Zero-iptables bypass: keeps tethered clients (Wi-Fi hotspot / USB / BT) completely
# direct as if the proxy were off, with zero NAT/FORWARD overhead.
# Uses sed instead of awk so stock Pixel / minimal toybox ROMs without awk also work.

TETHER_SIG=""

list_tether_ifaces_from_rules() {
  lt_r4="$1"
  lt_r6="$2"
  {
    printf '%s\n' "$lt_r4"
    printf '%s\n' "$lt_r6"
  } | sed -n 's/^[0-9]*:.*iif \([^ ]*\) lookup .*/\1/p' | while read -r d; do
    case "$d" in
      ""|lo|"$TUN"|dummy*|rmnet*|ccmni*|v4-*|tun*|utun*|abd_*) ;;
      *) echo "$d" ;;
    esac
  done
  ip -o link show up 2>/dev/null | sed -n 's/^[0-9]*: \([^:@]*\).*/\1/p' | while read -r d; do
    case "$d" in
      ap[0-9]*|ap_*|swlan*|softap*|rndis*|ncm*|bt-pan|wlan[1-9]*) echo "$d" ;;
    esac
  done
}

tether_subnets_v4() {
  dev="$1"
  {
    ip -4 route show table local_network dev "$dev" 2>/dev/null
    ip -4 route show dev "$dev" proto kernel 2>/dev/null
  } | sed -n 's/^\([0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\/[0-9][0-9]*\).*/\1/p' | sort -u
}

tether_subnets_v6() {
  dev="$1"
  {
    ip -6 route show table local_network dev "$dev" 2>/dev/null
    ip -6 route show dev "$dev" proto kernel 2>/dev/null
  } | sed -n 's/^\([0-9a-fA-F:][0-9a-fA-F:]*\/[0-9][0-9]*\).*/\1/p' | grep -viE '^(fe80:|ff|::/)' | sort -u
}

sync_tether_bypass() {
  tb_r4="$1"
  tb_r6="$2"
  [ -n "$tb_r4" ] || tb_r4="$(ip -4 rule show 2>/dev/null)"
  printf '%s\n' "$tb_r4" | grep -q '^9010:' || return 0
  # Fast-exit when no hotspot/AP interface is up and no previous tether rules exist.
  if [ -z "$TETHER_SIG" ] && ! ip -o link show up 2>/dev/null | grep -qE ': (ap[0-9]|ap_|swlan|softap|rndis|ncm|bt-pan|wlan[1-9])'; then
    return 0
  fi
  [ -n "$tb_r6" ] || tb_r6="$(ip -6 rule show 2>/dev/null)"
  ifaces=$(list_tether_ifaces_from_rules "$tb_r4" "$tb_r6" | sort -u)
  sig=""
  for dev in $ifaces; do
    [ -n "$dev" ] || continue
    s4=$(tether_subnets_v4 "$dev" | tr '\n' ',')
    s6=$(tether_subnets_v6 "$dev" | tr '\n' ',')
    sig="${sig}${dev}|${s4}|${s6};"
  done
  # Fast path: topology unchanged and rules still installed.
  if [ "$sig" = "$TETHER_SIG" ]; then
    if [ -z "$ifaces" ] || printf '%s\n' "$tb_r4" | grep -q '^8990:'; then
      return 0
    fi
  fi
  while ip -4 rule del pref 8990 2>/dev/null; do :; done
  while ip -6 rule del pref 8990 2>/dev/null; do :; done
  if [ -n "$ifaces" ]; then
    has_v6_9010=0
    printf '%s\n' "$tb_r6" | grep -q '^9010:' && has_v6_9010=1
    # Keep local_network LAN routes & dnsmasq (UID 1052) ahead of table 2022.
    ip -4 rule add pref 8990 lookup local_network suppress_prefixlength 0 2>/dev/null ||
      ip -4 rule add pref 8990 lookup 97 suppress_prefixlength 0 2>/dev/null
    ip -4 rule add pref 8990 uidrange 1052-1052 goto 9010 2>/dev/null
    if [ "$has_v6_9010" = "1" ]; then
      ip -6 rule add pref 8990 lookup local_network suppress_prefixlength 0 2>/dev/null ||
        ip -6 rule add pref 8990 lookup 97 suppress_prefixlength 0 2>/dev/null
      ip -6 rule add pref 8990 uidrange 1052-1052 goto 9010 2>/dev/null
    fi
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
  fi
  TETHER_SIG="$sig"
  return 0
}

# ---------- standby network validation bypass ----------
# Android NetworkStack (UID 1073) & netd DNS (UID 1051) probe standby/candidate
# physical networks (e.g. 5G while on weak Wi-Fi, or candidate Wi-Fi while on 5G)
# using explicit per-network fwmarks (0x10000 | netId, pref 13000/16000). Without
# bypassing those non-default marks ahead of sing-tun's pref 9001, probes for 5G
# get hijacked into mihomo0 and sent out the stalled Wi-Fi, blocking automatic
# Wi-Fi -> 5G failover. The active default network stays untouched.

cleanup_netprobe() {
  while ip -4 rule del pref 8930 2>/dev/null; do :; done
  while ip -6 rule del pref 8930 2>/dev/null; do :; done
  return 0
}

standby_probe_marks_from_rules() {
  sp_cur="$1"
  sp_r4="$2"
  sp_r6="$3"
  [ -n "$sp_cur" ] || return 0
  {
    printf '%s\n' "$sp_r4"
    printf '%s\n' "$sp_r6"
  } |
    grep -E '^(13000|16000):' |
    sed -n 's/^[0-9]*:.*fwmark \(0x1[0-9a-fA-F][0-9a-fA-F][0-9a-fA-F][0-9a-fA-F]\)\/0x1ffff.* lookup \([^ ]*\).*/\1 \2/p' |
    sort -u |
    while read -r mark tbl; do
      [ -n "$mark" ] && [ -n "$tbl" ] || continue
      dev="$(resolve_table_uplink "$tbl" "$sp_r4")" || continue
      [ "$dev" != "$sp_cur" ] && echo "$mark"
    done | sort -u
}

sync_netprobe() {
  sn_cur="$1"
  sn_r4="$2"
  sn_r6="$3"
  cleanup_netprobe
  is_running || return 0
  [ -n "$sn_cur" ] || return 0
  [ -n "$sn_r4" ] || sn_r4="$(ip -4 rule show 2>/dev/null)"
  [ -n "$sn_r6" ] || sn_r6="$(ip -6 rule show 2>/dev/null)"
  marks="$(standby_probe_marks_from_rules "$sn_cur" "$sn_r4" "$sn_r6")"
  [ -n "$marks" ] || return 0
  has_9010_v4=0; printf '%s\n' "$sn_r4" | grep -q '^9010:' && has_9010_v4=1
  has_9010_v6=0; printf '%s\n' "$sn_r6" | grep -q '^9010:' && has_9010_v6=1
  for m in $marks; do
    if [ "$has_9010_v4" -eq 1 ]; then
      ip -4 rule add pref 8930 fwmark "${m}/0x1ffff" uidrange 1073-1073 goto 9010 2>/dev/null
      ip -4 rule add pref 8930 fwmark "${m}/0x1ffff" uidrange 1051-1051 goto 9010 2>/dev/null
    fi
    if [ "$has_9010_v6" -eq 1 ]; then
      ip -6 rule add pref 8930 fwmark "${m}/0x1ffff" uidrange 1073-1073 goto 9010 2>/dev/null
      ip -6 rule add pref 8930 fwmark "${m}/0x1ffff" uidrange 1051-1051 goto 9010 2>/dev/null
    fi
  done
  echo "level=info msg=\"[netprobe] standby validation bypass active for marks: $(echo $marks) (default=$sn_cur)\"" >> "$LOGF"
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
  vpn_rules=$(ip -4 rule show 2>/dev/null | grep -c 'fwmark 0x0/0x20000 uidrange')
  if [ "${vpn_rules:-0}" -gt 0 ]; then
    echo "level=warning msg=\"[preflight] $vpn_rules VPN-like ip rule(s) present; mihomo interface auto-detect may misread them\"" >> "$LOGF"
  fi
  return 0
}

# IPv6 is handled at the TUN boundary. tun.ipv6 stays enabled so IPv6 does not
# leak, and when the config contains IP-CIDR6,::/0,REJECT (the user turned IPv6
# off) we reject only packets whose output interface is the proxy TUN. Telephony
# uses rmnet_dataX, never mihomo0, so IMS/VoLTE on an IPv6-only PDN is untouched.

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

is_valid_uplink_name() {
  case "$1" in
    ""|local|main|default|local_network|mihomo0|lo|tun*|utun*|dummy*|abd_*|*_local|rndis*|ncm*|swlan*|ap[0-9]*|ap_*|softap*|bt-pan) return 1 ;;
  esac
  # Reject pure numeric routing table IDs (e.g. 1024, 1032) and malformed tokens.
  case "$1" in
    *[!0-9]*) ;;
    *) return 1 ;;
  esac
  case "$1" in
    *[!A-Za-z0-9_.-]*) return 1 ;;
  esac
  [ -d "/sys/class/net/$1" ] || return 1
  ip link show dev "$1" 2>/dev/null | grep -q 'UP' || return 1
  return 0
}

# Stable IP token for change detection: prefer IPv4 so routine RFC 4941 IPv6 privacy
# address rotations never cause false handoffs; on IPv6-only cellular links ignore
# temporary/deprecated addresses.
iface_addr_token() {
  [ -n "$1" ] || return 0
  ip4=$(ip -4 addr show dev "$1" scope global 2>/dev/null | sed -n 's/.*inet \([^/ ]*\).*/\1/p' | head -n 1)
  if [ -n "$ip4" ]; then
    echo "$ip4"
    return 0
  fi
  ip6=$(ip -6 addr show dev "$1" scope global 2>/dev/null | grep -v 'temporary' | grep -v 'deprecated' | sed -n 's/.*inet6 \([^/ ]*\).*/\1/p' | head -n 1)
  if [ -z "$ip6" ]; then
    ip6=$(ip -6 addr show dev "$1" scope global 2>/dev/null | grep -v 'deprecated' | sed -n 's/.*inet6 \([^/ ]*\).*/\1/p' | head -n 1)
  fi
  echo "$ip6"
}

# Resolve the real internet-capable physical device behind a routing table name or numeric
# Netd table ID (e.g. 1024, 1032), while explicitly rejecting restricted Android 16
# VoLTE/IMS/MMS/XCAP PDNs marked 0xc*/0xd* (such as rmnet_data0/1/2).
resolve_table_uplink() {
  tbl="$1"
  rt_rules="$2"
  [ -n "$tbl" ] || return 1
  case "$tbl" in
    local|main|default|local_network|2022|233|234) return 1 ;;
  esac
  if [ -n "$rt_rules" ] && printf '%s\n' "$rt_rules" | grep -qE "fwmark 0x[cd][0-9a-f]*/.* lookup ${tbl}($|[[:space:]])"; then
    return 1
  fi
  dev=$(ip -4 route show table "$tbl" 2>/dev/null | sed -n '/^default /s/.* dev \([^ ]*\).*/\1/p' | head -n 1)
  if [ -z "$dev" ]; then
    dev=$(ip -6 route show table "$tbl" 2>/dev/null | sed -n '/^default /s/.* dev \([^ ]*\).*/\1/p' | head -n 1)
  fi
  [ -n "$dev" ] || return 1
  if [ -n "$rt_rules" ] && [ "$dev" != "$tbl" ] && printf '%s\n' "$rt_rules" | grep -qE "fwmark 0x[cd][0-9a-f]*/.* lookup ${dev}($|[[:space:]])"; then
    return 1
  fi
  is_valid_uplink_name "$dev" || return 1
  [ -n "$(iface_addr_token "$dev")" ] || return 1
  echo "$dev"
  return 0
}

default_uplink_from_rules() {
  du_r4="$1"
  du_r6="$2"
  # 1) Android 12+ Netd default network (pref 31000) & Android 8-11 (pref 22000).
  for pref in 31000 22000; do
    for tbl in $(printf '%s\n' "$du_r4" | sed -n "s/^${pref}:.*lookup \([^ ]*\).*/\1/p"); do
      if dev="$(resolve_table_uplink "$tbl" "$du_r4")"; then
        echo "$dev"
        return 0
      fi
    done
    if [ -n "$du_r6" ]; then
      for tbl in $(printf '%s\n' "$du_r6" | sed -n "s/^${pref}:.*lookup \([^ ]*\).*/\1/p"); do
        if dev="$(resolve_table_uplink "$tbl" "$du_r6")"; then
          echo "$dev"
          return 0
        fi
      done
    fi
  done

  # 2) Non-restricted default-network rules (fwmark 0x0/0xffff, pref 23000, or plain from all).
  cand=""
  best=""
  old_ifs="$IFS"
  IFS='
'
  for line in $du_r4; do
    case "$line" in
      *"lookup 2022"*|*"lookup local"*|*"lookup main"*|*"lookup default"*|*"lookup local_network"*) continue ;;
      *"oif "*|*"uidrange"*) continue ;;
      *"fwmark 0x0/0xffff"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if dev="$(resolve_table_uplink "$tbl" "$du_r4")"; then best="$dev"; break; fi
        ;;
      23000:*"fwmark 0x"*"/0x1ffff"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if [ -z "$cand" ]; then
          if dev="$(resolve_table_uplink "$tbl" "$du_r4")"; then cand="$dev"; fi
        fi
        ;;
      *"fwmark"*|*"iif "*) continue ;;
      *"from all"*"lookup "*)
        tbl=$(printf '%s\n' "$line" | sed -n 's/.*lookup \([^ ]*\).*/\1/p')
        if dev="$(resolve_table_uplink "$tbl" "$du_r4")"; then best="$dev"; break; fi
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

  # 3) Fallback for non-Netd layouts: inspect main default route.
  dev=$(ip -4 route show table main 2>/dev/null | sed -n '/^default /s/.* dev \([^ ]*\).*/\1/p' | head -n 1)
  if [ -z "$dev" ]; then
    dev=$(ip -6 route show table main 2>/dev/null | sed -n '/^default /s/.* dev \([^ ]*\).*/\1/p' | head -n 1)
  fi
  if is_valid_uplink_name "$dev" && [ -n "$(iface_addr_token "$dev")" ]; then
    echo "$dev"
    return 0
  fi
  echo ""
}

default_uplink_iface() {
  r4="$(ip -4 rule show 2>/dev/null)"
  dev="$(default_uplink_from_rules "$r4" "")"
  if [ -n "$dev" ]; then
    echo "$dev"
    return 0
  fi
  default_uplink_from_rules "$r4" "$(ip -6 rule show 2>/dev/null)"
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
    # Backgrounded so netwatch never blocks on goAsync()'s overlay animation.
    am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 --es message "$msg" >/dev/null 2>&1 &
  elif command -v cmd >/dev/null 2>&1; then
    cmd notification post -t "FhClash" tunclash_net "$msg" >/dev/null 2>&1 &
  fi
}

# Soft reload to recreate stateful QUIC/UDP outbound pools on network change.
# When mark-based routing is active (use_mark=1), reload $CFG directly (empty interface-name)
# and verify pref 8920 afterwards; on fallback ROMs without mark routing, pre-pin interface-name.
soft_reload_with_uplink() {
  sr_if="$1"
  use_mark="${2:-0}"
  if [ "$use_mark" -eq 1 ]; then
    raw_http PUT "/configs?force=false" "{\"path\":\"$CFG\"}" >/dev/null
    sync_self_bypass
    return 0
  fi
  if is_valid_uplink_name "$sr_if" && [ -f "$CFG" ]; then
    {
      printf 'interface-name: "%s"\n' "$sr_if"
      grep -v '^interface-name:' "$CFG"
    } > "$RELOAD_CFG" 2>/dev/null
    if [ -s "$RELOAD_CFG" ]; then
      chmod 644 "$RELOAD_CFG" 2>/dev/null
      raw_http PUT "/configs?force=false" "{\"path\":\"$RELOAD_CFG\"}" >/dev/null
      rm -f "$RELOAD_CFG"
      sync_self_bypass
      return 0
    fi
  fi
  raw_http PUT "/configs?force=false" "{\"path\":\"$CFG\"}" >/dev/null
  sync_self_bypass
}

# Return 0 if the active outbound leaf uses a stateful QUIC/UDP pool (Hysteria2/TUIC/
# AnyTLS/WireGuard/SSH); 1 for plain TCP/DIRECT (no soft reload needed); 2 if unknown.
active_leaf_is_stateful() {
  pj="$(raw_http GET /proxies "")"
  [ -n "$pj" ] || return 2
  lines="$(printf '%s' "$pj" | tr '}' '\n')"
  cur=""
  if printf '%s\n' "$lines" | grep -Fq '"name":"🚀 节点选择"'; then
    cur="🚀 节点选择"
  else
    cur="$(printf '%s\n' "$lines" | grep -F '"type":"Selector"' | grep -Fv '"name":"GLOBAL"' | head -n 1 | sed -n 's/.*"name":"\([^"]*\)".*/\1/p')"
  fi
  [ -n "$cur" ] || return 2
  hop=0
  while [ $hop -lt 5 ]; do
    hop=$((hop+1))
    line="$(printf '%s\n' "$lines" | grep -F "\"name\":\"$cur\"" | head -n 1)"
    [ -n "$line" ] || return 2
    nxt="$(printf '%s' "$line" | sed -n 's/.*"now":"\([^"]*\)".*/\1/p')"
    if [ -z "$nxt" ] || [ "$nxt" = "$cur" ]; then
      ptype="$(printf '%s' "$line" | sed -n 's/.*"type":"\([^"]*\)".*/\1/p' | tr 'A-Z' 'a-z')"
      case "$ptype" in
        hysteria|hysteria2|tuic|anytls|wireguard|ssh) return 0 ;;
        "") return 2 ;;
        *) return 1 ;;
      esac
    fi
    cur="$nxt"
  done
  return 2
}

# Flush Android netd's shared DNS cache so stale fake-ip (198.18.0.x) or old-network
# answers never poison unselected apps across per-app / global mode transitions.
flush_android_dns() {
  command -v ndc >/dev/null 2>&1 || return 0
  ndc resolver flushdefaultif >/dev/null 2>&1
  for nid in $(ip -4 rule show 2>/dev/null | sed -n 's/^16000:.*fwmark 0x100\([0-9a-fA-F][0-9a-fA-F]\)\/0x1ffff.*/\1/p' | sort -u); do
    dec=$(printf '%d' "0x$nid" 2>/dev/null)
    [ -n "$dec" ] && [ "$dec" -gt 0 ] && ndc resolver flushnet "$dec" >/dev/null 2>&1
  done
  return 0
}

rebind_uplink() {
  target_if="$1"
  target_ip="$2"
  live_cfg="$3"
  reason="$4"
  use_mark="${5:-0}"
  is_valid_uplink_name "$target_if" || return 1
  [ -n "$target_ip" ] || return 1
  live_mode="$(printf '%s' "$live_cfg" | sed -n 's/.*"mode":"\([^"]*\)".*/\1/p')"
  live_if="$(printf '%s' "$live_cfg" | sed -n 's/.*"interface-name":"\([^"]*\)".*/\1/p')"
  did_reload=0
  # Reset persistent QUIC/UDP outbound pools only when the active leaf actually uses one;
  # plain TCP/VLESS/VMess/SS/Trojan skips full reload for instant handoff.
  if [ "$live_mode" != "direct" ] && grep -qiE 'type:[[:space:]]*(hysteria2?|tuic|anytls|wireguard|ssh)' "$CFG" 2>/dev/null; then
    active_leaf_is_stateful
    sf=$?
    if [ "$sf" -eq 0 ] || { [ "$sf" -eq 2 ] && [ "$reason" = "handoff" ]; }; then
      soft_reload_with_uplink "$target_if" "$use_mark"
      did_reload=1
    fi
  fi
  if [ "$use_mark" -eq 1 ]; then
    if [ -n "$live_if" ] || [ "$did_reload" -eq 1 ]; then
      case "$live_mode" in
        rule|global|direct)
          raw_http_ok PATCH /configs "{\"interface-name\":\"\",\"mode\":\"$live_mode\"}" || return 1
          ;;
        *)
          raw_http_ok PATCH /configs '{"interface-name":""}' || return 1
          ;;
      esac
    fi
  else
    case "$live_mode" in
      rule|global|direct)
        raw_http_ok PATCH /configs "{\"interface-name\":\"$target_if\",\"mode\":\"$live_mode\"}" || return 1
        ;;
      *)
        raw_http_ok PATCH /configs "{\"interface-name\":\"$target_if\"}" || return 1
        ;;
    esac
  fi
  raw_http DELETE /connections "" >/dev/null
  raw_http POST /cache/dns/flush "" >/dev/null
  flush_android_dns
  printf '%s' "${target_if}|${target_ip}" > "$LAST_UPLINK_FILE" 2>/dev/null
  return 0
}

# ---------- standalone module failover & scheduled sub auto-update ----------
sub_update_hours() {
  h=$(cat "$DIR/sub_update_hours" 2>/dev/null | tr -d '\r\n ')
  case "$h" in
    ''|*[!0-9]*) echo "24" ;;
    *)
      if [ "$h" -le 0 ]; then echo "0"
      elif [ "$h" -gt 168 ]; then echo "168"
      else echo "$h"; fi
      ;;
  esac
}

update_subs_standalone() {
  [ -s "$DIR/subs.list" ] || return 1
  command -v curl >/dev/null 2>&1 || return 1
  mkdir -p "$DIR/data" "$DIR/run" 2>/dev/null
  old_hash=$(sha256sum "$CFG" 2>/dev/null | cut -d' ' -f1)
  k=""
  [ -f "$DIR/skip_tls" ] && k="-k"
  idx=0
  ok=0
  while IFS='|' read -r sname surl; do
    [ -z "$sname" ] && continue
    case "$surl" in
      http://*|https://*)
        tmp="$DIR/data/sub${idx}.tmp"
        dst="$DIR/data/sub${idx}.yaml"
        rm -f "$tmp"
        if curl -fsSL $k --max-time 35 -o "$tmp" "$surl" 2>/dev/null &&
          [ -s "$tmp" ] &&
          ! head -c 256 "$tmp" 2>/dev/null | tr -d ' \t\r\n' | grep -q '^<'; then
          mv -f "$tmp" "$dst"
          rm -f "$DIR/data/p${idx}.yaml" 2>/dev/null
          ok=$((ok+1))
        else
          rm -f "$tmp"
        fi
        ;;
    esac
    idx=$((idx+1))
  done < "$DIR/subs.list"
  touch "$DIR/run/last_sub_update" 2>/dev/null
  [ "$ok" -gt 0 ] || return 1
  if sh "$DIR/gen.sh" >/dev/null 2>&1; then
    new_hash=$(sha256sum "$CFG" 2>/dev/null | cut -d' ' -f1)
    if is_running && [ "$old_hash" != "$new_hash" ]; then
      raw_http PUT "/configs?force=true" "{\"path\":\"$CFG\"}" >/dev/null
      sync_self_bypass
      cleanup_ipv6
      block_tun_ipv6
      pin_uplink
      sync_tether_bypass
      echo "level=info msg=\"[netwatch] standalone auto-updated $ok subscription(s) and hot-reloaded config\"" >> "$LOGF"
    else
      echo "level=info msg=\"[netwatch] standalone auto-updated $ok subscription(s) (no config diff, reload skipped)\"" >> "$LOGF"
    fi
    return 0
  fi
  echo "level=warning msg=\"[netwatch] standalone subscription validation failed; kept existing config\"" >> "$LOGF"
  return 1
}

url_encode() {
  printf '%s' "$1" | od -An -tx1 -v | tr -s ' \n' '\n' | sed '/^$/d; s/^/%/' | tr -d '\n'
}

# Prints "group<TAB>now<TAB>leaf" for the main Selector group.
active_selector_and_leaf() {
  pj="$(raw_http GET /proxies "")"
  [ -n "$pj" ] || return 1
  lines="$(printf '%s' "$pj" | tr '}' '\n')"
  grp=""
  if printf '%s\n' "$lines" | grep -Fq '"name":"🚀 节点选择"'; then
    grp="🚀 节点选择"
  else
    grp="$(printf '%s\n' "$lines" | grep -F '"type":"Selector"' | grep -Fv '"name":"GLOBAL"' | head -n 1 | sed -n 's/.*"name":"\([^"]*\)".*/\1/p')"
  fi
  [ -n "$grp" ] || return 1
  gline="$(printf '%s\n' "$lines" | grep -F "\"name\":\"$grp\"" | head -n 1)"
  now="$(printf '%s' "$gline" | sed -n 's/.*"now":"\([^"]*\)".*/\1/p')"
  [ -n "$now" ] || return 1
  cur="$now"
  hop=0
  while [ $hop -lt 5 ]; do
    hop=$((hop+1))
    line="$(printf '%s\n' "$lines" | grep -F "\"name\":\"$cur\"" | head -n 1)"
    [ -n "$line" ] || break
    nxt="$(printf '%s' "$line" | sed -n 's/.*"now":"\([^"]*\)".*/\1/p')"
    if [ -z "$nxt" ] || [ "$nxt" = "$cur" ]; then
      break
    fi
    cur="$nxt"
  done
  printf '%s\t%s\t%s\n' "$grp" "$now" "$cur"
  return 0
}

close_connections_for_nodes() {
  cn_bad1="$1"
  cn_bad2="$2"
  cj="$(raw_http GET /connections "")"
  [ -n "$cj" ] || return 0
  printf '%s' "$cj" | tr '}' '\n' | while read -r rec; do
    case "$rec" in
      *'"id":"'*) ;;
      *) continue ;;
    esac
    cid="$(printf '%s' "$rec" | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')"
    [ -n "$cid" ] || continue
    case "$rec" in
      *'"chains":["DIRECT"]'*) continue ;;
    esac
    matched=0
    if [ -n "$cn_bad1" ]; then
      case "$rec" in
        *"\"$cn_bad1\""*) matched=1 ;;
      esac
    fi
    if [ "$matched" -eq 0 ] && [ -n "$cn_bad2" ]; then
      case "$rec" in
        *"\"$cn_bad2\""*) matched=1 ;;
      esac
    fi
    if [ "$matched" -eq 1 ]; then
      raw_http DELETE "/connections/$cid" "" >/dev/null
    fi
  done
  return 0
}

standalone_failover() {
  is_running || return 0
  live_cfg="$(raw_http GET /configs "")"
  case "$live_cfg" in *'"mode":"direct"'*) return 0 ;; esac
  info="$(active_selector_and_leaf)" || return 0
  grp="$(printf '%s' "$info" | cut -f1)"
  cur_now="$(printf '%s' "$info" | cut -f2)"
  cur_leaf="$(printf '%s' "$info" | cut -f3)"
  [ -n "$grp" ] || return 0
  case "$cur_now" in ""|DIRECT|REJECT|COMPATIBLE|PASS) return 0 ;; esac
  case "$cur_leaf" in ""|DIRECT|REJECT|COMPATIBLE|PASS) return 0 ;; esac
  grp_enc="$(url_encode "$grp")"
  delays="$(raw_http GET "/group/$grp_enc/delay?timeout=3500&url=https%3A%2F%2Fwww.gstatic.com%2Fgenerate_204" "")"
  best_line="$(printf '%s' "$delays" |
    tr '{},' '\n' |
    sed -n 's/^"\(.*\)":[[:space:]]*\([1-9][0-9]*\)$/\2\t\1/p' |
    grep -Ev '(DIRECT|REJECT|COMPATIBLE|PASS|自动选择|故障转移|负载均衡|剩余流量|距离下次|套餐|到期|过期|重置|官网|网址|建议每日|更新订阅|有超时|客服|失联|公告|教程)' |
    while IFS='	' read -r ms node; do
      [ "$node" = "$cur_now" ] && continue
      [ "$node" = "$cur_leaf" ] && continue
      printf '%s\t%s\n' "$ms" "$node"
    done |
    sort -n | head -n 1)"
  if [ -n "$best_line" ]; then
    best_ms="${best_line%%	*}"
    best_node="${best_line#*	}"
    esc_node="$(printf '%s' "$best_node" | sed 's/\\/\\\\/g; s/"/\\"/g')"
    if raw_http_ok PUT "/proxies/$grp_enc" "{\"name\":\"$esc_node\"}"; then
      close_connections_for_nodes "$cur_now" "$cur_leaf"
      echo "level=info msg=\"[netwatch] standalone failover switched $grp: $cur_now -> $best_node (${best_ms}ms)\"" >> "$LOGF"
      return 0
    fi
  fi
  if [ -s "$DIR/subs.list" ] && command -v curl >/dev/null 2>&1; then
    now_ts=$(date +%s 2>/dev/null)
    last_sub_ts=$(stat -c %Y "$DIR/run/last_sub_update" 2>/dev/null)
    case "$now_ts:$last_sub_ts" in
      *[!0-9:]*) last_sub_ts=0 ;;
    esac
    if [ -n "$now_ts" ] && [ $((now_ts - ${last_sub_ts:-0})) -ge 1800 ]; then
      if curl -fsSI --max-time 4 https://connect.rom.miui.com/generate_204 >/dev/null 2>&1; then
        echo "level=warning msg=\"[netwatch] all nodes failed while direct internet is up; auto-updating standalone subscriptions\"" >> "$LOGF"
        update_subs_standalone
      fi
    fi
  fi
  return 0
}

stop_netwatch() {
  if [ -f "$WATCH_PIDF" ]; then
    WP=$(cat "$WATCH_PIDF" 2>/dev/null)
    if [ -n "$WP" ] && tr '\0' ' ' < "/proc/$WP/cmdline" 2>/dev/null | grep -q 'ctl\.sh'; then
      kill -TERM "$WP" 2>/dev/null
      i=0
      while kill -0 "$WP" 2>/dev/null && [ $i -lt 10 ]; do sleep 0.1; i=$((i+1)); done
      kill -9 "$WP" 2>/dev/null
    fi
    rm -f "$WATCH_PIDF"
  fi
}

netwatch_loop() {
  # Exit immediately on planned stop/restart so we never run crash-cleanup against a newly started core.
  trap 'exit 0' TERM INT HUP
  sleep 2
  r4="$(ip -4 rule show 2>/dev/null)"
  r6="$(ip -6 rule show 2>/dev/null)"
  prev_if="$(default_uplink_from_rules "$r4" "$r6")"
  prev_ip="$(iface_addr_token "$prev_if")"
  if [ -n "$prev_if" ] && [ -n "$prev_ip" ] && [ ! -f "$LAST_UPLINK_FILE" ]; then
    printf '%s' "${prev_if}|${prev_ip}" > "$LAST_UPLINK_FILE" 2>/dev/null
  fi
  sync_self_bypass "$r4" "$r6"
  sync_tether_bypass "$r4" "$r6"
  prev_probe="${prev_if}|$(standby_probe_marks_from_rules "$prev_if" "$r4" "$r6" | tr '\n' ',')"
  sync_netprobe "$prev_if" "$r4" "$r6"
  tick=0
  offline_ticks=0
  link_dropped=0
  last_handoff_ts=0
  last_failover_ts=0
  fail_err_prev=0
  fail_log_pos=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
  case "$fail_log_pos" in ''|*[!0-9]*) fail_log_pos=0 ;; esac
  while is_running; do
    sleep 1
    tick=$((tick+1))
    if [ $((tick % 60)) -eq 0 ]; then
      log_size=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
      case "$log_size" in ''|*[!0-9]*) log_size=0 ;; esac
      if [ "$log_size" -gt 10485760 ]; then
        cp -f "$LOGF" "$LOGF.old" 2>/dev/null
        : > "$LOGF"
        fail_log_pos=0
        echo "level=info msg=\"[log] rotated core.log at $log_size bytes\"" >> "$LOGF"
      fi
    fi

    # Cache ip rule dump once per tick to minimize netlink overhead & battery drain.
    r4="$(ip -4 rule show 2>/dev/null)"
    r6=""
    cur_if="$(default_uplink_from_rules "$r4" "")"
    if [ -z "$cur_if" ]; then
      r6="$(ip -6 rule show 2>/dev/null)"
      cur_if="$(default_uplink_from_rules "$r4" "$r6")"
    fi

    # Track hotspot bypass & standby network validation probes every 2s.
    if [ $((tick % 2)) -eq 0 ]; then
      [ -n "$r6" ] || r6="$(ip -6 rule show 2>/dev/null)"
      sync_tether_bypass "$r4" "$r6"
      cur_probe="${cur_if}|$(standby_probe_marks_from_rules "$cur_if" "$r4" "$r6" | tr '\n' ',')"
      if [ "$cur_probe" != "$prev_probe" ]; then
        prev_probe="$cur_probe"
        sync_netprobe "$cur_if" "$r4" "$r6"
      fi
    fi

    cur_ip="$(iface_addr_token "$cur_if")"
    if [ -z "$cur_if" ] || [ -z "$cur_ip" ]; then
      offline_ticks=$((offline_ticks+1))
      [ "$offline_ticks" -ge 2 ] && link_dropped=1
      # Never keep a dead or bogus SO_BINDTODEVICE binding while offline: with pref 8920
      # active, clearing interface-name avoids loopback and gives 0ms reconnect on link return.
      if [ $((tick % 5)) -eq 0 ]; then
        [ -n "$r6" ] || r6="$(ip -6 rule show 2>/dev/null)"
        has_self_bypass "$r4" "$r6" || { sync_self_bypass "$r4" "$r6"; r4="$(ip -4 rule show 2>/dev/null)"; r6="$(ip -6 rule show 2>/dev/null)"; }
        live_cfg="$(raw_http GET /configs "")"
        if printf '%s' "$live_cfg" | grep -q '"interface-name":'; then
          live_if="$(printf '%s' "$live_cfg" | sed -n 's/.*"interface-name":"\([^"]*\)".*/\1/p')"
          if [ -n "$live_if" ]; then
            if printf '%s' "$live_cfg" | grep -Eq "\"routing-mark\":[[:space:]]*$SELF_MARK_DEC([^0-9]|$)" && has_self_bypass "$r4" "$r6"; then
              raw_http PATCH /configs '{"interface-name":""}' >/dev/null
              echo "level=info msg=\"[netwatch] cleared stale interface binding ($live_if) while offline (pref 8920 active)\"" >> "$LOGF"
            elif ! is_valid_uplink_name "$live_if"; then
              raw_http PATCH /configs '{"interface-name":""}' >/dev/null
              echo "level=warning msg=\"[netwatch] cleared invalid outbound interface ($live_if)\"" >> "$LOGF"
            fi
          fi
        fi
      fi
      continue
    fi
    offline_ticks=0

    if [ "$cur_if" != "$prev_if" ] || [ "$cur_ip" != "$prev_ip" ] || [ "$link_dropped" -eq 1 ]; then
      sleep 1
      r4="$(ip -4 rule show 2>/dev/null)"
      r6="$(ip -6 rule show 2>/dev/null)"
      cur_if="$(default_uplink_from_rules "$r4" "$r6")"
      cur_ip="$(iface_addr_token "$cur_if")"
      if [ -z "$cur_if" ] || [ -z "$cur_ip" ]; then
        continue
      fi
      same_if=0
      [ "$cur_if" = "$prev_if" ] && same_if=1
      was_drop="$link_dropped"
      link_dropped=0
      last_handoff_ts=$(date +%s 2>/dev/null)
      case "$last_handoff_ts" in ''|*[!0-9]*) last_handoff_ts=0 ;; esac
      fail_err_prev=0
      fail_log_pos=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
      case "$fail_log_pos" in ''|*[!0-9]*) fail_log_pos=0 ;; esac
      has_self_bypass "$r4" "$r6" || { sync_self_bypass "$r4" "$r6"; r4="$(ip -4 rule show 2>/dev/null)"; r6="$(ip -6 rule show 2>/dev/null)"; }
      prev_probe="${cur_if}|$(standby_probe_marks_from_rules "$cur_if" "$r4" "$r6" | tr '\n' ',')"
      sync_netprobe "$cur_if" "$r4" "$r6"
      cur_tok="${cur_if}|${cur_ip}"
      handled_tok="$(cat "$LAST_UPLINK_FILE" 2>/dev/null)"
      live_cfg="$(raw_http GET /configs "")"
      live_if="$(printf '%s' "$live_cfg" | sed -n 's/.*"interface-name":"\([^"]*\)".*/\1/p')"
      use_mark=0
      expected_if="$cur_if"
      if mark_routing_ready "$live_cfg" "$r4" "$r6"; then
        use_mark=1
        expected_if=""
      fi
      if [ "$live_if" != "$expected_if" ] || [ "$handled_tok" != "$cur_tok" ] || [ "$was_drop" -eq 1 ]; then
        if rebind_uplink "$cur_if" "$cur_ip" "$live_cfg" "handoff" "$use_mark"; then
          prev_if="$cur_if"
          prev_ip="$cur_ip"
          last_handoff_ts=$(date +%s 2>/dev/null)
          case "$last_handoff_ts" in ''|*[!0-9]*) last_handoff_ts=0 ;; esac
          fail_err_prev=0
          fail_log_pos=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
          case "$fail_log_pos" in ''|*[!0-9]*) fail_log_pos=0 ;; esac
          if [ "$use_mark" -eq 1 ]; then
            echo "level=info msg=\"[netwatch] handoff recovered on $cur_if ($cur_ip) via mark-based routing, flushed stale connections & DNS\"" >> "$LOGF"
          else
            echo "level=info msg=\"[netwatch] rebound outbound interface => $cur_if ($cur_ip), flushed stale connections & DNS\"" >> "$LOGF"
          fi
          if [ "$same_if" -eq 0 ] || [ "$was_drop" -eq 1 ]; then
            notify_handoff "$cur_if"
          fi
        else
          echo "level=warning msg=\"[netwatch] failed to recover outbound routing on $cur_if; will retry\"" >> "$LOGF"
        fi
      else
        prev_if="$cur_if"
        prev_ip="$cur_ip"
      fi
    elif [ $((tick % 5)) -eq 0 ]; then
      # Periodic self-heal: keep pref 8920 intact, prefer mark-based routing (empty interface-name)
      # when supported, or fall back to pinning cur_if on non-standard ROMs.
      [ -n "$r6" ] || r6="$(ip -6 rule show 2>/dev/null)"
      if ! has_self_bypass "$r4" "$r6"; then
        sync_self_bypass "$r4" "$r6"
        r4="$(ip -4 rule show 2>/dev/null)"
        r6="$(ip -6 rule show 2>/dev/null)"
      fi
      live_cfg="$(raw_http GET /configs "")"
      live_if="$(printf '%s' "$live_cfg" | sed -n 's/.*"interface-name":"\([^"]*\)".*/\1/p')"
      if [ -n "$live_cfg" ]; then
        if mark_routing_ready "$live_cfg" "$r4" "$r6"; then
          if [ -n "$live_if" ]; then
            if rebind_uplink "$cur_if" "$cur_ip" "$live_cfg" "heal" 1; then
              prev_if="$cur_if"
              prev_ip="$cur_ip"
              echo "level=info msg=\"[netwatch] self-healed to mark-based routing (current=$cur_if $cur_ip)\"" >> "$LOGF"
            fi
          fi
        elif [ "$live_if" != "$cur_if" ]; then
          if rebind_uplink "$cur_if" "$cur_ip" "$live_cfg" "heal" 0; then
            prev_if="$cur_if"
            prev_ip="$cur_ip"
            echo "level=info msg=\"[netwatch] self-healed outbound interface => $cur_if ($cur_ip)\"" >> "$LOGF"
          fi
        fi
      fi
      # Passive smart node failover monitor (zero extra probes when healthy):
      # every 10s scan only newly appended log bytes for real proxy dial failures.
      if [ $((tick % 10)) -eq 0 ] && [ ! -f "$DIR/no_auto_failover" ]; then
        now_ts=$(date +%s 2>/dev/null)
        case "$now_ts" in ''|*[!0-9]*) now_ts=0 ;; esac
        cur_sz=$(wc -c < "$LOGF" 2>/dev/null | tr -d ' ')
        case "$cur_sz" in ''|*[!0-9]*) cur_sz=0 ;; esac
        if [ "$cur_sz" -lt "$fail_log_pos" ]; then
          fail_log_pos=0
          fail_err_prev=0
        fi
        cur_errs=0
        if [ "$cur_sz" -gt "$fail_log_pos" ]; then
          cur_errs=$(tail -c +$((fail_log_pos + 1)) "$LOGF" 2>/dev/null |
            grep -E 'level=(warning|error) msg="\[(TCP|UDP)\] dial ' |
            grep -v 'dial DIRECT ' |
            grep -v 'context canceled' |
            grep -c 'error:')
          case "$cur_errs" in ''|*[!0-9]*) cur_errs=0 ;; esac
          fail_log_pos="$cur_sz"
        fi
        win_errs=$((fail_err_prev + cur_errs))
        fail_err_prev="$cur_errs"
        trigger_failover=0
        if [ "$win_errs" -ge 3 ] && [ $((now_ts - last_handoff_ts)) -ge 15 ] && [ $((now_ts - last_failover_ts)) -ge 90 ]; then
          trigger_failover=1
        elif [ $((tick % 180)) -eq 0 ] && [ $((now_ts - last_handoff_ts)) -ge 20 ] && [ $((now_ts - last_failover_ts)) -ge 180 ] &&
          grep -qE '^log-level:[[:space:]]*(error|silent)' "$CFG" 2>/dev/null; then
          trigger_failover=1
        fi
        if [ "$trigger_failover" -eq 1 ] && [ ! -f "$DIR/run/paused" ]; then
          last_failover_ts="$now_ts"
          fail_err_prev=0
          if pm path com.mihomo.tproxy >/dev/null 2>&1; then
            pre_info="$(active_selector_and_leaf 2>/dev/null)"
            pre_grp="$(printf '%s' "$pre_info" | cut -f1)"
            pre_now="$(printf '%s' "$pre_info" | cut -f2)"
            pre_leaf="$(printf '%s' "$pre_info" | cut -f3)"
            echo "level=info msg=\"[netwatch] detected proxy dial failures (count=$win_errs); invoking smart node failover\"" >> "$LOGF"
            am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 --es action failover >/dev/null 2>&1 &
            (
              sleep 6
              is_running || exit 0
              [ -f "$DIR/no_auto_failover" ] && exit 0
              [ -f "$DIR/run/paused" ] && exit 0
              post_info="$(active_selector_and_leaf 2>/dev/null)" || exit 0
              post_grp="$(printf '%s' "$post_info" | cut -f1)"
              post_now="$(printf '%s' "$post_info" | cut -f2)"
              post_leaf="$(printf '%s' "$post_info" | cut -f3)"
              if [ -n "$pre_grp" ] && [ "$post_grp" = "$pre_grp" ] && [ "$post_now" = "$pre_now" ] && [ -n "$post_leaf" ]; then
                leaf_enc="$(url_encode "$post_leaf")"
                if ! raw_http_ok GET "/proxies/$leaf_enc/delay?timeout=2500&url=https%3A%2F%2Fwww.gstatic.com%2Fgenerate_204" ""; then
                  echo "level=info msg=\"[netwatch] app failover did not recover $post_leaf in 6s; running root failover fallback\"" >> "$LOGF"
                  standalone_failover
                fi
              fi
            ) >/dev/null 2>&1 &
          else
            echo "level=info msg=\"[netwatch] detected proxy dial failures (count=$win_errs); running standalone failover\"" >> "$LOGF"
            standalone_failover &
          fi
        fi
      fi
      # Standalone module scheduled subscription auto-update (only when App is not installed).
      if [ $((tick % 1800)) -eq 0 ] && [ -s "$DIR/subs.list" ] && ! pm path com.mihomo.tproxy >/dev/null 2>&1; then
        sh_hrs="$(sub_update_hours)"
        if [ "$sh_hrs" -gt 0 ]; then
          now_ts=$(date +%s 2>/dev/null)
          last_sub_ts=0
          if [ -f "$DIR/run/last_sub_update" ]; then
            last_sub_ts=$(stat -c %Y "$DIR/run/last_sub_update" 2>/dev/null)
          elif [ -f "$DIR/data/sub0.yaml" ]; then
            last_sub_ts=$(stat -c %Y "$DIR/data/sub0.yaml" 2>/dev/null)
          fi
          case "$now_ts:$last_sub_ts" in
            *[!0-9:]*) ;;
            *)
              if [ -n "$now_ts" ] && [ $((now_ts - last_sub_ts)) -ge $((sh_hrs * 3600)) ]; then
                update_subs_standalone &
              fi
              ;;
          esac
        fi
      fi
    fi
  done
  # Double-check after a short beat so a transient /proc read never tears down a live core.
  sleep 0.5
  if is_running; then
    exit 0
  fi
  cleanup_ipv6
  cleanup_rules
  echo "level=warning msg=\"[netwatch] core exited unexpectedly; restored direct networking\"" >> "$LOGF"
  if pm path com.mihomo.tproxy >/dev/null 2>&1; then
    am broadcast --user 0 -n com.mihomo.tproxy/.HandoffNotifyReceiver -f 0x01000000 \
      --es message "内核已退出 · 已恢复直连，请重新开启代理" --ez critical true >/dev/null 2>&1 &
  elif command -v cmd >/dev/null 2>&1; then
    cmd notification post -t "FhClash" tunclash_net "内核已退出 · 已恢复直连" >/dev/null 2>&1 &
  fi
  rm -f "$WATCH_PIDF"
}

start_netwatch() {
  stop_netwatch
  nohup sh "$0" netwatch >/dev/null 2>&1 &
  echo $! > "$WATCH_PIDF"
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
  r4="$(ip -4 rule show 2>/dev/null)"
  r6="$(ip -6 rule show 2>/dev/null)"
  up_if="$(default_uplink_from_rules "$r4" "$r6")"
  up_ip="$(iface_addr_token "$up_if")"
  live_cfg="$(raw_http GET /configs "")"
  live_if="$(printf '%s' "$live_cfg" | sed -n 's/.*"interface-name":"\([^"]*\)".*/\1/p')"
  if mark_routing_ready "$live_cfg" "$r4" "$r6"; then
    if [ -n "$live_if" ]; then
      raw_http_ok PATCH /configs '{"interface-name":""}' && {
        raw_http DELETE /connections "" >/dev/null
        raw_http POST /cache/dns/flush "" >/dev/null
      }
    fi
    if is_valid_uplink_name "$up_if" && [ -n "$up_ip" ]; then
      printf '%s' "${up_if}|${up_ip}" > "$LAST_UPLINK_FILE" 2>/dev/null
    fi
    echo "level=info msg=\"[start] mark-based routing active (pref 8920 -> kernel default; current=${up_if:-none} ${up_ip:-})\"" >> "$LOGF"
    return 0
  fi
  if is_valid_uplink_name "$up_if" && [ -n "$up_ip" ]; then
    if [ "$live_if" != "$up_if" ]; then
      raw_http_ok PATCH /configs "{\"interface-name\":\"$up_if\"}" &&
        raw_http DELETE /connections "" >/dev/null
    fi
    printf '%s' "${up_if}|${up_ip}" > "$LAST_UPLINK_FILE" 2>/dev/null
    echo "level=info msg=\"[start] pinned outbound interface => $up_if ($up_ip)\"" >> "$LOGF"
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
  rmdir "$START_LOCK" 2>/dev/null
}

start() {
  acquire_start_lock || { echo "start busy"; return 1; }
  trap 'release_start_lock' EXIT INT TERM
  if is_running; then
    release_start_lock
    trap - EXIT INT TERM
    echo "already running"
    return 0
  fi
  rm -f "$PIDF"
  stop_probe
  stop_netwatch
  cleanup_ipv6
  cleanup_rules
  mkdir -p $DIR/run $DIR/logs $DIR/data
  if [ -f "$LOGF" ]; then mv -f "$LOGF" "$LOGF.old"; fi
  preflight_conflicts
  cd $DIR/data || { release_start_lock; trap - EXIT INT TERM; return 1; }
  # Pre-bind the live physical uplink BEFORE mihomo spawns so the very first DNS/UDP
  # sockets use SO_BINDTODEVICE even on cold boot / CLI start.
  RUN_CFG="$CFG"
  init_if="$(default_uplink_iface)"
  if is_valid_uplink_name "$init_if" && [ -f "$CFG" ]; then
    {
      printf 'interface-name: "%s"\n' "$init_if"
      grep -v '^interface-name:' "$CFG"
    } > "$START_CFG" 2>/dev/null
    if [ -s "$START_CFG" ]; then
      chmod 644 "$START_CFG" 2>/dev/null
      RUN_CFG="$START_CFG"
    fi
  fi
  nohup $BIN -d $DIR/data -f "$RUN_CFG" >> $LOGF 2>&1 &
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
  # Wait for mihomo0 + table 2022 rules BEFORE applying bypass/probe rules or patching interface-name.
  wait_tun_ready
  r4="$(ip -4 rule show 2>/dev/null)"
  r6="$(ip -6 rule show 2>/dev/null)"
  sync_self_bypass "$r4" "$r6"
  block_tun_ipv6
  sync_tether_bypass "$r4" "$r6"
  pin_uplink
  sync_netprobe "$(default_uplink_from_rules "$r4" "$r6")" "$r4" "$r6"
  flush_android_dns
  start_netwatch
  release_start_lock
  trap - EXIT INT TERM
  echo started
  return 0
}

stop() {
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
  flush_android_dns
  release_start_lock
  echo stopped
}

case "$1" in
  start) start ;;
  stop) stop ;;
  restart) stop; sleep 0.5; start ;;
  status) if is_running; then echo running; else echo stopped; fi ;;
  start-probe) start_probe ;;
  stop-probe) stop_probe; echo "probe stopped" ;;
  probe-status) if is_probe_running; then echo running; else echo stopped; fi ;;
  cleanup) stop_probe; stop_netwatch; cleanup_ipv6; cleanup_rules; release_start_lock; echo cleaned ;;
  sync-ipv6|sync_ipv6) cleanup_ipv6; block_tun_ipv6; echo synced ;;
  sync-self-bypass|sync_self_bypass) sync_self_bypass; echo synced ;;
  flush-dns|flush_dns) flush_android_dns; echo flushed ;;
  sync-tether|sync_tether)
    r4="$(ip -4 rule show 2>/dev/null)"
    r6="$(ip -6 rule show 2>/dev/null)"
    sync_self_bypass "$r4" "$r6"
    sync_tether_bypass "$r4" "$r6"
    sync_netprobe "$(default_uplink_from_rules "$r4" "$r6")" "$r4" "$r6"
    echo synced
    ;;
  update_subs) update_subs_standalone && echo updated || echo unchanged_or_failed ;;
  failover) standalone_failover; echo done ;;
  netwatch) netwatch_loop ;;
  *) echo "usage: $0 start|stop|restart|status|cleanup|sync-ipv6|sync-tether|sync-self-bypass|update_subs|failover" ;;
esac
