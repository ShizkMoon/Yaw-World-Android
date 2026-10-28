#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

APK=${1:-apk/base.apk}
OUT=${2:-analysis}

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

echo "[1/5] SDK 包前缀"
rg -a -o 'L(com|cn|org|io|net)/[A-Za-z0-9_/$]+;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' \
    | cut -d/ -f1-3 \
    | sort | uniq -c | sort -nr \
    > "$OUT/strings/sdk-prefixes.txt"

echo "[2/5] URL 与 iydsj 主机"
rg -o 'https?://[A-Za-z0-9._~:/?#@!$&*+,;=%-]+' "$OUT/strings/classes.strings.txt" 2>/dev/null \
    | sed 's/[),;]*$//' | sort -u \
    > "$OUT/strings/endpoints.txt" || true

rg -o '[A-Za-z0-9._-]+\.iydsj\.com' "$OUT/strings/classes.strings.txt" 2>/dev/null \
    | sort | uniq -c | sort -nr \
    > "$OUT/strings/iydsj-hosts.txt" || true

echo "[3/5] 应用广告类与 SDK 类"
rg -a -o 'L(com|cn|org|io|net|android|androidx|kotlin)/[A-Za-z0-9_/$]+;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' | sort -u \
    > "$OUT/strings/class-descriptors.txt" || true

rg -a -o 'Lcom/zjwh/android_wh_physicalfitness/(advertise|mvi/splash|entity/ad)[A-Za-z0-9_/$]*;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' | sort -u \
    > "$OUT/strings/app-ad-classes.txt" || true

rg -a -o 'L(com/(bytedance|qq/e|kwad|baidu|tianmu|adgain|yfanads|jd/ad|miui/zeus|huawei/openalliance)|com/bykv/vk)[A-Za-z0-9_/$]*;' "$dex_tmp" \
    | sed 's/^L//;s/;$//' | sort -u \
    > "$OUT/strings/sdk-ad-classes.txt" || true

echo "[4/5] 广告位与配置字段"
rg -i 'XYZAdConfigBean|AdvOnOff|WhiteTeacher|ExpiredOpenScreen|IndexScreen|ReturnIndexScreen|MinePageAd|AdPosition|INTERSTITIAL_|NATIVE_EXPRESS' \
    "$OUT/strings/classes.strings.txt" \
    | sed 's/^[[:space:]]*//' | sort -u \
    > "$OUT/strings/ad-config-strings.txt" || true

echo "[5/5] manifest 组件计数"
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
echo "  $OUT/strings/app-ad-classes.txt"
echo "  $OUT/strings/sdk-ad-classes.txt"
echo "  $OUT/strings/ad-config-strings.txt"
echo "  $OUT/recon/manifest-counts.txt"

