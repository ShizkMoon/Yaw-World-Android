# 任务 18：动效与跑步页布局重构

日期：2026-10-31 · 工作区 `client/`（未提交）· 前置：`2026-10-31-motion.md`（任务 12/13 的旧预算表）

这一版把三件事一起做掉了：动效从「一堆时长 + 贝塞尔」换成 **六条有名字的弹簧**；跑步页去掉所有
「客户端自我说明」的装饰（品牌条、状态胶囊、`老师 · 校区` 头行、常驻的「长按结束」提示），
让地图拿到真正的 weight；地图渲染从 SurfaceView 切到 TextureView，使它能跟着页面一起淡入淡出。

结论先说：单元测试 563 通过 / 0 失败（基线 520），`connectedDebugAndroidTest` 9/9 全绿，
`:app:assembleDebug` 与 `:app:lintDebug` 无新增错误（lint 60 条全是警告，全是既有代码）。
转场卡顿（janky 帧占比）在四个动作里三个持平或更好，pop 从 76–91% 降到 **0%**。
「动画真的在动」不再靠截图⑤说话，而是由可控时钟的仪器测试逐帧读边界证明（见 §7）。

---

## 1. 动效：六条弹簧（`ui/theme/Motion.kt`）

| 名字 | stiffness | damping | 允许过冲 | 用在哪 |
| --- | --- | --- | --- | --- |
| `spatial()` | 380 | 0.8 | 是 | 默认的位置/尺寸/缩放：shared-axis 位移、`scaleIn/scaleOut` |
| `fastSpatial()` | 800 | 0.6 | 是（略） | 退场、按压回弹、主按钮换态、长按扫光收回、指标值落定 |
| `slowSpatial()` | 200 | 0.8 | 是 | 大块面积改变尺寸：地图容器、底栏、问题条展开 |
| `effects()` | 1600 | 1.0 | **否** | 所有颜色与淡入 |
| `fastEffects()` | 3800 | 1.0 | **否** | 必须先消失再让位的东西：旧页淡出、旧标签淡出 |
| `slowEffects()` | 800 | 1.0 | **否** | 大面积淡入：底栏显隐的淡入淡出 |

规则写在文件头，也由 `CampusMotionTest` 钉住：

- **颜色与 alpha 只能走 effects 族**（`dampingRatio == 1f`）。过冲的 alpha 会闪（>1 截断、<0 闪一下），
  过冲的颜色会穿过中间色相。
- **位置/尺寸/缩放只能走 spatial 族**（damping < 1）。弹簧的意义就是带着当前速度接着跑，
  `tween(300)` 做不到——它每次都从静止开始，这就是旧版「顿一下再走」的来源。
- 六个函数是普通函数（非 `@Composable`），能在 `transitionSpec`、`Animatable.animateTo` 和 JVM 测试里直接用。

删掉的：`PAGE_ENTER_MS` / `PAGE_EXIT_MS` / `PAGE_SLIDE_DIVISOR` / `PAGE_EXIT_SLIDE_DIVISOR` /
`FEEDBACK_MAX_MS`、`pageEnterSpec()` / `pageExitSpec()`、以及两条不再有人用的 `CubicBezierEasing`。
`MotionBudget` 只留下**不是时长**的数：长按 800 ms 下限、扫光 150 ms 延迟、相机 900/600 ms、
遮罩 5%/6%。`MotionBudgetTest` 换成 `CampusMotionTest`（并用反射断言旧常量真的没了，防止悄悄复活）。

---

## 2. 转场（`ui/CampusRunApp.kt`）

方向感靠「新页从哪来、旧页往哪退」，不靠时长差。

