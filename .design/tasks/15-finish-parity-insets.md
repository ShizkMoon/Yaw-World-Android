# Task 15 — 结束路径一致 + 底部安全区 + 序号居中断言

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
先读：`ui/CampusRunApp.kt`（`Scaffold` 的 `topBar` / `bottomBar`）、
`ui/run/RunScreen.kt`、`ui/run/components/RunControls.kt`（`HoldToFinishButton`）、
`ui/run/components/RunDialogs.kt`（`FinishRunDialog`）、
`data/run/session/RunNotification.kt`、`data/run/session/RunSessionService.kt`、
`data/run/session/RunSessionCommands.kt`、`MainActivity.kt`、
`.design/tasks/13-transition-physics-longpress.md` §2。

## 现场证据（本轮实测）

1. **模拟器 720×1480 / 320dpi，手势条 inset = 48px = 16dp。**
   `RunSessionService` 运行中，`CampusRunApp` 把 `NavigationBar` 整条 `AnimatedVisibility` 收掉；
   `NavigationBar` 默认自己吃 `navigationBars` inset，它一消失，`Scaffold` 的 `innerPadding.bottom`
   就变成 0 —— 于是主按钮下的「长按结束」只剩 8dp，底下直接压着系统手势条。
   截图 37 / 本轮 `screencap` 均能看到按钮底边到系统条只有一条细缝。
2. **结束路径不一致**：应用内是「长按 → FinishRunDialog → 结束并保存」两步；
   通知栏的「结束」`RunNotification` 直接发 `ACTION_FINISH`，`RunSessionService` 收下就结束，
   **没有确认、没有对话框**。锁屏上误触一次，本次记录就落地（甚至可能什么都没记录）。
   用户在任务 13 里明确要求「结束运动就是长按暂停」——通知栏绕过了这条规则。

## A. 底部安全区（必修）

`CampusRunApp` 的 `bottomBar` 改成 `Column`：`NavigationBar` 按原样 `AnimatedVisibility`，
另加一个只在「底导隐藏」时出现的 `Spacer`，高度取 `WindowInsets.navigationBars`
（`Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)`，进/出用同一组
`pageEnterSpec/pageExitSpec`）。要求：

- 底导可见时**不允许**叠加两份 inset（视觉上不能多出一条 16dp 空白）；
- 底导隐藏（RUNNING / PAUSED）时，`Scaffold` 的 `innerPadding.bottom` 仍 ≥ 系统手势条高度，
  主按钮下方「长按结束」与系统条之间 ≥ 12dp；
- 用模拟器实测证明：`adb shell dumpsys window` 取 `navigationBars` inset，
  `uiautomator dump` 或截图量主按钮底边到系统条的像素距离，两种状态各给一张截图。

## B. 通知栏「结束」必须走同一个确认（必修）

1. `RunNotification` 的第二个 action 不再直接 `ACTION_FINISH`，改成
   `RunSessionCommands.ACTION_REQUEST_FINISH`（新增）：`PendingIntent` 打开 `MainActivity`，
   `Intent` 带 `EXTRA_REQUEST_FINISH = true`（同时 `FLAG_ACTIVITY_SINGLE_TOP | CLEAR_TOP`）。
2. `MainActivity` 在 `onCreate` / `onNewIntent` 里把这个 extra 交给跑页：
   跑页收到后**与长按完全等价**——先 `pauseRun()`（若 RUNNING），再弹 `FinishRunDialog`；
   用户选「继续跑」就 `resumeRun()` 恢复计时。会话不 live 时忽略这个 extra。
3. 实现上不许让 `MainActivity` 直接持有 `RunViewModel`：沿用现有依赖注入方式
   （`AppContainer` / `CampusRunApp` 里已有的 `runViewModel`），用
   `MutableStateFlow<Boolean>` / `Channel` 这类一次性事件，消费后清空，
   避免 `configChanges` 重放导致对话框反复弹。
4. 通知栏 action 文案改为「结束…」（带省略号，表示还有一步确认）；
   点通知本体仍然只是打开应用。
5. 新增 JVM 测试：`ACTION_REQUEST_FINISH` 不被 `RunSessionService` 当作结束处理；
   一次性事件消费两次只弹一次；非 live 会话收到 extra 不弹。

## C. 序号居中断言（给 task 14 收尾用，若 task 14 已合入则改为校验）

`ui/map/RunMapView.kt` 的 Compose `Canvas` 画序号时，**圆心必须与该 checkpoint 的
屏幕坐标严格重合**（同一 `projection.toScreenLocation` 结果，`drawText` 用
`TextMeasurer` 的居中度量，不许再出现「2 号数字掉在圆点下方 56px」这种偏移）。
本轮 `screencap` 里 1 号居中、2 号明显掉在圆点下方——若 task 14 未覆盖，
在这里补一个纯函数 `labelTopLeft(center, textSize)` + JVM 测试断言偏移为 0（±0.5px）。
若 task 14 已经换成 TextureView 贴图/`text-field` 图层，则只补测试，不改实现。

## D. 验收

1. `./gradlew :app:testDebugUnitTest --offline` 绿（基线 520/0，只许增不许减）。
2. `./gradlew :app:assembleDebug --offline`、`:app:lintDebug --offline` 不新增 error。
3. `ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.campusrun.client.MainFlowTest`
   6/6（若新增用例则更多）。
4. 截图（360×740）：`41-run-running-inset.png`（无底导，主按钮离系统条 ≥12dp）、
   `42-run-idle-inset.png`（有底导，无多余空白）、`43-finish-from-notification.png`
   （从通知进来弹的是 FinishRunDialog，不是直接结束）。

## E. 文件所有权

`ui/CampusRunApp.kt`、`ui/run/RunScreen.kt`、`ui/run/RunViewModel.kt`（仅新增一次性事件）、
`MainActivity.kt`、`data/run/session/RunNotification.kt`、`data/run/session/RunSessionService.kt`、
`data/run/session/RunSessionCommands.kt`、`app/src/test/**`、`client/screenshots/**`、`client/docs/**`。
**不要动**：`data/location/**`、`data/map/**`、`ui/map/**`、`ui/run/components/RunControls.kt`、
`ui/run/components/RunDialogs.kt`、`build.gradle.kts`、manifest。

## F. 约束

- 不改配色、不改零滚动、不改长按阈值与扫光参数。
- 不运行 `git commit` / `git push`。
