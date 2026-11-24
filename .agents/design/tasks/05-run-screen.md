# Task 05 — rebuild 跑步 as a zero-scroll MD3 Expressive console

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client. Read first: `.agents/design/run-shell-spec.md` §2/§4/§5 (authoritative), `ui/run/RunScreen.kt` (current), `ui/components/*`, the new `RunMapView`/`RunMapState` API from task 02 (find it under `ui/map/`), the new `RunUiState` from task 04. Depends on: task 02 (map composable) and task 04 (session ViewModel). Both are expected to have landed; if an expected API is missing, report it to the coordinator rather than inventing a parallel implementation.

## Target (ownership — edit only these)
- `app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt` (rewrite)
- `app/src/main/java/com/campusrun/client/ui/run/components/**` (new; split the screen into focused composables)
- delete `app/src/main/java/com/campusrun/client/ui/run/CampusMap.kt` and its helper tests if they become unused (check references first)
- `app/src/test/java/com/campusrun/client/ui/run/**` Do NOT touch `ui/CampusRunApp.kt`, `ui/profile/**`, `ui/map/**`, `data/**`.

## Change — implement spec §2 exactly
1. **Zero scroll.** The root of `RunScreen` is a `Column` (no `LazyColumn`, no `verticalScroll`). On 360x740 no element may be clipped: verify with a screenshot on the emulator. If something does not fit, move it to the sheet — do not add a scroll.
2. **State-driven layout.** IDLE/RUNNING/PAUSED/FINISHED per spec §2, one primary action per state, secondary actions in a quiet row (two-stage 放弃本次 in PAUSED only). Keep test tags used by `MainFlowTest` where the action still exists (`run_start`, `run_pause`, `run_resume`, `run_finish`, `run_reset`, `confirm_finish`, `confirm_abandon`) so the instrument test keeps working; coordinate with task 03's test changes by keeping tags stable.
3. **Status strip + sheet.** Replace the location gate card / zone error card / mode row with one compact status strip under the top bar (icon + one line + retry). Tapping opens a `ModalBottomSheet` with: 跑法 (随机/顺序/定点 + policy), 定位状态, 跑区来源 (policy → fence → points), 上传状态, accuracy, mock-fix warning. The sheet is the only place for detail.
4. **Map.** Use `RunMapView` from task 02 with `testTag("campus_map")`. It takes the remaining vertical space (`weight(1f)`) and never scrolls.
5. **Metrics.** Four cells per spec with tabular figures; timer `mm:ss`, distance km 2 decimals, pace `m'ss"`, points `n/N`.
6. **Upload state.** After FINISHED the primary area shows 已上传 / 待上传（会自动重试）/ 上传失败（message）+ a 重试 text button, driven by the run's `UploadState` from `RunViewModel`. Remove all 「仅在本机」「不上传服务器」 copy from this screen (it will be false once uploads are wired).
7. **History removed from 跑步** (it lives under 我的).
8. Add a JVM/compose test if practical; at minimum update existing `RunViewModelTest`-adjacent UI tests you own and report.

## Constraints
- No new dependency.
- Do not change `RunScreen`'s parameter list.
- Do not run `git commit`/`git push`.

## Observable acceptance
- `./gradlew :app:assembleDebug` + `:app:testDebugUnitTest` green.
- Instrument test `MainFlowTest` green on `CampusRun_QA` (boot it with `-no-window -gpu swiftshader_indirect`).
- Screenshots of IDLE / RUNNING / PAUSED / FINISHED + the status sheet, at 360x740; report paths. A screenshot showing a clipped element is a failure.
- Report: composable breakdown, tags kept/added, what moved to the sheet, and proof of no scroll (source grep + test).
