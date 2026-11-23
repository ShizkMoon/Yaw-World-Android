#!/usr/bin/env bash
# e2e runner for the campus-run gateway.
#
# Usage: ./run.sh <command> [args...]
#   login | fetch-points | gen-run | upload | e2e | build
#
# The signer (libnetseckit channel 0 + libswsport getSecretKey) lives in tools/unidbg and is
# loaded in-process through tools/unidbg/src/SignService.java, so this script only has to put
# both class trees and unidbg's jars on one classpath.
#
# Everything runs with the repo root as the working directory and relative classpath entries:
# Git Bash hands out /c/... paths that the JVM cannot resolve, and SignService resolves the APK
# and the .so files against -Drepo.root.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/c/Users/Administrator/agent-src/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"

cd "$REPO"

build() {
    # SignService is the signer; it must be compiled before the runner that calls it.
    ( cd tools/unidbg && "$JAVAC" -encoding UTF-8 -cp 'lib/*' -d out src/*.java )
    rm -rf runner/out
    mkdir -p runner/out
    "$JAVAC" -encoding UTF-8 -cp 'tools/unidbg/out;tools/unidbg/lib/*' -d runner/out \
        $(find runner/src -name '*.java')
}

if [ "${1:-}" = "build" ]; then
    build
    echo "built runner/out"
    exit 0
fi

if [ "${1:-}" = "selftest" ]; then
    build
    # No `exec` here: after the in-script build, a Git Bash `exec` of the Windows JVM does not
    # inherit this shell's directory, so the relative classpath stops resolving.
    "$JAVA" -cp 'runner/out;tools/unidbg/out;tools/unidbg/lib/*' \
        -Dfile.encoding=UTF-8 -Drepo.root=. -Drunner.root=runner \
        runner.track.TrackParityTest || exit $?
    # The core api parity needs core/target/release/campusrun_core.dll:
    #   cargo build --release --manifest-path core/Cargo.toml
    "$JAVA" -cp 'runner/out;tools/unidbg/out;tools/unidbg/lib/*' \
        -Dfile.encoding=UTF-8 -Drepo.root=. -Drunner.root=runner \
        runner.api.ApiParityTest
    exit $?
fi

if [ ! -d runner/out ]; then
    build
fi

exec "$JAVA" -cp 'runner/out;tools/unidbg/out;tools/unidbg/lib/*' \
    -Drepo.root=. \
    -Drunner.root=runner \
    -Dfile.encoding=UTF-8 \
    runner.RunnerMain "$@"
