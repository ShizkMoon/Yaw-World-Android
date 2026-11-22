# 32 UI 审计（client/ 客户端）

结论：主框架、跑中控制台、绑定条这三块已经成型，剩下的缺陷有共同形状，同一个概念存在多个实现：卡片与浮层用了 6 种容器色，主按钮有 4 种高度，输入框有 2 种圆角，空态/错误态有 3 套写法。P0 共 4 项，其中 3 项是硬门槛（触摸 48 dp、暗色对比 4.5:1、inset 只消费一次），第 4 项是胶囊导航没有真正浮起来。最差的三屏是 RunStatus/RunPill（15/30）、TeacherScreen（16/30）、GeeTestActivity（16/30）。

## 0 范围、方法与前提修正

审计对象为 `client/app/src/main/java/com/campusrun/client/ui/` 下 26 个文件，8422 行，逐文件通读源码，未编译、未跑 App、未截图。`data/` 层、`RunViewModel`（1264 行）与 `GeeTestTouchInjector` 的业务逻辑不在范围内，只在 UI 读取它们的值时引用。

任务描述里的三处前提与代码不符，先记下来，避免下一轮按错的路子找文件：

| 任务描述 | 实际 |
| --- | --- |
| 有 `ui/navigation/`（FloatingNavBar, NavigationMaterial, NavigationStyle） | 没有 `navigation/` 包；`FloatingNavBar` 与 `FloatingNavItem` 是 `CampusRunApp.kt:437-565` 的私有 composable，没有 NavigationStyle 文件 |
| `run/` 下有 `HoldToFinishButton.kt` | 没有该文件；`HoldToFinishButton` 是 `RunControls.kt:434-585` 的私有 composable |
| `run/` 下有 `RunStatus.kt` 与 `RunPill.kt` 分列 | 两者都在 `run/components/`，且 `run/` 下还有 `RunTopBar.kt`、`RunMetrics.kt`、`RunFormat.kt` 三个任务未列的文件 |

另外 `CampusRunApp.kt` 里的 `displayName` 参数在 `RunScreen` 上已经无人使用（`RunScreen.kt:81-87` 有 `@Suppress("UNUSED_PARAMETER")`），保留是为了不动调用点，属已知的技术债，不计入本次问题数。

## 1 分级口径

P0 必须改，满足任一条：

- 违反硬门槛：触摸目标小于 48 dp、正文对比度低于 4.5:1、WindowInsets 被消费两次造成可见错位。
- 与 `docs/archive/31-oem-adaptive-design.md` 明文规则冲突，且冲突在屏幕上看得见。
- 任务的核心设计目标（悬浮胶囊、卡片浮起）在当前实现下不成立。

P1 建议改：同一概念多个实现、圆角/间距/颜色体系漂移、reviewer 提过仍未修的死分支、模态面不一致。改动需要审美判断或跨文件，但不改变交互。

P2 可选：死代码、注释与代码漂移、硬编码常量、可读性。

打分 1 到 5，5 最好：

| 分 | 含义 |
| --- | --- |
| 5 | 该维度无需改动 |
| 4 | 1 到 2 处 P2 |
| 3 | 存在 P1 |
| 2 | 多处 P1，或 1 处 P0 |
| 1 | 多处 P0 |

## 2 汇总：按屏 × 维度

| 屏 | 一致性 | 语言纯度 | slop 清理 | 交互/三态 | 无障碍 | 遗留项 | 合计 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| RunStatus + RunPill | 2 | 3 | 2 | 4 | 2 | 2 | 15 |
| TeacherScreen | 2 | 3 | 2 | 4 | 3 | 2 | 16 |
| GeeTestActivity | 2 | 2 | 4 | 3 | 3 | 2 | 16 |
| ProfileScreen | 3 | 4 | 3 | 3 | 2 | 3 | 18 |
| LoginScreen | 3 | 4 | 3 | 4 | 4 | 3 | 21 |
| Theme + components | 3 | 4 | 3 | 3 | 4 | 4 | 21 |
| RunMapView | 3 | 4 | 4 | 4 | 3 | 4 | 22 |
| RunControls + RunDialogs | 3 | 4 | 4 | 5 | 3 | 4 | 23 |
| 壳与导航（CampusRunApp） | 4 | 3 | 4 | 5 | 4 | 3 | 23 |
| RunScreen（控制台框架） | 4 | 5 | 3 | 5 | 4 | 4 | 25 |

最差的三处：RunStatus/RunPill（44 dp 触摸、死分支、三种容器色同屏）、TeacherScreen（双重 inset、18 dp 装订线、三档容器色）、GeeTestActivity（两个等权主按钮、无可见关闭入口）。

最好的：RunScreen 的框架本身，圆角、阴影、间距全部走 token，没有任何硬编码的 shape 或 elevation，可以作为其它屏的模板。

