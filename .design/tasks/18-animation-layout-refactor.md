# Task 18 — 动效与跑步页布局重构（去 AI 味）

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。

先读（按顺序）：`ui/theme/Motion.kt`、`ui/CampusRunApp.kt`、`ui/run/RunScreen.kt`、
`ui/run/components/RunHeader.kt`、`ui/run/components/RunMetrics.kt`、
`ui/run/components/RunControls.kt`、`ui/run/components/RunStatus.kt`、
`ui/map/RunMapView.kt`（重点看 `textureMode` 那一行和它的注释）、
`ui/components/Common.kt`、`ui/profile/ProfileScreen.kt`、`util/BuildLabels.kt`、
`docs/2026-10-31-task14-basemap.md` §3–4、`.design/tasks/13-transition-physics-longpress.md`。

---

## 0. 本轮实测（截图与数字，不要重测）

模拟器 `emulator-5560`，720×1480 @ 320dpi（=360×740dp）。演示包截图 `/tmp/animref/02-run.png`。

跑步页从上到下的像素预算：

| 区域 | 高度 | 问题 |
| --- | --- | --- |
| 品牌栏（跑步小人 + 校园跑 + 第三方客户端 + 本地演示） | 64dp + 1px 通栏细线 | **产品名 + 自我描述**，用户点名要删 |
| 「未绑定老师 · 东湖校区」+「准备」胶囊 | 40dp | 同一件事在下面状态条/地图里已经说了一遍 |
| 错误横幅「需要定位权限 · 允许」 | 48dp + 12dp 间距 | 红底大条，而下面主按钮同时是灰的、说同一件事 |
| 地图 | 剩余 ~430px | 被上面吃掉的正是地图 |
| 四格指标 96dp | 96dp | label 11sp / value 24sp，中间是空的；「距离 km」「点位 0/3」把单位塞进 label |
| 主按钮 56dp | 56dp | — |
| 按钮下两行 11sp 小字 +「去绑定」 | 40dp | 两块内容互相打架，且都是次要信息 |
| 底部导航 80dp | 80dp | — |

地图只拿到整屏的 29%。一条跑步应用的跑步页，主视觉不该是文字。

---

## A. 动效：全部换成弹簧，删掉手工贝塞尔

### A1. 现状错在哪

`Motion.kt` 里所有页面动效都是 `tween(300, EmphasizedDecelerate)` 这类**定长贝塞尔**：

- 贝塞尔没有残余速度。一个转场进行到 60% 时用户又点了一次返回，新动画从静止重新起跑，
  观感是「顿一下再走」。弹簧会带着当前速度接上去。
- M3 Expressive 的规范本身就把 spatial 定义为弹簧（`defaultSpatial` = stiffness 380 /
  damping 0.8），effects 定义为临界阻尼（`defaultEffects` = 1600 / 1.0）。
  用 300ms 贝塞尔是在用 M2 的运动语言描述 M3E 的界面。
- 现在的 `pageEnterSpec()` 同时被用在「页面位移」和「高度展开」上，
  两者需要的时间常数不同。

### A2. 要做的

`Motion.kt` 重写为六个具名规格，全部返回 `FiniteAnimationSpec`，底层是弹簧：

| 名称 | 参数 | 用于 |
| --- | --- | --- |
| `spatial()` | stiffness 380 / damping 0.8 | 位置、尺寸、共享轴位移（默认） |
| `fastSpatial()` | stiffness 800 / damping 0.6 | 退场、按钮按下回弹 |
| `slowSpatial()` | stiffness 200 / damping 0.8 | 大块内容（地图容器扩展、底部栏升降） |
| `effects()` | stiffness 1600 / damping 1.0 | 颜色、透明度（**永不超调**） |
| `fastEffects()` | stiffness 3800 / damping 1.0 | 瞬时颜色反馈、淡出 |
| `slowEffects()` | stiffness 800 / damping 1.0 | 大面积的淡入 |

硬规则，写进文件头注释并用 JVM 测试钉住：
- **颜色与 alpha 只能走 effects，位置/尺寸/缩放只能走 spatial。**
  effects 用了欠阻尼 → 文字会「闪一下」，这是最常见的 M3E 误用。
- 保留 `MotionBudget` 里仍有意义的**数值**（长按阈值、扫光、地图相机时长、veil alpha），
  但删掉 `PAGE_ENTER_MS / PAGE_EXIT_MS / PAGE_SLIDE_DIVISOR / PAGE_EXIT_SLIDE_DIVISOR /
  FEEDBACK_MAX_MS` 这类「靠时长控制转场」的常量，以及 `pageEnterSpec()/pageExitSpec()`。
  它们的调用点全部改成上面的六个规格。
