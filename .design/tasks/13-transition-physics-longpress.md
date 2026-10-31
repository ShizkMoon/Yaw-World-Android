# Task 13 — 转场物理修正 + 长按结束 + 审查项落地

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
基线：task 12 已交付（`MotionBudget`、40dp 次级槽、地图 reduce-motion、截图 16–35），但**以下三组改动一条都没进代码**——
task 12 的 worker 在追加消息送达前就结束了，本轮全部重做。先读：
`.design/tasks/12-motion-continuity.md`（§0 动效论点、§6b 追加需求）、`ui/CampusRunApp.kt`、
`ui/run/components/{RunControls,RunDialogs,RunScreen,RunFormat}.kt`、`ui/theme/Motion.kt`、
`screenshots/32-transition-tab.png`、`screenshots/33-transition-forward.png`、`docs/2026-10-31-motion.md`。

## 0. 先说清楚现在为什么"不顺、没有前后关系"（已核实，按这个改）

1. **页面没有不透明底**：`RunScreen` / `ProfileScreen` / `HistoryScreen` / `TeacherScreen` 的根都不画背景，
   `NavHost` 外层 `Box` 也不画。于是转场时**两页互相透视**——截图 32/33 里能同时看到跑步页和我的/老师页，
   这就是"切不干净"的第一因。
2. **push 时旧页往右跑**：`pageExit()` 里 `targetOffsetX = { it / PAGE_EXIT_SLIDE_DIVISOR }` 是**正数**，
   新页也从右侧进来（`+it/6`）——两页同向、互相穿过，前后关系反了。必须是 `-it/12`（旧页向左退）。
3. **pop 时被返回的页从右边来**：`pagePopEnter()` 用 `initialOffsetX = { +it/12 }`，但被返回的页本就在**左边**，
   应该从左侧 `-it/12` 回来；`pagePopExit()` 往右出是对的。
4. **tab 退出页还在放大**：`pageExit()` 根 tab 分支保留了 `scaleOut(1.02f)`，两页同时"呼吸"，看着飘。删掉。

## 1. 导航转场（`ui/CampusRunApp.kt`）

1. **每个目的地自绘不透明底**：在 `NavHost` 的每个 `composable {}` 里用
   `Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { … }` 包住页面
   （或等价地在页面根上 `.background(background)`；不要只在外层 Box 画一次——z 序上仍会透出上层页）。
   验收：转场中间帧里**只能看到一页的内容**，另一页已完全被遮住。
2. **push**：新页 `slideInHorizontally(initialOffsetX = { +it / 6 }) + fadeIn`；
   旧页 `slideOutHorizontally(targetOffsetX = { -it / 12 }) + fadeOut`。
3. **pop**：旧页 `slideOutHorizontally(targetOffsetX = { +it / 6 }) + fadeOut`；
   被返回页 `slideInHorizontally(initialOffsetX = { -it / 12 }) + fadeIn`。
4. **根 tab 切换**：进入 `fadeIn + scaleIn(0.94)`；退出**只** `fadeOut`（删 `scaleOut`）。
5. **一次点击一次导航**：在二级页点底部 tab 时只 `popBackStack(tab.route, inclusive = false)`，
   不要再 `navigate` 一次（现在会连排两个转场）。
6. **品牌顶栏不能一帧消失**：`Scaffold.topBar` 里 `if (showTopBar)` 改成
   `AnimatedVisibility(showTopBar, enter = expandVertically(pageEnterSpec()) + fadeIn(...), exit = shrinkVertically(pageExitSpec()) + fadeOut(...))`。
7. 转场期间 `innerPadding` 不得抖；`Box`/`NavHost` 用 `fillMaxSize` 承接。
8. 时长沿用 `MotionBudget`（进 300 / 出 210），曲线沿用 `EmphasizedDecelerate/Accelerate`。
   **不要**给整页位移用有阻尼回弹的弹簧（`fastSpatial` 阻尼 0.6 会晃）；要换就换 `spring(stiffness = 380f, dampingRatio = 1f)`。

## 2. 长按结束 + 放弃位置（`ui/run/components/RunControls.kt`、`RunDialogs.kt`、`RunScreen.kt`）

产品负责人原话：「现在的结束运动和放弃都是小字，不方便点击，放弃运动放到不容易误触的位置，结束运动就是长按暂停」。

