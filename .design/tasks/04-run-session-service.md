# Task 04 — foreground run session (lock-screen recording) + RunViewModel restructure

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client  ← resolve the real path from your cwd; it is the `client/` directory of this repo.
Read first: `ui/run/RunViewModel.kt`, `data/location/AndroidLocationSource.kt`, `data/location/LocationProvider.kt`, `data/run/track/**`, `MainActivity.kt`, `app/src/main/AndroidManifest.xml`, `docs/17-location-and-run-contract.md`.

Coworkers are editing the same worktree concurrently: task 01 owns `data/run/track/**`, `data/run/upload/RunUploadQueue.kt`, `data/AppContainer.kt`; task 03 owns `ui/CampusRunApp.kt` and is adding `navigation-compose` to `app/build.gradle.kts`. Do not edit those files. You may add dependencies to `app/build.gradle.kts` only for `androidx.lifecycle:lifecycle-service:2.9.2` and `androidx.core:core-ktx:1.17.0` (both verified) — announce them in your report.

## Target (ownership — edit only these)
- new `app/src/main/java/com/campusrun/client/data/run/session/**` (service, notification, controller)
- `app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt` (state/session ownership only; visual layout is owned by task 05 — do not touch `RunScreen.kt`)
- `app/src/main/java/com/campusrun/client/MainActivity.kt` (only to request POST_NOTIFICATIONS once)
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/values/strings.xml` if needed
- `app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt` and new `data/run/session/**` tests
Do NOT touch `ui/run/RunScreen.kt`, `ui/run/CampusMap.kt`, `ui/CampusRunApp.kt`, `ui/profile/**`, `data/run/track/TrackStore.kt`, `data/run/upload/**`, `data/AppContainer.kt`.

## Change
1. **Foreground service.** `RunSessionService` (`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_LOCATION`, `android:foregroundServiceType="location"`, `exported=false`). While a run is RUNNING/PAUSED it owns:
   - the location subscription (`LocationManager`, GCJ-02, same filtering as `RunTrack`: mock/low-accuracy/implausible rejected);
   - the run clock (elapsed accumulates only while RUNNING; pauses freeze it);
   - the checkpoint tracker;
   - the step/HR recorder if task 01 has landed its interface (`RunSensorRecorder`); if it has not landed by the time you reach this point, define your consumption against an interface and adapt — do not duplicate sensor code.
   Persist the in-progress state (`RunSessionState`: status, startedAtEpochMillis, accumulatedMillis, runningSinceMillis, samples, checkpoint pass ids, policy, zone/fence payloads, unid, selDistance) so a process death during a run loses at most the last few seconds; a `SavedRun` is written on finish through the existing `TrackStore` and handed to `AppContainer.runUploadQueue` if present (otherwise leave the upload call behind a small `RunUploadSink` interface with a no-op default and say so).
   Notification: ongoing, low importance, content: 跑步中 · mm:ss · 0.00 km, actions 暂停/继续 and 结束（结束 is a `PendingIntent` that finishes via the same code path as the in-app button). Tapping opens `MainActivity`.
2. **Start/stop contract.** `startForegroundService` only when a run starts and location permission is granted; `stopSelf` on finish/abandon. Handle `Service.onDestroy` mid-run by persisting and stopping cleanly. Do not start the service from application start.
3. **RunViewModel becomes a thin client.** Keep its public API (`RunUiState`, `startRun/pauseRun/resumeRun/finishRun/abandonRun/resetToIdle`, `events`, `refreshZone`, etc.) so `RunScreen` compiles unchanged except for the fields you add. Bind to the service through a controller (`RunSessionController` with `StateFlow<RunSessionState>`), so rotation/process recreation restores a live run (`uiState.status` = RUNNING with elapsed continuing). The screen may still read location for the idle gate/map dot — that stays as it is.
4. **Permissions.** Manifest: keep FINE/COARSE; add `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS` (< uses-permission, only for API 33+; request at first run start, and if denied the run still starts with the service running but no notification visible — that is allowed for location FGS on 34+? If Android forbids a visible-less FGS, fall back to in-app-only recording and surface the reason; prove which case applies on API 37 and report it). Do not add `ACCESS_BACKGROUND_LOCATION`.
5. **Tests.** JVM tests for the session state machine (pause/continue accumulation, finish from service action, process-death restore, abandon discards and does not write). Keep `RunViewModelTest` green (adapt where the VM now delegates).

## Constraints
- Android 14+/15/16 FGS rules: start the service from a foreground context (the app is on screen at run start); no `startForegroundService` after `onStop` without an exemption.
- No new location provider; reuse `AndroidLocationSource`.
- Do not run `git commit`/`git push`.

## Observable acceptance
- `./gradlew :app:assembleDebug` and `:app:testDebugUnitTest` green.
- On a real device (`adb -s 0586D49041A00540` is attached) or the `CampusRun_QA` emulator: start a demo run, press Home, wait ~60 s, return — the elapsed time and track continued; take a screenshot of the notification shade showing the running notification (path in the report). If no device is available, report that and the exact blocker; do not claim it passed.
- Report: manifest diff, notification actions, restore behaviour, and the API-level check you performed for notification-less FGS.
