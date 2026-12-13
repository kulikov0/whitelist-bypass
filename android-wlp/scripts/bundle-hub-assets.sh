#!/bin/sh
# Pull Direct conf + proxy-routes into APK assets before release assemble.
set -e
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
SLUG="${WLP_SLUG:-admin-car}"
HUB="${WLP_HUB:-https://ruserverhub.ru}"
OUT="$ROOT/app/src/main/assets/bundled"
mkdir -p "$OUT"

echo "bundle from $HUB slug=$SLUG"
if ! curl -fsS "$HUB/network/clients/$SLUG.conf" -o "$OUT/client.conf"; then
  echo "failed to fetch $HUB/network/clients/$SLUG.conf" >&2
  echo "create the hub client or set WLP_SLUG to an existing slug" >&2
  exit 1
fi
curl -fsS "$HUB/network/clients/proxy-routes.txt" -o "$OUT/proxy-routes.txt"
test -s "$OUT/client.conf"
test -s "$OUT/proxy-routes.txt"
echo "bundled $SLUG conf=$(wc -c < "$OUT/client.conf")b routes=$(wc -c < "$OUT/proxy-routes.txt")b"
