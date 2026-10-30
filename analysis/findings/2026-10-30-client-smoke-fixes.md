# 2026-10-30 冒烟问题修复（客户端）

输入：`analysis/findings/2026-10-30-client-smoke.md` §4 的 7 条问题。
方式：TDD —— 先加会失败的测试（编译红或断言红），再改实现，逐条跑到绿。

约束遵守情况：

- 未改 `data/api/EndpointProbe.kt`（mtime 仍是 03:30，本次会话之前）。
- 未碰真机 `0586D49041A00540`、未起模拟器、未装 APK；只跑 `:app:testDebugUnitTest`，
  另加一次 `:app:assembleDebug` 确认 `main` 源码（含 Compose 界面）能编过。
- 未引入新依赖（持久化用 SharedPreferences + 已有 Gson）。
- 未改 `docs/`、未改输入报告、未 git commit。

---

## 1. 逐条对照

### 问题 1（高）无定位也能开始且全程不提示 —— 已修

改动：

- `ui/run/RunViewModel.kt:182` `startRun()`：开始前门禁。
  - 权限未授予（`_uiState.permission` 为 `NOT_REQUESTED` 时直接问 provider，`LocationProvider.kt:130 hasPermission()`）→
    发事件 `还没有定位权限，先允许定位再开始`，不开始。
  - `LocationState.ServiceDisabled`（系统定位关）→ 发 `系统定位是关的，先打开系统定位再开始`，不开始。
  - 仍在 `Acquiring` 时**允许开始**（人走到室外会拿到信号），由下面的紧凑提示兜底。
  - 理由：只有「明确拿不到定位」才拦；否则会把「在校门口等 GPS」这种正常情况也拒掉。
- `ui/run/RunViewModel.kt:241` `ensureLocationUpdates()` + `ui/run/RunScreen.kt` 的 `LifecycleResumeEffect`：
  现在 IDLE 页也订阅定位。否则门禁要求「有 fix 才能开始」，而 fix 只会在跑步时产生 —— 死锁。
- `ui/run/RunScreen.kt:179`：定位门卡从 `status == IDLE` 放宽到 `status != FINISHED`；
  跑步中以 `compact` 形态显示 `location_gate_compact`（「正在等待 GPS 信号 / 这一段暂时没有记录轨迹」），
  有 fix 时不显示，避免正常跑步被常驻卡片占位。
- `ui/run/RunScreen.kt:532`：`开始定点跑` 在 `canAcquireLocation()` 为假时禁用，并在按钮下给
  `no_location_hint`（`RunScreen.kt:545`）说明原因；卡片上仍有「允许定位 / 打开系统设置」动作。
- 结束提示：`RunViewModel.kt:387 savedMessage()` 与 `RunScreen.kt:616 no_location_result` ——
  轨迹为空时结果卡写「本次没有定位：0.00 km 是因为整段没有有效 GPS 轨迹」，保存提示改为
  `本次没有定位，记录 0.00 km 已保存在本机`；只有模拟位置时另有一句。结束对话框也加了「本次没有定位，轨迹是空的。」
- 跑步中掉定位：`RunViewModel.kt:367 onLocationLost()`（经 `onLocationChange`，`:357`）清掉精度并发一次提示。

对应测试（`ui/run/RunViewModelTest.kt`）：

- `startRunIsRefusedWithoutLocationPermissionAndSaysSo` —— 无权限时 `startRun()` 被拒、`source.started == 0`、
  事件恰为 `还没有定位权限，先允许定位再开始`。
- `startRunIsRefusedWhileTheSystemLocationToggleIsOff` —— 系统开关关闭时被拒、事件为
  `系统定位是关的，先打开系统定位再开始`。
- `startRunWhileStillAcquiringIsAllowedButWaitsForTheFirstFix` —— 仍在 `Acquiring` 时能开始，结束时
  保存提示是「本次没有定位，记录 0.00 km 已保存在本机」。