| 动作 | 新页 | 旧页 |
| --- | --- | --- |
| 根 tab 切换（跑步 ↔ 我的） | `fadeIn(effects) + scaleIn(spatial, 0.92)` | `fadeOut(fastEffects) + scaleOut(spatial, 0.92)` |
| push（我的 → 老师/记录/关于） | `fadeIn(effects) + slideIn(spatial){ it/10 }`（从右进） | `fadeOut(fastEffects) + slideOut(spatial){ -it/24 } + scaleOut(0.92, 原点在左)`（向左退、略缩小） |
| pop（返回） | `fadeIn(effects) + slideIn(spatial){ -it/24 } + scaleIn(0.92→1, 原点在右)`（从左回、放大） | `fadeOut(fastEffects) + slideOut(spatial){ it/10 } + scaleOut(0.92, 原点在左)`（向右退） |

- **fade-through 不再有手写延迟**：旧页的 `fastEffects()` 比新页的 `effects()` 快，天然先走光，
  不需要「等 90 ms 再进」。
- `OpaquePage` 保留：每一页自带不透明底，否则 fade 时能看见底下的页。
- `isRootTab` 保留：根页之间是 fade-through，二级页之间才是 shared-axis。
- 修正了旧的 `pagePopEnter` 用 `PAGE_EXIT_SLIDE_DIVISOR`（退场除数）导致的「返回时新页只挪一点点」的问题，
  现在返回页从左边进来、被返回页向右退出，两者方向相反。

底栏显隐：`AnimatedVisibility(expandVertically(slowSpatial) + fadeIn(slowEffects))`，
跑步中收成 12 dp 的 `navigationBarsPadding` 占位，保证按钮离手势条至少 12 dp。

---

## 3. 地图：textureMode 默认开（`ui/map/RunMapView.kt`，只改了这两处 + 画布）

`textureMode` 默认 **true**。降级开关是 `BuildConfig.MAP_TEXTURE_MODE`
（`app/build.gradle.kts`：`buildConfigField("boolean", "MAP_TEXTURE_MODE", "true")`），
改成 `false` 重新构建即得 SurfaceView 组。

之前那版留的 `System.getProperty("campusrun.map.texture")` **在 Android 上根本设不进去**：
`adb shell setprop` 写的是 `android.os.SystemProperties`，`System.getProperty` 读的是 ART 的
JVM 属性表，两个体系；也没有任何途径给已启动的应用进程注入 `-D`。那句话「留了一个测试钩子」
是假的——钩子从来没被任何代码写过，读到的永远是默认值。现在换成 `BuildConfig` 字段，
是本次唯一允许改 `build.gradle.kts` 的地方。

**取舍（实测）**：SurfaceView 有自己的 surface / 自己的窗口，祖先的 `graphicsLayer`
alpha/位移/缩放**都到不了它**。所以 tab fade-through 或 shared-axis push 时，文字和按钮在淡、
地图却一直不透明到最后一帧。切成 TextureView 后，地图和页面一起从浅到深地显出来。
代价是每帧多一次纹理拷贝，实测见 §5 的 A/B。

证据在 `screenshots/49-motion-frames.png`：切到跑步的第 2 格地图还只有六成不透明，
第 6 格才完全落定——同一个页面里的文字、按钮、地图是同步淡入的。
（改之前那张同名的图正好相反：文字一路淡到底，地图到最后一格都是实色。）

另外两处：

- 检查点序号的 `Canvas` 改成 `remember(labels, …) { DrawScope.() -> Unit }` 再传给
  `Canvas(onDraw = …)`。跑步页每秒重组一次（计时器），每次新建 lambda 会让这一层每秒重绘一次全屏；
  现在 `labelAlpha.value` 在 draw 阶段读，平移时的淡出依然生效，但不需要重组。
  由 `RunMapViewSourceTest` 扫源码钉住。
- OSM 署名从横贯底部的灰条改成右下角小药丸（`labelMedium`、55% surface 底、6 dp 圆角），
  ODbL 的署名仍然在屏幕上。

---

## 4. 布局重构（C）

### 4.1 删掉的东西

