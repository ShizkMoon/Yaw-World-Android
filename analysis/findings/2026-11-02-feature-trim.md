# App 收敛到三项功能 — 删除清单（只读分析）

- 日期：2026-11-02
- 范围：**只读**。不删文件、不改代码、不 commit。本文只描述「删什么、改哪行、先删哪个」。
- 入口：`client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt`
- 目标态：App 只剩 ①跑步（定点顺序跑）②绑定/解绑老师 ③个人信息
- 证据行号均为**当前工作区实际内容**（含其他 agent 本轮未提交改动），不是历史印象。

---

## 0. TL;DR

1. 导航图只有 **4 条路由 / 2 个 tab**：`run`、`profile`(我的)、`profile/teacher`、`profile/history`。前三项对应三项功能，**只有 `HISTORY` 必须整条移除**。
2. `Routes.HISTORY` + `HistoryScreen.kt` **仍然存在且完整可用**（316–324 行仍在 NavHost 里），`ProfileScreen.onOpenHistory` 也还在（79/146/458/493 行）。没有被动过。
3. `AboutDiagnosticsActions`（导出诊断/复制到剪贴板）**仍然挂在「关于」对话框里**（ProfileScreen.kt:221–224），是当前**唯一**能读 `DiagnosticsStore`/`LogCollector` 的 UI。它不是上传功能依赖：上传/队列/鉴权只是**写**日志，没有任何业务分支读它。
4. 「个人信息」页当前混进了 5 样不属于个人信息的东西：**本学期成绩卡、跑步记录、关于、诊断出口、退出登录**。其中本学期、退出登录归属**待定**（见 §9），其余三项按移除处理。
5. 删除**不会破坏编译**，前提是按 §8 的 5 个阶段原子提交，并把 §7 的 5 个测试文件同批改掉。**唯一会编译不过的中间态**是「先删 HistoryScreen.kt 再改 ProfileScreen/CampusRunApp」或反之。

---

## 1. 导航全量清单（从 `CampusRunApp.kt` 出发）

`CampusRunApp.kt` 里与导航有关的**全部**结构，一行不漏：

| 结构 | 位置 | 内容 |
| --- | --- | --- |
| `Routes` object | 477–482 | `RUN="run"` / `PROFILE="profile"` / `TEACHER="profile/teacher"` / `HISTORY="profile/history"` |
| `MainTab` enum | 491–499 | `RUN`「跑步」`tab_run`、`PROFILE`「我的」`tab_profile` |
| `NavHost` | 253–261 | `startDestination = Routes.RUN`，4 个 `composable` |
| `composable(Routes.RUN)` | 262–281 | → `RunScreen` |
| `composable(Routes.PROFILE)` | 283–304 | → `ProfileScreen` |
| `composable(Routes.TEACHER)` | 306–314 | → `TeacherScreen` |
| `composable(Routes.HISTORY)` | 316–324 | → `HistoryScreen` |
| `bottomBar` NavigationBar | 178–235 | 遍历 `MainTab.entries`（只有 2 个） |
| `navigateToTab` | 338–372 | tab 点击；`isRootTab` 只认 RUN/PROFILE（456–457） |
| 转场 4 个函数 | 388–446 | 按「root 切换 / push / pop」分派 |
| `OpaquePage` | 468–475 | 每个 destination 的不透明底 |

**跨页跳转一共有 5 条**，全部列在 §2 的表里（tab×2、我的→老师、我的→历史、跑步→我的→老师）。

---

## 2. 主表：每个入口/页面的归属

> 归属三选一：**跑步** / **老师** / **个人信息** / **移除** / **待定**。「基础设施」= 不呈现功能，但删了页面不成立（保留）。

