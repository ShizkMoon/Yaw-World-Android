#!/usr/bin/env bash
# e2e runner for the campus-run gateway.
#
# Usage: ./run.sh <command> [args...]
#   login | fetch-points | gen-run | upload | e2e | logout | selftest | build
#
# Every request is built, sealed and sent by the Rust core (`core/target/release/campusrun_core.dll`
# via JNA); there is no Java implementation of the protocol left in this tree. The dll is built
# separately: `cargo build --release --manifest-path core/Cargo.toml`.
#
# Everything runs with the repo root as the working directory and relative classpath entries:
# Git Bash hands out /c/... paths that the JVM cannot resolve.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/c/Users/Administrator/agent-src/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"

cd "$REPO"

build() {
    rm -rf runner/out
    mkdir -p runner/out
    "$JAVAC" -encoding UTF-8 -cp 'tools/unidbg/lib/*' -d runner/out \
        $(find runner/src -name '*.java')
}

if [ "${1:-}" = "build" ]; then
    build
    echo "built runner/out"
    exit 0
fi

if [ "${1:-}" = "selftest" ]; then
    build
    # The corpus parity needs core/target/release/campusrun_core.dll:
    #   cargo build --release --manifest-path core/Cargo.toml
    "$JAVA" -cp 'runner/out;tools/unidbg/lib/*' \
        -Dfile.encoding=UTF-8 -Djna.encoding=UTF-8 -Drepo.root=. -Drunner.root=runner \
        runner.api.RunnerSelfTest
    exit $?
fi

if [ ! -d runner/out ]; then
    build
fi

exec "$JAVA" -cp 'runner/out;tools/unidbg/lib/*' \
    -Drepo.root=. \
    -Drunner.root=runner \
    -Dfile.encoding=UTF-8 \
    -Djna.encoding=UTF-8 \
    runner.RunnerMain "$@"