`CampusTopBar`（产品名 + 第三方客户端 + Live 徽章）、`RunHeader` / `headerLine()` / `RunStatusPill`、
`BuildLabels.footer()`（「校园跑 0.2.0 · debug · Live 接口」）、常驻的「长按结束」提示行、
登录页的 `needsDecryption` / API Base URL 说明段。

### 4.2 跑步页现在的结构（FitoTrack RecordingScaffold 的骨架，代码自己写）

```
TopAppBar  东湖校区                                     ⋮ (→ 跑步状态 sheet)
┌─ 地图  weight(1f)，24 dp 圆角，左右 16 dp ─────────────┐
│  ● 进行中 / ● 已暂停   ← 浮在左上，只在 RUNNING/PAUSED 出现 │
│  [问题条]  浮在顶部居中，仅 tone != NORMAL/SUCCESS 时出现     │
│                        © OpenStreetMap contributors 右下 │
└──────────────────────────────────────────────────────┘
┌─ Surface，顶部 24 dp 圆角，shadowElevation 8 dp ────────┐
│ 0.00 km      距离第一：displayMedium 45 sp + tnum，km 是独立小节点、贴基线 │
│ 时长 00:00 · 配速 —   一行两格，labelMedium 标签 + titleLarge 值，无分割线 │
│ [ 开始跑步 / 暂停 / 继续 ]  56 dp，全宽                              │
│ 最多一行 bodySmall + 一个动作（权限 / 系统定位 / 未绑定老师 / 上传结果）   │
└──────────────────────────────────────────────────────┘
```

这和 FitoTrack 的 `RecordingScaffold` 是同一种骨架：地图吃满剩余高度，记录控件收在下面一块
带圆角和阴影的 Surface 里。**只借结构，不借代码**——FitoTrack 是 GPL-3.0，直接贴 `RecordingScaffold.kt`
会把整个项目拖进 GPL。底板的实现、状态胶囊、指标排布都是自己重写的。

- **状态胶囊回来了，但换了位置和规则**：`RunStatePill`（`ui/run/components/RunPill.kt`）浮在地图
  左上角，`RoundedCornerShape(50)`，8 dp 圆点 + `bodyMedium`；颜色全取主题（RUNNING → `primary`，
  PAUSED → `secondary`），没有硬编码 RGB。**只在 RUNNING / PAUSED 显示**——IDLE 和 FINISHED 的
  「准备 / 已完成」才是 AI 味，那时按钮自己已经写着「开始跑步 / 开始下一次」。
  问题条出现时胶囊自动下移 60 dp，避免压在 320 dp 宽的条下面。
- **距离第一**：大数字是距离（不是时长），`displayMedium` 45 sp、`fontFeatureSettings = "tnum"`，
  每秒跳动时数字宽度不变、km 不会左右抖；km 是独立小节点（`titleMedium`，`metric_distance_unit`）
  贴数字基线右下，这是 OpenTracks `stats_unit` 的做法。下方一排**两个**次要指标（时长、配速），
  不再四格等分、不再有竖线；点位从控制台撤掉（路线已经画了、完成对话框会说、状态表里还有一行「点位」）。
  三家开源 App（FitoTrack / OpenTracks / RunnerUp）都没有数值滚动或交叉淡入，时长与距离直接换字符串；
  只有配速保留一次落定回弹（按任务书 A4）。
- **问题条（RunStatusStrip）浮在图上**，`floating = true`：宽度上限 320 dp、50 dp 圆角、不透明
  容器 + 2 dp tonal / 3 dp shadow，否则一条半透明的条压在底图上字会花。它的显隐仍然只由
  `stripIsVisible()` 决定：SUCCESS 与 NORMAL 都是 0 dp，唯一例外是 `loading`（转圈是当时唯一在
  说「正在重新取跑区」的东西）。
- **权限 / 系统定位不重复**：这两句已经由按钮下面那一行负责（`secondaryNotice`），遮罩条再说一遍
  就是同一句话隔 500 dp 出现两次。规则抽成 `stripIsVisible(model, notice)`，屏幕和组件共用。