| # | 入口 / 页面 | 归属 | 证据 `file:line` | 依赖风险 |
| --- | --- | --- | --- | --- |
| 1 | `MainTab.RUN`「跑步」tab | 跑步 | CampusRunApp.kt:497、194–217 | 无 |
| 2 | `MainTab.PROFILE`「我的」tab | 个人信息 | CampusRunApp.kt:498、160–164 | 无（但它同时是老师页的唯一入口） |
| 3 | `Routes.RUN` → `RunScreen` | 跑步 | CampusRunApp.kt:262–281 | 无 |
| 4 | `Routes.PROFILE` → `ProfileScreen` | 个人信息（壳） | CampusRunApp.kt:283–304 | 无 |
| 5 | `Routes.TEACHER` → `TeacherScreen` | 老师 | CampusRunApp.kt:306–314、480 | 无；跑步页的「去绑定」也走这里（270–277） |
| 6 | **`Routes.HISTORY` → `HistoryScreen`** | **移除** | CampusRunApp.kt:316–324、481 | **中**：`savedRuns` 只在这里被浏览；`clearSavedRuns`/`retryUpload(id)` 只有它调用。见 §6 |
| 7 | 底部 `NavigationBar` | 基础设施 | CampusRunApp.kt:178–235 | 跑步进行中隐藏（183–219），删 tab 时要保留这套逻辑 |
| 8 | `SnackbarHost` | 基础设施 | CampusRunApp.kt:236–243；`SNACKBAR_BOTTOM_INSET` 489 | `SnackbarInsetTest` 锁 96 dp，别动 |
| 9 | **`files/autologin.json` 自动登录** | **移除（调试面）** | CampusRunApp.kt:90–106 | 低：仅 `BuildConfig.DEBUG`；删掉不影响登录 |
| 10 | 页面转场（fade/shared-axis） | 基础设施 | CampusRunApp.kt:254–261、388–446 | `TransitionMotionTest` 依赖，只改测试里的落地页，不改动画 |
| 11 | `RunTopBar`（校区名 + 状态入口） | 跑步 | RunTopBar.kt:27–53 | 无 |
| 12 | `RunStatusSheet`「跑步状态」 | 跑步（**内容待收敛**） | RunStatus.kt:224–399 | 低。跑法/跑区来源/底图三行是工程诊断口径，见 §9-④ |
| 13 | 其中「重新下载底图」 | 跑步 | RunStatus.kt:282–289 | 低：底图是跑步地图资产，不是设置项 |
| 14 | 其中「切换到当前跑区」 | 跑步 | RunStatus.kt:290–297 | 低 |
| 15 | 其中「重试上传」 | 跑步 | RunStatus.kt:380–393 | **保留**：这是删掉历史页后最后一个手动补传入口 |
| 16 | 问题条 `FloatingStatusStrip` | 跑步 | RunScreen.kt:405–430 | 无 |
| 17 | 状态药丸 `RunStatePill` | 跑步 | RunScreen.kt:262–267 | 无 |
| 18 | 指标面板 `RunMetrics` | 跑步 | RunScreen.kt:291 | 无 |
| 19 | 控制面板 `RunControls` | 跑步 | RunScreen.kt:292–311 | 无 |
| 20 | 「去绑定老师」CTA | 老师 | RunControls.kt:277–280 → CampusRunApp.kt:270–277 | 无 |
| 21 | 结束/放弃对话框 | 跑步 | RunScreen.kt:331–364；RunDialogs.kt | 无 |
| 22 | 定位权限弹窗 + 系统设置跳转 | 跑步前置 | RunScreen.kt:103–141 | 无 |
| 23 | `ProfileTopBar`（「我的」+ 溢出菜单） | 个人信息（壳） | ProfileScreen.kt:240–276 | 菜单里 2 项：关于（移除）/退出登录（待定） |
| 24 | `IdentityPanel`（头像/昵称/学院/年级/校区/学号/uid/刷新） | **个人信息** | ProfileScreen.kt:278–449 | 无。`ProfileIdentity.identityLine/maskUid` 继续用 |
| 25 | `SemesterCard`「本学期」 | **待定** | ProfileScreen.kt:122–137、595–708 | 中：它是**成绩统计**，不是个人信息；见 §9-① |
| 26 | `profile_teacher_row`「我的老师」 | 老师 | ProfileScreen.kt:473–486 | 无 |
| 27 | **`profile_history_row`「跑步记录」** | **移除** | ProfileScreen.kt:488–495；`onOpenHistory` 参数 79/146/458 | **中**：唯一的历史入口；`savedRunCount` 同时被关于对话框复用（221–224） |
| 28 | **`profile_about_row`「关于」** | **移除** | ProfileScreen.kt:497–503；菜单同名项 259–263 | 低：删后 `BuildLabels` 全项目无引用 → 连测试一起删 |
| 29 | `sign_out`「退出登录/退出演示账号」 | **待定** | ProfileScreen.kt:505–511、155–180；菜单 264–269 | 低；见 §9-② |
| 30 | **关于对话框**（版本/渠道/上传说明/诊断按钮） | **移除** | ProfileScreen.kt:182–231 | 中：里面的诊断按钮是唯一日志出口，见 §6 |
| 31 | **`AboutDiagnosticsActions`**（导出诊断/复制） | **移除（有非 UI 依赖，须先读 §6）** | ProfileScreen.kt:221–224；AboutDiagnostics.kt:42–74 | **高**：删它 = 设备上再也拿不到任何日志；但**不**影响上传 |
| 32 | `TeacherScreen`（搜索/绑定/解绑/班级 chip/只读提示） | 老师 | TeacherScreen.kt:78–108（壳）、111–315（内容） | 无 |
| 33 | `LoginScreen`（账号密码/极验/演示入口） | **保留（前置条件，不算第四项）** | LoginScreen.kt:66–276 | 删它三项功能都进不去 |
| 34 | `GeeTestActivity` | 保留（登录依赖） | AndroidManifest.xml:56–60；ui/auth/GeeTestActivity.kt | 无 |
| 35 | `DebugOverrides`（`overrides.json`） | **待定（非 UI 调试面）** | AppContainer.kt:87–88；data/api/DebugOverrides.kt | 低（仅 DEBUG）；见 §9-⑤ |
| 36 | `EndpointProbe`（`probe.json`） | **待定（非 UI 调试面）** | AppContainer.kt:93–95；data/api/EndpointProbe.kt | 低（仅 DEBUG）；见 §9-⑤ |
| 37 | `DiagnosticsStore` + `LogCollector`（环形缓冲 + 全量日志文件） | **待定（数据层）** | CampusRunApplication.kt:29–33 | **高**：被 run/session/upload/api/auth/track 共 9+ 文件写入，见 §6 |
| 38 | `PendingUploadRecovery`（冷启动/断网补传） | **跑步（上传的一部分，保留）** | AppContainer.kt:189–221 | 无。它的 `onRecordsOpened()`（PendingUploadRecovery.kt:48）**当前没有任何调用点**，是历史页留下的孤儿 |
| 39 | `ui/location/LocationViewModel` | **移除（已死代码）** | ui/location/LocationViewModel.kt（全文件） | 仅被 `LocationViewModelTest` 引用；主代码零引用（`CampusLocator` 直接被 `CheckpointRepository.kt:291` 用） |

