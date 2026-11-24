"""Fill the debug client's login screen by simulated hand typing.

Reads the credentials from the workspace-local ``.secrets/test-account.json`` (outside
every git repository), locates the two login ``EditText`` nodes from a uiautomator dump,
and types the values through ``adb shell input text`` — exactly what a user's fingers
would do, with no app-side support. The values never appear in stdout; only their
lengths are reported, so the transcript stays free of the credentials.

Usage:
    python fill_login.py            # fill both fields
    python fill_login.py --check    # locate fields and report, type nothing
"""

import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

# Credentials live beside the skill: repo-root/.agents/secrets/test-account.json, gitignored
# (the .agents/secrets/ rule), read only by this script — never by the agent. Layout:
# scripts/ -> fill-login/ -> skills/ -> .agents/, so up three levels lands on .agents/.
AGENTS_DIR = os.path.normpath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
SECRETS = os.path.join(AGENTS_DIR, "secrets", "test-account.json")

PKG = "com.campusrun.client.debug"
DUMP_REMOTE = "/sdcard/fill_login_dump.xml"

# The device side runs `input text <arg>` through /system/bin/sh, so these must be
# backslash-escaped or the value breaks (or worse, executes) at the device shell.
SHELL_SPECIALS = set(' \t$"\';&()<>|*?~`#\\!')


def device_arg(ch):
    """One character -> what `adb shell input text` needs to receive for it."""
    if ch in (" ", "\t"):
        # `input text`'s documented substitution: a literal space breaks the command.
        return "%s"
    if ch in SHELL_SPECIALS:
        return "\\" + ch
    return ch


ADB = os.environ.get(
    "ADB",
    # This machine's SDK adb is not on PATH (see the workspace manual); fall back to the
    # standard SDK location before giving up.
    r"C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe",
)


def adb(*args):
    """Run adb, capture stdout, raise with stderr on failure."""
    cmd = [ADB]
    if os.environ.get("ANDROID_SERIAL"):
        cmd += ["-s", os.environ["ANDROID_SERIAL"]]
    cmd += list(args)
    res = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    if res.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args[:2])} failed: {res.stderr.strip()[:200]}")
    return res.stdout


def load_credentials():
    """Read the secret file. Never log or echo anything from it."""
    with open(SECRETS, encoding="utf-8") as fh:
        root = json.load(fh)
    account = root.get("account")
    password = root.get("password")
    if not account or not password:
        raise RuntimeError("test-account.json must carry non-empty 'account' and 'password'")
    return account, password


def find_fields():
    """Dump the UI and return [(x, y), …] for the login EditTexts, in on-screen order.

    Compose testTags do not surface in a plain uiautomator dump (they only exist under
    instrumentation with testTagsAsResourceId), so identification is positional: the
    login screen's only two EditTexts are 账号 first and 密码 below it.
    """
    # MSYS_NO_PATHCONV: Git Bash would otherwise rewrite the /sdcard path; harmless under
    # pure Python but set for parity with the shell conventions in tools/.
    os.environ.setdefault("MSYS_NO_PATHCONV", "1")
    adb("shell", "uiautomator", "dump", DUMP_REMOTE)
    time.sleep(0.5)
    local_fd, local_path = tempfile.mkstemp(suffix=".xml")
    os.close(local_fd)
    try:
        adb("pull", DUMP_REMOTE, local_path)
        tree = ET.parse(local_path)
    finally:
        os.unlink(local_path)
    adb("shell", "rm", DUMP_REMOTE)

    fields = []
    for node in tree.iter("node"):
        if node.get("class") == "android.widget.EditText":
            # bounds="l,t][r,b]" -> center point.
            bounds = node.get("bounds", "")
            coords = bounds.replace("][", ",").strip("[]").split(",")
            if len(coords) == 4:
                x = (int(coords[0]) + int(coords[2])) // 2
                y = (int(coords[1]) + int(coords[3])) // 2
                fields.append((y, x))
    fields.sort()  # top-to-bottom: account field first, password second
    return [(x, y) for y, x in fields]


def type_into(x, y, value, label):
    """Tap the field, clear whatever is there, then type the value."""
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(0.4)
    # Ctrl+A then DEL clears the whole field on API 30+; the DEL loop is the fallback for
    # older images and for fields the combination misses.
    adb("shell", "input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A") or \
        adb("shell", "input", "keyevent", "--longpress", "KEYCODE_MOVE_END")
    for _ in range(80):
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
    for ch in value:
        adb("shell", "input", "text", device_arg(ch))
        time.sleep(0.02)
    print(f"ok    {label}: typed {len(value)} chars at ({x}, {y})")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="locate fields only, type nothing")
    args = parser.parse_args()

    if not os.path.isfile(SECRETS):
        print(f"MISS  {SECRETS}")
        print('Create it with {"account": "...", "password": "..."} (UTF-8 JSON).')
        return 1

    fields = find_fields()
    if len(fields) < 2:
        print(f"MISS  expected 2 login EditTexts, found {len(fields)}")
        print("Is the debug app showing its login screen? Retry --check once it settles.")
        return 1
    for i, (x, y) in enumerate(fields[:2]):
        print(f"ok    field{i} ({'account' if i == 0 else 'password'}): at ({x}, {y})")

    if args.check:
        print("check only - nothing typed")
        return 0

    account, password = load_credentials()
    type_into(*fields[0], account, "account")
    type_into(*fields[1], password, "password")
    print("ok    both fields filled; submit stays with the user/automation")
    return 0


if __name__ == "__main__":
    sys.exit(main())