- **「长按结束」改为一次性 Snackbar**：第一次进入 RUNNING 时说一次，进程内不再说。
- **未绑定老师**：`未绑定老师，本次成绩不计入课程` + `去绑定`，永远不禁用按钮。
- **手势条内边距挪进底板**：跑步中底栏隐藏，底板就是屏幕最下面那块，`navigationBarsPadding()` 现在由
  `RunScreen` 的 Surface 内层 Column 负责，壳层不再塞 12 dp 的 Spacer。

### 4.3 实测抓到的两个 bug（已修）

**空地图。** 第一版跑起来地图整块是空的——一张浅灰卡片 + 浮在中间的署名，没有任何报错。
原因是次级槽 `AnimatedContent(Modifier.fillMaxSize())` 外面那层 `Box` 没有高度，
`fillMaxSize` 在 Column 里撑满了**剩余全部高度**（约 708 dp），地图的 `weight(1f)` 分到 0，
MapLibre 拿到的是 0 dp 的 surface，`getMapAsync` 根本没回调。
修法：槽固定 `height(SECONDARY_SLOT_HEIGHT)`（40 dp），由
`RunScreenSourceTest.theSecondarySlotIsExactlyOneLineTall` 钉住。

**长按松手时整条按钮闪白。** 800 ms 的阈值比原来长，`indication(interaction, ripple)` 的涟漪到
松手时还没散；松手落在扫光 80 ms 的补满窗口里，白色涟漪（约 3–8% alpha）盖满 56 dp 的按钮。
按住这条按钮的全部反馈是扫光本身，所以直接去掉 ripple；`stateDescription` + `onLongClick` 语义不变，
TalkBack 仍能结束跑步。


### 4.4 我的页

`TopAppBar 我的 + ⋮`（关于 / 退出），身份卡不再挂 Live/演示徽章，
徽章与版本号一起挪进「关于」弹窗（`版本 0.2.0 · debug` + `本地演示`），
列表底部不再有 `校园跑 0.2.0 · debug · Live 接口` 这行。

**学号重复（验收发现，已修）**。旧版把身份写成两行：`江城大学 · 2024 级 · 计算机学院`
下面再来一行 `学号 2024 级 · 计算机学院`。根因有三层，各修一层：

1. 演示账号把学号字段塞成了 `"2024 级 · 计算机学院"`（`DemoAuthRepository`）——那是个年份加院系，
   不是学号。换成真学号；年份/院系本来就该由 `enrollmentYear` / `department` 承担。
2. `ProfileDetails` 又把 学院 / 年级 各印一行，和身份行重复。现在只剩 校区 / 学号 / uid
   三行，身份行没带的信息才成行。
3. `ProfileIdentity.line()` 在学号里已含年份时不再拼年份（对「服务器把院系塞进学号字段」兜底）。
   `ProfileIdentityTest.theYearIsNotRepeatedWhenTheNumberAlreadyCarriesIt` 钉住。

### 4.5 小字审计（C5）

- 跑步页主路径 0 处 `labelSmall`（11 sp）；地图署名也是 `labelMedium`。
- 11 sp 只剩密集列表的次要信息：历史记录行的时间戳、老师候选卡片、Geetest WebView。
- 登录页只剩一句 `本地演示模式` / `登录到学校账号`，错误用 error 色显示结果，不再解释 API。

### 4.6 「按住结束」怎么被看见（验收发现，已修）

长按是个没有外形的动作：按钮写着 `暂停`，按一下就是暂停，结束只藏在长按里。
第一版用**一次性 Snackbar** 交代这件事，验收时三次有两次没看见——它出现的时机恰好是
用户在看地图开始定位的那几秒。

现在这句话走控制台已有的 40 dp 槽（`RunControls` 的 `secondarySlot`）：