---

## 3. 「个人信息」页逐项拆解（ProfileScreen.kt 当前内容）

页面当前 = **1 个顶栏 + 3 个列表项**，逐项判定：

| 页面区块 | 行号 | 是不是个人信息 | 处置 |
| --- | --- | --- | --- |
| 头像 + 昵称 + 真实姓名 + uid（脱敏） | 293–323 | 是 | 保留 |
| 学校 · 学院 · 年级 | 327–337 | 是 | 保留 |
| 校区 / 学号 / uid 行 | 397–449 | 是 | 保留 |
| 「刷新资料」 | 375–391 | 是（资料的操作） | 保留 |
| 加载/错误态 | 347–373 | 是 | 保留 |
| **「本学期」成绩卡**（里程/目标/进度/次数/有效次数/平均） | 122–137、595–708 | **不是**：这是成绩统计 | **待定**（§9-①） |
| **「跑步记录」行** | 488–495 | 不是（历史浏览） | 移除 |
| **「关于」行 + 对话框** | 497–503、182–231 | 不是（设置/版本） | 移除 |
| **对话框内诊断两键** | 221–224 | 不是（调试） | 移除（先看 §6） |
| **溢出菜单**（关于 / 退出登录） | 240–276 | 不是（设置/账户） | 关于项移除；菜单只剩一项时建议并入列表行 |
| **「退出登录」行 + 确认框** | 505–511、155–180 | 不是个人信息，但是账户操作 | **待定**（§9-②） |

判定依据：任务只允许三项。个人信息的边界取「**描述我是谁**」（identity + 学期归属由老师绑定体现）；「我跑了多少」属于成绩统计，「版本/渠道/日志」属于工程信息。

---

## 4. 删除清单（文件级）

### 4.1 可直接删（纯 UI，除测试外无生产引用）

