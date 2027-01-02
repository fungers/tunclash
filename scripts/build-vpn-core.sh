#!/usr/bin/env bash
# Builds the embedded Android VPN Mihomo AAR (arm64-v8a) using gomobile bind.
# Usage: bash scripts/build-vpn-core.sh [mihomo-version]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CORE_DIR="$ROOT/vpn-core"
OUT_DIR="$ROOT/Android/vpn-core/libs"
OUT_AAR="$OUT_DIR/mihomo-vpn.aar"

VERSION="${1:-}"
if [ -z "$VERSION" ] && [ -f "$ROOT/Android/app/src/main/assets/core.version" ]; then
  VERSION="v$(tr -d ' \r\n' < "$ROOT/Android/app/src/main/assets/core.version")"
fi
VERSION="${VERSION:-v1.19.36}"

if ! command -v go >/dev/null 2>&1; then
  echo "error: go is required on PATH to build vpn-core" >&2
  exit 1
fi

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "error: ANDROID_HOME or ANDROID_SDK_ROOT must be set" >&2
  exit 1
fi

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] && [ -d "$SDK/ndk" ]; then
  for d in $(ls -1d "$SDK"/ndk/* 2>/dev/null | sort -V); do
    if [ -f "$d/meta/platforms.json" ]; then
      NDK="$d"
    fi
  done
fi
if [ -z "$NDK" ] || [ ! -f "$NDK/meta/platforms.json" ]; then
  echo "error: valid Android NDK not found under $SDK/ndk; set ANDROID_NDK_HOME" >&2
  exit 1
fi

TOOLS_DIR="$(mktemp -d)"
trap 'rm -rf "$TOOLS_DIR"' EXIT

echo "==> Building gomobile/gobind tools"
(
  cd "$CORE_DIR"
  go build -o "$TOOLS_DIR/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
)

mkdir -p "$OUT_DIR"
echo "==> Binding vpn-core (mihomo $VERSION) for android/arm64"
(
  cd "$CORE_DIR"
  PATH="$TOOLS_DIR:$PATH" \
  ANDROID_HOME="$SDK" \
  ANDROID_NDK_HOME="$NDK" \
  "$TOOLS_DIR/gomobile" bind \
    -trimpath \
    -target=android/arm64 \
    -androidapi=26 \
    -javapkg=com.mihomo.tproxy.vpn.bridge \
    -tags="with_gvisor,cmfa" \
    -ldflags="-s -w -X github.com/metacubex/mihomo/constant.Version=$VERSION" \
    -o "$OUT_AAR" \
    .
)

echo "done: $(du -h "$OUT_AAR" | cut -f1) -> $OUT_AAR"