- `savedMessageExplainsAnEmptyTrack` —— 三种提示文案。
- `losingLocationMidRunClearsAccuracyAndWarnsOnce` —— 跑步中掉定位：`ServiceDisabled`、精度清空、只提示一次。
- `grantingPermissionOnTheFlyStartsListeningWithoutAResume` —— 授权回调立刻开始订阅（否则门卡滞留在「需要定位权限」）。

### 问题 2（中）定位关闭时残留 ±5 m —— 已修

改动：

- `ui/run/RunViewModel.kt:319 resetToIdle()`：`accuracyMeters = null`，同时清 `mockFix/usedMockFix`
  （模拟位置横幅原本也会在复位后残留）。
- `ui/run/RunViewModel.kt:253 pauseRun()`：暂停时也清精度（暂停没有 live fix）。
- `data/location/LocationProvider.kt:100 recheck()`：**不打断**当前订阅地重读权限与系统定位开关；
  `ui/run/RunViewModel.kt:241 ensureLocationUpdates()` 在 RUNNING 时走 `recheck()`，其余状态走 `start()`。
  挂载点在 `RunScreen` 的 `LifecycleResumeEffect`，所以从系统设置回到 app 会立刻出现「系统定位是关的」卡片。
- minSdk 26：没有用 `registerLocationEnabledCallback`（API 28+），统一走 onResume 重读，26/27 行为一致。

对应测试：

- `RunViewModelTest.resetToIdleDropsTheAccuracyOfTheRunThatJustEnded` —— 跑出 `±8 m` 后复位 → `accuracyMeters == null`。
- `RunViewModelTest.losingLocationMidRunClearsAccuracyAndWarnsOnce`。
- `LocationProviderTest.recheckNoticesTheToggleWentOffMidRunWithoutReRegistering` —— 开关关掉后 `recheck()`
  → `ServiceDisabled` 且 `source.started == 1`（没重复注册）。
- `LocationProviderTest.recheckKeepsALiveSubscriptionWhenNothingChanged`、
  `LocationProviderTest.recheckStartsWhenUpdatesWereNotRunning`。

### 问题 3（高）老师绑定重启即丢 —— 已修

改动：

- `data/teacher/SelectedTeacherStore.kt:17` 新增 `TeacherBindingStorage` 接口（read/write/clear），
  `:29 PreferencesTeacherBindingStorage` 用 `SharedPreferences("teacher_binding")` 存一条 JSON。
- `SelectedTeacherStore.kt:58`：构造时从 storage 读回（坏 JSON / 缺字段当作未绑定）；
  `:65 select()` 与 `:70 clear()` 写透 —— 落盘失败不抛，只保内存值。
- 无 storage 参数的构造仍走纯内存（现有单测不动）。
- `data/AppContainer.kt:100`：`SelectedTeacherStore(PreferencesTeacherBindingStorage(appContext))`。

对应测试（`data/teacher/SelectedTeacherStoreTest.kt`）：

- `selectionSurvivesANewStoreInstanceOverTheSameStorage` —— 落盘后新实例读回 id/name/teacherMid/tags/isBound。
- `clearRemovesThePersistedBinding` —— `clear()` 后新实例读回为空。
- `corruptPersistedJsonReadsAsUnboundInsteadOfCrashing`。
- `storeWithoutStorageStillWorksInMemory`。

### 问题 4（中）「我的」里程不刷新 —— 已修

改动：

- `data/run/track/TrackStore.kt:49`：`RunTrackStore` 新增 `val changes: StateFlow<Int>`；
  `:68 append()` / `:75 clear()` 成功后自增。
- `data/profile/ProfileViewModel.kt:36`：`runsChanged.drop(1).collect { refresh() }`，不轮询；
  `drop(1)` 保证不会把初值当成一次额外刷新。
- `ProfileViewModel.factory` 传入 `container.trackStore.changes`。

