"""Sign the debug client in: fill the two login fields, then submit.

Reads the credentials from the workspace-local ``.agents/secrets/test-account.json``
(gitignored, outside every committed path), locates the two login ``EditText`` nodes from a
uiautomator dump, types the values through ``adb shell input text`` — exactly what a user's
fingers would do, with no app-side support — and then taps the sign-in button. The values
never appear in stdout; only their lengths are reported, so the transcript stays free of the
credentials.

Usage:
    python fill_login.py              # fill both fields and submit
    python fill_login.py --no-submit  # fill only, leave the button to a human
    python fill_login.py --check      # locate fields and the button, type nothing
"""

import argparse
import json
import os
import re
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

PKG = "gh.shizkmoon.yawworld.debug"
DUMP_REMOTE = "/sdcard/fill_login_dump.xml"

# The submit button's label. Compose renders it as a clickable node whose text is this, and a
# plain uiautomator dump is the only view of it we have (testTags need instrumentation).
SUBMIT_LABELS = ("登录",)

# The device side runs `input text <arg>` through /system/bin/sh, so these must be
# backslash-escaped or the value breaks (or worse, executes) at the device shell.
SHELL_SPECIALS = set(' \t$"\';&()<>|*?~`#\\!')

# How long to wait for the login round trip (GeeTest included) before giving up on the
# "did it work" check. The observed end-to-end is a few seconds; a minute is generous.
SIGN_IN_TIMEOUT_SECONDS = 90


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
    res = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
    if res.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args[:2])} failed: {res.stderr.strip()[:200]}")
    return res.stdout


def load_credentials(gender=None):
    """Read the secret file and pick one credential pair. Never log or echo a value.

    Two shapes are accepted:

    - legacy: ``{"account": "…", "password": "…"}``
    - pool:   ``{"pool": [{"own": bool, "gender": "male"|"female",
                           "account": "…", "password": "…"}, …]}``

    With a pool, ``gender`` selects the matching entry (the gender-branch checks need a
    female account while the primary one is male). Without ``gender`` a single-entry pool
    works; a multi-entry pool must be told which one to use rather than guessing.
    """
    with open(SECRETS, encoding="utf-8") as fh:
        root = json.load(fh)

    pool = root.get("pool")
    if not isinstance(pool, list) or not pool:
        account = root.get("account")
        password = root.get("password")
        if not account or not password:
            raise RuntimeError(
                "test-account.json must carry 'account'/'password' or a non-empty 'pool'"
            )
        return account, password

    entries = [e for e in pool if isinstance(e, dict) and e.get("account") and e.get("password")]
    if not entries:
        raise RuntimeError("test-account.json 'pool' has no entry with account + password")

    if gender:
        entries = [e for e in entries if str(e.get("gender", "")).lower() == gender.lower()]
        if not entries:
            raise RuntimeError(f"test-account.json 'pool' has no {gender} entry")

    if len(entries) > 1:
        raise RuntimeError(
            f"test-account.json 'pool' has {len(entries)} usable entries; pass --gender to choose"
        )

    entry = entries[0]
    print(f"ok    credential: gender={entry.get('gender', '?')} own={bool(entry.get('own'))}")
    return entry["account"], entry["password"]


def dump_tree():
    """Pull a uiautomator dump and parse it."""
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
    return tree


