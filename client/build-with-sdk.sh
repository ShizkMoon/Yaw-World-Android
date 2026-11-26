#!/usr/bin/env bash
# Build the client and merge the NetEase SDK dex into it as classes2.dex.
#
# The SDK ships as plain dex (dumped from memory, see `.agents/knowledge/unpack-failed-routes.md`),
# so it cannot go through AGP's dex pipeline. Adding it as an extra dex keeps the classes on
# the normal PathClassLoader, which is what the SDK expects.
#
# Usage: ./build-with-sdk.sh [assembleDebug|assembleRelease]
set -euo pipefail

cd "$(dirname "$0")"

TASK="${1:-assembleDebug}"
shift || true
# Accept -PSPORTS_WORLD_API_BASE_URL=... as extra args so callers do not have to
# export an env var; the first matching -P wins over the environment. Everything else
# (--offline, --stacktrace, other -P flags) is forwarded to Gradle untouched.
GRADLE_ARGS=()
for arg in "$@"; do
    case "$arg" in
        -PSPORTS_WORLD_API_BASE_URL=*) SPORTS_WORLD_API_BASE_URL="${arg#*=}" ;;
        *) GRADLE_ARGS+=("$arg") ;;
    esac
done
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$(ls -d "$SDK"/build-tools/*/ | tail -1)"
REPO="$(cd .. && pwd)"
DEX="$REPO/.scratch/dump/netease-sdk.dex"
OUT="build/sdk-out"

if [ ! -f "$DEX" ]; then
    echo "missing $DEX (gitignored; re-dump with tools/dump-dex.sh)" >&2
    exit 1
fi

if [ -z "${SPORTS_WORLD_API_BASE_URL:-}" ]; then
    echo "note: SPORTS_WORLD_API_BASE_URL not set, building demo-mode APK" >&2
fi

# app/build.gradle.kts decides whether to sign from $HOME at configuration time, and a Gradle
# daemon keeps the $HOME it was started with — so a build run with a different HOME can silently
# pick up the previous daemon's keystore. Pass the answer explicitly instead of trusting the daemon.
SIGNING_FLAG=()
if [ ! -f "$HOME/.android/campusrun-release.jks" ] || [ ! -f "$HOME/.android/campusrun-release.pass" ]; then
    SIGNING_FLAG=(-PcampusrunSigning=disabled)
fi

ANDROID_HOME="$SDK" ./gradlew "$TASK" --console=plain -q \
    ${SPORTS_WORLD_API_BASE_URL:+-PSPORTS_WORLD_API_BASE_URL="$SPORTS_WORLD_API_BASE_URL"} \
    ${SIGNING_FLAG[@]+"${SIGNING_FLAG[@]}"} \
    ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}

if [ "$TASK" = "assembleDebug" ]; then
    VARIANT="debug"
else
    VARIANT="release"
fi

# Gradle caches BuildConfig; a run without the property leaves an empty URL in the APK and the
# app silently falls back to demo mode. Fail loudly instead of shipping that.
if [ -n "${SPORTS_WORLD_API_BASE_URL:-}" ]; then
    BC="app/build/generated/source/buildConfig/$VARIANT/com/campusrun/client/BuildConfig.java"
    if ! grep -q "SPORTS_WORLD_API_BASE_URL = \"$SPORTS_WORLD_API_BASE_URL\"" "$BC" 2>/dev/null; then
        echo "BuildConfig has no API base URL after the build (demo-mode APK); check $BC" >&2
        exit 1
    fi
fi

# A keystore-backed release build emits app-release.apk; a checkout without
# ~/.android/campusrun-release.jks emits app-release-unsigned.apk (see app/build.gradle.kts).
APK=""
for candidate in \
    "app/build/outputs/apk/$VARIANT/app-$VARIANT.apk" \
    "app/build/outputs/apk/$VARIANT/app-$VARIANT-unsigned.apk"; do
    if [ -f "$candidate" ]; then APK="$candidate"; break; fi
done
if [ -z "$APK" ]; then
    echo "no $VARIANT APK produced under app/build/outputs/apk/$VARIANT/" >&2
    ls -l "app/build/outputs/apk/$VARIANT/" >&2 2>/dev/null || true
    exit 1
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

# Adding a dex with `zip` invalidates whatever signature the APK had, so it is re-signed below
# either way. A signed release APK also carries v1 signature files in META-INF; they must go
# before zipalign or apksigner keeps the stale digest.
if unzip -l "$OUT/base.apk" | grep -qE 'META-INF/[^/]+\.(SF|RSA|DSA|EC)$'; then
    (cd "$OUT" && zip -q -d base.apk 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' 'META-INF/*.EC' 2>/dev/null || true)
fi

"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

# Debug builds keep the debug key. Release builds use the same keystore
# app/build.gradle.kts signs with when it is present; without it (fresh clone, CI) the APK is
# re-signed with the debug key and we say so loudly, because that build cannot upgrade an
# installed production release.
REL_KS="$HOME/.android/campusrun-release.jks"
REL_PASS="$HOME/.android/campusrun-release.pass"
if [ "$VARIANT" = "release" ] && [ -f "$REL_KS" ] && [ -f "$REL_PASS" ]; then
    # Store and key share one password, and apksigner defaults the key password to the store
    # password; passing --key-pass with the same single-line file makes it look for a 2nd line
    # and fail with "end of file reached".
    "$BT/apksigner" sign \
        --ks "$REL_KS" \
        --ks-pass "file:$REL_PASS" \
        --ks-key-alias campusrun \
        "$OUT/aligned.apk"
    SIGNED_WITH="release (CN=CampusRun Client)"
elif [ -f "$HOME/.android/debug.keystore" ]; then
    if [ "$VARIANT" = "release" ]; then
        echo "warning: release keystore not found at $REL_KS + $REL_PASS; signing with the" \
            "debug key. This APK cannot upgrade an installed production release." >&2
    fi
    "$BT/apksigner" sign \
        --ks "$HOME/.android/debug.keystore" \
        --ks-pass pass:android --key-pass pass:android \
        --ks-key-alias androiddebugkey \
        "$OUT/aligned.apk"
    SIGNED_WITH="debug key (CN=Android Debug)"
else
    # No key material at all (fresh CI runner). The dex went in after the last signature, so
    # the aligned APK is unsigned by construction; there is nothing to strip, nothing to add.
    echo "warning: neither $REL_KS nor ~/.android/debug.keystore found; APK left unsigned." >&2
    SIGNED_WITH="unsigned (no keystore on this machine)"
fi

FINAL="build/sdk-out/app-$VARIANT-sdk.apk"
cp "$OUT/aligned.apk" "$FINAL"
echo "signed with: $SIGNED_WITH"
echo "APK: $(pwd)/$FINAL"
echo "sha256: $(sha256sum "$FINAL" | cut -d' ' -f1)"
