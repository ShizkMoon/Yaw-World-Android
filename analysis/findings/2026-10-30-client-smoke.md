# 2026-10-30 客户端真机冒烟（emulator-5556，x86_64 AVD）

角色：冒烟测试，只验证、不改产品代码。设备固定 `emulator-5556`（Android 16 / x86_64，1080x2400 @420dpi），
真机 `0586D49041A00540` 全程未触碰（所有 adb 命令都带 `-s emulator-5556`）。

结论：**Demo 模式三页在真机上可交互、无崩溃（FATAL = 0），但发现 7 个真实缺陷**：
无定位时开始跑步不提示；定位关闭时反而显示假的 `±5 m` 精度；老师绑定不持久；
重启后「我的」本学期里程/次数不刷新；含易盾 SDK 的 APK 在 x86_64 上白盒不可用（`libnetseckit` 只有 arm 版）；
老师列表首屏裁切；版本号串成 `0.2.0-live-debug`。

---

## 1. 构建

```
$ cd client && ./build-with-sdk.sh assembleDebug
note: SPORTS_WORLD_API_BASE_URL not set, building demo-mode APK
sdk dex added as classes16.dex
APK: /home/shizuku/Repo/sports-world-campus-analysis/client/build/sdk-out/app-debug-sdk.apk
$ echo $?
0
```

- 产物 25,989,984 B，`classes16.dex` = 9,690,004 B（= `analysis/dump/netease-sdk.dex` 原大小）。
- 签名 `apksigner verify --print-certs` 通过：`CN=Android Debug`，V3 证书 SHA-256 `9a731b33958bfb9f2d647239e9f1f2b3611c4a84f75f148c3ae5e4f06412f1f7`。
- **sha256**：`5b5313b44520f285c071c5327b5e275b2baaec36c09de21f003aa8be6d4ac7de`
- 安装：`adb -s emulator-5556 install -r -t build/sdk-out/app-debug-sdk.apk` → `Success`；
  `dumpsys package`：`versionName=0.2.0-live-debug`，`lastUpdateTime=2026-10-30 05:32:40`。

## 2. 起点

安装后先 `am force-stop` + `pm clear` 做一次真正的冷启动（清掉上一版 APK 的 SharedPreferences）。
冷启动落的是**登录/落地页**，页面写明「未配置 API Base URL。这里不会发送账号或密码，也不会把演示数据当作真实登录。」，点「进入演示模式」进主界面。
之后逐页验证。全程 `topResumedActivity` 都是：

```
topResumedActivity=ActivityRecord{... com.campusrun.client.debug/com.campusrun.client.MainActivity t81}
```

---

## 3. 每页检查表

| # | 检查项 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 冷启动后前台是本 app | 通过 | `dumpsys activity activities \| grep topResumedActivity` 全程命中 MainActivity。注意 Android 16 上 `dumpsys activity activities` 已没有 `mResumedActivity` 字段，等价字段是 `topResumedActivity`（另有 `mFocusedApp`），任务书里的 grep 关键词在这版系统上会空返回 |
| 2 | logcat FATAL EXCEPTION | 通过 | `logcat -d \| grep -c "FATAL EXCEPTION"` = 0；`E AndroidRuntime` = 0（全量 9075 行） |
| 3 | 三页 tab 标题存在 | 通过 | uiautomator：`跑步` / `老师` / `我的` 三个可点 View 均在底部导航 |
| 4 | 跑步页关键控件 | 通过 | `开始定点跑`（可点，bounds 84,1821–996,1958）、`暂停`、`结束`、`完成`、`已用时长`、`距离 (km)`、`当前配速`、`已通过点位`、`定位精度`、`本机记录` |
| 5 | 老师页空态/列表 | 通过 | 未绑定时 `还没有绑定老师`；列表 6 位老师：林知夏/周衍/宋青/何川/顾南/罗文（各含职称、院系、标签）；搜索无结果时 `没有找到匹配的老师` + `换个姓名或院系试试。` |
| 6 | 我的页昵称/学号/学期里程 | 通过（"学号"槽位即「2024 级 · 计算机学院」） | 首次进入：`陈屿`、`江城大学`、`2024 级 · 计算机学院`、`本学期 0.0 / 目标 60 km`、`跑步次数 0`、`有效次数 —`；跑过 5 次后：`0.1 km`、`跑步次数 5`、`平均 0.01 km` |
| 7 | 三页非白屏/黑屏（像素统计） | 通过 | 见 §4，背景占比 33%–57%，其余为卡片/文字/地图/色块，不是纯色 |
| 8 | 跑步：开始/计时/距离 | 通过（见问题 1 的前提） | 计时 `00:00 → 00:54 → 01:23` 连续增长；注入定位后距离 `0.06 km`、精度 `±5 m`、`下一个：东门集合点 · 232 m` |
| 9 | 跑步：无 GPS 时给出明确提示 | **不通过** | 见问题 1 |
| 10 | 跑步：打卡点判定 | 通过 | 注入至打卡点时 `已通过点位 0/3 → 1/3`，`下一个：图书馆北侧 · 688 m` |
| 11 | 跑步：结束时落本机、重启后还在 | 通过 | `shared_prefs/local_run_tracks.xml` 有记录；`am force-stop` + 冷启动后本机记录仍在 |
| 12 | 老师页无 token 显示登录/空态 | 通过 | 冷启动停在登录页，可进 Demo；老师页在未绑定态显示 `还没有绑定老师`，未崩溃 |
| 13 | 我的页无 token 显示登录/空态 | 通过 | 冷启动登录页；`退出演示账号` 回到落地页，本机记录保留 |
| 14 | 深色模式 | 通过 | `cmd uimode night yes` 后 `Night mode: yes`，三页无 <3:1 正文对比 |
| 15 | 浅色模式 | 通过（配色）/ 见问题 5 | `cmd uimode night no` 后三页正文无 <3:1；老师列表第 4 张卡片标签在列表底边被裁切，见问题 5 |
| 16 | 白底白字（两种主题） | 未发现 | 见 §4 对比度算法结果 |