- 每次跑步开始（RUNNING/PAUSED）说一次 `按住「暂停」可结束本次跑步`，6 s 后自己消失；
- 槽本来就在，提示不额外占高度；消失后底栏回到只有数字 + 一个按钮；
- **不会盖住阻断提示**：槽的规则仍是一条，未绑定老师 / 权限 / 定位关闭优先，提示这时就不出现；
  换一句话说，槽里永远只有一句，且永远是当前最该说的一句；
- TalkBack 走 `stateDescription`（`暂停，按住可结束本次跑步`）+ `onLongClick` 语义动作，
  不依赖这句小字。

`RunScreen` 里原来那次 `onMessage(...)` 已删——同一件事不在两个地方说。

---

## 5. 性能（gfxinfo framestats）

方法：`adb shell dumpsys gfxinfo <pkg> reset` → 一次手势 → 等 2.5 s → 读
`Total frames rendered` / `Janky frames (legacy)`。设备 `emulator-5560`（720×1480，SwiftShader/llvmpipe）。

| 转场 | 改前（任务 13 基线，4 次） | 改后（定稿布局，3–4 次） |
| --- | --- | --- |
| tab 跑步 → 我的 | 1–2 / 53（1.9–3.8%） | 0/53, 0/53, 0/53（0%） |
| tab 我的 → 跑步 | 14–16 / 52（27–31%） | 0/53, 0/53, 0/53（0%） |
| push 我的 → 跑步记录 | 0 / 22（0%） | 10/20, 1/20, 0/20, 0/20（0–50%，仅冷启动首帧） |
| pop 跑步记录 → 我的 | 16–20 / 21（76–91%） | 0/20, 0/20, 0/20, 0/20（0%） |

- 前三项的两个例外都是「同一页第一次组合」：push 的 10/20 只出现在刚登录后的第一次，
  之后三次全 0；tab 我的 → 跑步 这一版也不再在冷启动后掉帧（旧版 11/51 那次是 map 首次创建，
  现在首帧在跑步页 idle 时就建好了）。
- pop 从 76–91% 归零，主要是两处：旧版返回时新页的退出/进入用错除数导致整屏重绘，
  以及这一版把地图换成了 TextureView（可以让整页一起合成，不再单独重新渲染 surface）。

**textureMode A/B —— 单看这两行不能读成「帧率翻倍」**

| `MAP_TEXTURE_MODE` | 采样时长 | 有效帧 | Janky |
| --- | --- | --- | --- |
| `true`（默认 / 定稿） | 10 s（地图在动） | 167 | 19（11.4%） |
| `false`（SurfaceView） | 10 s（地图基本静止） | 75 | 20（26.7%） |

这两次采样**不是受控对照**：`true` 那次每 2 s 喂一次 `geo fix`、相机在跟，`false` 那次几乎没动，
有效帧数（167 vs 75）差的就是「有没有东西要动」，不是纹理模式的成本。所以上表只能说明
**两种模式在 SwiftShader 上都没有失控**，不能说明纹理模式更快。

真正支撑默认开的是 §3 的可观察事实：SurfaceView 是独立合成层，祖先的 alpha/位移到不了它，
转场时地图会硬切。代价（每帧一次纹理拷贝）在模拟器上测不出来，真机上若成为瓶颈，降级路径是
`build.gradle.kts` 的 `MAP_TEXTURE_MODE = false`（本次唯一允许改的那个文件）重新构建。

---

## 6. 参考的开源项目：用了哪些、没采用哪些

都读的是源码（raw.githubusercontent.com / api.github.com），不是看截图：

