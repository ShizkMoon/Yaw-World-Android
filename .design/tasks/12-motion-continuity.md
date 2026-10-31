# Task 12 — 动效与连贯度：跑步页 + 两栏外壳

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`（Android，Kotlin + Compose + MD3 1.4.0 Expressive）。
先读：`.design/run-shell-spec.md`、`ui/theme/Motion.kt`、`ui/CampusRunApp.kt`、`ui/run/RunScreen.kt`、
`ui/run/components/{RunHeader,RunControls,RunMetrics,RunStatus,RunFormat}.kt`、`ui/map/RunMapView.kt`、
`app/src/test/java/com/campusrun/client/ui/run/RunScreenSourceTest.kt`、`screenshots/16..31`。

用户诉求原话：「优化下动画和UI的连贯度，以及去学习这类运动类型的应用是如何设计前端的，去模仿学习（特别是MD3/3e）」。
本任务不是重做视觉世界（现有配色/布局/文案是设计权威，保留），而是**把已有的动效补成一套连贯的、有节制的运动系统**，并修掉跨屏的接缝。

## 0. 动效论点（实现前先认下这份契约，所有决定以此为准）

**唯一被编排的时刻**：`开始跑步` → 计时从 00:00 起步、地图第一次锁到人、指标从「—」变成数字。
这一下要慢（≤450ms 的合奏），其余一切都是**反馈**，要快（≤250ms）且安静。

四条原则：

1. **连续性 > 炫技。** 跨屏要能认出「同一个东西」：底部指示器、返回箭头、地图卡片、四格指标、状态胶囊。
   转场只表达层级关系，不做共享元素变形（两个根页结构不同，变形会读成魔法）。
2. **反馈分级。**
   - 状态回响（主按钮文字/图标、状态胶囊颜色）：150–250ms，只淡入淡出，不位移布局。
   - 数据刷新（时长/距离）：**不做动画**，tabular figures 直接换数——每秒跑一次动画是噪声。
   - 首次成值（配速 `—`→`5'12"`、点位 `0/3`→`1/3`）：200ms 淡入 + 1.0→0.97→1.0 的极轻缩放。
   - 触觉：主操作（开始/继续/暂停/完成）一次 `HapticFeedbackType.Confirm`，别的地方不加。
3. **预算。** 常规 ≤250ms；页面转场 300ms 进 / 210ms 出；**退出永远快于进入**；不出现回弹/过冲。
4. **Reduce motion 必须真的生效。** 系统「移除动画」（`animator_duration_scale == 0`）时：
   Compose 动画会被系统自动压成 0（已核实：Compose UI 在 `WindowRecomposer` 里把
   `Settings.Global.ANIMATOR_DURATION_SCALE` 绑到 `MotionDurationScaleImpl.setScaleFactor`），
   但 **MapLibre 的 `easeCamera` 不会**——它必须自己读开关并改成瞬时跳转。

### 0.1 MotionScheme 是弹簧，不是 duration（研究结论，按此实现）

| spec | expressive |
| --- | --- |
| `defaultSpatialSpec` | stiffness 380 / damping 0.8 |
| `fastSpatialSpec` | stiffness 800 / damping 0.6（有回弹） |
| `slowSpatialSpec` | stiffness 200 / damping 0.8 |
| `defaultEffectsSpec` | stiffness 1600 / damping 1.0 |
| `fastEffectsSpec` | stiffness 3800 / damping 1.0 |

来源：AndroidX `ExpressiveMotionTokens.kt`。规则：**颜色/透明度只用 effects（damping 1.0，永不过冲）；
位移/缩放只用 spatial。** 状态回响直接用 `CampusMotion.effects()/fastSpatial()/spatial()`，
不要混自定义曲线；只有导航转场用下面 §1 里手写的 `tween`。

## 1. 导航外壳（`ui/CampusRunApp.kt`）

现状：`NavHost` 四个目的地零转场，切 tab 和进二级页都是硬切；根页顶栏在二级页上仍然存在，形成
「品牌顶栏 + 页面顶栏」两条 bar 叠着，且二级页 `TopAppBar` 默认 `surface` 容器色，与根页 `background` 有色差。
这是当前最明显的「不连贯」。

