#!/usr/bin/env bash
# Build the client and merge the NetEase SDK dex into it as classes2.dex.
#
# The SDK ships as plain dex (dumped from memory, see docs/12-dex-extraction-and-auth.md),
# so it cannot go through AGP's dex pipeline. Adding it as an extra dex keeps the classes on
# the normal PathClassLoader, which is what the SDK expects.
#
# Usage: ./build-with-sdk.sh [assembleDebug|assembleRelease]
set -euo pipefail

cd "$(dirname "$0")"

TASK="${1:-assembleDebug}"
shift || true
# Accept -PSPORTS_WORLD_API_BASE_URL=... as extra args so callers do not have to
# export an env var; the first matching -P wins over the environment.
for arg in "$@"; do
    case "$arg" in
        -PSPORTS_WORLD_API_BASE_URL=*) SPORTS_WORLD_API_BASE_URL="${arg#*=}" ;;
    esac
done
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$(ls -d "$SDK"/build-tools/*/ | tail -1)"
REPO="$(cd .. && pwd)"
DEX="$REPO/analysis/dump/netease-sdk.dex"
OUT="build/sdk-out"

if [ ! -f "$DEX" ]; then
    echo "missing $DEX (gitignored; re-dump with tools/dexdump)" >&2
    exit 1
fi

if [ -z "${SPORTS_WORLD_API_BASE_URL:-}" ]; then
    echo "note: SPORTS_WORLD_API_BASE_URL not set, building demo-mode APK" >&2
fi

ANDROID_HOME="$SDK" ./gradlew "$TASK" --console=plain -q \
    ${SPORTS_WORLD_API_BASE_URL:+-PSPORTS_WORLD_API_BASE_URL="$SPORTS_WORLD_API_BASE_URL"}

# Gradle caches BuildConfig; a run without the property leaves an empty URL in the APK and the
# app silently falls back to demo mode. Fail loudly instead of shipping that.
if [ -n "${SPORTS_WORLD_API_BASE_URL:-}" ]; then
    BC="app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java"
    if ! grep -q "SPORTS_WORLD_API_BASE_URL = \"$SPORTS_WORLD_API_BASE_URL\"" "$BC" 2>/dev/null; then
        echo "BuildConfig has no API base URL after the build (demo-mode APK); check $BC" >&2
        exit 1
    fi
fi

if [ "$TASK" = "assembleDebug" ]; then
    VARIANT="debug"; APK="app/build/outputs/apk/debug/app-debug.apk"
else
    VARIANT="release"; APK="app/build/outputs/apk/release/app-release-unsigned.apk"
fi

mkdir -p "$OUT"
cp "$APK" "$OUT/base.apk"

# The whitebox SDK ships libnetseckit only for arm64-v8a/armeabi-v7a. Merging its dex into an APK
# with no matching native library produces a build that installs, starts, and silently cannot sign
# requests in Live mode (headerSign always null -> every call rejected by the gateway). Check the
# native half before the dex goes in, so the warning is about the build being made right now.
NETSEC_ABIS=$(unzip -l "$OUT/base.apk" \
    | grep -oE 'lib/[^/]+/libnetseckit[^/]*\.so' | cut -d/ -f2 | sort -u || true)
if [ -z "$NETSEC_ABIS" ]; then
    echo "warning: APK has no lib/<abi>/libnetseckit-*.so; Live mode is unavailable on" \
        "every ABI of this build (demo mode is unaffected)." >&2
else
    echo "whitebox native lib ABIs: $(echo "$NETSEC_ABIS" | paste -sd, -)"
    MISSING=$(comm -23 <(printf 'arm64-v8a\narmeabi-v7a\nx86\nx86_64\n' | sort) \
        <(echo "$NETSEC_ABIS" | sort) | paste -sd, -)
    if [ -n "$MISSING" ]; then
        echo "note: no libnetseckit for $MISSING; Live mode is unavailable on those ABIs" \
            "(e.g. do not run Live smoke on an x86_64 emulator)." >&2
    fi
fi
# AGP already emits classes.dex..classesN.dex; pick the next free slot.
NEXT=$(unzip -l "$OUT/base.apk" | grep -oE 'classes[0-9]*\.dex' | sort -V | tail -1)
NUM=$(echo "$NEXT" | sed -E 's/^classes([0-9]*)\.dex$/\1/')
if [ -z "$NUM" ] || [ "$NUM" = "$NEXT" ]; then
    IDX=2
else
    IDX=$((NUM + 1))
fi
DEXNAME="classes$IDX.dex"
cp "$DEX" "$OUT/$DEXNAME"
(cd "$OUT" && zip -q base.apk "$DEXNAME")
echo "sdk dex added as $DEXNAME"
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign \
    --ks "$HOME/.android/debug.keystore" \
    --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    "$OUT/aligned.apk"

FINAL="build/sdk-out/app-$VARIANT-sdk.apk"
cp "$OUT/aligned.apk" "$FINAL"
echo "APK: $(pwd)/$FINAL"
