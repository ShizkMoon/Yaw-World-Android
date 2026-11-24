# Run shell / navigation spec (MD3 Expressive, two destinations)

This is the shared design contract for the navigation + 跑步页 rebuild. Every worker that touches `ui/` implements against this file. It is authoritative for layout, tokens and copy.

> **时效注记（2026-11-24）**：本文写于 0.2.0 重构期，信息架构（两目的地、跑步页零滚动、文案原则）至今仍是权威，
> 但细节已随实现演进：计划的 `profile/history` 路由落地为 `record`（见 `ui/CampusRunApp.kt` 的 `Routes`），
> BOM / 组件可用性以当前 `app/build.gradle.kts` 为准。改 `ui/` 之前先读本文 + 现行代码，冲突时以代码现状为
> 事实、以本文的原则为裁量基准。

## 1. Information architecture

Two top-level destinations only:

| destination | route | content |
| --- | --- | --- |
| 跑步 (run) | `run` | the live run console: map, metrics, primary control. **No vertical scroll.** |
| 我的 (profile) | `profile` | identity, semester summary, current teacher, run history, settings, sign-out |

Teacher selection is a **second-level page** under 我的, not a destination:

- `profile` → tap "我的老师" row → `profile/teacher` (existing `TeacherScreen`, embedded).
- Reached only from 我的; system/gesture back returns to 我的.
- The run screen's "bind a teacher" affordance navigates `run → profile/teacher`; back goes to 我的 (standard back stack), not to 跑步.

App launch (`AuthState.SignedIn`) always lands on `run`. Tab switches do not reset scroll in 我的.

Navigation implementation: `androidx.navigation:navigation-compose` with a nested graph (`NavHost` with `run`, `profile`, `profile/teacher`). `NavigationBar` from MD3, 2 items. Since there are only 2 destinations use `NavigationBar` (not `NavigationRail`) — phone-first. For width >= 600.dp use `NavigationSuiteScaffold` from `material3-adaptive-navigation-suite` if it is already available in the resolved BOM; otherwise keep `NavigationBar` (a phone app, tablet is not a target). Do not add a new adaptive dependency beyond that artifact.

## 2. 跑步 page — zero scroll

The screen is a single column with fixed vertical budget on a 360x740 dp phone:

```
┌ status bar ──────────────────────────────┐
│ 62dp  Top bar: 校园跑 · <coach or 未绑定>   [status pill] │
│ flex  Map (MapLibre, 16dp corner, fills)                 │
│ 96dp  Metrics row: 时长 · 距离 · 配速 · 点位               │
│ 72dp  Primary control (FilledButton, full width, 56dp tall)│
│ 24dp  Secondary affordance row (text buttons, e.g. 暂停/结束)│
│ nav bar 80dp                                             │
└──────────────────────────────────────────┘
```

Rules:

- **No `LazyColumn` / `verticalScroll` anywhere on `run`.** This is a hard constraint; instrument the layout so content that does not fit is removed or collapsed, not scrolled.
- State machine drives what is visible:
  - `IDLE` → map + "开始跑步" primary button; secondary row shows teacher note only if unbound.
  - `RUNNING` → map + metrics + 暂停 (primary) and 结束 (secondary, destructive-quiet).
  - `PAUSED` → map + metrics + 继续 (primary); secondary row: 结束 / 放弃本次 (two-stage, see below).
  - `FINISHED` → map + summary metrics + upload status; primary: 完成 (returns to IDLE).
- "放弃本次" stays two-stage and only appears in `PAUSED` (existing rationale in `client/README.md`; keep it).
- Loading/error states for the run chain (policy → fence → points) are a **single compact status strip** under the top bar, replacing the current gate card + error card stack. One line + a retry icon. Detail (what failed) goes into an expandable sheet toggled by tapping the strip — `ModalBottomSheet`, not a permanent card.
- Location gate (permission / system location off / acquiring) is the same strip, never a card.
- The map is the only flexible element. On very short screens it shrinks; nothing else may.