1. **删掉 PAUSED 次要行里的「结束」「放弃本次」两个 TextButton**（40dp 高、<48dp 命中、且相邻）。
2. **长按主按钮 = 结束本次**，RUNNING（暂停）与 PAUSED（继续）都成立：
   - 阈值 `maxOf(LocalViewConfiguration.current.longPressTimeoutMillis, 450L)`（AOSP 400；与 TalkBack「双击并按住」一致）。
   - 用 `awaitEachGesture` 实现，**不用** `combinedClickable`（与 Button 自带 clickable 双触发）。
     结构：`awaitFirstDown` → `withTimeoutOrNull(threshold) { waitForUpOrCancellation() }`；
     超时未松手 → 已武装，再 `waitForUpOrCancellation()`，松手才提交；中途 cancel 或手指离开即取消。
   - 视觉：按住 **150ms 后**按钮内出现从左到右的进度扫光（`onPrimary.copy(alpha = 0.16f)`，占满高度，
     用 `graphicsLayer` 或 `drawWithContent`，不影响布局）；提前松手 150ms 收回，无触觉。
   - 到阈值：`HapticFeedbackType.LongPress` 一次；标签切成「松开结束」（**不要变红**，红大按钮诱发恐慌）。
   - 提交（松手）：起于 **RUNNING** → 先 `pauseRun()` 再弹 `FinishRunDialog`，**取消对话框后自动 `resumeRun()`**；
     起于 **PAUSED** → 弹框，取消后保持 PAUSED。
   - 单击语义不变（暂停/继续）。
3. **无障碍硬要求**：`awaitEachGesture` 没有长按语义。必须加
   `Modifier.semantics { onLongClick(label = "结束本次跑步") { … } }` 与
   `stateDescription = "暂停，按住可结束本次跑步"`（PAUSED：「继续，按住可结束本次跑步」）。
4. **可发现性**：RUNNING/PAUSED 次要行右侧放一行**不可点击**提示「长按结束」（labelSmall / onSurfaceVariant），
   不给 testTag、不加点击。
5. **放弃**只保留在 `FinishRunDialog` 的次要位置（`discard_from_finish`）；`AbandonRunDialog` 保留。
   主界面任何状态都不再出现放弃入口。

## 3. 设计审查项（6 条，按此实现）

1. **地图遮罩无效**：现在 `surface` 10%/14% 叠在浅色底图上只差 0.5–1 个 RGB。改 `onSurface`，
   PAUSED `0.05f`、FINISHED `0.06f`；若实拍仍看不出，**删掉遮罩**，改用「PAUSED 时四格数字降为 onSurfaceVariant」。
   二选一，不要两个都留。改 `MotionBudget` 常量。
2. **RUNNING/PAUSED 隐藏底部两栏导航**：`Scaffold.bottomBar` 用 `AnimatedVisibility`
   （`visible = status !in (RUNNING, PAUSED)`，进 `expandVertically + fadeIn`、出 `shrinkVertically + fadeOut`）。
   地图因此多出约 80dp。IDLE/FINISHED 保留底导。
3. **FINISHED 文案**：状态条只说 `本次已完成`（上传那句只留在按钮上方那一行）；主按钮 `完成` → `开始下一次`；
   FINISHED 时配速格标签 `配速` → `平均配速`。
4. 同步改 `RunScreenSourceTest` / `MainFlowTest` 里依赖这些文字的断言。

## 4. 测试与证据

1. `./gradlew :app:testDebugUnitTest --offline` 绿（报告数量，基线 495）。
2. `./gradlew :app:assembleDebug --offline`、`:app:lintDebug --offline` 不新增 warning。
3. `MainFlowTest`：跑步流程里 `run_finish` 已不存在，改为对 `run_pause` 执行
   `performTouchInput { longClick() }` → 等 `confirm_finish` → `performClick()`。
   新增：长按未满阈值不弹框（`down`/`up` 快速点击后 `confirm_finish` 不存在）；
   RUNNING/PAUSED 时 `tab_profile` 不存在、IDLE 时存在。
4. 截图（360×740，light + dark）：
   - 重拍 16–31；
   - `32-transition-tab.png`：tab 切换中间帧，**只能看到一页内容**；
   - `33-transition-forward.png`：进二级页中间帧，旧页向左退、新页从右进，**无两页互透**；
   - `34-run-start-mid.png`、`35-reduce-motion-run.png` 保留重拍；
   - `36-longpress-hold.png`：按住约 300ms 的一帧，能看到扫光与「松开结束」；
   - `37-run-running-nonav.png`：跑动中无底导、地图变高。
5. `docs/2026-10-31-motion.md` 更新：转场方向表、遮罩取值、长按参数表、底导隐藏规则。

## 5. 文件所有权

`ui/CampusRunApp.kt`、`ui/theme/Motion.kt`、`ui/run/**`、`ui/map/RunMapView.kt`（仅相机）、
`ui/profile/HistoryScreen.kt`、`ui/profile/ProfileScreen.kt`（仅加不透明底）、`ui/teacher/TeacherScreen.kt`（仅加不透明底）、
`app/src/test/**`、`app/src/androidTest/**`、`client/docs/2026-10-31-motion.md`、`client/screenshots/**`。
**不要动**：`data/**`、`build.gradle.kts`、`AndroidManifest.xml`、`ui/map/OfflineMapStyle.kt`、`.design/**`。

## 6. 约束

- 零滚动红线不变（`ui/run/**` 不得出现 `LazyColumn/LazyRow/verticalScroll/rememberScrollState`）。
- 不改配色、不改固定高度预算（除底导隐藏带来的地图弹性增长）。
- 不运行 `git commit` / `git push`。
