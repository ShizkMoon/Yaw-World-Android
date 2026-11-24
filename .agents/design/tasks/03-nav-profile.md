# Task 03 — two-destination shell (跑步 / 我的), teacher as a second-level page, MD3 Expressive theme

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client. Read first: `.agents/design/run-shell-spec.md` (authoritative), `ui/CampusRunApp.kt`, `ui/profile/ProfileScreen.kt`, `ui/teacher/TeacherScreen.kt`, `ui/theme/Theme.kt`, `app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt`, `client/README.md`. Coworkers are editing other files in the same worktree: `data/**` and `build.gradle.kts` (deps) are being changed concurrently. Do not edit `data/**` or `build.gradle.kts`; if a build fails only because a dependency another worker is adding is not resolvable yet, wait 60 s and retry (max 3), and say so in the report.

## Target (ownership — edit only these)
- `app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt`
- `app/src/main/java/com/campusrun/client/ui/profile/**`
- `app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt` (only the embedding surface: a `TeacherScreen(..., onBack: () -> Unit)` variant; do not rewrite its logic)
- `app/src/main/java/com/campusrun/client/ui/theme/Theme.kt`, `ui/theme/Type.kt`
- new `app/src/main/java/com/campusrun/client/ui/profile/HistoryScreen.kt` (or under `ui/history/`)
- `app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt`
- `app/src/test/java/com/campusrun/client/ui/**` (only tests for files you own) Do NOT touch `ui/run/**`, `ui/map/**`, `ui/components/**` (you may add new components under `ui/components/` if needed, but do not modify `Common.kt`/`StateViews.kt` signatures).

## Change
1. **Navigation.** Add `androidx.navigation:navigation-compose:2.9.5` (verified on Google Maven) to `app/build.gradle.kts` — this is the one edit allowed there. Create a `NavHost` with routes `run`, `profile`, `profile/teacher`, `profile/history`. The bottom `NavigationBar` exposes only 跑步 / 我的 and must keep dispatching to the top-level graph; a bottom-tab tap from a second-level page returns to that tab's root (`popUpTo(startDestination) { saveState = true }`, `restoreState = true`). Launch destination is `run` (do not restore a previous tab on cold start — `rememberSaveable` tab index must go).
2. **Teacher page under 我的.** `ProfileScreen` gets a "我的老师" row (trailing: bound teacher name or 未绑定) that navigates to `profile/teacher`; that destination renders `TeacherScreen` with a top app bar containing a back arrow (system back works too). Remove the teacher tab entirely. The run screen's `onBindTeacher` callback must navigate `run → profile/teacher` (it becomes a parameter of the run destination wiring, which stays in `CampusRunApp.kt`; `RunScreen`'s signature is owned by the other worker — adapt at the call site and coordinate via the coordinator if the signature changes).
3. **History under 我的.** 跑步记录 row → `profile/history`, rendering the existing saved-runs list (`SavedRunCard` logic lives in `ui/run/RunScreen.kt` today and is owned by the other worker — do **not** import it; copy the card's presentation into `ui/profile/HistoryScreen.kt` as a self-contained composable reading from `RunViewModel.uiState.savedRuns` or a small dedicated view model). Includes the clear-records confirmation.
4. **我的 page layout** per spec §3: identity, semester card, grouped rows, sign-out. Keep all existing behaviours (semester progress, teacher name, error states).
5. **MD3 Expressive theme** per spec §4: `MotionScheme.expressive()` in `MaterialTheme` (`ExperimentalMaterial3ExpressiveApi`), expressive shape scale, tabular figures for numerals in `Type.kt` (the metrics themselves are the other worker's). Do not change the colour schemes.
6. **Tests.** Update `MainFlowTest` to the 2-tab IA (teacher flow: 我的 → 我的老师 → search/select/bind/unbind → back). Add an instrument test asserting a cold start lands on `run` and that the teacher route is only reachable through 我的. Keep all four original flows covered.

## Constraints
- No `NavigationRail`/adaptive split — phone only (spec §1).
- Zero data-layer changes. No new permission.
- Do not run `git commit`/`git push`.

## Observable acceptance
- `./gradlew :app:testDebugUnitTest` green (report count).
- `./gradlew :app:assembleDebug` green.
- `MainFlowTest` green on an x86_64 emulator: `$ANDROID_HOME/emulator/emulator -avd CampusRun_QA -no-window -no-audio -gpu swiftshader_indirect &`, wait for boot, then `./gradlew :app:connectedDebugAndroidTest`. If the emulator cannot boot in your environment, report the exact error and still leave the instrumentation tests updated.
- Report: route graph, files changed, test results, and the screenshots of 我的 + 我的老师 + 跑步记录 pages (paths).