| 文件 | 说明 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/ui/profile/HistoryScreen.kt` | 整页 + 三个 `internal` 辅助函数 `uploadBreakdown`(350)、`runCanRetry`(364)、`runFailureReason`(375) |
| `client/app/src/main/java/com/campusrun/client/ui/profile/AboutDiagnostics.kt` | 只有 `ProfileScreen.kt:221` 一个引用 |
| `client/app/src/main/res/xml/file_paths.xml` | 只被 manifest 的 `.diagnostics` provider 引用 |
| `client/app/src/main/java/com/campusrun/client/util/BuildLabels.kt` | 删「关于」后全项目零引用（唯一使用点 ProfileScreen.kt:192–198、500） |

### 4.2 有条件删（先确认 §6 的依赖结论）

| 文件 | 条件 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/diagnostics/DiagnosticsExport.kt` | 仅 `AboutDiagnostics.kt` 使用（write/share/clipboardText）；删后可一并删 manifest 的 `FileProvider`(67–75) 与 `file_paths.xml` |
| `client/app/src/main/java/com/campusrun/client/data/diagnostics/SessionDiagnostics.kt` | 仅 `AboutDiagnostics.kt:132` 与 `DiagnosticsExportContentTest.kt:139` 使用 |

### 4.3 **不要删**（属于跑步，不是额外功能）

`data/run/track/`（落盘）、`data/run/upload/`（上传）、`data/run/session/`（前台服务/恢复）、`data/location/`、`ui/map/`、`ui/run/` 全部；`RunStatus.kt` 的「重试上传」；`PendingUploadRecovery`。

### 4.4 需要改（不整文件删）

| 文件 | 改什么 |
| --- | --- |
| `ui/CampusRunApp.kt` | 删 `import HistoryScreen`(70)、`onOpenHistory` 实参(296–300)、`composable(Routes.HISTORY)`(316–324)、`Routes.HISTORY`(481)、`autologin` 块(90–106)；`ProfileScreen` 调用去掉 `onOpenHistory`/`savedRunCount`(290) |
| `ui/profile/ProfileScreen.kt` | 删 `onOpenHistory` 参数(79)、实参(146)、`ProfileActions` 参数(458)、历史行(488–495)、关于行(497–503)、关于对话框(182–231)、菜单关于项(259–263)；随后清掉不再使用的 import：`BuildConfig`、`BuildLabels`、`UploadCopy`、`StatusPill`、`Icons.Rounded.Info`/`History` |
| `ui/run/RunViewModel.kt` | 删 `clearSavedRuns()`(299–308)、`retryUpload(runId)`(914–950，注意保留 902–903 的无参版本)；`savedRuns`/`recordsError`/`refreshSavedRuns` **暂留**（finishRun 用 + 测试断言），收尾阶段再定 |
| `util/UploadCopy.kt` | 删 `aboutFooter`(52)、`historyRowSubtitle`(64)（`historySummary`(56) 在删除前**就已无生产引用**，只有测试）；`runPill`(75) 在 HistoryScreen 删后无生产引用 |
| `util/Formatters.kt` | `formatRecordTime`(37–46) 只有 HistoryScreen 用，删后成孤儿（无测试） |
| `data/run/upload/PendingUploadRecovery.kt` | `onRecordsOpened()`(48) 无调用点，可删（保留 `onAppStarted`/`onNetworkAvailable`） |
| `AndroidManifest.xml` | 删 provider 66–75（与 §4.2 同批） |
| `ui/location/LocationViewModel.kt` | 死代码，可整文件删（与 §4.1 同性质，单列因为它在另一包） |

---

## 5. 精确引用点（逐条 file:line）

### 5.1 历史页链路（删 `Routes.HISTORY` 时必须一起动的 8 处）

```
ui/CampusRunApp.kt:70        import ...ui.profile.HistoryScreen
ui/CampusRunApp.kt:296-300   onOpenHistory = { navController.navigate(Routes.HISTORY) ... }
ui/CampusRunApp.kt:290       savedRunCount = runStatus.savedRuns.size     ← 若关于也删，这个可一起去
ui/CampusRunApp.kt:316-324   composable(Routes.HISTORY) { ... HistoryScreen(...) }
ui/CampusRunApp.kt:481       const val HISTORY = "profile/history"
ui/profile/ProfileScreen.kt:79    onOpenHistory: () -> Unit,
ui/profile/ProfileScreen.kt:146   onOpenHistory = onOpenHistory,
ui/profile/ProfileScreen.kt:458   onOpenHistory: () -> Unit,      (ProfileActions 形参)
ui/profile/ProfileScreen.kt:493   onClick = onOpenHistory,         (历史行本体 488-495)
```