## 3 P0：必须改

### P0-01 TeacherScreen 把手势条 inset 算了两遍

位置：

- `client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt:131` 读取 `WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()`
- `client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt:140` 把它加到 `contentPadding.bottom`
- `client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt:513` 绑定条自己的 `.navigationBarsPadding()`

现象：绑定条与列表末项都比设计位置高出一条手势条，手势导航设备约 24 dp，三键导航约 48 dp。绑定条与系统胶囊之间留出空白，页面底部因此空一段。

机制：`CampusRunApp.kt:165` 的 `bottomBar` 槽里放的是 `FloatingNavBar`，它在 `CampusRunApp.kt:466` 已经 `.navigationBarsPadding()`。`Scaffold` 把 bottomBar 的实测高度计入 `innerPadding`，`NavHost` 外层在 `CampusRunApp.kt:206-210` 已经 `.padding(innerPadding)`。TeacherScreen 作为 `Routes.TEACHER` 的目的地组合在这层 padding 之内，所以它读到的导航栏 inset 是已经被消费过的第二份。代码注释（`TeacherScreen.kt:129-130`）说的「Scaffold zeroes its content insets」只对 `contentWindowInsets` 成立，`bottomBar` 占位不受影响。

违反：Material 3 的 inset 消费规则（同一 inset 只能被一个子层级消费）；`docs/archive/31-oem-adaptive-design.md:72-75` 的悬浮规则（底部间距是 `PANEL_FLOAT_GAP` 加手势条占位，各算一次）。

改法：删掉 `TeacherScreen.kt:131` 与 `:140` 里的 `navigationBarInset +`，删掉 `:513` 的 `.navigationBarsPadding()`，`BindBar` 改为 `.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)`，16 dp 与 `RunScreen.PANEL_FLOAT_GAP` 同值。列表 `contentPadding.bottom` 保留三档（118/158/28），这三档本就该等于绑定条高度加 12 dp，去掉 inset 后重新核对一次实测高度。

验收：

- 手势导航与三键导航各一台设备：`teacher_screen` 最后一张卡底边到绑定条顶边 12 dp，绑定条底边到屏幕底 16 dp 加手势条。
- `MainFlowTest.teacherCanBeSearchedSelectedBoundAndUnbound`（`client/app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt:150`）仍然可以 `performScrollTo()` 到 `teacher_item_t-lin-zhixia`。
- 源码级：`TeacherScreen.kt` 不再包含 `navigationBarsPadding` 与 `WindowInsets.navigationBars`，可加一条断言进 `RunScreenSourceTest`。

### P0-02 状态条的重试按钮 44 dp

位置：`client/app/src/main/java/com/campusrun/client/ui/run/components/RunStatus.kt:172-178`，`IconButton(... modifier = Modifier.size(44.dp))`。

现象：`run_status_retry` 的可点区域 44×44 dp。外层 `Surface` 只有 48 dp 高（`RunStatus.kt:120`），44 已经顶到上下边框，视觉上像被裁过。

违反：M3 最小交互尺寸 48 dp；One UI 8.5 与 HyperOS 2 的图标按钮都是 48 dp；本任务的无障碍准入线「触摸目标 ≥48 dp」。

改法：`Modifier.size(48.dp)`，图标 `19.dp` 不变。若嫌按钮贴满 48 dp 高的条，把 `RunStatus.kt:120` 的 `.height(48.dp)` 改成 `.height(52.dp)`，让 48 dp 按钮上下各余 2 dp。

验收：`Modifier.size(44.dp)` 在 `ui/` 下无匹配；instrumented 断言 `onNodeWithTag("run_status_retry").assertHeightIsAtLeast(48.dp)`。

### P0-03 Profile 身份卡的次要文字在暗色下 3.8:1

位置：

- `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt:249`（院系、年级，`labelMedium` 12 sp，alpha 0.7）
- `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt:340`（明细行标签，`labelMedium` 12 sp，alpha 0.62）

计算：暗色下 `onPrimaryContainer` 为 `#A0F3D3`，`primaryContainer` 为 `#00513F`（`client/app/src/main/java/com/campusrun/client/ui/theme/Theme.kt:68-69`）。

- alpha 0.62 的合成色为 `#63B59B`，对 `#00513F` 的对比度 3.83:1。
- alpha 0.70 的合成色为 `#70C2A7`，对比度 4.43:1。

两处都低于 4.5:1，且都是 12 sp 小字。同屏 `:273`、`:328`、`:360` 用的 0.72 是 4.57:1，刚好过线。

违反：WCAG 2.1 AA 正文 4.5:1；本任务的无障碍准入线。

