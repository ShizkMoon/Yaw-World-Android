#!/usr/bin/env bash
# unidbg 0.9.9 harness for the sports-world campus arm64 libs.
# Usage: ./run.sh {build|swsport|netsec|deepknow} [args...]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

JAVA_HOME="${JAVA_HOME:-/c/Users/Administrator/agent-src/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
CP='out;lib/*;src'
LIBS=../../analysis/libs/lib/arm64-v8a
APK=../../apk/base.apk

build() {
    "$JAVAC" -encoding UTF-8 -cp 'lib/*' -d out src/*.java
}

case "${1:-}" in
    build)
        build
        ;;
    swsport)
        build
        shift
        if [ "$#" -eq 0 ]; then
            set -- 0 1 2 3 4 5 6 7 8
        fi
        "$JAVA" -cp "$CP" SwsportEmu "$LIBS/libswsport.so" "$@"
        ;;
    netsec)
        build
        PROBE=()
        if [ -n "${NETSEC_PROBE:-}" ]; then
            PROBE=(-Dnetsec.probe=true)
        fi
        "$JAVA" "${PROBE[@]}" -cp "$CP" NetsecEmu "$LIBS/libnetseckit-4.2.4.so" "${2:-$APK}" "${3:-{\"a\":1\}}"
        ;;
    deepknow)
        build
        "$JAVA" -cp "$CP" DeepknowEmu "$LIBS/libdeepknow-lib.so" "${2:-campus}"
        ;;
    *)
        echo "usage: ./run.sh {build|swsport|netsec|deepknow} [args...]" >&2
        exit 2
        ;;
esac
