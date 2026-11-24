# Task 01 — run data: collect what `save/record` needs, and make uploads retryable

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client (Android app). Read first: `.agents/design/run-shell-spec.md` (context only — you do not touch UI), `app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt`, `data/run/upload/RunUploadRepository.kt`, `data/run/track/TrackStore.kt`, `data/run/track/RunTrack.kt`, `data/run/RunPolicy.kt`, `data/location/CheckpointRepository.kt`, `docs/25-run-session-contract.md`, `docs/17-location-and-run-contract.md`.

## Target (ownership — edit only these)
- `app/src/main/java/com/campusrun/client/data/run/track/**` (TrackStore, SavedRun, RunTrack, CheckpointTracker if needed)
- new `app/src/main/java/com/campusrun/client/data/run/sensor/**` (step/heart-rate recorder)
- new `app/src/main/java/com/campusrun/client/data/run/upload/RunUploadQueue.kt` (+ tests)
- `app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt`, `RunUploadPacket.kt` only where steps/wall-clock are handled
- `app/src/main/java/com/campusrun/client/data/AppContainer.kt` (wire the queue/recorder; do not touch navigation)
- `app/src/test/java/com/campusrun/client/data/run/**` Do NOT touch `ui/**`, `data/location/AndroidLocationSource.kt`, `build.gradle.kts`, the manifest, or anything under `ui/map`.

## Change
1. **Step + heart-rate collection.** `SavedRun.totalSteps` exists but nothing fills it (always 0, so `avgStepFreq` in the signed entity is 0 and `stepsPerTenSec` is `[]`). Add a `RunSensorRecorder` (interface + Android impl) that:
   - counts steps for the run window from `TYPE_STEP_COUNTER` (delta of the first fix at run start; never the lifetime value) with `TYPE_STEP_DETECTOR` as a fallback/corroboration when the counter is absent;
   - records `TYPE_HEART_RATE` samples when the device has that sensor, else reports "no sensor" (do not invent values);
   - is lifecycle-explicit (`start(atMillis)` / `stop(): RunSensorSummary`), never reads sensors when no run is active, and tolerates a sensor that disappears (`onSensorChanged` stops / `Unregister`). `RunSensorSummary` = steps, heart samples (`timestampMillis`, bpm), and whether each sensor existed. Persist what matters into `SavedRun` (add fields; keep `TrackCodec` backward compatible — old JSON must still decode, add a round-trip test for a legacy blob).
2. **Wall-clock start.** `SavedRun`/`RunUploadSnapshot` already carry timestamps; the current `finishRun` (UI layer, not yours) builds `SavedRun` — expose the pieces it needs through this layer without editing it: `SavedRun` must be constructible/copyable with `totalSteps`, `heartSamples`, `unid`, `fivePoints`, `geoFencesJson`, `runAreaId`, `freedomElectronicFence`, `upload` and docs on each.
3. **Retryable upload queue.** `RunUploadRepository.upload` exists but nothing calls it and a failed upload is lost. Add `RunUploadQueue`:
   - input: a stored `SavedRun` + `UploadContext`; output: a `StateFlow`/snapshot update applied via `RunUploadPacket.apply`;
   - persists the attempt state through the existing `RunUploadSnapshot` (uuid reused on retry — the server keys the record on it);
   - retries `UploadResult.Failed` with capped exponential backoff (e.g. 5 s, 15 s, 45 s, 2 min, 5 min; give up after N attempts and leave the row `PENDING` with the message); **never retries `Refused`/`Uploaded`**;
   - is app-scoped (created in `AppContainer`), deduplicates by run id, and has no dependency on a ViewModel;
   - offers `enqueue(run, context)` and `retry(runId)` for the UI to call.
   - Expose it as `AppContainer.runUploadQueue`.
4. **Correction to the clock gate.** `RunUploadRepository.upload` currently refuses when `|Δ| <= 5 min` — but the evidence (`docs/25` §6.1, `analysis/findings/2026-10-30-run-session.md:577-595`) says the blocking condition is `|Δ| > 5 min`; `<= 5 min` is the success path. Fix the comparison and add a unit test for each side of the boundary. Do not change any other upload step.
5. **`stepsPerTenSec` / `speedPerTenSec`** stay `[]` unless the dex evidence proves how they are sampled: state the reason in a comment instead of guessing.

## Constraints
- Kotlin, no new Gradle dependency for this task (sensors and coroutines are already available).
- No upload of fabricated data: an empty track still yields `snapshotOf == null`; the queue must not invent samples.
- All existing unit tests keep passing; add tests for: step delta across a counter wrap/reset, no-sensor device, legacy SavedRun JSON, queue backoff schedule, uuid reuse on retry, `Refused` not retried, clock-gate boundary.
- Do not run `git commit`/`git push`. Leave changes in the worktree.

## Observable acceptance
- `cd client && ./gradlew :app:testDebugUnitTest --offline` green; report exact test count delta.
- `./gradlew :app:assembleDebug --offline` green.
- Report: files changed, new public API of `RunUploadQueue` and `RunSensorRecorder`, test names added, and any place the dex evidence forced a different design (with the doc line).
