#!/usr/bin/env bash
# Downloads the mihomo core + geo databases used by the Android app.
# Usage: bash scripts/fetch-deps.sh [mihomo-version]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="${1:-v1.19.36}"
MIRROR="${MIRROR:-https://gh-proxy.com/}"

echo "==> mihomo ${VERSION}"
TMP="$(mktemp -d)"
curl -fL --retry 3 -o "$TMP/mihomo.gz" \
  "${MIRROR}https://github.com/MetaCubeX/mihomo/releases/download/${VERSION}/mihomo-android-arm64-v8-${VERSION}.gz"

ASSETS="$ROOT/Android/app/src/main/assets"
mkdir -p "$ASSETS"
gzip -t "$TMP/mihomo.gz"
cp "$TMP/mihomo.gz" "$ASSETS/mihomo.gz"
printf '%s\n' "${VERSION#v}" > "$ROOT/Android/app/src/main/assets/core.version"
echo "==> geo databases"
for f in geoip.metadb geosite.dat; do
  curl -fL --retry 3 -o "$TMP/$f" \
    "${MIRROR}https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/$f"
  cp "$TMP/$f" "$ROOT/Android/app/src/main/assets/$f"
done

rm -rf "$TMP"
echo "done: $(du -h "$ASSETS/mihomo.gz" | cut -f1) core, geo ok"