### 5.2 关于/诊断链路

```
ui/profile/ProfileScreen.kt:84        showAboutDialog 状态
ui/profile/ProfileScreen.kt:97        onOpenAbout = { showAboutDialog = true }   (顶栏)
ui/profile/ProfileScreen.kt:147       onOpenAbout = { showAboutDialog = true }   (列表行)
ui/profile/ProfileScreen.kt:182-231   关于 AlertDialog 整块
ui/profile/ProfileScreen.kt:221-224   AboutDiagnosticsActions(isLive, recordCount = savedRunCount)
ui/profile/ProfileScreen.kt:243       ProfileTopBar(onOpenAbout:)
ui/profile/ProfileScreen.kt:259-263   菜单「关于」
ui/profile/ProfileScreen.kt:459       ProfileActions(onOpenAbout:)
ui/profile/ProfileScreen.kt:497-503   「关于」列表行
ui/profile/ProfileScreen.kt:213       UploadCopy.aboutFooter(isLive)   ← 随对话框一起删
ui/profile/AboutDiagnostics.kt:42-74  AboutDiagnosticsActions 本体
ui/profile/AboutDiagnostics.kt:76-163 exportAndShare / copyDiagnostics / buildExport
```

### 5.3 诊断数据层（若决定连底删，影响面）

```
CampusRunApplication.kt:29-33       install + LogCollector.start   (入口)
data/diagnostics/DiagnosticsStore.kt:94   → LogCollector.mirrorFromStore（两半耦合）
data/diagnostics/DiagnosticsLog.kt:51     → LogCollector.println
data/api/WireLogInterceptor.kt:70,81      写
data/api/ApiClientFactory.kt:27          注释引用
data/run/session/RunSessionController.kt:115,133,144,157,172,205,218,221  写
data/run/upload/RunUploadQueue.kt:278-288 写
data/run/upload/UploadPacketSummary.kt:31 注释引用
data/run/track/TrackStore.kt:240          写
ui/auth/AuthViewModel.kt:62,73,77         写
ui/run/RunViewModel.kt:922-926            写
ui/run/RunScreen.kt:110-118               写
MainActivity.kt:68-72                     写
data/AppContainer.kt:98-103, 228-232      写
```

**结论：`DiagnosticsStore` 是全应用的写日志出口，不是「关于页的附属」。** 删 UI 不会让它们编译失败（`append` 只是被调用），但这些日志将**永远无法导出**。

---

## 6. 非 UI 依赖与风险（不能直接删的部分）

### 6.1 历史记录 → 被谁用

| 依赖 | 现状 | 删历史页后的影响 |
| --- | --- | --- |
| `RunUiState.savedRuns` | 由 `refreshSavedRuns()` 填充（RunViewModel.kt:263–280），`finishRun` 后刷新（860/864） | **无功能影响**：只是没人显示。测试 `RunViewModelTest` 仍有 5 处断言（121/813/856/1456–1458） |
| `TrackStore.read()` | 落盘记录的唯一读取口 | **保留**：上传队列 `contextFor`、`PendingUploadRecovery` 都直接读 store，不经过 UI |
| `clearSavedRuns()` | 只有 HistoryScreen.kt:212 调用 | 删后成为死方法；**清理本地记录的能力随之消失**（这是产品决策，不是编译问题） |
| `retryUpload(runId)` | 只有 HistoryScreen.kt:160 调用 | 删后死方法；**单条历史补传只剩**「跑步状态」sheet 的 `sheet_upload_retry`（仅作用于 `lastRun`，RunStatus.kt:380–393） |
| `PendingUploadRecovery.onRecordsOpened()` | **删历史页之前就已无调用点** | 无变化；冷启动(`AppContainer.kt:204`)与断网(`:221`)补传照常 |
| `formatRecordTime` / `UploadCopy.runPill` / `uploadBreakdown` | 仅历史页 | 删后成孤儿，不影响编译 |