### 交互细节

- **老师绑定**：点林知夏 → 底部确认栏 `待绑定 · 林知夏` → `绑定` → `已绑定 林知夏 老师`；跑步页副标题同步变为 `陈屿 · 林知夏 老师`，「我的」变成 `已绑定`。解绑：二次确认 `解绑老师？` → `解绑` → `还没有绑定老师`。
- **搜索**：输入 `zzzz` → 空态；输入 `Gu` → 空态（拼音不匹配，符合「按姓名/院系本地过滤」的设计）。`adb input text` 只能输 ASCII，中文关键词未能验证。
- **跑步全流程**：`开始定点跑` → 计时/距离/精度/下一个打卡点 → `结束` → 对话框 `结束本次跑步？当前用时 01:17，已跑 0.00 km，通过 0/3 个点位。结束后只保存到本机。` → `结束并保存` → 结果卡 `本次 0.00 km · 01:23 / 点位 0/3 · 仅本机` → `完成` 复位。历史行含 `今天 05:35`、`0.00 km`、`01:23`、`配速 --'--"`（0 距离时正确回退到占位符）。

### 截图占比（screencap + 纯 python 解码，未贴图）

| 页面 | 主题 | 背景占比 | 非背景占比 |
| --- | --- | --- | --- |
| 跑步 | 浅 / 深 | 33.3% / 33.2% | 66.7% / 66.8% |
| 老师 | 浅 / 深 | 38.0% / 38.0% | 62.0% / 62.0% |
| 我的 | 浅 / 深 | 56.5% / 56.5% | 43.5% / 43.5% |

深色模式下三页主色为 `#0e1512 / #161e19 / #1a221e`，浅色为 `#f7f8f3 / #f0f3ee / #e5eae9`，符合预期背景。
文字对比度用「文字节点 bounds 内像素亮度分位数取前景、众数取背景」估算，两套主题下正文均 ≥3:1（唯一低于 3:1 的两个节点是老师列表滚动裁切处的标签，属布局问题非配色问题）。

> 方法学备注：uiautomator dump 在 text 含双引号时会写成单引号属性（如历史行配速 `text='--&apos;--"'`），
> 用 `text="..."` 正则抓节点的脚本会漏掉这类节点，统计「关键文案是否存在」时要带上单引号分支。

---

## 4. 问题清单（均为实测）

### 问题 1（高）无任何定位时也能「开始定点跑」，且不提示在等定位