- `EmphasizedDecelerate / EmphasizedAccelerate` 两个 `CubicBezierEasing` 若在 A3 之后
  还有调用点才保留，否则删掉（死代码就是下一次被误用的来源）。

### A3. 转场语义（M3 shared-axis，不是整页滑入）

现在的实现是「整页从 1/6 屏宽处滑入 + 旧页反向滑 1/12」，位移量是全屏比例。
M3 的 shared-axis 不是这样：位移只有 **30dp** 量级，主要靠**缩放 + 淡入**表达前后关系。

`CampusRunApp.kt`：

1. **同级 tab 切换（跑步 ⇄ 我的）**：fade-through。
   旧页 `fadeOut(fastEffects())` 先走，新页 `fadeIn(effects())` 稍后；两者都带
   `scaleIn(0.92f) / scaleOut(0.92f)`。**不要**再手写 `FADE_THROUGH_HOLD_MS` 的延迟，
   M3 的 fade-through 就是「先出后进」，由弹簧的时间常数自然形成这个先后。
2. **二级页 push（我的 → 历史 / 老师）**：shared-axis X。
   - 进场：`fadeIn(effects()) + slideInHorizontally(spatial()) { it / 10 }`（30dp 量级）
     `+ scaleIn` 由 1.0 保持（进场页不缩放）。
   - 退场：`fadeOut(fastEffects()) + slideOutHorizontally(spatial()) { -it / 24 }
     + scaleOut(targetScale = 0.92f)`，锚点在**新页进入方向的对侧**。
3. **返回（pop）**：完整镜像，且**退出的永远是子页、进入的永远是父页**——
   子页向右滑出、父页从 0.92 放大回 1.0。现在 `pagePopEnter` 用的是
   `-it / PAGE_EXIT_SLIDE_DIVISOR`，和 push 的进场方向不同，读起来像「又推了一次」，改掉。
4. 所有转场都保留 `OpaquePage` 的不透明底。删掉它会让两个页面在半透明的瞬间叠在一起，
   这条是 task 13 已经验证过的，不要动。
5. `AnimatedContentTransitionScope` 里判断方向的函数（`isRootTab`）保留，逻辑不变。

### A4. 逐项状态动画

- `RunStatusPill`（`RunHeader.kt`）：整体删除，见 C3。
- `RunMetrics` 的 `SettledMetricCell`：keyframes 的 1.0→0.97→1.0 改成
  `fastSpatial()` 弹簧 + `Animatable(1f)`，去掉手写 keyframes。
- `PrimaryControl` 的 `AnimatedContent`：进场 `fastSpatial()` 弹簧，退场 `fastEffects()`。
  现在进场是 `CampusMotion.effects<Float>()`（这是**颜色**规格，用在 scale 上属于 A2 明令禁止的混用）。
- `HoldToFinishButton` 的扫光：**保持线性**（它是进度指示，不是运动），不改。
  但 `LONG_PRESS_RETRACT_MS` 的 150ms tween 改成 `fastSpatial()`。
- `MapVeil` 的 alpha tween 改 `effects()`。

---

## B. 地图必须能跟着页面一起动（否则 A 段全部白做）

### B1. 根因（已确认，不要重新论证）

`RunMapView.kt:103` 用的是 `.textureMode(forceTexture)`，而 `forceTexture` 默认 **false**，
即默认走 **SurfaceView**。SurfaceView 在 Android 上是**独立合成层**（独立 surface / 独立
window），它：

- 不受任何祖先 `graphicsLayer` 的 alpha / translation / scale 影响。
  所以 tab fade-through 时，地图**根本不会淡出**——文字和按钮化掉了，地图到最后一帧才「啪」地消失。
  这是当前切换「不连贯」最直接、最可测的原因。
- 页面滑动的每一帧，地图在它自己的窗口里按自己的节奏重绘，而 Compose 画的
  点位序号、轨迹线在另一个层——两者会错位。

### B2. 要做的

1. `RunMapView.kt`：把默认值翻过来，**默认 `textureMode = true`**。
   保留 `System.getProperty("campusrun.map.texture")` 作为**降级开关**（传 `false` 走 SurfaceView），
   并把注释改写成事实：
   > SurfaceView 在旧实机上更省一次纹理拷贝，但它是独立合成层，无法参与任何页面转场，
   > 且与 Compose 画的点位序号分属两层。为了转场连贯性改走 textureMode；
   > `-Dcampusrun.map.texture=false` 可切回去做对比。
