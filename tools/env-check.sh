#!/usr/bin/env bash
set -euo pipefail

missing=0

check() {
    if command -v "$1" >/dev/null 2>&1; then
        printf 'ok    %-16s %s\n' "$1" "$(command -v "$1")"
    else
        printf 'MISS  %-16s\n' "$1"
        missing=1
    fi
}

check jadx
check apktool
check aapt2
check unzip
check sha256sum
check strings
check rg
check adb
check frida
check frida-dexdump

for tool in apksigner zipalign; do
    if command -v "$tool" >/dev/null 2>&1; then
        printf 'ok    %-16s %s\n' "$tool" "$(command -v "$tool")"
        continue
    fi
    found=$(find -L "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -name "$tool" -type f 2>/dev/null | sort -V | tail -n 1 || true)
    if [ -n "$found" ]; then
        printf 'ok    %-16s %s\n' "$tool" "$found"
    else
        printf 'MISS  %-16s\n' "$tool"
        missing=1
    fi
done

if [ ! -f apk/base.apk ]; then
    printf 'WARN  apk/base.apk 不存在，先运行 ./fetch-apk.sh <path>\n'
fi

exit "$missing"

