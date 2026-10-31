# Task 10 — 收口：动效、起跑原因、几处「模板感」来源

Read `client/docs/2026-10-31-ux-review.md` (P1-3, P1-8, P2-1/3/5/7) and `.design/run-shell-spec.md` §6…
Product principle: 高级感来自删和顺，不来自加。Do not add elements; remove or refine.

## 1. State motion (P1-3) — the single biggest template tell
`MotionScheme.expressive()` is wired in `Theme.kt` but nothing uses it. Add motion to the run screen
**without changing layout height** (the zero-scroll contract and `RunScreenSourceTest` must stay green):
- Primary control swaps per state (开始/暂停/继续/完成): `AnimatedContent` keyed on `RunStatus`
  with `MaterialTheme.motionScheme.slowEffectsSpec()` (or the defaultEffectsSpec for the container),
  fade+scale never larger than 1.0→1.06; label and icon move together.
- The upload status line appearing on FINISHED: `AnimatedVisibility` (expandVertically + fade) —
  and give it its height back by tightening the metrics row on FINISHED only if needed to keep
  the screen non-scrolling at 360×740 (verify with the source test + screenshot).
- State pill colour/label change: `animateColorAsState` + `AnimatedContent` on the label.
- Do not animate the map, do not animate the timer digits, no infinite animations.

## 2. P1-8 start reason hidden behind the teacher note
`components/RunControls.kt`: when the button is disabled, the reason (`noStartMessage`) must be
visible even when a teacher note exists — reason first, teacher note second (two lines max,
`labelSmall`), or put the reason directly under the button. Prove with the demo state that has
no location.

## 3. P2-1 history: 清空 is the loudest action
Move 清空 into the TopAppBar overflow (or bottom of the list); put an honest summary where it was:
「已上传 n · 待上传 m · 未上传 k」derived from `upload.state`, no "clear" colour for a destructive
action on the primary position.

## 4. P2-3 nav contrast, P2-5 dead-looking card, P2-7 status strip weight
- NavigationBar: selected label/icon use `onPrimaryContainer`-family colours from the theme
  (do not use default Material purple); measure nothing, just state the token pair used.
- History cards: either make them obviously static (divider list, no card chrome) or add a chevron
  and a detail route. Choose the cheaper honest one — static list + no card shadow is fine.
- Run status strip (`RunStatus`): drop the border and the filled background in the healthy state;
  keep colour only for problems. Chevron stays (it opens the sheet).

## Ownership
`ui/run/RunScreen.kt`, `ui/run/components/**` (not the map), `ui/profile/HistoryScreen.kt`,
`ui/CampusRunApp.kt` (NavigationBar colours only), `ui/theme/**`, tests + screenshots.
Do not touch `data/**`, `RunViewModel.kt`, `MainFlowTest.kt`.

## Acceptance
- Unit tests green + `RunScreenSourceTest` still asserts zero vertical scroll containers.
- Screenshots 360×740, light+dark, of IDLE/RUNNING/PAUSED/FINISHED and history; record a short
  screen recording of IDLE→RUNNING→PAUSED→FINISHED (`adb shell screenrecord`) and describe the
  transitions you actually see (start/end frames). If a transition cannot be seen in a screenrecord,
  say so.
- Report: each item → change → evidence.

## 5. Delete dead UI (P2-6)
`ui/location/LocationCard.kt` (486 lines, greps to 0 references repo-wide) and the unused
`HorizontalStats`/`InlineStat` in `components/Common.kt` are dead. Delete them and any imports they
leave behind; `assembleDebug` must stay green. (This also removes the last "不上传额外信息" string that
would otherwise show up in a copy audit.) Ownership for this item: `ui/location/LocationCard.kt`,
`ui/components/Common.kt` — nothing else.
