#!/usr/bin/env bash
# unidbg 0.9.9 harness for the sports-world campus arm64 libs.
#
# What survives here is the signer, not the probes: `SignService` loads the official arm64
# libraries (`libswsport.so` + `libnetseckit-4.2.4.so`) into one unidbg VM and answers over a
# stdio line protocol (`./run.sh serve`). It is the external arbiter for the whitebox envelope:
# when the Rust core's own decrypt refuses a body, this is what settles whether the body or the
# core is at fault. The protocol experiment classes (Netsec*, Kdf*, DiffDriver, ...) are gone;
# their conclusions live in `.agents/knowledge/` (see [[unidbg-and-sign]],
# [[api-contract-basics]]).
#
# Usage: ./run.sh {build|serve}
#
# The libraries and the APK are process artefacts and stay out of the repo:
# `.scratch/libs/lib/arm64-v8a/` and `apk/base.apk` (see AGENTS.md §1.5).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

JAVA_HOME="${JAVA_HOME:-/c/Users/Administrator/agent-src/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
CP='out;lib/*;src'

build() {
    "$JAVAC" -encoding UTF-8 -cp 'lib/*' -d out src/*.java
}

case "${1:-}" in
    build)
        build
        ;;
    serve)
        # stdio line protocol, one JSON request per line: `{"op":"encrypt","plain":".."}` etc.
        # See SignService.main for the exact ops. Traces go to logs/signservice.log.
        build
        "$JAVA" -cp "$CP" -Drepo.root=../.. SignService
        ;;
    *)
        echo "usage: ./run.sh {build|serve}" >&2
        echo "  build   compile SignService + NetsecJni + DeviceProfile into out/" >&2
        echo "  serve   stdio line protocol (one JSON request per line; see SignService.main)" >&2
        exit 2
        ;;
esac