2. 地图容器（`RunScreen` 里 `weight(1f)` 的 Box）的进入/退出也要走弹簧：
   IDLE → RUNNING 时地图高度会被底部栏让位而增长，用 `slowSpatial()` 的 `animateContentSize`
   或对 `weight` 做 `animateFloatAsState`，**不要**让它在一帧内跳。
3. 验收必须用**录屏**，不能用截图：`adb shell screenrecord --time-limit 6` 录
   我的 → 历史 → 返回 的全过程，抽 8 帧拼成一条横向条带放进 `client/screenshots/`。
   静态截图看不出地图有没有跟着淡出，这一点上一轮已经吃过一次亏。

---

## C. 布局重构：按同类开源应用的做法，清掉 AI 味

参考对象（**必须实际去读源码，不要凭印象**，抓取方式见 §E 末尾）：
`android/nowinandroid`（M3E 的下限标杆）、FitoTrack、OpenTracks、RunnerUp 的跑步页。

### C1. 删除顶部品牌栏

`CampusTopBar` 整个删掉。它上面只有三样东西：

- 「校园跑」——产品名。用户点名要删的就是这个。
- 「第三方客户端」——自我描述，比产品名更没用（用户已经知道自己在用什么）。
- 「Live / 本地演示」徽章——这是**构建信息**，不是用户界面信息，挪到 C4。

删掉之后所有根页面直接顶到 `statusBars` 下面，地图多出 65dp。

### C2. 根页面各自带一个 M3 `TopAppBar`

- 跑步页：`TopAppBar(title = { Text("东湖校区") })`（无跑区时 `Text("未选择跑区")`），
  右侧一个 `IconButton(Icons.Rounded.MoreVert)` 打开现有 `RunStatusSheet`。
  **不留任何副标题**。`TopAppBarDefaults.pinnedScrollBehavior()` 不需要（不滚动）。
- 我的页：`TopAppBar(title = { Text("我的") })`，右侧同款菜单入口（关于 / 退出）。

### C3. 跑步页内容

结构照 **FitoTrack `RecordingScaffold.kt`**（它也是 Compose + M3，是三个参考里唯一同时有地图
和完整数据面板的）：

```
Column {
    Box(Modifier.weight(1f)) {            // 地图吃掉除 TopAppBar 外全部剩余高度
        地图铺满
        状态胶囊（浮在左上角）+ attribution（右下角）
    }
    Surface(tonalElevation = 3.dp, shadowElevation = 8.dp,
            shape = 顶部圆角 24dp) {       // 底部面板：指标 + 主按钮 + 一行提示
        ...
    }
}
```

指标区与主按钮属于**同一块底部面板**，不要各占一行散着放。从上到下，只允许这些：

1. `TopAppBar`（C2）
2. **地图**：`weight(1f)`，不要左右内边距也不要圆角——它是整块面板的底，
   圆角交给下面的 `Surface` 的顶部两角。
3. **状态胶囊**：浮在地图左上角（不是 header 里），`RoundedCornerShape(50)`，
   内容 = 8dp 圆点 + `bodyMedium` 文案。**只在 RUNNING / PAUSED 时显示**；
   IDLE 的「准备」与 FINISHED 的「已完成」一律不显示（这两个才是 AI 味）。
   颜色取主题色板（RUNNING 用 `primary`，PAUSED 用 `secondary`），不要硬编 RGB。
   FitoTrack 用 4dp 阴影 + 阴影形状，可以直接借用。
4. **指标区**（value-first，照 OpenTracks 的 `stats_generic_item.xml`）：
   - 大数：距离，`displayMedium`（约 45sp）+ `tnum`；
     单位 `km` 用**独立小字节点**贴在数字基线右下（OpenTracks 的 `stats_unit`，
     `titleSmall` + `onSurfaceVariant`），**不要拼进字符串**。
   - 大数下方：`labelMedium`「距离」。
   - 再下方一行两个次要指标：时长、配速，各占 1/2，`titleLarge` 数值 +
     `labelSmall` 标签，**没有竖线分隔**。
   - 「距离 km」「点位」这类把单位塞进 label 的写法全部去掉。
5. **主按钮**：56dp，`filled`，宽度 100%。
6. **按钮下方最多一行**（`bodySmall`），只放**当前最该处理的那一件事**：
   - 没定位 → 「需要定位权限」+ 行内 `TextButton("去允许")`
   - 没绑老师 → 「未绑定老师，成绩不计入课程」+ `TextButton("去绑定")`
   - 都正常 → 不渲染这一行。
   现在的实现是两个 `Column` 项 + 一个 `TextButton` 挤在 40dp 里，两块内容同时出现互相抢。
