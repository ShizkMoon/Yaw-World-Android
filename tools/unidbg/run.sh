#!/usr/bin/env bash
# unidbg 0.9.9 harness for the sports-world campus arm64 libs.
# Usage: ./run.sh {build|swsport|netsec|netsec-sweep|netsec-dec|netsec-decrypt|netsec-lab|netsec-encrypt-key|netsec-key-trace|netsec-k-trace|netsec-k-wrap|netsec-k-rand|netsec-diff|netsec-table-dump|netsec-trace|netsec-probe|netsec-bypass|deepknow} [args...]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

JAVA_HOME="${JAVA_HOME:-/c/Users/Administrator/agent-src/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
CP='out;lib/*;src'
LIBS=../../.scratch/libs/lib/arm64-v8a
NSLIB="$LIBS/libnetseckit-4.2.4.so"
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
        "$JAVA" "${PROBE[@]}" -cp "$CP" NetsecEmu "$NSLIB" "${2:-$APK}" "${3:-{\"a\":1\}}"
        ;;
    netsec-sweep)
        build
        "$JAVA" -cp "$CP" NetsecEmu "$NSLIB" sweep "${2:-$APK}"
        ;;
    netsec-dec)
        build
        if [ "$#" -lt 2 ]; then
            echo "usage: ./run.sh netsec-dec <envelope|@file>" >&2
            exit 2
        fi
        "$JAVA" -cp "$CP" NetsecEmu "$NSLIB" dec "$2"
        ;;
    netsec-decrypt)
        build
        PROBE=()
        if [ -n "${NETSEC_PROBE:-}" ]; then
            PROBE=(-Dnetsec.probe=true)
        fi
        if [ -n "${NETSEC_TRACE:-}" ]; then
            PROBE+=(-Dnetsec.trace=true)
        fi
        INPUT=()
        if [ "$#" -ge 2 ] && [ -n "$2" ]; then
            INPUT=("$2")
        fi
        "$JAVA" "${PROBE[@]}" -cp "$CP" NetsecDecrypt "$NSLIB" "$APK" "${INPUT[@]}"
        ;;
    netsec-lab)
        build
        INPUT=()
        if [ "$#" -ge 2 ] && [ -n "$2" ]; then
            INPUT=("$2")
        fi
        "$JAVA" -cp "$CP" NetsecDecryptLab "$NSLIB" "$APK" "${INPUT[@]}"
        ;;
    netsec-encrypt-key)
        build
        SWLIB="$LIBS/libswsport.so"
        FORCE=()
        if [ -n "${NETSEC_FORCE_KEY:-}" ]; then
            FORCE=(-Dnetsec.forceKey="$NETSEC_FORCE_KEY")
        fi
        "$JAVA" "${FORCE[@]}" -cp "$CP" NetsecEncryptKey "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-key-trace)
        build
        SWLIB="$LIBS/libswsport.so"
        "$JAVA" -cp "$CP" NetsecKeyTrace "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-k-trace)
        build
        SWLIB="$LIBS/libswsport.so"
        "$JAVA" -cp "$CP" NetsecKTrace "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-k-wrap)
        build
        SWLIB="$LIBS/libswsport.so"
        WRAPFLAGS=()
        if [ -n "${NETSEC_HEAP_KEY:-}" ]; then
            WRAPFLAGS+=("-Dnetsec.heapKey=$NETSEC_HEAP_KEY")
        fi
        "$JAVA" "${WRAPFLAGS[@]}" -cp "$CP" NetsecKWrap "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-diff)
        build
        SWLIB="$LIBS/libswsport.so"
        DIFFFLAGS=()
        if [ -n "${NETSEC_RAND_SEED:-}" ]; then
            DIFFFLAGS+=("-Dnetsec.randSeed=$NETSEC_RAND_SEED")
        fi
        OUT="${2:?usage: ./run.sh netsec-diff <out.json> <body>...}"
        shift 2
        "$JAVA" "${DIFFFLAGS[@]}" -cp "$CP" DiffDriver "$NSLIB" "$SWLIB" "$APK" "$OUT" "$@"
        ;;
    netsec-k-rand)
        build
        SWLIB="$LIBS/libswsport.so"
        RANDFLAGS=()
        if [ -n "${NETSEC_RAND_SEED:-}" ]; then
            RANDFLAGS+=("-Dnetsec.randSeed=$NETSEC_RAND_SEED")
        fi
        if [ -n "${NETSEC_RAND_VARY:-}" ]; then
            RANDFLAGS+=("-Dnetsec.randVary=true")
        fi
        "$JAVA" "${RANDFLAGS[@]}" -cp "$CP" NetsecKRand "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-table-dump)
        build
        SWLIB="$LIBS/libswsport.so"
        "$JAVA" "-Dnetsec.dumpDir=$HERE/../../.scratch/dump" -cp "$CP" NetsecTableDump \
            "$NSLIB" "$SWLIB" "${2:-$APK}" "${3:-{\"a\":1}}"
        ;;
    netsec-trace)
        build
        if [ "$#" -lt 2 ]; then
            echo "usage: ./run.sh netsec-trace <plaintext|@file>" >&2
            exit 2
        fi
        TRACE_CODE="${NETSEC_TRACE_CODE:-false}"
        "$JAVA" "-Dnetsec.traceCode=$TRACE_CODE" -cp "$CP" NetsecEmu "$NSLIB" trace "$2"
        ;;
    netsec-probe)
        build
        "$JAVA" -cp "$CP" NetsecEmu "$NSLIB" probe "${2:-{\"a\":1}}"
        ;;
    netsec-bypass)
        build
        "$JAVA" -cp "$CP" NetsecEmu "$NSLIB" bypass "${2:-{\"a\":1}}"
        ;;
    deepknow)
        build
        "$JAVA" -cp "$CP" DeepknowEmu "$LIBS/libdeepknow-lib.so" "${2:-campus}"
        ;;
    *)
        echo "usage: ./run.sh {build|swsport|netsec|netsec-sweep|netsec-dec|netsec-decrypt|netsec-lab|netsec-encrypt-key|netsec-key-trace|netsec-k-trace|netsec-k-wrap|netsec-k-rand|netsec-diff|netsec-table-dump|netsec-trace|netsec-probe|netsec-bypass|deepknow} [args...]" >&2
        exit 2
        ;;
esac
