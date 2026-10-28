#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

APK=${1:-apk/base.apk}

if [ ! -f "$APK" ]; then
    echo "APK 不存在: $APK" >&2
    exit 1
fi

echo "== SHA-256 =="
sha256sum "$APK"

echo
echo "== badging =="
aapt2 dump badging "$APK" | rg 'package:|application-label:|launchable-activity:|native-code:' | head -n 10

APKSIGNER=${APKSIGNER:-$(find -L "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -name apksigner -type f 2>/dev/null | sort -V | tail -n 1)}

if [ -n "$APKSIGNER" ]; then
    echo
    echo "== 签名 =="
    "$APKSIGNER" verify --print-certs "$APK" | head -n 5
    "$APKSIGNER" verify -v "$APK" | head -n 8
else
    echo "找不到 apksigner，跳过签名检查"
fi

echo
echo "== 加固迹象 =="
smali_count=$(find analysis/apktool -name '*.smali' 2>/dev/null | wc -l)
echo "smali 文件数: $smali_count"
if [ "$smali_count" -lt 100 ]; then
    echo "结论: 业务 dex 很可能被加固（正常应用通常远大于 100）"
fi