| 项目 | 读到的东西 | 用法 |
| --- | --- | --- |
| nowinandroid | `TopAppBar.kt` | 采用：`CenterAligned`/普通 `TopAppBar` + 标题 + 单个 action 的形态；跑步页 / 我的页各一个 |
| OpenTracks | `statistics_recording.xml`、`stats_clock_item.xml`、`stats_generic_item.xml` | 采用布局思路：大数字旁边跟单位、标签在下；不采用它的 XML 层级（Compose 直接重画） |
| | RunnerUp（GPL-3.0） | `run.xml` 的指标头行 | 只借「一排两格指标」的排布思路；不采用它的两行标签 + 单位后缀写法（标签带单位正是这次要去掉的），不贴任何代码 |
| FitoTrack（GPL-3.0） | `RecordingScaffold` 的结构、长按结束阈值 2000 ms、状态指示的位置 | 只借结构：地图占剩余高度 + 底部记录面板 + 地图左上角的运行状态胶囊。长按阈值取 800 ms（在 FitoTrack 2000 与 OpenTracks 1000 之间、比平台 400/450 长）。**一行代码都没搬** |
| nowinandroid 的转场 | 已核实：main 已迁到 Navigation 3，没有自定义转场；实际生效的是 NavDisplay 默认 `fadeIn/fadeOut(tween(700))`；预测性返回才用 `spring(1.0, 1600) + scaleOut(0.7)`；adaptive-layout 的 `AnimatedPane` 默认是 `spring(0.8, 380)` + 水平滑动 | **不抄它的 fade(700)**。但它印证了本任务 `spatial()` = stiffness 380 / damping 0.8 的取值，也说明「有方向感的转场 = 弹簧驱动的短距离水平滑」是这个生态里唯一被官方库用过的规格 |

参考模块的许可证：FitoTrack 与 RunnerUp 是 **GPL-3.0**，OpenTracks 是 **Apache-2.0**。
所以前两个只照结构与交互规则重写，一句代码都没贴；OpenTracks 的 XML 只当布局思路看。
nowinandroid 是 Apache-2.0，本次只读了 `TopAppBar.kt` 的形态。

**明确没采用的（及原因）**

| 来源 / 做法 | 为什么不用 |
| --- | --- |
| nowinandroid 的 `NavDisplay` 默认 `fadeIn/fadeOut(tween(700))` | 700 ms 是「整页重进」的时长，写在 tab 和 push 上都慢得能看清；且 tween 无速度承接，连点会顿。方向感全丢——这正是用户说的「不符合前后关系」。改成 spring + 30 dp 短滑后保留其取值所印证的比例（0.8 / 380） |
| nowinandroid 预测性返回的 `scaleOut(0.7)` | 0.7 只在「整页即将消失」的预测性手势里合理；普通 pop 缩到 0.7 像一次抖动 |
| 共享元素转场（`SharedTransitionLayout`） | 跨 tab 的共享元素在两个独立 `NavHost` 之间不可靠；本项目的地图本身是 AndroidView，更没法参与 |
| `animateContentSize` | 跑步页是零滚动红线：底栏一变高，`weight(1f)` 的地图就跟着变，等于每次提示出现都缩一下地图 |
| RunnerUp 的「标签带单位后缀」写法（`距离 (km)`） | 每格挂两个文本节点、标签长度不一，中文下尤其容易挤成两行——这正是 C5 小字审计要删的东西 |
| OpenTracks 的 XML 层级 / `PreferenceFragment` 结构 | 项目是 Compose；只借排布思路，重画 |
| FitoTrack 的 2000 ms 长按阈值 | 跑动中拇指压着按钮两秒不松手，vibration 前没有任何进度反馈会以为是没点到；800 ms + 扫描条是在 FitoTrack(2000) / OpenTracks(1000) / 平台(400/450) 之间取的折中，扫描条负责「我按到了」 |
| 各开源项目的 Snackbar 式提示 | 4 s 一到就没了，而提示恰好落在用户看地图的时候——所以「按住结束」这句改放在控制台上方那 40 dp 槽里，跑一次说一次，6 s 后自己让位（见 §4.6） |
| 数字滚动动画（数字位翻牌） | 跑动中每 100 ms 刷新一次距离，滚动动效会把可读性换掉观赏性；OpenTracks / FitoTrack / RunnerUp 三家都不用 |
| 跑步页顶部的品牌栏 + 版本号 + 「第三方客户端」角标 | 同类应用（三家）在记录页都不出现应用名；这是这次「去 AISlop」的第一项，已删 |