6. **删掉这些**：
   - `RunStatusPill` 的 1.045 脉冲与四态配色（见上，只留 RUNNING/PAUSED 两态，浮在图上）。
   - `RunHeader` 的 `headerLine()` 拼接行（「老师 · 校区」）与整个 `RunHeader` 文件——
     校区上了 TopAppBar，老师在「我的」里，跑步页不需要第二份。
   - 状态条（`RunStatusStrip`）**保留**，但只在 `tone != NORMAL` 时显示，
     正常状态下一行都不占（现在健康态也占 48dp）。
   - `RunControls` 里的常量小字「长按结束」：改为按钮自身的语义，
     即在 RUNNING/PAUSED 下不单独占行。若实测发现没有提示用户找不到长按，
     用**首次**进入 RUNNING 时的一次性 `Snackbar` 讲一次，然后永不重复。
7. 地图上的 `© OpenStreetMap contributors` 灰条现在是贴在地图内的一个灰底块。
   OSM 要求署名，必须保留，但改成地图**右下角**一个 `labelSmall` + 半透明底的圆角小条，
   不要现在这块 12dp 高的灰砖。

### C3b. 长按阈值提到 800ms

FitoTrack 长按 2000ms、OpenTracks 1000ms，我们是 450ms。一次 450ms 的按压在跑步中
很容易被步频抖动意外满足。`MotionBudget.LONG_PRESS_MIN_MS` 改为 `800L`，
扫光时长已由 `thresholdMs - LONG_PRESS_SWEEP_DELAY_MS` 推导，会自动跟随；
注释里写清三个参考值。测试里写死 450 的地方同步改。

### C4. 我的页

- 删 `BuildLabels.footer()` 在页脚那一行（`校园跑 0.2.0 · debug · Live 接口`）——
  「产品名 + 版本 + 构建类型 + 渠道」四段式是典型的开发者自嗨标注。
  版本号与构建类型只在「关于」里出现。
- 「Live / 本地演示」徽章从跑步页顶栏挪到「关于」对话框，那里是它唯一有意义的位置。
- `BuildLabels.APP_SUBTITLE`、`CHANNEL_LIVE`、`CHANNEL_DEMO` 若删除后无引用则一并删除，
  `BuildLabelsTest` 同步更新。

### C5. 小字审计

全仓 `labelSmall`（11sp）与应用字号之外的 `bodySmall` 逐处检查，规则：

- 11sp 只允许出现在**密集列表的次要信息**（历史记录行的时间、老师列表的院系）。
- 主操作路径上（跑步页、登录页）不允许出现 11sp。
- 任何「说明这段话在干什么」的文字（如登录页那段
  「请求发送到构建时配置的 API 地址。响应若被加密或解析失败会明确显示 needsDecryption…」）
  一律删除——那是写给开发看的，用户不需要。这类文案改成一条 `error` 色的结果，成功时不显示。

---

## D. 性能（「不能卡顿」的硬指标）

1. 每次转场用 `adb shell dumpsys gfxinfo <pkg> framestats` 记录，改前改后各一条，
   **掉帧数不得增加**；`janky frames` 百分比写进交付文档。
2. `RunMapView` 的 Compose `Canvas` 重绘：确认它只在 `cameraTick` / `state` 变化时 invalidate，
   不跟着秒表每秒重组。若跟着秒表重生，把计时值从 `RunMapState` 里摘出去。
3. textureMode 打开后，若 `janky frames` 明显上升（>5 个百分点），
   在交付文档里写清取舍，并保留 `-Dcampusrun.map.texture=false` 的降级路径。

---

## E. 验收（每一条都要有证据）

1. `./gradlew :app:testDebugUnitTest --offline` 绿。基线 **520 passed / 0 failed**，
   只许增不许减。新增测试至少覆盖：
   - `CampusMotion` 的六个规格是弹簧且 damping ≥ 1.0 的只有 effects 三档；
   - `headerLine()` 删除后 `RunScreenSourceTest` 的对应断言同步更新（不许直接删断言了事，
     要断言成「跑步页源码里不再出现 headerLine/RunStatusPill」）；
   - `BuildLabelsTest` 随 C4 更新。
2. `:app:assembleDebug --offline`、`:app:lintDebug --offline` 不新增 error。
3. `ANDROID_SERIAL=emulator-5560 ./gradlew :app:connectedDebugAndroidTest` 全绿。
   （**注意：模拟器现在是 `emulator-5560`，不是 5554。**）
