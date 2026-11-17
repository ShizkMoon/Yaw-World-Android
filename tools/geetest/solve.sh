#!/usr/bin/env bash
# Solve the GeeTest v4 slider for the pending login attempt and write
# runner/state/geetest-result.json. Ego-browser owns the Node runtime, so the script is imported
# rather than executed with `node`.
#
#   tools/geetest/solve.sh
#   ./runner/run.sh login --gee runner/state/geetest-result.json
set -euo pipefail
cd "$(dirname "$0")"
here=$(pwd -W 2>/dev/null || pwd)
exec ego-browser nodejs -e "await import('file:///$here/solve.mjs')"