1. **根页 tab 切换 → fade-through**（MD3 顶层导航语义）：
   `fadeIn(tween(300, easing = EmphasizedDecelerate)) + scaleIn(0.94f)`，
   退出 `fadeOut(tween(210, easing = EmphasizedAccelerate)) + scaleOut(1.02f)`。背景不缩放（M3 不缩放背景）。
2. **进/出二级页 → shared-axis X**（MD3 前进/后退语义）：
   进：`slideInHorizontally(initialOffsetX = { it / 6 }) + fadeIn(300ms)`；
   出：`fadeOut(210ms) + slideOutHorizontally(targetOffsetX = { it / 12 })`；
   pop 时完全反向（`popEnterTransition` / `popExitTransition`）。位移只用 1/6 屏，别做整屏推。
3. **二级页不再叠根顶栏**：`showTopBar` 只在 `run` / `profile` 为真。二级页只留自己的 `TopAppBar`。
4. **顶栏色统一**：`HistoryScreen` / `TeacherScreen` 的 `TopAppBar` 显式 `containerColor = MaterialTheme.colorScheme.background`，
   与根页同底；返回图标与标题的间距/高度与根页品牌行对齐（64dp 高、20dp 左右内边距），让「返回」出现在用户预期位置。
5. **底部栏不动**：`Scaffold` 在 `NavHost` 外（已满足），切页时导航栏不得参与转场；检查 `innerPadding` 在转场期间不抖。
6. **tab 点击触觉**：`HapticFeedbackType.TextHandleMove`（轻），只在**选中态真的变化**时触发，重复点同一 tab 不加。

## 2. 跑步页（`ui/run/**`，零滚动红线不变）

### 2.1 底部 40dp 状态区：消掉「展开/塌陷两个动画打架」

现状 `RunControls`：FINISHED 时上传行 `expandVertically` 在按钮**上方**出现，同时下方 `结束/放弃` 那一行塌陷——
两个高度动画同时跑，按钮会被推一下。改成**一个固定 40dp 高的 `AnimatedContent`**（`targetState = status`），
里面放各状态的次要内容：

- IDLE：`原因 / 老师提示` + `去绑定`
- RUNNING：右对齐 `结束`
- PAUSED：右对齐 `结束 · 放弃本次`
- FINISHED：上传状态行（24dp，垂直居中）

容器高度恒定 40dp，按钮上下永不位移；内容用 `fadeIn(150) togetherWith fadeOut(120)`（不需要方向感）。
`upload_status` / `run_finish` / `run_abandon` / `bind_teacher_cta` / `no_location_hint` / `teacher_note`
这些 testTag 必须继续存在且可达（`MainFlowTest` 依赖）。FINISHED 时额外保留 14dp 与导航栏的间距（现在已有，别丢）。

### 2.2 主按钮

- 保持「同一个 56dp 按钮在变」的现有结构（`AnimatedContent` + 固定高 Box），**不要**改成滑入/尺寸变形。
- 进：`fadeIn(CampusMotion.effects()) + scaleIn(0.96f, CampusMotion.fastSpatial())`；
  出：`fadeOut(tween(120))`。缩放用 `graphicsLayer` 语义（不影响布局）。
  fastSpatial 阻尼 0.6 会回弹——小元件允许，但**回弹幅度 ≤4%**；截图里看着过头就退回 effects-only 交叉淡入并说明。
- 主操作触发 `HapticFeedbackType.Confirm`：开始 / 暂停 / 继续 / 完成。

### 2.3 状态胶囊

- 保留 `animateColorAsState`。
- 状态**变化**时（不是每秒）做一次 1.0→1.045→1.0 的脉冲，`fastSpatial`（阻尼 0.6，峰值 ≤1.045），
  `graphicsLayer` 实现（不能改宽度、不能让 header 行重排），收尾必须精确回 1.0。首次组合不脉冲。
- 标签切换保留现有 1.0→0.94 挤压，时长对齐到 180/120。

### 2.4 四格指标（`RunMetrics.kt`）

- 时长 / 距离：直接 `Text`，**不包** `AnimatedContent`（每秒一帧动画 = 抖动）。
- 配速 / 点位：`AnimatedContent`，只在**值真的变了**时跑 200ms 淡入 + 0.97 缩放；`0/3`→`1/3` 属于
  「过点」反馈，可以做同样的轻脉冲（一次，200ms）。