- 复现：`pm clear` 后冷启动 → 进 Demo → 绑定老师 → 跑步页点 `开始定点跑`（此时 `ACCESS_FINE/COARSE_LOCATION` 均为 `granted=false`，系统定位开启）。
- 现象：状态直接 `准备 → 进行中`，计时开始走（`00:05 → 00:54 → 01:23`），但地图、距离、精度全为占位符，**整页没有任何「等待定位 / 定位不可用」的提示**；权限门卡（`需要定位权限`）因为只在 `RunStatus.IDLE` 渲染而消失。结束对话框只写 `当前用时 01:17，已跑 0.00 km，通过 0/3 个点位`，没有任何「本次没有定位」的说明。再次复现时（已授权、系统定位关闭）开始跑步同样直接进「进行中」，只靠一个残留的 `±5 m` 撑场面。
- 证据：`uiautomator dump` 的「进行中」页只有 `定点跑 / 江城大学 · 东湖校区 / 进行中 / 演示校园区 / 00:54 / 已用时长 / 0.00 / 距离 (km) / 当前配速 / 0/3 / 已通过点位 / — / 定位精度 / 暂停 / 结束`，无任何缺定位文案；`dumpsys package` 同屏显示 `ACCESS_FINE_LOCATION: granted=false`、`ACCESS_COARSE_LOCATION: granted=false`。
- 最小修复建议：
  1. `RunViewModel.kt:181 startRun()` 前加门禁：`permission` 未授权且 `locationState !is LocationState.Active` 时 `_events.tryEmit("还没有定位，先允许定位再开始")` 并 return；或把 `RunScreen.kt:172` 的 `if (uiState.status == RunStatus.IDLE)` 放宽到 `status != FINISHED`，让 `LocationGate` 在跑步中也能以紧凑形态提示「正在获取 GPS 信号」，文案复用 `RunScreen.kt:636-643` 已有的「没有定位时也可以开始，轨迹会在有信号后记录」。
  2. 结束保存时把「本次没有定位」写进 `lastRun` 提示（`RunViewModel.kt:242-275 finishRun()` 里根据 `track.samples.isEmpty()` 追加一行），避免记录里出现无解释的 `0.00 km`。

### 问题 2（中）系统定位关闭时，页面显示过期的 `±5 m` 精度

- 复现：跑完一次后 `cmd location set-location-enabled false`（`is-location-enabled=false`，`dumpsys location` 确认 gps/network provider 全部 `enabled=false`）→ `完成` 复位回 IDLE。
- 现象：IDLE 页 `定位精度 ±5 m` 仍显示上一次的有效值，而定位门卡没有出现（`serviceDisabled` 卡也没出现），用户会以为定位正常。
- 证据：`cmd location is-location-enabled` → `false`；同屏 dump 里 `定位精度 ±5 m` 与 `开始定点跑` 并存，无「系统定位是关的」卡片。
- 最小修复建议：`RunViewModel.kt:278 resetToIdle()` 除了清 `distance/pace`，还应 `accuracyMeters = null`；另外定位门卡的显隐不应只依赖 `LocationState`（`RunScreen.kt:610-616`）。系统开关只在 `DefaultLocationProvider.start()`（`LocationProvider.kt:51-64`）检查一次，跑步结束就再没人检查了；可以在 `RunScreen` 的 `onResume`/`LifecycleEventEffect(ON_RESUME)` 里重新读 `LocationManager.isLocationEnabled`，或在 provider 里注册 `LocationManager.registerLocationEnabledCallback`（API 28+）推 `LocationState.ServiceDisabled`。

### 问题 3（高）老师绑定不持久，重启后丢失

- 复现：绑定林知夏 → `am force-stop` + `am start` → 进 Demo。跑步页副标题显示 `陈屿 · 还没有绑定老师`，并出现 `先绑定一位老师才能开始。`；本机记录里的「点位 0/3 · 林知夏」仍在（说明记录里的老师名是保存时的快照，不是当前绑定）。
- 现象：README/设计承诺「当前老师持久化在本机，跑步页与「我的」共用」，实际只存在内存。
- 证据：`SelectedTeacherStore.kt:8-18` 只有 `MutableStateFlow`，没有落盘；`AppContainer.kt:98` 每次 `AppContainer` 构造都是新的 store；重启后 `shared_prefs/` 下只有 `device_identity.xml`、`local_run_tracks.xml`，无任何 teacher/binding 文件。
- 最小修复建议：给 `SelectedTeacherStore` 接 `SharedPreferences`（存 `id/name/title/department` 或 CID/MID），构造时 `initialValue` 从 prefs 读；`AppContainer.kt:98` 传入 `appContext`。`clear()` 同时清 prefs。

### 问题 4（中）「我的」本学期里程/次数在同一次进程里不刷新

