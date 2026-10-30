#!/usr/bin/env bash
# Build the probe as a non-debuggable release APK and merge the NetEase SDK dex into
# it as classes2.dex, so the SDK is loaded by the APK's own PathClassLoader instead
# of an in-memory dex loader.
#
# Usage: ./build-inject.sh [applicationId]
set -euo pipefail

cd "$(dirname "$0")"

APP_ID="${1:-com.campusrun.secprobe}"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$(ls -d "$SDK"/build-tools/*/ | tail -1)"
OUT="build/inject"

mkdir -p "$OUT"
ANDROID_HOME="$SDK" ./gradlew :app:assembleRelease \
    "-Psecprobe.appId=$APP_ID" --console=plain -q

cp app/build/outputs/apk/release/app-release.apk "$OUT/base.apk"
cp app/src/main/assets/secruity.dex "$OUT/classes2.dex"
(cd "$OUT" && zip -q base.apk classes2.dex)
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign \
    --ks "$HOME/.android/debug.keystore" \
    --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    "$OUT/aligned.apk"

echo "APK: $(cd "$OUT" && pwd)/aligned.apk"