- 数字全部保持 `fontFeatureSettings = "tnum"`，`maxLines=1`，宽度不跳（现布局已等分，别引入 `animateContentSize`）。

### 2.5 地图（`ui/map/RunMapView.kt` + `RunScreen.kt` 的容器）

1. **Reduce motion**：新增纯函数（放 `ui/theme/Motion.kt` 或 `ui/map/`，可 JVM 单测）：
   `fun cameraDurationMs(animatorScale: Float, requestedMs: Int): Int = if (animatorScale == 0f) 0 else requestedMs`。
   在 `RunMapView` 里读 `Settings.Global.ANIMATOR_DURATION_SCALE`（默认 1f），`easeCamera(..., cameraDurationMs(...))`。
2. **首次跟人**：冷启动/开始跑步后的第一次相机跟随用 900ms（属于 §0 那个唯一时刻），后续 600ms 不变。
   用 `remember` 记住是否已跟随过一次。
3. **暂停可一眼看出**：PAUSED 时在地图容器上叠一层 `surface` 色 10% alpha（`animateFloatAsState` 200ms），
   FINISHED 时 14%——这是状态反馈，不是装饰；不得给地图加边框/阴影/渐变。
4. 地图卡片圆角/裁剪不变（16dp）。

### 2.6 状态条（`RunStatus.kt`）

- 出问题时容器色 150ms 淡入即可（`animateColorAsState`，`CampusMotion.effects()`），健康态保持透明；
  不要给整条做高度/位移动画。
- `loading` 的 spinner 与图标互换时用 150ms 交叉淡入，避免图标闪跳。

## 3. 二级页

- `HistoryScreen`：列表项进入不需要 stagger（列表短、可能为空）；清空确认对话框用 MD3 默认。
- `TeacherScreen`：搜索/绑定结果的插入用 `animateItem()`（LazyColumn item 动画，Compose 1.8 已支持）——只在
  已有列表项位置变化时生效，空→有不做整屏动画。
- 两个页面的返回必须与系统返回/手势返回表现一致（都用 `popBackStack`，转场走 pop 反向）。

## 4. Reduce motion 与可访问性

- 所有 Compose 动画自动跟随系统时长缩放（不要手动绕开 `LocalMotionDurationScale`）。
- 地图相机（§2.5.1）是唯一需要手动处理的非 Compose 动画。
- 动效不得承载**唯一**的信息：状态胶囊/按钮文字/状态条在静止帧里也必须完整可读（截图验证）。

## 5. 文件所有权（只改这些）

- `app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt`
- `app/src/main/java/com/campusrun/client/ui/theme/Motion.kt`
- `app/src/main/java/com/campusrun/client/ui/run/**`
- `app/src/main/java/com/campusrun/client/ui/map/RunMapView.kt`（仅相机时长 + reduce motion）
- `app/src/main/java/com/campusrun/client/ui/profile/HistoryScreen.kt`（仅 TopAppBar 容器色/高度对齐）
- `app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt`（仅 TopAppBar 容器色/高度对齐 + `animateItem`）
- `app/src/test/java/com/campusrun/client/ui/**`、`app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt`
- `client/docs/2026-10-31-motion.md`（新）、`client/screenshots/**`（重拍 16–31，新增转场帧）

**不要动**：`data/**`、`build.gradle.kts`、`AndroidManifest.xml`、`ui/map/OfflineMapStyle.kt`、文案常量
（`UploadCopy`、`RunFormat` 的字符串）、`.design/run-shell-spec.md`。

## 6. 验收（必须逐条给出证据）

1. `./gradlew :app:testDebugUnitTest --offline` 绿（报告数量），`./gradlew :app:assembleDebug --offline` 绿，
   `./gradlew :app:lintDebug --offline` 不新增 warning。
2. `RunScreenSourceTest` 全绿——零滚动红线：`ui/run/**` 里不得出现 `LazyColumn/LazyRow/verticalScroll/rememberScrollState`。
3. 新增 JVM 测试：
   - `cameraDurationMs(0f, 600) == 0`、`cameraDurationMs(1f, 600) == 600`、`cameraDurationMs(0.5f, 600) == 600`（只认 0）；
   - 动效预算常量：常规 ≤250、转场进 300、转场出 ≤ 进入（把常量抽成可测的 `internal object MotionBudget`）。