**一句话**：跑完落盘 + 上传 + 冷启动/断网补传，全部不经过历史页；删历史页只损失「浏览/清空/按条手动补传」这三件 UI 能力。

### 6.2 日志导出 → 被谁用

- **上传链路不依赖导出**：`RunUploadQueue`/`RunUploadRepository`/`HttpRunUploadGateway` 的每个分支只看 `UploadResult`，`DiagnosticsStore.append` 是旁路写入，返回值被丢弃（`runCatching`）。
- **诊断页不依赖上传**：`AboutDiagnostics` 反过来读 `RunSessions.current()`、`DiagnosticsStore.snapshot()`、`LogCollector.tail()` 并 `FileProvider.share`。
- 所以：**删 AboutDiagnostics 只删「读」，不删「写」**；`DiagnosticsStore`/`LogCollector` 可原样保留（继续给 crash 与现场排障留证），也可整层删掉（那会连带删 §5.3 的 13 个写入点与 4 个测试文件）。
- **风险要点**：当前 2026-10-31 那类「上传失败无法取证」的现场能力，唯一出口就是这两个按钮。删之前需要明确「以后排障靠 adb / 另一条渠道」。

### 6.3 「关于」版本信息

`BuildLabels` 只有「关于」用。删关于 → `BuildLabels.kt` + `BuildLabelsTest.kt` 一起删；`UploadCopy.aboutFooter` 同时死掉。

### 6.4 「本学期」成绩卡

数据来自 `ProfileSnapshot.semester`（`ProfileRepository.kt:66` 起），`DemoProfileRepository` 还会读 `trackStore` 现算（`ProfileRepository.kt:503–515`）。删这张卡**不会**删掉仓库层（`RemoteProfileRepository` 同一个 `load()` 里取 user + semester）；若删，`ProfileSnapshot.semester/semesterError`、`SemesterSummary`、`SemesterSummaryTest` 需要一并收口——**这已经在改数据层，不属于"删 UI 入口"**，所以列为待定。

---

## 7. 受影响测试（删了会编译不过 / 断言失效）

| 测试文件 | 影响 | 处理 |
| --- | --- | --- |
| `client/app/src/test/java/com/campusrun/client/ui/profile/HistorySummaryTest.kt` | **整个文件**测的是 `HistoryScreen.kt` 里的 `uploadBreakdown/runCanRetry/runFailureReason` | 随文件删除 |
| `client/app/src/test/java/com/campusrun/client/util/UploadCopyTest.kt` | `theHistorySummaryIsChannelAware`(14–17)、`theProfileRowAndAboutFooterAreChannelAware`(19–25)、`theHistoryPillFollowsTheSameFiveRules…`(64–82)、`thePillNeverClaims…`(84–91)、`onlyTheDemoWording`(105–112)，以及私有 helper `pill`(93–103) | 删这 5 个用例 + helper，保留 `everyFinishedStatusLineFitsOnOneLine` / `eachFinishedStatusSaysWhatActuallyHappened` 等 `STATUS_*` 用例 |
| `client/app/src/test/java/com/campusrun/client/util/BuildLabelsTest.kt` | 依赖被删的 `BuildLabels` | 随文件删除 |
| `client/app/src/androidTest/java/com/campusrun/client/MainFlowTest.kt` | `runCanStartPauseResumeFinishAndReset` 末尾 214–229 行整段走 `profile_history_row` → `history_screen` → `history_back` | 删除 214–229；`demoLoginRevealsExactlyTwoTabs`(88–98) 不受影响（仍 2 个 tab） |
| `client/app/src/androidTest/java/com/campusrun/client/TransitionMotionTest.kt` | `aPushSlidesTheNewPageInFromTheRight`(50–96)、`aPopSendsTheChildOutToTheRight`(134–~182) 用历史页当 push/pop 样本；`aTabSwitchGrows…`(102–128) 只用两个 tab，不受影响 | **改指向老师页**：`profile_history_row`→`profile_teacher_row`，`history_screen`→`teacher_screen`，`history_back`→`teacher_back`（老师页仍在，语义不变） |
| `client/app/src/test/java/com/campusrun/client/data/diagnostics/DiagnosticsExportContentTest.kt` | 只有连数据层一起删时才受影响 | 阶段 3 决定 |
| `client/app/src/test/java/com/campusrun/client/data/diagnostics/{DiagnosticsLogTest,LogCollectorTest,DiagnosticsStoreTest}.kt` | 只测写入侧，删 UI 不受影响 | 保留 |
| `client/app/src/test/java/com/campusrun/client/ui/run/RunScreenSourceTest.kt` | 148–167 行断言 `CampusRunApp.kt` 含 `windowInsetsBottomHeight(WindowInsets.navigationBars)` | **不要动**这段 shell 逻辑，测试保持绿 |
| `client/app/src/test/java/com/campusrun/client/ui/SnackbarInsetTest.kt` | 锁 96 dp | 不动 |
| `client/app/src/test/java/com/campusrun/client/ui/LocationViewModelTest.kt`（实际路径 `ui/location/`） | 若删 `LocationViewModel` 则必须删 | 收尾阶段 |
| `client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt` | 121/344/813/856/1456–1458 断言 `savedRuns` | 只要保留 `RunUiState.savedRuns` 就不受影响 |