改法：这一屏所有 `onPrimaryContainer` 次要文字统一到 0.78（暗色 5.10:1，亮色 6.3:1），与 `:233` 的身份行同档。四个 alpha（0.78/0.7/0.72/0.62）收成一个常量，例如 `ProfileScreen.kt` 私有 `private const val INK_SOFT = 0.78f`。

验收：脚本按 `Theme.kt` 的色值对 0.62/0.70/0.72/0.78 四档各算一次，暗色与亮色都 ≥4.5；`ProfileScreen.kt` 里 `copy(alpha = 0.7f)` 与 `copy(alpha = 0.62f)` 无匹配。

### P0-04 胶囊导航没有内容从下面经过，所以它不悬浮

位置：

- `client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:165-204`（`bottomBar` 槽）
- `client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:466-476`（`navigationBarsPadding`、24/12 padding、`floatingSurface`、`panelElevation`）

现象：底部是一条两侧留 24 dp、下方留 12 dp 的圆角胶囊，读起来是「带圆角的贴边底栏」，不是压住页面的一层。阴影落在页面底色上，与底色同色，HyperOS 皮肤 1 dp 阴影等于看不见。

机制：`Scaffold` 为 `bottomBar` 预留实测高度，`NavHost` 内容在 `CampusRunApp.kt:210` 被 `padding(innerPadding)` 整体抬到胶囊之上。胶囊下方那 12 dp 是「页面空白」，不是「页面内容从胶囊下穿过」。悬浮的判据是遮挡关系，胶囊从未遮挡任何内容。

违反：任务目标「悬浮胶囊导航、下方有内容穿透」；`docs/archive/31-oem-adaptive-design.md:194` 说底部导航五包共享（现在是按皮肤取 `panelElevation`，1/4/2/2/8 dp，反而随皮肤变）。

改法（两条路，选一条并在文档里固定）：

A. 真悬浮，推荐。删掉 `bottomBar`，把 `FloatingNavBar` 移到 `CampusRunApp.kt:207` 那个 `Box` 内，`Modifier.align(Alignment.BottomCenter)`。各页底部为胶囊让位：`RunScreen` 的面板在 `PANEL_FLOAT_GAP` 之上再加 73 dp（胶囊 61 dp 加 12 dp 底距）；`ProfileScreen.kt:90-95` 的 `contentPadding.bottom` 从 30 dp 改为 103 dp；`TeacherScreen` 同理。`shadowElevation` 换成 `floatingPanelElevation`，与面板同一个 token。

B. 保留 `bottomBar`，只把 `shadowElevation` 换成 `floatingPanelElevation`，并在 `docs/31` 里写明「胶囊不遮挡内容，靠留白与投影表达层级」。省一次重构，但「悬浮」只是视觉近似。

改法 A 的连带改动：`SnackbarInsetTest`（`client/app/src/test/java/com/campusrun/client/ui/SnackbarInsetTest.kt`）钉住 96 dp；`RunScreenSourceTest.theBottomPanelFloatsAsACardAndDoesNotClaimTheGestureInsetTwice`（同目录 `run/RunScreenSourceTest.kt:146`）要求 `CampusRunApp.kt` 仍包含 `windowInsetsBottomHeight(WindowInsets.navigationBars)`，跑中隐藏底栏时那段 `Spacer` 必须保留。

验收：`profile_screen` 滚到底时最后一张卡从胶囊下缘穿过并至少被遮 8 dp；HyperOS 皮肤上胶囊下缘有可见投影；`MainFlowTest` 的四个 `tab_*` 点击与 `teacher_screen` 断言全绿。

## 4 P1：建议改

### 4.1 主题与 token 的规则冲突

P1-01 `client/app/src/main/java/com/campusrun/client/ui/theme/CampusStyle.kt:56` 的 `cardOutlineWidth` 在 `borderWidth = 0.dp` 时返回 1 dp。因此 HYPER、ORIGIN、COLOR、MATERIAL 四个皮肤的三张描边卡（`ProfileScreen.kt:380`、`:504`，`TeacherScreen.kt:427`）都画 1 dp 细线。`docs/archive/31-oem-adaptive-design.md:79` 对 HYPER 的定性是「无描边」，`:90` 的 `borderWidth` 也是 0。代码与文档对「0 表示什么」的读法相反，屏幕上看到的是 HyperOS 卡片带一条线。改法：`borderWidth = 0.dp` 表示不描边，卡内分隔线另立 `hairlineWidth = 1.dp`；`cardOutlineWidth` 直接返回 `borderWidth`。注意 `CampusStyleTest.kt:134` 明写 `assertEquals("$style adds no stroke of its own", 1.dp, ...)`，改动要同步更新这条断言，不能顺手删测试。

P1-02 `client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:475` 胶囊用 `panelElevation`，而控制台面板（`RunScreen.kt:300`）与绑定条（`TeacherScreen.kt:518`）用 `floatingPanelElevation`（= 1.5 倍）。三个都是浮在页面上的面板，同一类元素两个阴影档。改法与 P0-04 合并执行。

