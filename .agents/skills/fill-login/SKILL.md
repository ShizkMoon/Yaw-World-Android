---
name: fill-login
description: Use when the Sports World debug client on the emulator needs to be signed in — fills the login screen's account and password fields by simulating hand typing over adb, reading credentials from the workspace-local .secrets/test-account.json so no value ever passes through the agent's context. Fills the two fields only; it never submits the form.
metadata:
  version: "1.0.0"
  date: "2026-11-24"
---

# Fill the login screen (simulated hand typing)

The debug client's login screen needs an account and a password. The values live in
`<workspace-root>/.secrets/test-account.json` (`{"account": "…", "password": "…"}`), a
plain-local directory outside every git repository. The agent must never read, print, or
copy that file's contents — the script reads it so the values stay out of the transcript.

## How to use

1. Make sure the debug app is installed and showing the login screen (two empty fields).
   With several devices attached, set `ANDROID_SERIAL` first.
2. Run the script — it locates the login screen's two `EditText` nodes from a uiautomator
   dump (top-to-bottom: account, then password), taps each one, clears any existing
   content, and types the value through `adb shell input text`:

   ```bash
   python .agents/skills/fill-login/scripts/fill_login.py           # fill both fields
   python .agents/skills/fill-login/scripts/fill_login.py --check   # inspect only, type nothing
   ```

   Output reports field positions and text **lengths only**, never the values.
3. After `ok`, the two fields hold the credentials. Submitting the sign-in (and whatever
   the server then demands) is the established automation's job — this skill stops here.

## Rules

- If the script reports fewer than two `EditText` nodes, the login screen is not up (or
  the dump caught a transition, or another screen hosts an extra input). Re-run `--check`
  after the screen settles; do not try to "help" by typing the values yourself or
  passing them as arguments anywhere.
- If the file is missing, tell the user to create `.secrets/test-account.json`; never
  inline credentials into a command, a file, or a chat message.
- A literal `%s` sequence in a value would be typed as a space (`input text`'s escaping);
  pick a test password without one. Everything else — quotes, `$`, spaces — is handled.

## Files

- `scripts/fill_login.py` — the whole flow; no arguments beyond `--check`.

## Status

Not yet exercised against a live emulator (written 2026-11-24, no device was running).
First real login should confirm: the dump shows exactly two EditTexts on the login
screen, and long-press + DEL clears a prefilled field cleanly.