---

## 8. 执行顺序（每阶段一个原子提交，编译/单测全绿再进下一阶段）

> 校验命令（每个阶段结束跑一次）：
> `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`
> androidTest 涉及的两个文件在阶段 1 同步改，想跑就 `:app:connectedDebugAndroidTest`。

### 阶段 0 — 基线
只读：记录 `./gradlew :app:testDebugUnitTest` 当前是否全绿，作为后续对比。**不改任何文件。**

### 阶段 1 — 砍历史页（一次性 5 个文件 + 3 个测试）
顺序**无所谓**，但必须**同批**，否则 `ProfileScreen` 已有的 `onOpenHistory` 会指向不存在的 import/route：

1. `ui/profile/ProfileScreen.kt`：删 79 / 146 / 458 / 488–495（历史行）
2. `ui/CampusRunApp.kt`：删 70 / 296–300 / 316–324 / 481
3. 删 `ui/profile/HistoryScreen.kt`
4. 测试：删 `HistorySummaryTest.kt`；删 `MainFlowTest.kt` 214–229；把 `TransitionMotionTest.kt` 两处 push/pop 样本换成老师页；删 `UploadCopyTest.kt` 的 5 个用例 + `pill` helper

**此阶段后**：`savedRuns`/`clearSavedRuns`/`retryUpload(id)` 变死代码但**仍可编译**（Kotlin 不报未使用 public 函数）。

### 阶段 2 — 砍「关于」+ 诊断 UI
1. `ui/profile/ProfileScreen.kt`：删 84 / 97 / 147 / 182–231 / 259–263 / 459 / 497–503，以及随之不用的 import（`BuildConfig`/`BuildLabels`/`UploadCopy`/`StatusPill`/`Info`/`History`）
2. 删 `ui/profile/AboutDiagnostics.kt`
3. 删 `util/BuildLabels.kt` + `test/.../BuildLabelsTest.kt`
4. `util/UploadCopy.kt`：删 `aboutFooter`、`historyRowSubtitle`（配 `UploadCopyTest` 已删用例）
5. 若溢出菜单只剩「退出登录」一项：把该行并入 `ProfileActions` 列表（`sign_out` 行 505–511 已在，直接删菜单即可），或整块删 `ProfileTopBar` 的 `actions`（保留标题）
6. **`DiagnosticsStore` / `LogCollector` 不动**——它们仍被跑步/上传/鉴权写

**此阶段后**：`ProfileScreen` 的 `savedRunCount` 只服务已删的 `AboutDiagnosticsActions`，可一并删参数（`CampusRunApp.kt:290`）——建议在这一阶段顺手做掉。

### 阶段 3（可选，需要产品拍板）— 砍诊断数据层
只有在明确「设备上不再提供任何日志导出」时执行：
1. 删 `data/diagnostics/DiagnosticsExport.kt`、`SessionDiagnostics.kt`
2. 删 `AndroidManifest.xml:66–75` 的 provider、`res/xml/file_paths.xml`
3. 删 `DiagnosticsExportContentTest.kt`
4. **保留** `DiagnosticsStore`/`DiagnosticsLog`/`LogCollector`（§5.3 的 13 个写入点太多，单独一个任务处理）
   —— 或作为阶段 3b：连写入侧一起拆，改动面见 §5.3，**不建议**与本次收收敛混做。

