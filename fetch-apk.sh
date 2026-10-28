#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

mkdir -p apk

if [ "$#" -ge 1 ]; then
    src=$1
    if [ ! -f "$src" ]; then
        echo "输入文件不存在: $src" >&2
        exit 1
    fi
    install -m 0444 "$src" apk/base.apk
elif [ -n "${APK_URL:-}" ]; then
    ua='Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126 Mobile Safari/537.36'
    curl -fL -A "$ua" "$APK_URL" -o apk/base.apk
else
    cat >&2 <<'EOF'
用法:
  ./fetch-apk.sh /path/to/base.apk
  APK_URL='https://example.invalid/base.apk' ./fetch-apk.sh

本仓库不内置第三方 APK 下载站地址。优先使用官方渠道或自己已安装应用的
base.apk；把路径传进来即可。
EOF
    exit 2
fi

sha256sum apk/base.apk | tee apk/base.apk.sha256