4. 仪器测试：`ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.campusrun.client.MainFlowTest`
   5/5 通过（手机 `25032RP42C` 会因 MIUI 安装确认失败，不要用它）。
5. 截图（360×740，light + dark）：重拍 `16`–`31` 全部；新增：
   - `32-transition-tab.png`（tab 切换中途一帧）
   - `33-transition-forward.png`（进「跑步记录」中途一帧）
   - `34-run-start-mid.png`（开始跑步后 ~250ms 的一帧）
   - `35-reduce-motion-run.png`（`adb shell settings put global animator_duration_scale 0` 后跑起来的截图，证明地图不缓动也不崩）
   用 `adb exec-out screencap -p` 或 `screenrecord` + `ffmpeg -vf fps=8` 抽帧，不要用示意图。
6. `client/docs/2026-10-31-motion.md`：一张表列出「元素 / 触发 / 时长 / 曲线 / 是否影响布局」，以及 reduce-motion 行为。
7. 报告里明确：动效期间有没有掉帧证据（`adb shell dumpsys gfxinfo com.campusrun.client` 的 janky frames 或 `SurfaceFlinger` 数据），
   没有就说没有，不要编。

## 6b. 追加需求（产品负责人原话）

> 「现在的结束运动和放弃都是小字，不方便点击，放弃运动放到不容易误触的位置，结束运动就是长按暂停」
> 「界面切换过程中不够顺畅，不能够顺利地切，也没有符合真实的物理与前后关系」

### A. 结束 / 放弃

- PAUSED 次要行的「结束」「放弃本次」两个 TextButton **删除**（跑动中命中率低、相邻易误触）。
- **长按主按钮 = 结束本次**，RUNNING 与 PAUSED 都成立：按住 600ms 触发；按住期间按钮内部从左到右扫光
  `onPrimary.copy(alpha = 0.16f)`，提前松手 120ms 收回；触发时 `HapticFeedbackType.LongPress`；
  触发后**先暂停再弹 `FinishRunDialog`**（取消则停在 PAUSED，不自动恢复计时）。
- 单击语义不变（暂停/继续）。实现用 `awaitEachGesture` + `withTimeoutOrNull(600) { waitForUpOrCancellation() }`，
  不用 `combinedClickable`；长按触发后等手指抬起再消费，避免再触发一次 click。
- **放弃**只保留在 `FinishRunDialog` 的次要位置（`discard_from_finish`）；`AbandonRunDialog` 保留。
- 可发现性：RUNNING/PAUSED 的次要行右侧放不可点击的提示「长按结束」（labelSmall / onSurfaceVariant），不给 testTag。
- `MainFlowTest` 的 `run_finish` 路径改为对 `run_pause` 做 `performTouchInput { longClick() }` → 等 `confirm_finish`。

### B. 导航的物理与前后关系

- push：新页从右侧 1/6 屏进入 + 淡入；**旧页向左退 1/12 屏**（负偏移）后淡出——不是往右跑。
  pop 完全镜像（旧页向右出 1/6，被返回的页从左侧 1/12 回来）。
- tab 切换：进入页 0.94→1 放大 + 淡入，**退出页只淡出**（删掉 `scaleOut(1.02f)`）。
- 一次点击只允许一次导航：在二级页点 tab 时只 `popBackStack(tab.route, false)`，不再 navigate 一次。
- 品牌顶栏用 `AnimatedVisibility`（`expandVertically(pageEnterSpec()) + fadeIn` / `shrinkVertically(pageExitSpec()) + fadeOut`），
  不能一帧消失导致内容上跳。
- 截图追加 `36-longpress-hold.png`（按住 300ms 中途一帧，能看到扫光）。

## 7. 约束

- 不改配色、不改布局预算（360×740 零滚动仍是硬约束）、不改任何用户可见文案。
- 不引入新依赖；不加 `Modifier.animateContentSize` 到会推动布局的容器上。
- 不做回弹/弹性过冲；不使用 `spring` 的无阻尼参数。
- 不运行 `git commit` / `git push`，改动留在 worktree。
