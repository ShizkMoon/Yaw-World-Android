---
name: fill-login
description: Use when the Sports World debug client on the emulator needs to be signed in — fills the login screen's account and password fields by simulating hand typing over adb, reading credentials from the workspace-local .agents/secrets/test-account.json so no value ever passes through the agent's context. Fills the two fields only; it never submits the form.
metadata:
  version: "1.0.0"
  date: "2026-11-24"
---

# Fill the login screen (simulated hand typing)

The debug client's login screen needs an account and a password. The values live in
`.agents/secrets/test-account.json` at the repository root, a gitignored directory read only
by the script below. Two shapes are accepted:

```json
{"account": "…", "password": "…"}                                  // legacy, single account
{"pool": [{"own": true, "gender": "male", "account": "…", "password": "…"}, …]}  // pool
```

With a `pool`, pass `--gender male|female` to pick the entry (the daily-limit checks need a
female volunteer while the primary account is male). A single-entry pool needs no flag; a
multi-entry pool without `--gender` errors instead of guessing. The agent must never read,
print, or copy the file's contents — the script reads it so the values stay out of the
transcript.

## How to use

1. Make sure the debug app is installed and showing the login screen (two empty fields).
   With several devices attached, set `ANDROID_SERIAL` first.
2. Run the script — it locates the login screen's two `EditText` nodes from a uiautomator
   dump (top-to-bottom: account, then password), taps each one, clears any existing
   content, and types the value through `adb shell input text`:

   ```bash
   python .agents/skills/fill-login/scripts/fill_login.py                    # fill both fields
   python .agents/skills/fill-login/scripts/fill_login.py --gender female    # pick the female pool entry
   python .agents/skills/fill-login/scripts/fill_login.py --check            # inspect only, type nothing
   ```

   Output reports field positions and text **lengths only**, never the values.
3. After `ok`, the two fields hold the credentials. Submitting the sign-in (and whatever
   the server then demands) is the established automation's job — this skill stops here.

## Rules

- If the script reports fewer than two `EditText` nodes, the login screen is not up (or
  the dump caught a transition). Re-run `--check` after the screen settles; do not try to
  "help" by typing the values yourself or passing them as arguments anywhere.
- If the file is missing, tell the user to create `.agents/secrets/test-account.json` at the
  repository root; never inline credentials into a command, a file, or a chat message.
- A literal `%s` sequence in a value would be typed as a space (`input text`'s escaping);
  pick a test password without one. Everything else — quotes, `$`, shell metacharacters —
  is escaped by the script.
- An already-signed-in app never shows the login screen (the persisted session wins).
  Sign out first: 我的 tab → 退出登录 → confirm. That path is the tested way back.

## Files

- `scripts/fill_login.py` — the whole flow; no arguments beyond `--check`. Honors
  `ANDROID_SERIAL`; `ADB` overrides the binary (the workspace machine's adb is not on
  PATH, the script falls back to the SDK location).

## Status

Exercised end to end on the emulator (2026-11-24): fields located, both typed (lengths
matched the secret file), sign-in tapped by the agent, in-app GeeTest auto-solve passed
on attempt 1, `login` returned 200 and a fresh session token landed in
`session_store.xml`. Notes from that run:

- uiautomator's stdout prefix (`UI hierchary dumped to: …`) precedes the XML when shell
  output is captured; the script tolerates it, but a plain `pull` is cleaner.
- The account value appears **in cleartext inside the dump XML** on the device's
  `/sdcard` — fine on a test emulator, one more reason this skill never touches a
  personal device.