P1-03 `client/app/src/main/java/com/campusrun/client/ui/theme/Theme.kt:91` 定义 `large = 16.dp`，`CampusStyle.kt:156` 又手写 `RoundedCornerShape(16.dp)` 作为 MATERIAL 的 `buttonShape`。两处必须同步，但没有机制保证。改法：`MaterialTokens.buttonShape` 改成读一个共享常量 `MaterialButtonRadius = 16.dp`，或干脆让 `CampusPrimaryButton` 在 MATERIAL 下读 `MaterialTheme.shapes.large`。

### 4.2 TeacherScreen

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-04 | `TeacherScreen.kt:137-138` | 页面装订线 18 dp，Profile 与 Run 都是 16 dp | `docs/archive/31-oem-adaptive-design.md:73-75`「页面 16 dp 装订线」 | 改 16 dp，切页时卡片宽度不再跳 2 dp |
| P1-05 | `TeacherScreen.kt:149` | `spacedBy(12.dp)` 硬编码，其它屏用 `style.cardGap` | 皮肤差异只在 token 里 | 改 `style.cardGap` |
| P1-06 | `TeacherScreen.kt:415` | 候选卡容器用 `surfaceContainerLow`，与浮层 token 不同 | `FloatingSurfaceSourceTest` 的单一容器规则 | 改 `floatingSurface`；选中态靠描边与 `primaryContainer` 表达 |
| P1-07 | `TeacherScreen.kt:355` 与 `:413` | 已绑定卡 `primaryContainer@0.6`、待绑定卡 `@0.55`、身份卡 `@1.0`（`ProfileScreen.kt:202`），同一语义三档透明度 | 语义色只能有一个渲染 | 已绑定用实色 `primaryContainer`，待绑定用描边加 `primaryContainer.copy(alpha = 0.24)` 的浅层 |
| P1-08 | `TeacherScreen.kt:246` | 搜索框 `shape = MaterialTheme.shapes.small`（8 dp），登录框用 `listItemCornerRadius`（`LoginScreen.kt:296`、`:316`） | 同一控件两种圆角 | 统一到 `listItemCornerRadius` |
| P1-09 | `TeacherScreen.kt:521` | 绑定条内距 18/12，控制台面板 16/12（`RunScreen.kt:308`） | 同类面板不同内距 | 16/12 |

### 4.3 RunStatus 与 RunPill

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-10 | `RunStatus.kt:86-91`＋`RunFormat.kt:127` | `StripTone.SUCCESS` 与 `NORMAL` 非 loading 两个分支不可达：`stripIsVisible` 要求 `tone != SUCCESS` 且 `NORMAL` 必须 `loading`，而 `RunStatusStrip` 在 `RunStatus.kt:82` 已提前 return | 死代码，reviewer 上一轮已提 | 删掉 `SUCCESS` 分支与 `Color.Transparent`，`targetContent` 与 `stripIcon` 的 `SUCCESS` 一并删 |
| P1-11 | `RunStatus.kt:236` | `ModalBottomSheet` 未传 `shape`，落到 M3 默认 28 dp；ONE 的 `dialogCornerRadius` 是 26，ORIGIN 与 COLOR 是 20 | 模态面圆角应同源 | `StyleTokens` 增 `sheetTopRadius`，或直接 `RoundedCornerShape(topStart = style.dialogCornerRadius, topEnd = ...)` |
| P1-12 | `RunStatus.kt:238` | sheet 容器色 `surfaceContainerLow`，为全应用第三种「浮起」色 | `docs/31` 的浮层单一 token | 改 `floatingSurface`，需要区分层级时加顶部 hairline |
| P1-13 | `RunStatus.kt:293-295` | 分隔线 `alpha = 0.5f` 字面量，token 是 0.55 | `StyleTokens.hairlineAlpha` 是唯一来源 | 改 `LocalCampusStyle.current.hairlineAlpha` |
| P1-14 | `RunStatus.kt:349-351` | mock 位置警告卡 `shape = MaterialTheme.shapes.small`（8 dp），同一张 sheet 里两种圆角 | 圆角体系 | 改 `listItemCornerRadius` |