def center(node):
    """bounds="l,t][r,b]" -> the centre point, or None."""
    bounds = node.get("bounds", "")
    coords = bounds.replace("][", ",").strip("[]").split(",")
    if len(coords) != 4:
        return None
    return ((int(coords[0]) + int(coords[2])) // 2, (int(coords[1]) + int(coords[3])) // 2)


def find_fields(tree):
    """[(x, y), …] for the login EditTexts, in on-screen order.

    Compose testTags do not surface in a plain uiautomator dump (they only exist under
    instrumentation with testTagsAsResourceId), so identification is positional: the
    login screen's only two EditTexts are the account field first and the password field
    below it.
    """
    fields = []
    for node in tree.iter("node"):
        if node.get("class") == "android.widget.EditText":
            point = center(node)
            if point:
                fields.append((point[1], point[0]))
    fields.sort()  # top-to-bottom: account field first, password second
    return [(x, y) for y, x in fields]


def find_submit(tree):
    """The sign-in button's centre, or None.

    Compose splits a button into two nodes: a clickable container (`android.view.View`, empty
    text) and a non-clickable `TextView` carrying the label. So the label is what we search for
    and the *parent* is what we tap — matching on `clickable == true` alone finds the container
    but has no text to match, and matching on the label alone finds a node that ignores taps.
    """
    parents = {child: parent for parent in tree.iter() for child in parent}
    for node in tree.iter("node"):
        text = (node.get("text") or "").strip()
        if text not in SUBMIT_LABELS:
            continue
        target = node if node.get("clickable") == "true" else parents.get(node)
        if target is None:
            continue
        if target.get("clickable") == "true":
            return center(target)
        # The label's own bounds still work when the parent is not clickable (a plain Button
        # with no wrapper): a tap inside the label lands on the button either way.
        return center(node)
    return None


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


def signed_in():
    """Whether the app left the login screen: the two EditTexts are gone.

    Cheaper and more honest than reading a session file (which lives in the app's private
    storage and differs per build): if the login form is no longer on screen, the app moved
    on, and the only thing that moves it on is a successful sign-in.
    """
    try:
        tree = dump_tree()
    except (RuntimeError, ET.ParseError):
        return False
    return len(find_fields(tree)) < 2


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="locate fields and button, type nothing")
    parser.add_argument(
        "--no-submit",
        action="store_true",
        help="fill the fields only; leave the sign-in tap to a human",
    )
    parser.add_argument(
        "--gender",
        choices=("male", "female"),
        help="pool entry to use (required when the secret file carries more than one)",
    )
    args = parser.parse_args()

    if not os.path.isfile(SECRETS):
        print(f"MISS  {SECRETS}")
        print('Create it with {"account": "...", "password": "..."} (UTF-8 JSON).')
        return 1

    tree = dump_tree()
    fields = find_fields(tree)
    submit = find_submit(tree)
    if len(fields) < 2:
        print(f"MISS  expected 2 login EditTexts, found {len(fields)}")
        print("Is the debug app showing its login screen? Retry --check once it settles.")
        return 1
    for i, (x, y) in enumerate(fields[:2]):
        print(f"ok    field{i} ({'account' if i == 0 else 'password'}): at ({x}, {y})")
    if submit:
        print(f"ok    submit button: at ({submit[0]}, {submit[1]})")
    elif not args.check and not args.no_submit:
        # Filling without a button is still useful (a human can tap it); submitting without
        # one is impossible, and guessing a coordinate would be worse than saying so.
        print("MISS  sign-in button not found; fill only")
        args.no_submit = True

    if args.check:
        print("check only - nothing typed")
        return 0

    account, password = load_credentials(gender=args.gender)
    type_into(*fields[0], account, "account")
    type_into(*fields[1], password, "password")

    if args.no_submit:
        print("ok    both fields filled; submit left to the user")
        return 0

    # Hide the keyboard first: it covers the button on a phone-sized window, and a tap that
    # lands on the IME types a character into the focused field instead of submitting.
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.5)
    adb("shell", "input", "tap", str(submit[0]), str(submit[1]))
    print(f"ok    tapped sign-in at ({submit[0]}, {submit[1]})")

    deadline = time.time() + SIGN_IN_TIMEOUT_SECONDS
    while time.time() < deadline:
        time.sleep(3)
        if signed_in():
            print("ok    signed in: the login form is gone")
            return 0
    print(f"MISS  still on the login screen after {SIGN_IN_TIMEOUT_SECONDS}s")
    print("Check logcat for the login response; the server may have refused the credentials.")
    return 1


if __name__ == "__main__":
    sys.exit(main())