对应测试（`data/profile/ProfileViewModelTest.kt`）：

- `runsChangedSignalTriggersAReload` —— 信号 +1 后 `load()` 次数 1→2，页面拿到新的 km/次数。
- `idleProfileDoesNotReloadOnItsOwn` —— 推进 10 分钟虚拟时间，装载次数仍为 1（证明确实没有轮询）。

### 问题 5（低）老师列表首屏裁切 —— 已修

改动：`ui/teacher/TeacherScreen.kt:80` 取 `WindowInsets.navigationBars` 的底部 inset，
`:89` 把它加到 `LazyColumn` 的 `contentPadding.bottom`（两种状态都加，绑定栏存在时同样叠加）。

未验证说明：这是布局改动，本机只做单元测试，没有截图/真机确认裁切是否消失——按任务约束，
这一条要等下一轮冒烟（`uiautomator dump` 里 `间歇跑` 标签应恢复 ~42 px 高）才能判定。
账面依据：导航栏起点是 2127 px，卡片标签被压到 10 px，吻合「列表底边被导航栏覆盖」的成因。

对应测试：无。这是纯 Compose 布局常量，JVM 单测覆盖不到（没有 Robolectric/截图测试，
且不许新增依赖）。

### 问题 6（中）x86_64 缺 libnetseckit —— 按要求只做两件事

改动：

- `data/api/NeteaseCipher.kt:113 nativeLibraryInstalled()` + `:72`：初始化前先看平台解包出来的
  `nativeLibraryDir` 有没有 `*netseckit*`；没有就直接
  `Log.w(TAG, missingLibraryMessage(Build.SUPPORTED_ABIS))`（`:121`，含 ABIs、`headerSign disabled`、
  `Live mode unavailable on this ABI`），不再等 `InvocationTargetException` 堆栈。
  仍会因打包了但加载失败（错 ABI/被裁）抛 `UnsatisfiedLinkError` 的路径，`:99` 同样打一行人能读的 `Log.w`。
- `build-with-sdk.sh:63`：合并 SDK dex **之前**检测 APK 里 `lib/*/libnetseckit-*.so`。
  一个都没有 → 打「Live mode is unavailable on every ABI of this build」；
  有但缺 arm/x86 某一档 → 打印实际 ABI 列表并点名缺的 ABI（例：`no libnetseckit for x86,x86_64`）。
- **没有**给 x86_64 造任何假白盒。

对应测试：`data/api/NeteaseCipherLogTest.kt` `missingLibraryMessageNamesTheLibraryTheAbisAndTheConsequence`。
`build-with-sdk.sh` 的两条分支已用 bash 对现有 `build/sdk-out/base.apk` 实跑过：
`whitebox native lib ABIs: arm64-v8a,armeabi-v7a` + `note: no libnetseckit for x86,x86_64; Live mode is unavailable on those ABIs`；
空列表时走 warning 分支。`bash -n` 语法通过。

### 问题 7（低）版本号 `0.2.0-live-debug` —— 已修

改动：

- 新增 `util/BuildLabels.kt`：`version()` 去掉 `-*` 后缀（`:17`），`buildType()` 返回 debug/release（`:23`），
  `footer()`（`:26`）拼成 `定点跑 0.2.0 · debug · 本地演示 · 轨迹只保存在本机`。
- `ui/profile/ProfileScreen.kt:227` 改用 `BuildLabels.footer(...)`。
- 「live/debug 一眼分辨」：顶栏 `Live`/`本地演示` 徽章保留，页脚另外显式写出 `debug`/`release` 与
  `Live 接口`/`本地演示`，两件事不再糊在一个字符串里。

对应测试：`util/BuildLabelsTest.kt`（3 个）—— 断言页脚精确文案，并断言 `0.2.0-live-debug` 不再出现。

---

## 2. 测试结果

```
$ cd client && ./gradlew :app:testDebugUnitTest --rerun
BUILD SUCCESSFUL
classes=29  tests=191  failures=0  errors=0  skipped=0
```