### 4.4 主按钮的形状与尺寸

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-15 | `TeacherScreen.kt:570-580` | 绑定按钮不传高度，落到 M3 默认 40 dp；其它主按钮是 48（`RunDialogs.kt:67`）、54（`LoginScreen.kt:247`）、56（`RunControls.kt:388`） | `CampusPrimaryButton` 的注释说高度由调用点决定，但 40 dp 这一档没人声明 | `CampusPrimaryButton` 加 `size: ButtonSize`（LARGE 56 / MEDIUM 48），绑定条用 MEDIUM |
| P1-16 | `RunControls.kt:393`、`:484` | 主按钮 elevation 取 `cardShadow`，MATERIAL 下按钮 6 dp 与卡片 6 dp 同级 | 层级语义 | 按钮用 `cardShadow * 0.5f` 或 0 |
| P1-17 | `RunControls.kt:180`、`:246` | `SECONDARY_SLOT_HEIGHT = 40.dp` 里嵌 `TextButton`（`:253`、`:265`、`:271`），M3 最小触摸 48 dp 会被 40 dp 约束裁掉 | 触摸 48 dp | 槽高 48 dp，或把该行改成 40 dp 视觉加 48 dp 触摸（`Modifier.height(48.dp)` 外套 40 dp 内容） |

### 4.5 Profile 与三态一致性

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-18 | `ProfileScreen.kt:204`（18 dp）、`:509`（17/15）、`:401`（16/12 行） | 同一屏三张卡三种内距 | 卡片内距应同源 | 统一 16 dp，标题类卡可 18 |
| P1-19 | `ProfileScreen.kt:199-206` | 身份卡无描边，另两张卡有 `BorderStroke`（`:380`、`:504`）；ONE 皮肤下 1/3 卡片缺 0.75 dp 线 | ONE 的签名要一致 | 加 `BorderStroke(style.cardOutlineWidth, ...)`，或在文档里写明身份卡豁免 |
| P1-20 | `ProfileScreen.kt:273`、`:328` 对照 `TeacherScreen.kt:256-264` | Profile 用内联红字表达加载失败，Teacher 用 `LoadingState`/`ErrorState`/`EmptyState` 组件 | 同一 App 两套三态 | Profile 的 `loadError` 与 `semester == null` 分支换 `ErrorState`，或反向统一为内联 |

### 4.6 登录与验证码

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-21 | `client/app/src/main/java/com/campusrun/client/ui/auth/GeeTestActivity.kt:818-824` | 失败态「再试一次」与「返回」是两个等权 `Button` | 一主一次（`FinishRunDialog` 已经这么做） | 主按钮换 `CampusPrimaryButton`，次按钮换 `TextButton` |
| P1-22 | `GeeTestActivity.kt:700-716` | 顶栏是手搓 64 dp `Row`，无关闭按钮，只有 `BackHandler`（`:689`） | 顶栏应可关闭，且与其它页同一套 | 加 `IconButton(Close)`，或改用 `TopAppBar` 与 `RunTopBar.kt:29` 统一 |

### 4.7 组件与地图

| 编号 | 位置 | 问题 | 违反 | 改法 |
| --- | --- | --- | --- | --- |
| P1-23 | `client/app/src/main/java/com/campusrun/client/ui/components/StateViews.kt:155`、`components/Common.kt:189`、`components/Common.kt:111` | `DemoNotice`、`HorizontalStats` 无调用点，`InlineStat` 只被 `HorizontalStats` 调用：约 90 行死代码 | slop 清理 | 删三个 composable；同步把 `FloatingSurfaceSourceTest.everyFloatingLayerReadsTheToken` 映射表里的 `components/StateViews.kt` 一项改到别处，否则测试红 |
| P1-24 | `client/app/src/main/java/com/campusrun/client/ui/map/RunMapView.kt:437-439` | OSM 署名的底板用 `surface.copy(alpha = 0.55f)`，是全应用第五种浮层色；卫星底图上文字落在半透明面上，对比度不可控 | 浮层单一 token＋4.5:1 | 改 `floatingSurface`（不透明），字号已是最小档 12 sp |

## 5 P2：可选

