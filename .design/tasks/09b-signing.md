# 09b — Real release signing (read together with task 09)

A release keystore now exists **outside the repo** (never commit it):

- keystore: `~/.android/campusrun-release.jks`
- alias: `campusrun`, RSA 4096, valid 10000 days, DN `CN=CampusRun Client, O=sports-world-campus-analysis, C=CN`
- password: single line in `~/.android/campusrun-release.pass` (same value for store and key)
- cert SHA-256: `C3:FC:8D:DF:89:AE:77:B1:DF:CC:9B:04:48:03:A5:A7:19:A6:98:1A:4E:AC:42:72:F2:06:7D:B2:6A:6E:B4:F4`

## What to change
1. `app/build.gradle.kts` — add a `signingConfigs { create("release") { ... } }` that reads the
   keystore and password file from `~/.android/` **only if both exist**, and wire it into
   `buildTypes.release`. A fresh clone / CI without the keystore must still build, unsigned, with
   no error (guard on existence; never hard-code the password, never read it from the repo).
2. `build-with-sdk.sh` — `assembleRelease` now emits `app-release.apk` (signed) instead of
   `app-release-unsigned.apk`. Make the APK lookup accept either name (`app-release.apk` first),
   and for a signed release keep the existing `zipalign` + `apksigner` pass but sign with the same
   release keystore instead of `debug.keystore` (debug builds keep the debug key).
3. `client/docs/2026-10-31-release.md` — record the keystore location, alias, cert fingerprint and
   that the password lives only in `~/.android/campusrun-release.pass`; state that losing the
   keystore means future releases cannot update an installed 0.2.0 (same-signature upgrade rule).

## Acceptance
- `./build-with-sdk.sh assembleRelease -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`
  produces an APK that `apksigner verify --print-certs` reports as `CN=CampusRun Client` with the
  fingerprint above (not `CN=Android Debug`).
- The same command run with `--offline` and **without** the keystore reachable (simulate by
  temporarily pointing `HOME` at an empty dir, or by a gradle property gate) still completes
  unsigned — prove it in the report; do not leave the repo in a broken state.
- Report both APK paths + sha256, plus which ABIs carry `libnetseckit*.so`.

## Extra: the debug keystore is also the whitebox licence key
`docs/13-netease-whitebox-and-licence.md` — the NetEase whitebox SDK's licence APK was stamped with
the official signature block and the app is allowed to *hand a licence APK's `sourceDir`* to it, so
the keystore used for the **signing** half does not by itself break live login. But the licence APK
path/setup must be re-verified for the release build (it currently resolves a debug-only artifact).
Check `tools/make-license.sh` + whatever `sourceDir` override the app uses, run the release APK on
the arm64 phone `0586D49041A00540` with the live base URL, and record in `client/docs/2026-10-31-release.md`
whether login + one real run upload worked with the release signature. If it cannot be made to work
without the official signature, say so plainly — do not claim live is verified.