- 基线（改动前）：`tests=171 failures=0`。
- 现在：`191`，全部通过；新增/改写覆盖见上表。
- 被改写（不是删除）的旧测试：`RunViewModelTest.permissionDeniedKeepsTheRunIdleAndExposesTheState`
  原来的断言是「无权限也能 `startRun()`，只是不注册 provider」—— 这正是问题 1，改成
  `startRunIsRefusedWithoutLocationPermissionAndSaysSo`。
  另外三个旧测试（`mockFixes…`、`zoneFailure…`、`runTracksGps…`）在开始前补了 `onPermissionResult/ensureLocationUpdates`，
  以适配新的门禁，断言未放宽。
- 为验证 `main` 源集（含 Compose UI 改动）能编译，另跑过一次 `./gradlew :app:assembleDebug` → `EXIT=0`。
  **没有**用它出包、没有安装。

中途排障记录（不粉饰）：

- 首次全量跑挂住。原因是我新写的两个测试让 ticker 一直跑，`runTest` 会把它排空到死循环；
  改测试在末尾 `pauseRun()` 后恢复。这是测试写法问题，不是产品缺陷。
- 期间还有三次断言红，都是我的新测试假设过强，已改：
  门禁拿 `_uiState.permission`（初始 `NOT_REQUESTED`）当权限真相，与真实平台的权限不一致 → 门禁改为
  在 `NOT_REQUESTED` 时问 provider；以及两处「无 fix 也能开始」的旧前提。

## 3. 改动文件

`git status --short client/` 只有一行 `?? client/`（整个 `client/` 尚未入库，本轮之前就是未跟踪状态），
所以无可对比的逐文件 diff 状态；以下按 mtime 列出本轮改动的文件：

```
client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt
client/app/src/main/java/com/campusrun/client/data/AppContainer.kt
client/app/src/main/java/com/campusrun/client/data/location/LocationProvider.kt
client/app/src/main/java/com/campusrun/client/data/profile/ProfileViewModel.kt
client/app/src/main/java/com/campusrun/client/data/run/track/TrackStore.kt
client/app/src/main/java/com/campusrun/client/data/teacher/SelectedTeacherStore.kt
client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt
client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt
client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt
client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt
client/app/src/main/java/com/campusrun/client/util/BuildLabels.kt            (新增)
client/app/src/test/java/com/campusrun/client/data/api/NeteaseCipherLogTest.kt        (新增)
client/app/src/test/java/com/campusrun/client/data/profile/ProfileViewModelTest.kt    (新增)
client/app/src/test/java/com/campusrun/client/data/teacher/SelectedTeacherStoreTest.kt(新增)
client/app/src/test/java/com/campusrun/client/ui/location/LocationProviderTest.kt  (改)
client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt           (改)
client/app/src/test/java/com/campusrun/client/util/BuildLabelsTest.kt       (新增)
client/build-with-sdk.sh                                                   (改)
```

（`ui/CampusRunApp.kt` mtime 落在本轮之前，本轮未改它；`data/api/EndpointProbe.kt` 未触碰。）

## 4. 没修 / 需要下一轮验证的

- **问题 5 的界面效果未实测**：只改了 inset，需下一轮冒烟用 `uiautomator dump` 确认标签高度恢复。
- **问题 6 的 Live 行为未实测**：x86_64 上本就不可用；arm 真机的 `headerSign` 是否正常仍待测。
- 未做的额外加固（不在任务范围，列出以免误认为已覆盖）：跑步中途掉权限/关定位的恢复（重新打开后是否自动接续记录）
  只验证了「状态正确、提示一次」，没有做「自动重新注册 provider」之外的端到端验证；
  另外 `RunScreen` 的紧凑门卡与 `MetricsCard` 的「定位精度 —」在无 fix 时是重复信息，下一轮冒烟可看观感是否要合并。
