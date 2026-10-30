#!/usr/bin/env bash
# Install the built probe on a USB device, tapping MIUI's install prompts, then run it
# and print the probe logs.
#
# Usage: ./deploy-device.sh <serial> <apk> [package]
set -uo pipefail

SERIAL="${1:?serial required}"
APK="${2:?apk required}"
PKG="${3:-com.zjwh.android_wh_physicalfitness}"
D=(adb -s "$SERIAL")

"${D[@]}" install -r -d "$APK" > /tmp/deploy-install.log 2>&1 &
INSTALL_PID=$!

for _ in $(seq 1 30); do
    sleep 2
    "${D[@]}" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    NODE=$("${D[@]}" exec-out cat /sdcard/ui.xml 2>/dev/null \
        | tr '<' '\n' | grep -E 'text="(允许|安装|继续安装)"' | head -1)
    if [ -n "$NODE" ]; then
        B=$(echo "$NODE" | grep -oP 'bounds="\[\K[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+')
        X1=${B%%,*}; REST=${B#*,}; Y1=${REST%%]*}; R2=${REST#*][}; X2=${R2%%,*}; Y2=${R2#*,}
        "${D[@]}" shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 ))
    fi
    grep -q 'Success\|Failure' /tmp/deploy-install.log && break
done

wait "$INSTALL_PID" 2>/dev/null
tail -2 /tmp/deploy-install.log
if ! grep -q Success /tmp/deploy-install.log; then
    exit 1
fi

"${D[@]}" logcat -c
"${D[@]}" shell am force-stop "$PKG"
"${D[@]}" shell am start -n "$PKG/com.campusrun.secprobe.MainActivity" >/dev/null
sleep 10
"${D[@]}" logcat -d | grep -E 'SECPROBE'
