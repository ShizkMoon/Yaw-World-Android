# Task 07 — sensor permissions and runtime request (steps/heart rate)

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client.

## Why
`RunSensorRecorder` landed (data/run/sensor/) and is wired into `RunSessionController`, but
`AndroidManifest.xml` still lacks `ACTIVITY_RECOGNITION` and `BODY_SENSORS`, so on API 29+
`TYPE_STEP_COUNTER` / `TYPE_HEART_RATE` registration fails and every run uploads `totalSteps=0`
(and an empty `stepsPerTenSec`). The signed `save/record` entity includes `totalSteps` and
`avgStepFreq`, so this is a data-loss bug, not a nicety.

## Target (ownership)
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/campusrun/client/MainActivity.kt` (runtime request only)
- `app/src/main/java/com/campusrun/client/data/run/session/RunSessionController.kt` and
  `RunSessionState.kt` **only** if a "sensor permission missing" state/event is needed
- tests under `app/src/test/java/com/campusrun/client/data/run/session/` and
  `app/src/test/java/com/campusrun/client/data/run/sensor/`
Do not touch `ui/run/**`, `ui/profile/**`, `ui/CampusRunApp.kt`, `data/run/track/**`, `data/run/upload/**`.

## Change
1. Manifest: add
   - `<uses-permission android:name="android.permission.ACTIVITY_RECOGNITION" />`
   - `<uses-permission android:name="android.permission.BODY_SENSORS" />`
   with a one-line Chinese comment each explaining why (steps / heart rate for the signed run
   record). Keep FINE/COARSE and the FGS permissions; do NOT add `ACCESS_BACKGROUND_LOCATION`.
2. Request at the same moment the notification permission is requested (a run going live), via
   `ActivityResultContracts.RequestMultiplePermissions`, API-gated:
   - `ACTIVITY_RECOGNITION` only on API 29+;
   - `BODY_SENSORS` only when the device reports a heart-rate sensor
     (`SensorManager.getDefaultSensor(TYPE_HEART_RATE) != null`), API 33+ for the runtime dialog
     (on older versions it is a normal permission).
   Denial must not block or fail the run: the sessions keeps recording GPS, `totalSteps` stays 0,
   and the UI may note "未获得步数权限，本次不记录步数" through the existing event channel.
3. Make `AndroidRunSensorRecorder` register only when the permission is granted (check
   `ContextCompat.checkSelfPermission` before `registerListener`) so a post-denial start does not
   throw; return the existing "unavailable" summary. Add a JVM-testable seam if needed.
4. Tests: unit tests for the permission predicate matrix (API <29, granted, denied, no HR sensor)
   and that `stop()` still returns a summary when registration never happened.

## Observable acceptance
- `./gradlew :app:assembleDebug :app:testDebugUnitTest --offline` green; report counts.
- On the attached device (`adb -s 0586D49041A00540`) install the debug APK, start a demo run, and
  report whether the permission dialog appears and whether `totalSteps` becomes non-zero after a
  short walk — if you cannot physically walk, say exactly that and instead prove via
  `RunSensorRecorder`'s unit tests that a granted counter delta is recorded. Do not claim device
  proof you did not get.
- Report: permission diff, request flow, and the recorder's behaviour when permission is revoked
  mid-run.
