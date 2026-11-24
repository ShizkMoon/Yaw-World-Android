# Task 11 — 收尾文案：只剩两张小单（都在 ui/run/components 与 ui/location）

Worktree: `client/`. Read `client/docs/2026-10-31-task08-p0-fixes.md` and `.agents/design/run-shell-spec.md` §5 first. Do NOT touch data/**, build files, docs, or the release APKs.

## 1. LocationCard deletion fallout (I already `git rm`'d `ui/location/LocationCard.kt`)
`./gradlew :app:assembleDebug :app:testDebugUnitTest --offline` must still be green. If the removal leaves an unused import, an unused `LocationViewModel.start/stop`-only API, or a test that referenced the composable, clean it up minimally (do not delete `LocationViewModel` — it is still referenced).

## 2. Status strip must describe the current state, not the run mode (release-gate finding c)
`ui/run/components/RunFormat.kt` statusStrip: with a finished run and no fix it renders 「顺序打卡 · 等待定位」; PAUSED renders 「顺序打卡 · 已暂停」. Neither is right:
- `RunStatus.FINISHED` → strip is a quiet summary only: 「本次已完成 · 未上传」/「本次已完成 · 已上传」 (upload word from `UploadCopy`; tap still opens the sheet). Never a waiting/locating phrase.
- `RunStatus.PAUSED` → 「已暂停」only (the pill already says it; no mode word, no locating phrase).
- `RunStatus.IDLE` / `RUNNING` keep the locating phrase (`正在获取 GPS 信号` / `等待定位`), and the mode label (顺序打卡/自由打卡) may stay in IDLE only. Mode jargon still never appears on FINISHED/PAUSED.
- Keep `testTag`s and the sheet intact. Update/extend unit tests for each status.

## Acceptance
- `./gradlew :app:assembleDebug :app:testDebugUnitTest --offline` green; report count.
- 360x740 light screenshots: FINISHED (no fix), PAUSED, IDLE — read them back and state the strip text.
- `grep -rn "不上传\|仅本机\|只保存在本机" app/src/main` → 0 hits.
- Report: item → change → evidence.
