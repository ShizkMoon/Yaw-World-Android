#!/usr/bin/env bash
# Push a candidate "host APK" to the probe and report whether whitebox crypto works.
#
# Usage: ./try-apk.sh <local.apk> [serial]
set -uo pipefail

SERIAL="${2:-0586D49041A00540}"
PKG="com.zjwh.android_wh_physicalfitness"
D=(adb -s "$SERIAL")
DEST="/sdcard/Android/data/$PKG/files/official_alt.apk"

"${D[@]}" push "$1" "$DEST" >/dev/null
"${D[@]}" logcat -c
"${D[@]}" shell am force-stop "$PKG"
"${D[@]}" shell am start -n "$PKG/com.campusrun.secprobe.MainActivity" >/dev/null
sleep 10
LINE=$("${D[@]}" logcat -d | grep -m1 -E 'SECPROBE: (ENC=|WB=)')
if echo "$LINE" | grep -q 'SECPROBE: ENC={"d"'; then
    echo "PASS: ${LINE:0:120}..."
else
    echo "FAIL: $LINE"
fi