### Metrics row

Four equal cells, `labelSmall` label above `headlineSmall` (tabular figures) value:

| label | value | notes |
| --- | --- | --- |
| 时长 | `mm:ss` | running |
| 距离 | `0.00` km | one decimal for km is fine; match existing `formatDistance` |
| 配速 | `5'12"` | current pace; `—` when 0 |
| 点位 | `3/5` | passed/total |

Secondary facts (accuracy, mock-fix warning, upload status) move into the status strip or the sheet. Footer "本机记录" list is removed from 跑步 and lives in 我的 → 跑步记录.

## 3. 我的 page

Order (top to bottom):

1. Identity header (existing `ProfileScreen` header, keep).
2. 本学期 summary card (existing, keep).
3. Grouped list rows (`ListItem` / `ListItemContainer` from MD3 if available, else custom row):
   - 我的老师 — trailing: current teacher name or "未绑定" → `profile/teacher`
   - 跑步记录 — trailing: count → `profile/history` (a new second-level page; reuses the existing `SavedRunCard` list and clear action)
   - 关于 — build/version footer moved here (existing `BuildLabels.footer`)
   - 退出登录 — error color, existing confirm dialog
4. No settings center, no theme switch.

## 4. MD3 Expressive tokens

- BOM stays at the project's current one (`2025.06.01` resolves material3 1.4.0). Use `ExperimentalMaterial3ExpressiveApi` for: `MotionScheme.expressive()` in `MaterialTheme`, and expressive components where they fit (`ButtonGroup` for the 2–3 secondary actions, `LoadingIndicator` for the upload spinner, `WavyProgressIndicator` for the semester). Do **not** use `LargeFloatingActionButton`/`FloatingToolbar` for the primary run control — the primary control is a `FilledButton` anchored at the bottom of the fixed column.
- `MaterialTheme` gains `motionScheme = MotionScheme.expressive()`; shapes move to `MaterialTheme.shapes` expressive defaults (the theme file currently hard-codes small radii — raise `medium` to 12.dp, `large` to 16.dp, `extraLarge` to 28.dp for the expressive feel).
- Typography: keep `CampusTypography`; numeric metrics must use tabular figures (`FontFeatureSettings` "tnum") so the timer does not jitter.
- Touch targets >= 48dp; primary button 56dp tall; `NavigationBar` items keep M3 defaults.
- Motion: state transitions (IDLE→RUNNING etc.) use `animateContentSize` with expressive spring; map/metrics must not reflow more than once per state change.

## 5. 别让我思考 (Don't Make Me Think) checks

- Every screen answers "what is this?" and "what do I do next?" in the first viewport.
- One primary action per state, visually dominant. Secondary/destructive actions are quieter and never adjacent at the same weight.
- No dead ends: every error strip carries the next action (retry / open settings).
- Copy is plain: 「开始跑步」「暂停」「继续」「结束」. No mode jargon on the run screen (随机跑/顺序跑 belongs in the sheet).
- Obvious > self-evident > requires thought; no help text, no onboarding.

## 6. Acceptance evidence (must be produced by the UI worker)

- `./gradlew :app:assembleDebug` passes.
- `./gradlew :app:testDebugUnitTest` passes (all existing tests updated, none deleted).
- `MainFlowTest` updated to the 2-tab IA and passing on an emulator (`CampusRun_QA` or `CampusRun_API36`); teacher flow now goes through 我的.
- Screenshots of run (IDLE / RUNNING / PAUSED / FINISHED) and 我的 + 老师 on the emulator, saved under `client/app/src/androidTest/screenshots/` or `/tmp/campusrun-shots/`, and their absolute paths reported. `RunScreen` must prove no scroll container by asserting the root is not a scrollable (a semantics test or a source grep is acceptable).
