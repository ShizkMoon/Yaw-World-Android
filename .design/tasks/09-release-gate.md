# Task 09 — Release gate: verify, document, bump, package

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client` (Android app; repo root is the parent).
Run this **after** task 08 (ux-fix) is merged into the worktree. You are the last gate before a public
GitHub Release, so every claim you make must come from a command you ran in this session.

## 1. Verify (record exact commands + tail of output)
- `./gradlew :app:testDebugUnitTest --offline` → all tests pass; report count (expected ≥ 480 now).
- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --offline` → green.
- `./gradlew :app:lintDebug --offline` → 0 errors (warnings allowed; report count).
- Instrumented: boot `CampusRun_QA` (x86_64) if not running, `adb install -r` the debug APK,
  `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.campusrun.client.MainFlowTest`
  → all pass. If the emulator cannot start within 10 minutes, say so plainly and mark it NOT RUN
  (do not claim it passed).
- Screenshots on a 360×740dp screen: 跑步 IDLE / RUNNING / PAUSED / FINISHED, 我的, 跑步记录,
  我的老师, 关于, light and dark. Save to `screenshots/16-*.png` … `23-*.png` (next free numbers).
  Then read them back (task requires you to *look* at each one) and confirm: no text clipped,
  no element overlapping the nav bar, 跑步 page shows no scrollbar/does not scroll.
- Grep proof for the spec contracts: `grep -rn "不上传\|仅本机\|只保存在本机" app/src/main` → no hits;
  `RunFormat` upload label branches on `uploadSupported`; `NavigationBar` items == 2.

## 2. Document (this is the only doc work; do not rewrite the analysis in the root README)

Note: `client/README.md`'s intro is now wrong in four ways (「底部固定三个入口」, 「地图是自绘 Canvas
（ui/run/CampusMap.kt）」 — that file is deleted, 「只保存在本机 / 没有上传路径」, and the 已实现 table).
Rewrite those sections to match the shipped app; do not touch the reverse-engineering parts of the
root README beyond the client-claim sentences.
- `client/README.md`: fix the three stale claims about "只保存在本机 / 不上传" and the "底部三个入口"
  description; update the 已实现 table to the current shell (两栏：跑步 / 我的；老师与跑步记录在二级页；
  MapLibre 离线底图；前台服务后台记录；跑完按官方链路上传). Keep it factual, no marketing.
- Root `README.md`: the client-facing claims are stale in these places and must be rewritten to the
  shipped app (two tabs; teacher under 我的/跑步记录 under 我的; MapLibre offline basemap —
  `ui/run/CampusMap.kt` is deleted; finished runs are uploaded over gate→OBS→save/record in live
  builds). Known stale lines (verify by reading, line numbers will shift): 4 「底部固定三个入口」,
  7 「自绘 Canvas（见 ui/run/CampusMap.kt）」, 82 「自绘地图」, 95–97 「底图自绘」 paragraph,
  133 「只保存在本机 … 不上传」, 174 「记录只在本机」, 239–241 「刻意不调用 save/record」,
  300 「上传链路不实现」, 372 「run/ RunScreen + CampusMap」. Keep the reverse-engineering content
  untouched.
- Ask: the design contract lives at `.design/run-shell-spec.md`; mention it in `client/README.md`
  under a "设计契约" line so the next editor finds it.
- `client/docs/2026-10-31-release.md`: new file — version, what changed since 0.1, verification
  table (command → result), known limits (x86 ABI has no libnetseckit so live mode unavailable
  there; GeeTest `emitSenseData` not implemented; signing is the debug keystore).

## 3. Bump
- `app/build.gradle.kts`: `versionCode = 2`, `versionName = "0.2.0"` (drop the `-live` suffix;
  channel is now a build-time property, not the version). Do not add a signingConfig.

## 4. Package (build only — do NOT commit, tag, push, or create a release; the orchestrator does that)
- Live APK: `./build-with-sdk.sh assembleRelease -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`
- Demo APK: `./build-with-sdk.sh assembleRelease` (empty base URL)
- Copy the live one to `client/build/release/campus-run-0.2.0-live.apk` and the demo one to
  `client/build/release/campus-run-0.2.0-demo.apk`; `sha256sum` both and write
  `client/build/release/SHA256SUMS`.
- Verify each with `apksigner verify --print-certs` and `unzip -l | grep libnetseckit`; report
  which ABIs carry the native lib and the resulting size of each APK.

## Ownership
Docs (`client/README.md`, root `README.md`, `client/docs/**`), `app/build.gradle.kts` (version only),
`screenshots/**`, and `client/build/release/**`. Do not change product code; if a P0 is found
during verification, report it instead of fixing it.

## Report
Table: check → command → result (PASS/FAIL/NOT RUN) → evidence path. Then leftover risks as a list.
