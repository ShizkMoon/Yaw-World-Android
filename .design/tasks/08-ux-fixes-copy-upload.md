# Task 08 — P0 fixes from the UX review: honest upload status + channel-aware copy + header density

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client.
Source of truth: `client/docs/2026-10-31-ux-review.md` (read it first), `.design/run-shell-spec.md`.

## Fix these review items
1. **P0-2 fake upload status.** `RunFormat.kt` (FINISHED upload label) ignores `uploadSupported`.
   - When `uploadSupported == false` (demo mode / no queue) the FINISHED area must NOT say
     "待上传（会自动重试）". It must say exactly what is true, e.g. 「本地演示 · 未连接服务器」
     or 「已保存到本机」, and offer no 重试 button.
   - When the run has no samples (`RunUploadPacket.snapshotOf == null`) treat it as
     「本次无轨迹，未上传」, not pending.
   - Add unit tests for all three branches (supported+PENDING, unsupported, empty track).
2. **P0-1 stale copy (only where it is untrue).** Four user-visible strings claim nothing is
   uploaded. Copy must be channel-aware, not deleted:
   - demo (`isLive == false`): 「本地演示，不会上传」
   - live (`isLive == true`): 「已按官方链路上传，失败会自动重试」
   Locations: `HistoryScreen.kt:116` and `:241` (仅本机 chip), `ProfileScreen.kt:404`,
   `BuildLabels.kt:39` (关于 dialog footer). Put the copy in one place (e.g. a small
   `UploadCopy` object with `forLive(isLive)`) so the wording cannot drift again, and pin it with
   a unit test.
3. **P1-1 header density.** On 跑步 the first ~190 dp repeat the product name twice (top bar
   title/subtitle, then the page header) plus the channel badge and a 「准备」 pill. Collapse to:
   one product line in the top bar with the channel badge; the page header shows only
   「<coach or 未绑定老师> · <campus>」 as one line at titleMedium with the state pill trailing.
   Do not duplicate 校园跑.
4. **P1-2 terminology.** Remove 「顺序跑/随机跑」 from the status strip; it shows
   「顺序打卡」/「自由打卡」 (or 跑法 name in plain words) and the exact server policy stays in the sheet.
5. **P1-4 finish dialog.** Three equal-weight text buttons (结束并保存 / 继续跑 / 放弃本次) read
   as equally important. Make 结束并保存 a filled button, 继续跑 a text button, 放弃本次 a quiet
   text button in a second row (keep tags and the two-stage rule).

## Target (ownership)
`ui/run/components/RunFormat.kt`, `ui/run/RunScreen.kt`, `ui/run/components/**` (non-map),
`ui/profile/HistoryScreen.kt`, `ui/profile/ProfileScreen.kt` (copy only), `util/BuildLabels.kt`,
`res/values/strings.xml`, tests under `app/src/test/java/.../ui/run|ui/profile|util`.
Do not touch `data/**`, `ui/map/**`, `ui/CampusRunApp.kt`, `MainFlowTest.kt`.

## Observable acceptance
- `./gradlew :app:assembleDebug :app:testDebugUnitTest --offline` green; report the count delta.
- Screenshots on CampusRun_QA at 360x740 of: IDLE (header), FINISHED (upload area, demo text),
  跑步记录 (copy), 关于 dialog, finish dialog. No element clipped.
- Report: each review item → what changed → the screenshot proving it.
