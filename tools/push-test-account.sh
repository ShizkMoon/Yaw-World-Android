#!/usr/bin/env bash
# Push the test-account prefill file onto a device/emulator for the debug build.
#
# Source of truth: <workspace-root>/.secrets/test-account.json — the workspace root
# (D:\Projects\sport-world-auto-rec) is NOT a git repository, so the credentials never enter
# any repo, any diff or any agent context; the path is merely referenced here.
#
# Target: Android/data/com.campusrun.client.debug/files/test-account.json — read by
# `TestAccount` at the login screen (debug builds only).
#
# Usage: tools/push-test-account.sh [adb-serial]
set -euo pipefail

serial="${1:-}"
ws_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
src="$ws_root/.secrets/test-account.json"

if [[ ! -f "$src" ]]; then
    echo "MISS  $src" >&2
    echo "Create it with {\"account\":\"…\",\"password\":\"…\"} (JSON, UTF-8)." >&2
    exit 1
fi

adb_cmd=(adb)
if [[ -n "$serial" ]]; then
    adb_cmd+=(-s "$serial")
fi

# MSYS_NO_PATHCONV: Git Bash rewrites /sdcard/... into a Windows path otherwise.
dest="/sdcard/Android/data/com.campusrun.client.debug/files/test-account.json"
MSYS_NO_PATHCONV=1 "${adb_cmd[@]}" push "$src" "$dest"

# The app re-reads the file on each login-screen composition start, no restart caching to
# defeat. Tighten the mode where the shell allows it; failures are fine (some builds deny it).
MSYS_NO_PATHCONV=1 "${adb_cmd[@]}" shell chmod 600 "$dest" >/dev/null 2>&1 || true
echo "ok    prefill pushed: $dest"
