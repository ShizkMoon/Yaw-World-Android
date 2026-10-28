#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

APK=${APK:-apk/base.apk}
WORK=${WORK:-build/apktool}
OUT=${OUT:-build/patched.apk}

if [ ! -f "$APK" ]; then
    echo "APK 不存在: $APK" >&2
    exit 1
fi

if [ ! -d "$WORK" ]; then
    mkdir -p "$(dirname "$WORK")"
    apktool d -f -o "$WORK" "$APK"
fi

echo "构建未签名 APK"
mkdir -p "$(dirname "$OUT")"
apktool b "$WORK" -o build/unsigned.apk

ZIPALIGN=${ZIPALIGN:-$(find -L "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -name zipalign -type f 2>/dev/null | sort -V | tail -n 1)}
APKSIGNER=${APKSIGNER:-$(find -L "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -name apksigner -type f 2>/dev/null | sort -V | tail -n 1)}

if [ -z "$ZIPALIGN" ] || [ -z "$APKSIGNER" ]; then
    echo "找不到 zipalign/apksigner，请设置 ANDROID_HOME 或显式传入路径" >&2
    exit 1
fi

"$ZIPALIGN" -f -p 4 build/unsigned.apk build/aligned.apk

if [ -z "${KEYSTORE:-}" ] || [ -z "${KS_PASS:-}" ] || [ -z "${KEY_ALIAS:-}" ]; then
    cat >&2 <<'EOF'
已生成 build/aligned.apk，但未签名。

设置以下变量后再运行本脚本即可签名:
  KEYSTORE=/path/to/release.jks
  KS_PASS=keystore_password
  KEY_PASS=key_password
  KEY_ALIAS=alias
EOF
    exit 0
fi

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-pass "pass:$KS_PASS" \
    --key-pass "pass:${KEY_PASS:-$KS_PASS}" \
    --ks-key-alias "$KEY_ALIAS" \
    --out "$OUT" \
    build/aligned.apk

"$APKSIGNER" verify --print-certs "$OUT"

cat >&2 <<'EOF'

注意：本脚本只重建 apktool 解出的树。当前 APK 的业务 dex 被易盾加密，
重打包不会解密它，也可能触发签名校验。详见 docs/05-patch-strategies.md。
EOF