---

## 7. 验收证据

- 单元测试：`./gradlew :app:testDebugUnitTest --offline` → **564 passed / 0 failed**（基线 520）。
  新增 `CampusMotionTest`（六条弹簧的族别、顺序、数值；旧常量已删；长按阈值 800 ms 在平台
  400/450 ms 与 FitoTrack 2000 / OpenTracks 1000 之间）、
  `RunMapViewSourceTest`（textureMode 默认、画布 remember、署名保留）、
  `RunScreenSourceTest` 增补（问题条高度规则、次级槽固定高度、RunHeader/RunStatusPill 不得复活、
  状态胶囊只在 RUNNING/PAUSED 存在、底板接管手势条内边距）。
- 仪器测试：`ANDROID_SERIAL=emulator-5560 ./gradlew :app:connectedDebugAndroidTest --offline`
  → **9/9 通过**（`MainFlowTest` 6 + `TransitionMotionTest` 3）。
  - `MainFlowTest` 里等「进行中 / 已暂停 / 本次已完成」的断言改成了等 `run_state_pill` 出现、
    `run_status_retry` 不存在、`map_veil` 出现、`upload_status` 出现；
    长按从 `longClick()`（Compose 写死 600 ms，已经短于新的 800 ms 阈值）改成
    `down → advanceEventTime(1_200) → up`。
  - `TransitionMotionTest` 是「动画真的存在」的硬证据：`mainClock.autoAdvance = false`，
    测试自己按 16 ms 一帧推进时间，逐帧读真实 composable 的 `boundsInRoot`，断言
    **至少 3 个不同的中间几何值**且**方向单调**（damping 0.8 的过冲允许 2 dp 内的回落）。
    三条：push（新页左缘从 +W/10 收到 0）、tab fade-through（新页宽度从 92% 长到 100%）、
    pop（旧页左缘从 0 推到 +W/10）。一次「切」只会有两个值，这条测试就是用来排除它的。
- 构建：`:app:assembleDebug --offline` 通过；`:app:lintDebug --offline` 60 条警告、0 错误（全为既有代码）。
- 截图（`client/screenshots/`，全部用 `adb exec-out screencap -p` 实拍，720×1480 = 360×740 dp，
  浅色 + 深色各一张）：`44-run-idle`、`45-run-running`、`46-run-paused`、`47-profile`
  （这四张里 `45`/`46` 是真在跑/真暂停，配速 3'56"–4'31" 来自 `adb emu geo fix` 喂的真实点位），
  `50-run-finished`（结束并保存后的结果页）、
  **`53-run-hint`**（跑起来第一秒：控制台上方那行「按住『暂停』可结束本次跑步」，6 s 后消失）、
  **`52-profile-fixed` / `54-profile-dark-fixed`**（学号修好后的我的页，浅色 + 深色）、
  `48-transition-strip.png`（我的 → 跑步记录 push，6 格）、
  `49-motion-frames.png`（我的 → 跑步 tab fade-through，6 格）。

  两张连拍图是在 `settings put global animator_duration_scale 10` 下连拍 45 张 `screencap` 再抽帧的
  （`screenrecord` 在这台 SwiftShader 模拟器上抽不到转场中间帧，所以不靠它）；录完已把 scale 改回 1。
  45 张里第 15–30 帧每帧都不同，`48` 取 15/18/21/24/27/30、`49` 取 15/19/23/27/31/35。
  这两张图能直接看出：push 时新页从右侧滑入、旧页向左退并缩到 0.92；tab 切换时旧页先淡出，
  新页（包括地图——TextureView 让它跟着一起淡）再从 0.92 放大到 1.0。