| 编号 | 位置 | 问题 | 改法 |
| --- | --- | --- | --- |
| P2-01 | `LoginScreen.kt:99` | 品牌图块 `RoundedCornerShape(12.dp)` 硬编码 | 用 `listItemCornerRadius` 或新 token |
| P2-02 | `LoginScreen.kt:127`、`:349` | 裸 `surfaceContainerHigh`，与 `floatingSurface` 同值但绕过别名 | 改 `floatingSurface` |
| P2-03 | `LoginScreen.kt:225-229` | `DiagnosticsLog.i` 写在 composition 主体里，每次重组都写日志 | 移到 `LaunchedEffect` 或删 |
| P2-04 | `ProfileScreen.kt:93` | 列表顶部 6 dp，Teacher 14 dp，Run 用 `cardGap` | 三屏统一为 `cardGap` |
| P2-05 | `ProfileScreen.kt:341` | 标签列 `width(52.dp)` 固定，fontScale 2.0 时中文标签换行 | 改 `widthIn(min = 52.dp)` 或 `Modifier.weight` 比例 |
| P2-06 | `RunStatus.kt:392` | 标签列 `width(76.dp)` 固定，同上 | 同上 |
| P2-07 | `ProfileScreen.kt:258` | 卡内分隔线 alpha 0.14 无 token | 收进常量 |
| P2-08 | `RunScreen.kt:229` | 页面装订线 `16.dp` 写死，同一文件出现 3 次 | 提 `PAGE_GUTTER` 常量 |
| P2-09 | `RunScreen.kt:262`、`:281` | 8 dp 与 60 dp 是「状态条高度 + 间距」的推算值，状态条高度一变就错 | 由 `RunStatusStrip` 暴露高度或改用 `AnimatedVisibility` 的布局联动 |
| P2-10 | `RunScreen.kt:329` | 控制台内容 `padding(top = 10.dp)`，与 `cardGap` 无关 | 改 `style.cardGap` |
| P2-11 | `RunPill.kt:69-73` | 容器 `floatingSurface.copy(alpha = 0.88f)` 加 `tonalElevation = 2.dp` 又加 `shadowElevation`：alpha 与 M3 elevation tint 叠加后，实际颜色已不是 token 值 | 去掉 `tonalElevation`，或去掉 alpha 改用不透明 |
| P2-12 | `RunStatus.kt:125` | 同上，`tonalElevation = 2.dp` 与 `shadowElevation` 并存 | 只留一个 |
| P2-13 | `RunPill.kt:111-115` | `rememberLastPill` 在组合期写 state（`if (model != null && model != last) last = model`） | 改 `SideEffect` 或 `rememberUpdatedState` |
| P2-14 | `RunMetrics.kt:39` | 注释写 `displayMedium (45 sp)`，实际 42 sp（`theme/Type.kt:15`） | 改注释 |
| P2-15 | `RunMapView.kt:147` | 标注淡入用 `tween(120, LinearEasing)`，不吃 `animatorScale`，关动画的用户仍有淡入 | 换 `CampusMotion.effects()`，或保留并在注释里写明理由 |
| P2-16 | `RunMapView.kt:369-371` | `Color(0xFF141715)` 与 `Color.White` 两个字面量 | 是标记墨色，可提为命名常量 |
| P2-17 | `Common.kt:178`、`:194` | 两处重复构造 hairline 颜色 | 提一个私有 helper |
| P2-18 | `StateViews.kt:171` | `.padding(0.dp)` 空操作 | 删 |
| P2-19 | `TeacherScreen.kt:397` | 解绑用 `OutlinedButton`，非 error 色、非皮肤形状；`RunDialogs.kt:107-118` 的放弃是红色 | 统一破坏性操作为 error 色 `TextButton` |
| P2-20 | `TeacherScreen.kt:476-484` | 标签 chip 用 `labelSmall`（11 sp）与裸 `surfaceContainerHigh` | 改 `labelMedium` 与 `floatingSurface` |
| P2-21 | `TeacherScreen.kt:144` | 158/118 是绑定条高度的手算值 | 与 P0-01 一起改为实测或布局联动 |
| P2-22 | `RunStatus.kt:306-345` | 六处全限定名 `com.campusrun.client.data.location.LocationState.Failed` | 加 import |
| P2-23 | `ProfileScreen.kt:82-139` | `LazyColumn` 未随外层 `Column` 缩进，块结构读不准 | 格式化 |
| P2-24 | `GeeTestActivity.kt:795` | 失败遮罩 `surface.copy(alpha = 0.97f)` 字面量 | 用 token 或常量 |

## 6 上一轮 reviewer 的清单，逐条复核

| 上一轮提的问题 | 现状 | 证据 |
| --- | --- | --- |
| TeacherScreen 绑定条是否圆角 | 已修 | `TeacherScreen.kt:516` 用 `panelTopRadius` 四角，`:518` 用 `floatingPanelElevation` |
| 各屏 hairline alpha 是否统一 | 基本修好，漏一处 | 定义在 `CampusStyle.kt:38`（0.55），`Common.kt:178`、`:194`、`ProfileScreen.kt:381`、`:505`、`TeacherScreen.kt:429` 都用 token；`RunStatus.kt:295` 仍是 0.5f |
| ONE/COLOR 的 mapRadius 与 panel 是否一致 | 已修 | `CampusStyle.kt:104-105`（26/26）、`:141-142`（22/22）；ORIGIN 24/24、HYPER 28/28、MATERIAL 24/24，五套全部一致 |
| RunStatus dead branch | 未修 | `RunFormat.kt:127` 排除 SUCCESS 与 NORMAL 非 loading，`RunStatus.kt:86-91` 仍保留这两个分支（P1-10） |
| 按钮形状两系统并存 | 未修 | 只有 `CampusPrimaryButton`（`Common.kt:150`）与 `HoldToFinishButton`（`RunControls.kt:411`）读 `buttonShape`；`TextButton`（`RunStatus.kt:179-206`、`RunDialogs.kt:80-84`）、`OutlinedButton`（`TeacherScreen.kt:397`）、`FilterChip`（`TeacherScreen.kt:560`）、`GeeTestActivity.kt:818` 的 `Button` 全走 M3 默认形状 |