### 阶段 4 — 收尾死代码
1. `RunViewModel.kt`：删 `clearSavedRuns()`(299–308)、`retryUpload(runId)`(914–950)；若确认不需要任何 UI 消费 `savedRuns`，再删字段 101 + `recordsError` 111 + `observeRecordsHealth`(288–297)，并同步 `RunViewModelTest` 的 5 处断言
2. `util/UploadCopy.kt`：删 `runPill`；`util/Formatters.kt`：删 `formatRecordTime`
3. `data/run/upload/PendingUploadRecovery.kt`：删 `onRecordsOpened()`(48)
4. 删 `ui/location/LocationViewModel.kt` + `ui/location/LocationViewModelTest.kt`（先 `./gradlew compileDebugKotlin` 确认零引用）

### 阶段 5 — 调试面（待定项定案后）
`CampusRunApp.kt:90–106` autologin、`DebugOverrides`、`EndpointProbe`：三处都是 DEBUG-only 的文件驱动开关，不影响发布包；按本任务口径「调试面板移除」可删，但它们是目前唯一不改 APK 就能改请求头/做端点探测的手段（§9-⑤）。

### 为什么不能反着来
- 先删 `HistoryScreen.kt` 后改 `ProfileScreen`：`CampusRunApp.kt:70` 的 import 立刻红。
- 先删 `BuildLabels.kt` 后改关于对话框：`ProfileScreen.kt:192/500` 红。
- 先删 `AboutDiagnostics.kt` 后删关于对话框：`ProfileScreen.kt:221` 红。
- 删 manifest provider 却留着 `AboutDiagnostics.kt`：运行时 `IllegalArgumentException: Failed to find configured root`（编译过、崩溃在后）。

---

## 9. 待定项（归属不确定，需协调者/产品拍板）

| # | 项 | 为什么待定 | 建议 |
| --- | --- | --- | --- |
| ① | 「本学期」成绩卡 | 既不是个人信息，也不是三项之一；但它是**唯一的成绩反馈**，且数据层与个人信息同源（一次 `load()`） | 若严格按三项 → 移除；若「个人信息」含学业概览 → 保留。**删 UI 简单，数据层别动** |
| ② | 「退出登录 / 退出演示账号」 | 不在三项里，但删了就没有切换账号的入口（登录前无法到达） | 建议**保留**：账户操作属于「个人信息」的自然延伸，不构成第四项功能 |
| ③ | 「跑步状态」sheet 的技术行（跑法 `policy=`、跑区来源链、底图统计） | 是工程诊断口径，但服务跑步（底图下载/切换跑区） | 建议保留页面、**收敛文案**（删 `policy=` 等原始字段），不整页删 |
| ④ | `DiagnosticsStore`/`LogCollector` 写入侧 | 见 §6.2：删了就没有任何现场取证 | 建议**保留数据层、只删导出 UI**，并由协调者记录「以后靠 adb」 |
| ⑤ | `DebugOverrides` / `EndpointProbe` / `autologin.json` | 不是 UI 面板，是文件驱动调试开关；是本项目当前做接口验证的主力工具 | 建议**保留在 DEBUG 构建**（release 已不装载 `DebugOverrides`，`EndpointProbe` 自带 `BuildConfig.DEBUG` 门禁） |
| ⑥ | 「清空本机记录」能力 | 只存在于历史页；删除后用户无法清理本地轨迹 | 若要保留该能力，需在「跑步状态」或个人信息页另设入口——那就变成新 UI，需另行决定 |

---

## 10. 收敛后的目标结构（供复核）

```
Routes: run | profile | profile/teacher
MainTab: 跑步 | 我的

跑步:  RunTopBar / 地图 / 指标 / 控制 / 结束·放弃 / 状态sheet(重试上传) / 权限前置
老师:  profile_teacher_row → TeacherScreen（搜索·绑定·解绑·班级）
个人信息: 顶栏 + IdentityPanel + [本学期(待定)] + 我的老师 + [退出登录(待定)]
删除:  HISTORY 路由 / HistoryScreen / 跑步记录行 / 关于行+对话框 / AboutDiagnostics / BuildLabels
保留(非UI): TrackStore 落盘 · RunUploadQueue 上传 · PendingUploadRecovery 补传 · DiagnosticsStore 写日志
```
