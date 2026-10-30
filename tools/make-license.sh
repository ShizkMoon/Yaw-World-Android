#!/usr/bin/env bash
# Build the small "host APK" the NetEase SDK checks against.
#
# The SDK opens ApplicationInfo.sourceDir, walks the zip, and only hands out whitebox
# crypto when it finds the original signing block plus this exact asset entry. The
# result is a ~0.7 MB file instead of shipping the 330 MB original APK.
#
# Usage: tools/make-license.sh [path-to-official.apk] [output.apk]
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${1:-$REPO/apk/base.apk}"
OUT="${2:-$REPO/client/app/src/main/assets/license.apk}"

mkdir -p "$(dirname "$OUT")"
python3 "$REPO/tools/apksig-embed/make_license_apk.py" \
    "$SRC" "$OUT" assets/pic_error_78219.png

echo "license: $OUT ($(stat -c%s "$OUT") bytes)"