- 复现：先进一次「我的」（当时 prefs 里 1 条记录：0 m）→ 回跑步页跑一次 0.06 km 并保存（prefs 变 2 条、共 58 m）→ 再进「我的」，仍显示 `0.0 km / 跑步次数 1 / 平均 0.00 km`；同一份 prefs 里是 2 条 58 m。
- 反证：`am force-stop` 冷启动后再进「我的」显示 `0.1 km / 跑步次数 2`（数值口径正确：0.058 km 四舍五入、58/2=0.029→`0.03 km` 平均）。所以**落盘没问题，只是页面不重新加载**。
- 现象：`ProfileViewModel` 的作用域在 Activity（`CampusRunApp.kt:126`），切 tab 不会重建；`ProfileViewModel.kt:28 init { refresh() }` 只在首次创建时拉一次，之后跑步保存不会触发它。Demo 模式下页面上也没有手动刷新入口（`ProfileScreen.kt:147` 的「刷新」只在 `isLive` 时渲染）。
- 证据：`ProfileViewModel.kt:28-30`（只 init 刷新）；`ProfileScreen.kt:145-155`（刷新按钮被 `if (isLive)` 包住）；`RunViewModel.finishRun()` 保存成功后只调 `refreshSavedRuns()`（本地历史列表），没有通知 profile。
- 最小修复建议：给 `TrackStore`（或 `RunRepository`）加一个 `runsChanged: StateFlow<Int>`，`append/clear` 后自增；`ProfileViewModel` 在 init 里 `viewModelScope.launch { trackStore.runsChanged.drop(1).collect { refresh() } }`。或者在 `ProfileScreen` 用一个 `LaunchedEffect(latestRunId)` 调 `profileViewModel.refresh()`（`CampusRunApp.kt` 里已经有 `runViewModel.uiState` 的 `savedRuns` 可传）。

### 问题 5（低）老师列表第 4 张卡片的标签在列表可视区底边被截断

- 现象：1080x2400 下进入老师页，列表只渲染到「何川」卡片前半截，两行标签（`间歇跑`、`拉伸`）正好压在列表可视区下边界上，被裁成 10 px 高的一条；「顾南」「罗文」两张卡片在首屏完全看不到（需要滚动，列表本身可滚，`scrollable=true`）。这是首屏密度问题，不是滚动失效。
- 证据：`uiautomator dump` 中 `间歇跑` bounds `[234,2117][322,2127]`（高 10 px，同屏正常标签高约 42 px，如 `耐力训练` `[234,1834][351,1876]`）；列表可视区到 `2127` 结束，底部导航从 `2127` 开始。
- 最小修复建议：`TeacherScreen.kt:75` 的 `LazyColumn` 底部 `contentPadding`（当前非 pending 时 `28.dp`，`TeacherScreen.kt:81-89`）在首屏就加上 `WindowInsets.navigationBars.getBottom(density)`，或把 `bottom` 提到 88–96dp；也可以把教师卡片改成更紧凑的 2 行（头像 + 姓名/职称 + 院系，标签折行），让 4 张卡进首屏。

### 问题 6（中）含易盾 SDK 的 APK 上没有 x86_64 原生库，白盒签名不可用

- 现象：`AppContainer` 构造时 `NeteaseCipher` 初始化失败：`dlopen failed: library "libnetseckit-4.2.4.so" not found`，随后 `headerSign failed / InvocationTargetException`（`NeteaseCipher.kt:26` 的 `encrypt.invoke` 抛 `UnsatisfiedLinkError` 被包进 `InvocationTargetException`）。Demo 模式不影响使用（不签名任何请求），但 Live 模式在这台模拟器上必然拿不到 `headerSign`。
- 证据：`unzip -l build/sdk-out/app-debug-sdk.apk` 的 `lib/` 里 `libnetseckit-4.2.4.so` 只有 `arm64-v8a`（1,516,424 B）和 `armeabi-v7a`（704,792 B），x86/x86_64 下只有 `libandroidx.graphics.path.so`；logcat 05:49:40：
  ```
  10-30 05:49:40.190 16702 16702 D nativeloader: Load libnetseckit-4.2.4.so using class loader ns clns-9
    (caller=/data/app/~~J76_w9NAgkGWcbY_GwGKWg==/com.campusrun.client.debug-CaiPMpx2LCmzpWtw4siOkw==/base.apk!classes16.dex):
    dlopen failed: library "libnetseckit-4.2.4.so" not found
  10-30 05:49:40.192 16702 16702 W NeteaseCipher: headerSign failed
  10-30 05:49:40.192 16702 16702 W NeteaseCipher: java.lang.reflect.InvocationTargetException
      at com.campusrun.client.data.api.NeteaseCipher.headerSign(NeteaseCipher.kt:26)
      at com.campusrun.client.data.api.NeteaseCipher$Companion.create(NeteaseCipher.kt:80)
      at com.campusrun.client.data.api.NeteaseCipher$Companion.get(NeteaseCipher.kt:55)
      at com.campusrun.client.data.AppContainer.<init>(AppContainer.kt:50)
  ```
