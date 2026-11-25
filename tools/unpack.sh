#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

APK=${1:-apk/base.apk}
OUT=${2:-analysis}

if [ ! -f "$APK" ]; then
    echo "APK 不存在: $APK" >&2
    exit 1
fi

mkdir -p "$OUT"/{recon,strings,libs,apktool,jadx}

echo "[1/5] aapt2 badging / manifest"
aapt2 dump badging "$APK" > "$OUT/recon/badging.txt"
aapt2 dump xmltree --file AndroidManifest.xml "$APK" > "$OUT/recon/manifest.xmltree"

echo "[2/5] zip 清单"
unzip -l "$APK" > "$OUT/recon/zip-list.txt"

echo "[3/5] apktool"
apktool d -f -o "$OUT/apktool" "$APK" >/dev/null

echo "[4/5] jadx（业务 dex 被加固时只会得到壳）"
jadx -d "$OUT/jadx" --no-res -j "$(nproc)" "$APK" >/dev/null 2>&1 || true

echo "[5/5] 抽出 arm64 native libs 与字符串"
unzip -o -q "$APK" 'lib/arm64-v8a/*' -d "$OUT/libs"
if [ -d "$OUT/libs/lib/arm64-v8a" ]; then
    mv "$OUT/libs/lib/arm64-v8a" "$OUT/libs/arm64-v8a"
    rmdir "$OUT/libs/lib" 2>/dev/null || true
fi

unzip -p "$APK" classes.dex | strings -n 5 > "$OUT/strings/classes.strings.txt"
if [ -f "$OUT/libs/arm64-v8a/libapp.so" ]; then
    strings -n 7 "$OUT/libs/arm64-v8a/libapp.so" > "$OUT/strings/libapp.strings.txt"
fi

smali_count=$(find "$OUT/apktool" -name '*.smali' 2>/dev/null | wc -l)
java_count=$(find "$OUT/jadx" -name '*.java' 2>/dev/null | wc -l)

echo
echo "apktool smali: $smali_count"
echo "jadx java:     $java_count"

if [ "$smali_count" -lt 100 ]; then
    cat >&2 <<'EOF'

警告：smali 文件少于 100，业务 dex 很可能被加固。
这时的 jadx/apktool 结果只能用来确认壳和 manifest，不能用来读广告逻辑。
下一步参考 `.agents/knowledge/analysis-target.md` 的脱壳章节。
EOF
fi

