#!/bin/bash
# One login attempt on emulator-5554: tap the 登录 button, then read the outcome back.
export PATH=$PATH:/c/Users/Administrator/agent-src/tools/android-sdk/platform-tools
D=emulator-5554
adb -s $D logcat -c
adb -s $D shell input tap 540 1902   # center of the 登录 button [63,1839][1017,1965]
sleep 30
echo "--- logcat:"
adb -s $D logcat -d 2>/dev/null | grep -E "WireLog.*← 200|WireLog.*← 4|CryptoBody|RustCipher" | tail -14
adb -s $D shell "uiautomator dump /data/local/tmp/x.xml >/dev/null 2>&1"
adb -s $D shell "cat /data/local/tmp/x.xml" > .w/x.xml
echo "--- ui:"
grep -o 'text="[^"]*"' .w/x.xml | grep -v 'text=""' | head -30 | tr '\n' ' '; echo
