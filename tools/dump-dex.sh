#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

PKG=com.zjwh.android_wh_physicalfitness
OUT=${OUT:-analysis/dump}
DEVICE=${1:-}

if ! command -v frida-dexdump >/dev/null 2>&1; then
    echo "缺少 frida-dexdump: pip install frida-dexdump" >&2
    exit 1
fi

mkdir -p "$OUT"

args=(-U)
if [ -n "$DEVICE" ]; then
    args=(-D "$DEVICE")
fi

if ! frida-ps "${args[@]}" >/dev/null 2>&1; then
    cat >&2 <<'EOF'
Frida 连不上设备。

检查:
  1. 设备上 frida-server 的架构与进程一致（ARM64 真机用 arm64 server）。
  2. frida-server 已启动并监听 27042。
  3. adb devices 能看到设备。

Waydroid + libndk 的 x86_64 环境对 arm64 翻译进程注入不稳定，不建议作为主路径。
EOF
    exit 1
fi

echo "输出目录: $OUT"
echo "目标: $PKG"

if [ "${ATTACH:-0}" = "1" ]; then
    frida-dexdump "${args[@]}" -n "$PKG" -o "$OUT" ${REALM:+--realm "$REALM"}
else
    frida-dexdump "${args[@]}" -f "$PKG" -o "$OUT" ${REALM:+--realm "$REALM"}
fi

echo
echo "dump 完成。检查:"
echo "  file $OUT/*.dex"
echo "  jadx -d analysis/jadx-dump --no-res $OUT"

