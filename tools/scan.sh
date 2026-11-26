#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

APK=${1:-apk/base.apk}
OUT=${2:-.scratch}

if [ ! -f "$APK" ]; then
    echo "APK 不存在: $APK" >&2
    exit 1
fi

mkdir -p "$OUT"/{recon,strings}

dex_tmp=$(mktemp)
trap 'rm -f "$dex_tmp"' EXIT
unzip -p "$APK" classes.dex > "$dex_tmp"

if [ ! -s "$OUT/strings/classes.strings.txt" ]; then
    strings -n 5 "$dex_tmp" > "$OUT/strings/classes.strings.txt"
fi

echo "[1/4] SDK 包前缀"
rg -a -o 'L(com|cn|org|io|net)/[A-Za-z0-9_/$]+;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' \
    | cut -d/ -f1-3 \
    | sort | uniq -c | sort -nr \
    > "$OUT/strings/sdk-prefixes.txt"

echo "[2/4] URL 与 iydsj 主机"
rg -o 'https?://[A-Za-z0-9._~:/?#@!$&*+,;=%-]+' "$OUT/strings/classes.strings.txt" 2>/dev/null \
    | sed 's/[),;]*$//' | sort -u \
    > "$OUT/strings/endpoints.txt" || true

rg -o '[A-Za-z0-9._-]+\.iydsj\.com' "$OUT/strings/classes.strings.txt" 2>/dev/null \
    | sort | uniq -c | sort -nr \
    > "$OUT/strings/iydsj-hosts.txt" || true

echo "[3/4] 类描述符"
rg -a -o 'L(com|cn|org|io|net|android|androidx|kotlin)/[A-Za-z0-9_/$]+;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' | sort -u \
    > "$OUT/strings/class-descriptors.txt" || true

echo "[4/4] manifest 组件计数"
{
    printf 'activity\t%s\n' "$(rg -c 'E: activity ' "$OUT/recon/manifest.xmltree" 2>/dev/null || echo 0)"
    printf 'service\t%s\n' "$(rg -c 'E: service ' "$OUT/recon/manifest.xmltree" 2>/dev/null || echo 0)"
    printf 'receiver\t%s\n' "$(rg -c 'E: receiver ' "$OUT/recon/manifest.xmltree" 2>/dev/null || echo 0)"
    printf 'provider\t%s\n' "$(rg -c 'E: provider ' "$OUT/recon/manifest.xmltree" 2>/dev/null || echo 0)"
    printf 'exported_true\t%s\n' "$(rg -c 'exported\(0x01010010\)=true' "$OUT/recon/manifest.xmltree" 2>/dev/null || echo 0)"
} > "$OUT/recon/manifest-counts.txt"

echo
echo "生成:"
echo "  $OUT/strings/sdk-prefixes.txt"
echo "  $OUT/strings/endpoints.txt"
echo "  $OUT/strings/iydsj-hosts.txt"
echo "  $OUT/strings/class-descriptors.txt"
echo "  $OUT/recon/manifest-counts.txt"