## 7 改之前必须知道的约束

源码镜像测试会读 `ui/` 下的真实文件并断言字符串，改动落在这些字符串上会直接红：

| 测试 | 钉住什么 | 影响哪条改法 |
| --- | --- | --- |
| `client/app/src/test/java/com/campusrun/client/ui/theme/FloatingSurfaceSourceTest.kt` | 七个文件必须包含 `colorScheme.floatingSurface`，其中包含 `components/StateViews.kt` | P1-23 删 `DemoNotice` 后必须改映射表 |
| 同上 `everyPrimaryButtonTakesTheSkinShape` | `TeacherScreen.kt` 等五个文件不得出现裸 `Button(` | P1-21 若把 GeeTest 纳入该清单，其 `Button` 必须换掉；当前 GeeTest 不在清单里，所以漏网 |
| `client/app/src/test/java/com/campusrun/client/ui/run/RunScreenSourceTest.kt:146` | `RunScreen.kt` 必须含 `shadowElevation = style.floatingPanelElevation`、`RoundedCornerShape(style.panelTopRadius)`、`bottom = PANEL_FLOAT_GAP`、`padding(top = style.cardGap, bottom = PANEL_FLOAT_GAP)`，且不得含 `navigationBarsPadding`；`CampusRunApp.kt` 必须含 `windowInsetsBottomHeight(WindowInsets.navigationBars)` | P0-04 改法 A 时必须保留跑中那段 `Spacer` |
| 同上 `theRunConsoleUsesNoLabelSmall` | run 目录不得出现 `labelSmall` | P2-20 只改 Teacher，不受影响 |
| `client/app/src/test/java/com/campusrun/client/ui/theme/CampusStyleTest.kt:134` | 四个非 ONE 皮肤的 `cardOutlineWidth` 等于 1 dp | P1-01 必须同步改断言 |
| `client/app/src/test/java/com/campusrun/client/ui/SnackbarInsetTest.kt` | `SNACKBAR_BOTTOM_INSET` 等于 96 dp 且大于 80 dp | P0-04 后 96 dp 是否仍够，要按新胶囊高度重算 |
| `client/app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt` | 标签流：`tab_run`、`tab_profile`、`profile_teacher_row`、`teacher_back`、`teacher_item_*`、`confirm_teacher`、`unbind_teacher`、`run_start`、`run_status_retry` 的存在与点击序列 | 任何 tag 改名或层级重构都要跑这一套 |

## 8 下一轮的执行顺序

批次 1（P0，两个 PR）。PR1 是三个硬门槛：P0-01 双重 inset、P0-02 44 dp、P0-03 对比度。三处互不相干，可以一起改，回归面是一个文件加两条断言。PR2 是 P0-04 胶囊悬浮重构，单独做，因为它要动壳、三屏底部间距、96 dp 的 snackbar 常量与两个测试。先做 PR1：它不需要产品决策，改完立刻能过无障碍检查。

批次 2 做 TeacherScreen（P1-04 到 P1-09，加 P1-15 的按钮尺寸）。理由：这一屏同时踩了硬门槛、三色容器、18 dp 装订线、双重 inset，是全应用问题密度最高的一屏，而且改动集中在两个文件，回归面小；它的绑定条又是「悬浮面板」的第二个实例，改完可以当作 RunScreen 面板的对照。

批次 3 做 RunStatus 与 RunPill（P1-10 到 P1-14，加 P0-02 已完成的触摸）。这一屏的 sheet 是全应用最大的模态面，圆角与容器色定下来之后，对话框（`RunDialogs.kt:46`、`ProfileScreen.kt:144`、`TeacherScreen.kt:305`）可以一次改齐。

批次 4 做 Profile 的内距与三态（P1-18 到 P1-20），顺带确认 `IdentityPanel` 的描边豁免写进文档。

批次 5 清组件（P1-23、P1-24）与 GeeTest（P1-21、P1-22）。死代码与测试映射表一起改，避免有人先删 `DemoNotice` 再发现 `FloatingSurfaceSourceTest` 红了。

P2 全部随批次走，不单独排期。

## 9 附录

### 9.1 容器色矩阵（谁在用什么）