- 影响边界：`NeteaseCipher.get()` 返回 null 被 `AppContainer.kt:50-72` 接住，app 不崩溃（本轮 FATAL 仍为 0），只是 Live 模式下 `headerSign` 恒为空、请求会被网关拒。属于「构建能装、白盒用不了」的 ABI 缺口，不是 UI bug。
- 最小修复建议（需要产品/构建决策）：x86_64 上没有可用的 `libnetseckit`，因此**不要在 x86_64 上跑 Live 冒烟**；`build-with-sdk.sh` 可以检测目标 ABI 并打印一行警告（或用 `-PtargetAbi=` 决定是否合并 SDK dex）；`NeteaseCipher.create()` 在 `UnsatisfiedLinkError` 时打一条 `Log.w(TAG, "libnetseckit missing for ${Build.SUPPORTED_ABIS}, headerSign disabled")`，把问题从堆栈里捞出来变成一行人能读的话。Live 验证仍需 arm 设备。

### 问题 7（低）版本号串成 `0.2.0-live-debug`

- 现象：`我的` 页底部 `定点跑 0.2.0-live-debug · 轨迹只保存在本机`。debug 构建的 `versionNameSuffix = "-debug"` 叠加在 `versionName = "0.2.0-live"` 上，导致出现 `live-debug` 这种既像 Live 又像 Debug 的混合串，容易误认为这是「已连服务端」的构建。
- 证据：`app/build.gradle.kts:23 versionName = "0.2.0-live"`，`:38 versionNameSuffix = "-debug"`；`dumpsys package` 显示 `versionName=0.2.0-live-debug`。
- 最小修复建议：`ProfileScreen.kt:226` 的版本文案改用 `BuildConfig.VERSION_NAME.removeSuffix("-debug")`，或把 `versionName` 改成 `0.2.0`、由 suffix 区分构建类型（如 `versionNameSuffix = if (isLive) "-live-debug" else "-demo-debug"`，`app/build.gradle.kts:38` 附近）。

---

## 5. 无法验证的项

- **真实 GPS 轨迹**：模拟器只有 `emu geo fix` 注入的点，无法验证真实移动、漂移、低精度丢点；`TrackMath.MAX_HOP_METERS=150` 的跳跃逻辑实测可以触发（注入点瞬移 500 m 时不计里程，符合设计）。
- **Live 模式接口**：本轮 APK 是 demo 构建（`BuildConfig.SPORTS_WORLD_API_BASE_URL` 为空，`AppContainer.isLive=false`），未配置 Base URL；`RemoteAuthRepository/RemoteTeacherRepository/RemoteProfileRepository` 一条都没跑到。也不应在冒烟里填真实账号。
- **中文搜索**：`adb shell input text` 只能送 ASCII，中文关键词未验证。
- **老师列表裁切是首屏还是滚动位置**：浅色/深色两次 dump 都在同一位置（`间歇跑` bounds `[234,2117][322,2127]`），且都是从顶开始进页面，所以按「首屏进入即发生」记录；但它也可能是「列表停在某次滚动位置」造成的，未能百分百排除。
- **真机表现**：按要求未使用真机 `0586D49041A00540`，所以 x86_64 AVD 上的结论（尤其问题 6/性能）不代表真机。

## 6. 收尾状态

- 设备：`emulator-5556`，`cmd uimode night = no`，`cmd location is-location-enabled = true`，app 前台在登录/落地页（已 `退出演示账号`）。
- app 数据：保留了 5 条本机跑步记录（58 m），未清空；如需干净状态可 `pm clear com.campusrun.client.debug`。
- 未修改 `client/` 与 `docs/` 下任何文件，未 git commit。

**一句话结论：三页在 x86_64 模拟器上跑得起来、点得动、零 FATAL，但「无定位也能开始且全程不提示」「绑定老师重启即丢」「我的页数据不随跑步刷新」这三条会让用户误判状态，建议修完再做下一轮；x86_64 上不要跑 Live（无 `libnetseckit`）。**