4. 截图（360×740，深浅各一套，存 `client/screenshots/`）：
   - `44-run-idle.png` — 无品牌栏、无胶囊、无分割线、单行提示
   - `45-run-running.png` — 底导已隐藏，按钮区离系统手势条 ≥12dp
   - `46-run-paused.png`
   - `47-profile.png` — 页脚无版本串
   - `48-transition-strip.png` — 我的 → 历史的 8 帧横向条带（见 B3）
   - `49-motion-frames.png` — tab 切换的 6 帧条带，能看出地图参与了淡出
5. `client/docs/2026-10-31-motion-refactor.md`：
   - 六个规格的参数表与「为什么这个动效用这个规格」一句话；
   - gfxinfo 改前改后的数字；
   - 明确写出 SurfaceView → textureMode 的取舍；
   - 若某条开源参考没有采用，写清原因（例如「RunnerUp 的布局是 XML + 单 Activity 多
     Fragment，只取了它的指标排布，没有取它的转场」）。

---

## E2. 参考来源与许可证（必须写进交付文档）

| 项目 | 仓库 | 许可证 | 我们取了什么 |
| --- | --- | --- | --- |
| nowinandroid | `android/nowinandroid` | Apache-2.0 | M3E 转场的 NavHost 写法与弹簧参数 |
| FitoTrack | 上游在 **Codeberg `jannis/FitoTrack`**；GitHub 镜像 `chaitan3/FitoTrack` 的 4 个核心文件 sha256 与上游一致，可读取 | **GPL-3.0** | `ui/record/RecordingScaffold.kt` 的 `Column{Box(weight 1f)+Surface 面板}` 结构、`RecordingMapOverlays.kt` 的状态胶囊规则、`RecordingActiveBottomSheet.kt` 的控制区排布 |
| OpenTracks | `OpenTracksApp/OpenTracks` | Apache-2.0 | `res/layout/stats_generic_item.xml` 的 value-first + 独立单位节点 |
| RunnerUp | `jonasoreland/runnerup` | GPL-3.0 | 仅作「结束动作必须物理隔离且防误触」的佐证，未取代码 |

**GPL 红线**：FitoTrack / RunnerUp 是 GPL-3.0。只许**按结构重写**（换命名、换尺寸、换实现），
不许把 `RecordingScaffold.kt` / `HoldToStopButton` / `StatusPill` 的函数体整段贴进我们的代码。
OpenTracks 是 Apache-2.0，片段可近似直接搬，但要在注释里标出处。

三条已被证伪 / 已确认的事实，写进文档免得下一轮再查：

- 三个项目的记录页主界面**都没有** app 名称、版本号、"第三方客户端"字样（`app_name`/`versionName`
  在 layout 里命中 0）。所以 C1、C4 的删除方向不是口味，是同类产品的共识。
- 三个项目**都没有**数值滚动或交叉淡入动画，时长与距离都是直接换字符串。
- 三个项目**都不允许**单击结束：FitoTrack 长按 2s + 进度环，OpenTracks 长按 1s + 振动，
  RunnerUp 把 STOP 单独占整行并在物理上远离 PAUSE。

## F. 文件所有权

允许改：
`ui/theme/Motion.kt`、`ui/CampusRunApp.kt`、`ui/run/**`、`ui/map/RunMapView.kt`（仅 B2 那几行）、
`ui/components/Common.kt`、`ui/profile/ProfileScreen.kt`、`ui/profile/HistoryScreen.kt`（仅小字）、
`ui/auth/LoginScreen.kt`（仅 C5 说明文字）、`util/BuildLabels.kt`、`app/src/test/**`、
`client/screenshots/**`、`client/docs/**`、`app/src/androidTest/**`。

**不要动**：
`data/**`（除 `data/model/**` 的纯文案常量）、`ui/run/RunViewModel.kt` 的业务方法、
`data/location/**`、`build.gradle.kts`、`AndroidManifest.xml`、签名相关。

**与并行任务冲突**：task 15 会改 `CampusRunApp.kt` 的 `bottomBar` 和 `RunScreen.kt` 的
结束流程，task 16/17 会改 `HistoryScreen.kt`。本任务先做，做完再由 15 合并；
若发现 15 的改动已经在工作区里（`bottomBar` 已经是 Column），**不要回退它**，
在它之上继续。

## G. 硬约束

- 不运行 `git commit` / `git push`。
- 截图必须真的截（`screencap`），不许用旧图充数，不许画示意图。
- 删掉的 UI 元素若被测试引用，改测试而不是留死代码。
- 中文注释只写机制与取舍，不写「这里很重要」这类废话。