| 元素 | 容器色 | 阴影 | 圆角 |
| --- | --- | --- | --- |
| 导航胶囊 `CampusRunApp.kt:474-476` | `floatingSurface` | `panelElevation` | 50% |
| 选中药丸 `CampusRunApp.kt:527` | `primaryContainer` | 无 | 50% |
| 地图卡 `RunScreen.kt:243-245` | `floatingSurface` | `cardShadow` | `mapCornerRadius` |
| 控制台面板 `RunScreen.kt:298-300` | `floatingSurface` | `floatingPanelElevation` | `panelTopRadius` |
| 状态条 `RunStatus.kt:122-125` | `errorContainer` / `secondaryContainer` / `floatingSurface` | `cardShadow` + tonal 2 dp | 50% |
| 状态药丸 `RunPill.kt:66-73` | `floatingSurface@88%` | `cardShadow` + tonal 2 dp | 50% |
| 状态 sheet `RunStatus.kt:236-238` | `surfaceContainerLow` | 默认 | 默认 28 dp |
| mock 警告 `RunStatus.kt:349-351` | `errorContainer` | 0 | `shapes.small` 8 dp |
| 身份卡 `ProfileScreen.kt:201-205` | `primaryContainer` | `cardShadow` | `listItemCornerRadius`，无描边 |
| 学期卡 `ProfileScreen.kt:502-508` | `floatingSurface` + 描边 | `cardShadow` | `listItemCornerRadius` |
| 操作卡 `ProfileScreen.kt:378-384` | `floatingSurface` + 描边 | `cardShadow` | `listItemCornerRadius` |
| 已绑定卡 `TeacherScreen.kt:354-356` | `primaryContainer@60%` | `cardShadow` | `listItemCornerRadius` |
| 候选卡 `TeacherScreen.kt:425-430` | `surfaceContainerLow` + 描边 | `cardShadow` | `listItemCornerRadius` |
| 未绑定提示 `TeacherScreen.kt:176-179` | `floatingSurface` | 0 | `listItemCornerRadius` |
| 只读提示 `TeacherScreen.kt:331-334` | `floatingSurface` | 0 | `listItemCornerRadius` |
| 绑定条 `TeacherScreen.kt:516-518` | `floatingSurface` | `floatingPanelElevation` | `panelTopRadius` |
| 标签 chip `TeacherScreen.kt:476` | `surfaceContainerHigh` | 0 | `CircleShape` |
| 空态底座 `StateViews.kt:76-78` | `surfaceContainerHigh` | 0 | `listItemCornerRadius` |
| 错误态底座 `StateViews.kt:121-122` | `errorContainer` | 0 | `listItemCornerRadius` |
| 登录提示 `LoginScreen.kt:347-349` | `surfaceContainerHigh` | 0 | `listItemCornerRadius` |
| 失败遮罩 `GeeTestActivity.kt:794-796` | `surface@97%` | 0 | 无 |
| 地图署名 `RunMapView.kt:437-439` | `surface@55%` | 0 | `listItemCornerRadius` |
| 对话框 `RunDialogs.kt:44-46` | 默认 | 默认 | `dialogCornerRadius` |

六种卡片容器色、三种圆角来源（skin token、`MaterialTheme.shapes`、字面量）、四种阴影档。

### 9.2 硬编码 dp 分布（每文件前 12）

| 文件 | 字面量 dp 数量 |
| --- | --- |
| `theme/CampusStyle.kt` | 46（token 定义，正常） |
| `profile/ProfileScreen.kt` | 46 |
| `teacher/TeacherScreen.kt` | 38 |
| `run/components/RunStatus.kt` | 29 |
| `auth/LoginScreen.kt` | 26 |
| `components/StateViews.kt` | 24 |
| `components/Common.kt` | 14 |
| `run/components/RunControls.kt` | 12 |
| `auth/GeeTestActivity.kt` | 12 |
| `run/RunScreen.kt` | 10 |
| `CampusRunApp.kt` | 9 |

`ui/` 下 `Color(0x…)` 字面量只有两处，都在 `RunMapView.kt:369-371`，且是底图标记的墨色。没有 TODO、FIXME 或占位文本。没有第三方 UI 库，所有控件都是 M3 加自定义。

### 9.3 复核用的命令

```bash
cd client/app/src/main/java/com/campusrun/client/ui
grep -rn "RoundedCornerShape(\|CircleShape\|MaterialTheme.shapes\." --include=*.kt .
grep -rn "shadowElevation\|tonalElevation\|\.shadow(" --include=*.kt .
grep -rn "floatingSurface\|surfaceContainer" --include=*.kt .
grep -rn "copy(alpha = " --include=*.kt .
grep -rn "navigationBarsPadding\|WindowInsets.navigationBars" --include=*.kt .
grep -rn "Modifier.size(4[0-7]\.dp)" --include=*.kt .
grep -rn "tween(\|keyframes\|LinearEasing" --include=*.kt .
```

作者：worker，2026-11-19。源码基线 `client/app/src/main/java/com/campusrun/client/ui/`，26 文件 8422 行。
