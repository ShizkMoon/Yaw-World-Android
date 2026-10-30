# 跑步起跑端到端验收 · 第三轮（真机 · arm64）— 2026-10-30 16:15–16:24

> **边界声明**：本轮**启动了跑步**（`16:18:30` → 计时到 `04:07`），**没有正常结束**、**没有点「结束并保存」**、
> **没有 `save/record`**、**没有 OBS 上传**、**没有调任何写接口**（含 `choose/class`）。
> **没有 `pm clear` / `uninstall`**、**没有改 `files/autologin*.json*`**（`autologin.json.hold` 原样在，`autologin.real.json` 未改名）、
> **全程没有 `v70100/login`**（会话复用了 `shared_prefs/session_store.xml`）。
> **未改 `client/` 产品代码**、**未 git commit**。设备只有 `0586D49041A00540`，全程 `-s`；`emulator-5556` 未碰。

---

## 0. 一句话结论

「未绑定老师」门禁**已确认解除**：IDLE 页 `run_start` 与 `teacher_note` 同时可见、按钮可点；点击后进入 RUNNING，**计时连续三次 dump 走字（00:04 → 00:12 → 01:27 → 03:09）**，状态胶囊 `准备 → 进行中`；
本轮**由于 app 没有「放弃」出口**，用 `am force-stop` + 冷启动把只存在于内存里的本次跑步丢弃，页面回到 IDLE `00:00`，三条证据全部成立（IDLE 复位 / 禁用端点 grep 全 0 / `shared_prefs` 无新增跑步记录文件）。
**遗留 P1：产品缺「放弃本次跑步」路径**——RUNNING/PAUSED 只有「暂停/继续/结束」，结束对话框只有「结束并保存 / 继续跑」，没有任何不落盘的退出方式。

---

## 1. 构建与安装

| 项 | 值 |
| --- | --- |
| 命令 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com` |
| 退出码 | `0` |
| 构建尾部输出 | `whitebox native lib ABIs: arm64-v8a,armeabi-v7a` / `sdk dex added as classes16.dex` / `APK: …/client/build/sdk-out/app-debug-sdk.apk` |
| 产物 | `client/build/sdk-out/app-debug-sdk.apk`，**26 051 424 B**，mtime `2026-10-30 16:15` |
| **sha256** | `a77c1937020e2a05004e87334031a17492d1dfcde0df9969890adbfbb18b0df3` |
| BuildConfig 核对 | `SPORTS_WORLD_API_BASE_URL = "https://run.gxapp.iydsj.com"`、`VERSION_NAME = "0.2.0-live-debug"`（`client/app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java:11,13`） |
| 安装 | `adb -s 0586D49041A00540 install -r client/build/sdk-out/app-debug-sdk.apk` → `Performing Streamed Install` / `Success`（这一轮 **MIUI 没弹「继续安装」**，无需 uiautomator 找坐标） |
| 设备侧 | `lastUpdateTime=2026-10-30 16:16:14`，`versionName=0.2.0-live-debug` |

> 上一轮 sha256 是 `a50653ee…0b8c27`（26 047 328 B）；本轮包含 `run-gate-fixes` 的改动，故不同。

---

## 2. 会话状态（安装前后未被触碰）

| 项 | 值 | 证据 |
| --- | --- | --- |
| 设备 | 真机 `0586D49041A00540`（Xiaomi 25032RP42C / jinghu，Android 17 / sdk 37），freeform 窗口 `[1105,132][2050,1820]` | `adb devices -l` |
| `shared_prefs/session_store.xml` | **存在**，469 B，mtime `2026-10-30 15:24`（安装、force-stop、冷启动前后**都没变**） | `ls -la` |
| token / uid | token `090e…1f31`（len=36）/ uid `146*****78`（打码）；用户名「肆意撒欢的倔强跑者8531」，校区「广东*** <校区>」 | `cat session_store.xml`（本文已打码） |
| 登录请求 | `grep -c "v70100/login"` → **0**（全程 16:17–16:24 五份 logcat 快照全为 0） | 见 §4.1 |
| `files/autologin*` | **`autologin.json` 不存在**（app 只在 `getExternalFilesDir(null)` 下找这个精确文件名），`autologin.json.hold` / `autologin.real.json` 都原样在外部目录，**未改名、未删除** | `ls -la /sdcard/Android/data/com.campusrun.client.debug/files/` |
| 冷启动 | `am start -W` → `LaunchState: COLD`，`TotalTime 561ms`，直接进跑步页（Live 角标），**没有登录页** | `16:17:08` |

> 说明：内部 `files/` 目录里从来没有过 `autologin.json.hold`——`.hold` / `.real` 两份都在 `/sdcard/Android/data/com.campusrun.client.debug/files/`，即 `getExternalFilesDir(null)`。
> 因此「app 不会自动登录」是因为**精确文件名 `autologin.json` 不存在**，`.hold` 后缀并不参与判断（`client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:82`）。

---

## 3. IDLE 页按钮 / 提示验证

`16:17:12` 首屏 dump 时按钮在折叠区外，滚一次（`input swipe 1570 1450 → 1570 900`）后 dump：

| 元素 | 期望 | 实际 | 证据（uiautomator 文本 + bounds） |
| --- | --- | --- | --- |
| `run_start`（`开始跑步`） | **存在且可点** | ✅ 存在且可点 | `'开始跑步'` `[1554,1081][1666,1122]`；点击容器 `[1178,1043][1977,1160]` `clickable=true` `enabled=true`；对应 `RunScreen.kt:576-581`（`testTag("run_start")` 在 :579） |
| `teacher_note`（未绑定/已退课提示） | 同时可见、**不挡按钮** | ✅ 见 `'本学期课程已退出（2026-2027-1），成绩不会记录'` `[1178,955][1839,988]` + 右侧 `'去绑定'` `[1866,951][1950,992]` | `RunScreen.kt:561-574`（`testTag("teacher_note")` 在 :567），位于按钮**上方**，按钮 full-width 不受影响 |
| 其它静态度量 | — | `00:00` / `0.00` / `0/5` / `—`（定位精度）/ 状态胶囊 `准备` / 页眉 `肆意撒欢的倔强跑者8531 · 还没有绑定老师` | dump `16:18:18` |
| 围栏 + 点位 | 仍要画出 | ✅ 虚线闭合多边形（含东侧小矩形教学区）+ 5 个点名 `学生宿舍4` `学生宿舍6` `西南门旁` `主干道2` `田径场2/3` 等 | 截图 `_shots/round3-idle-start-visible.png` |
| 页眉「进行中」时副标题 | — | `学校`（`subtitle()` 的 RUNNING/PAUSED 分支取 `zone.name`，`RunScreen.kt:910-916`） | 见 §4 截图 |

> 与 round2 的对照：round2 `RunScreen.kt:556-572` 把整个按钮换成「去绑定老师」，本轮已被 `run-gate-fixes` 改为「提示行 + 常驻按钮」，**真机确认生效**。

---

## 4. 点击开始后的验证

### 4.1 计时是否走字

| # | 时刻 | dump 原文 | 说明 |
| --- | --- | --- | --- |
| 0 | `16:18:18` | `00:00`，状态胶囊 `准备`，`开始跑步` 在 | IDLE |
| tap | `16:18:30` | `input tap 1577 1101`（`开始跑步` 中心） | — |
| 1 | `16:18:35` | **`00:04`**，胶囊 `进行中`，按钮变 `暂停` / `结束` | tap 后 5 s |
| 2 | `16:18:43` | **`00:12`** | +8 s |
| 3 | `16:19:58` | **`01:27`** | +75 s |
| 4 | `16:21:30` | **`02:58`** | 从「老师」页切回跑步页，**仍在计时** |
| 5 | `16:22:42` | **`04:07`**（PAUSED，按钮变 `继续` / `结束`，`定位精度` 从 `±30 m` 变 `—`） | 暂停后停止走字 |

> **计时走字成立**：连续两次 dump（#1 vs #2）时间不同；再往后 #3–#5 继续递增；暂停（`pauseRun()`，`RunViewModel.kt:335`）后不再递增。

### 4.2 文案是否合理（不允许原始串）

- RUNNING 期 dump 出现的全部文本：`进行中` `学校` `本次跑法：顺序跑 · 学校` `已用时长` `距离 (km)` `当前配速` `已通过点位` `定位精度` `下一个：学生宿舍4 · 124 m` → 后段变为 `下一个：社工宿舍旁 · 101 m`、`下一个：社工宿舍旁 · 101 m`。
- `grep -oE 'text="[^"]*(404|HTTP|Exception|error|失败|错误)[^"]*"'` 对 `r3_run1/run2/p3/d2` 四份 dump → **0 命中**。
- 无 `WaitingForGps` / `等待定位` / `信号弱` 卡片出现：定位已是 Active（`±30 m`），所以**没触发**该状态，属正常（不是 bug）。
- 「下一个点位」名称会随位置变化（`学生宿舍4 · 124 m` → `社工宿舍旁 · 101 m`），说明 `CheckpointTracker` 在跑。

### 4.3 logcat 异常

窗口 `16:17:07.244 → 16:23:59.775`（5 份快照合并，见 §4.5）：

| 检查 | 结果 |
| --- | --- |
| `FATAL EXCEPTION` / `ANR in com.campusrun` | **0** |
| 进程 `19822`（起跑那次）/ `22209`（冷启动复验）的 `E/` `W/` 行 | 65 行，**全部是系统/MIUI 噪音**：`FramePredict registerContentObserver fail`、`VibratorInfo NaN`、`libbinder Large outgoing transaction`（`uiautomator dump` 触发的 accessibility 大头包）、`SKIA pipeline cache missed`、`Access denied finding property "ro.vendor.gamingplus.enable"`。**没有一条来自 app 业务代码** |
| `runModePolicy` 次数 | **1**（`16:21:26.699`，即从「老师」页切回跑步页触发 `LifecycleResumeEffect → refreshZone()`，`RunScreen.kt:114-136`；**起跑本身不发**） |
| `distance/1500` 次数 | **1**（`16:21:27.392`） |
| `getGeoFenceForRun` 次数 | **1**（`16:21:27.070`） |
| `student/get/class` | **0**（本轮窗口内；那次读取发生在 16:17 更早，已被环形缓冲冲刷） |
| `choose/class` / `v70100/login` / `uploaddata` / `obsclient` / `v70260` | **0** |

> **「只发一次」是成立的**，但要写清楚**口径**：一次**页面挂载**内 `refreshZone()` 有 `zoneJob?.isActive` 去重（`RunViewModel.kt:173-174`），所以在 16:17→16:18:30 这段单次挂载里 `runModePolicy` / `distance` **各 1 次**；
> 切到「老师」页再切回跑步页会**重新挂载**并**再发一轮**（16:21:26–27），这是设计行为（`LifecycleResumeEffect` + `onPauseOrDispose { }` 不解绑）。
> 起跑/暂停/继续/打开结束对话框**都不产生任何请求**（16:18:30–16:22:48 期间 `WireLog` **0 行**）。

### 4.4 距离

**无法验证（预期内）**：真机无模拟定位，`0.00 km` 全程不变，`已通过点位 0/5`；`当前配速 —`。这是真实设备静置的必然结果，**不判 bug**。

### 4.5 本轮全部 HTTP 请求（`WireLog`，全窗口）

```
1 GET  /api/v69/student/get/class
1 GET  /api/v70390/user/info
1 POST /api/v77/home/page
1 POST /api/v55/runnings/recordssummary/semester
2 POST /api/v1/getGeoFenceForRun
2 POST /api/v560/get/1/distance/1500
2 POST /api/v70103/runModePolicy
```
**8 条，全部只读 GET/POST，无 PUT/DELETE/PATCH**（`grep -cE "WireLog.*(PUT|DELETE|PATCH)"` → **0**）。
两轮分别是 16:17:08（首次冷启动，缓冲已冲刷大半）与 16:21:26（从老师页切回，整轮可见）以及 16:23:30（丢弃后冷启动）。

---

## 5. 「放弃本次跑步」——怎么做的、三条证据

### 5.1 结论先行：app **没有**「放弃」入口

核对代码（未修改）：

| 位置 | 状态 | 可用控件 |
| --- | --- | --- |
| `RunScreen.kt:596-616` | RUNNING | `暂停` + `结束`（只有这两个） |
| `RunScreen.kt:618-640` | PAUSED | `继续` + `结束`（只有这两个） |
| `RunScreen.kt:281-306`（结束对话框） | 任一 | `结束并保存`（`confirm_finish`，调 `viewModel.finishRun()`）+ `继续跑`（**只关对话框，不丢弃**） |
| `RunViewModel.kt:357` `finishRun()` | — | 无条件 `trackStore.append(run)` 写 `shared_prefs/local_run_tracks.xml` |
| `RunViewModel.kt:401` `resetToIdle()` | — | `if (status != FINISHED) return`——**只有 FINISHED 才能复位**，且 `resetToIdle` 只是清 UI，**不删**已落盘记录 |

实测确认：`16:20:50` 打开「结束本次跑步？」对话框，读数 **`当前用时 02:19，已跑 0.00 km，通过 0/5 个点位。结束后只保存到本机。`**，按钮只有 `继续跑` `[1560,1076][1644,1117]` / `结束并保存` `[1716,1076][1856,1117]`；点 `继续跑` 后返回 RUNNING（dump `02:36`），**对话框没有任何「放弃」语义**。

### 5.2 采用的放弃方式：进程级丢弃

既然 RUNNING/PAUSED 的计时、轨迹 `RunTrack()`、`checkpointTracker` 都只在 `RunViewModel` 内存里（`RunViewModel.kt` 无 `SavedStateHandle`，`finishRun()` 之前**从不触碰 `trackStore`**），**冷启动即可无损丢弃**：

```sh
# 16:23:28
adb -s 0586D49041A00540 shell am force-stop com.campusrun.client.debug
adb -s 0586D49041A00540 shell am start -W -n com.campusrun.client.debug/com.campusrun.client.MainActivity
#   LaunchState: COLD, TotalTime: 556ms, 16:23:37 回到跑步页
```

（`16:23:16` 先试过 KEYCODE_BACK：`MIUIInput: OnBackInvokedCallback is enabled, drop Back Key Event … handled: true`，app 只是退到桌面（`topResumedActivity=com.miui.home/.launcher.Launcher`），进程还在，计时仍在后台跑——所以退回桌面**不等于丢弃**，必须 force-stop。）

### 5.3 证据一：页面回到 IDLE

`16:23:37` + 滚一次后 dump：

```
'准备'              [1938,348][1986,380]      ← 状态胶囊从「进行中」回到「准备」
'00:00'            [1182,1228][1437,1328]    ← 计时归零
'0.00' / '0/5' / '—'                          ← 距离/点位/精度归零
'开始跑步'          [1554,1081][1666,1122]    ← 按钮从「暂停/结束」回到「开始跑步」
'本学期课程已退出（2026-2027-1），成绩不会记录'  ← teacher_note 仍在
'还没有跑步记录'
```

截图：`_shots/round3-after-abandon-idle.png`。

### 5.4 证据二：禁用端点 grep（全窗口，贴命令与行数）

```sh
adb -s 0586D49041A00540 logcat -d -v time > /tmp/r3_lc_full.txt      # 223 758 行，16:17:07.244 → 16:23:59.775
grep -c "iydsj-hbase-hot" /tmp/r3_lc_full.txt      # → 0
grep -c "save/record"     /tmp/r3_lc_full.txt      # → 0
grep -c "uploaddata"      /tmp/r3_lc_full.txt      # → 0
grep -c "obsclient"       /tmp/r3_lc_full.txt      # → 0
grep -c "v70260"          /tmp/r3_lc_full.txt      # → 0
grep -c "choose/class"    /tmp/r3_lc_full.txt      # → 0
grep -c "v70100/login"    /tmp/r3_lc_full.txt      # → 0
grep -cE "WireLog.*(PUT|DELETE|PATCH)" /tmp/r3_lc_full.txt  # → 0
grep -c "PUT " /tmp/r3_lc_full.txt                 # → 3，全部是系统日志，与网络无关：
#   16:22:47.496  D/HomeStatusBarViewBinderInjector  applyMiuiSystemInfoLogic: OUTPUT - VisibilityModel(...)
#   16:23:30.914  D/HomeStatusBarViewBinderInjector  applyMiuiSystemInfoLogic: OUTPUT - VisibilityModel(...)
#   16:23:31.014  D/HomeStatusBarViewBinderInjector  applyMiuiSystemInfoLogic: OUTPUT - VisibilityModel(...)
```

另取「放弃前」快照交叉验证（`/tmp/r3_lc_preabandon.txt`，231 003 行，`16:17:07 → 16:22:48`，覆盖 16:18:30 起跑到 16:22:48 全程）：

| 关键词 | 行数 |
| --- | --- |
| `iydsj-hbase-hot` | **0** |
| `save/record` | **0** |
| `uploaddata` | **0** |
| `PUT ` | **1**（同一条 `HomeStatusBarViewBinderInjector` 系统日志） |
| `choose/class` / `v70100/login` | **0** / **0** |

### 5.5 证据三：`shared_prefs` 无新增跑步记录文件（前后 `ls` 对比）

```sh
# 放弃前 16:22:50
adb -s … shell "run-as com.campusrun.client.debug ls -la shared_prefs/ files/" > /tmp/r3_prefs_before.txt
# 放弃并冷启动后 16:23:53
adb -s … shell "run-as com.campusrun.client.debug ls -la shared_prefs/ files/" > /tmp/r3_prefs_after.txt
diff /tmp/r3_prefs_before.txt /tmp/r3_prefs_after.txt
```

`diff` **只有 2 处、都是冷启动必然产生的 mtime**：

```
3c3
< drwxrwx--x 3 u0_a263 u0_a263 3452 2026-10-30 16:17 .
> drwxrwx--x 3 u0_a263 u0_a263 3452 2026-10-30 16:23 .          ← files/ 目录 mtime（profileInstalled 被重写引起）
6c6
< -rw------- 1 u0_a263 u0_a263   24 2026-10-30 16:17 profileInstalled
> -rw------- 1 u0_a263 u0_a263   24 2026-10-30 16:23 profileInstalled  ← 内容长度不变，冷启动检查标记
```

关键：

- `shared_prefs/local_run_tracks.xml` **仍然不存在**（起跑前 `16:20:23`、放弃前 `16:22:50`、放弃后 `16:23:53` 三次 `ls` 都是 `No such file or directory`）。
- `shared_prefs/` 目录本身 mtime **仍是 `15:24`**（没有新文件被创建）。
- `files/` 内仍只有 `license/` 与 `profileInstalled`。
- 页面侧交叉验证：IDLE 的「本机记录」仍显示 `还没有跑步记录` / `在校园里跑一次，轨迹会留在这台设备上。`

---

## 6. 问题清单

### P1（新发现，产品缺功能）RUNNING/PAUSED 没有「放弃」出口，只有「结束并保存」

- **现象**：本轮为了遵守「不保存」边界，只能 `am force-stop` 冷启动丢弃；用户在真机上想中途放弃必须强杀 app 或让 0 轨迹记录落盘。
- **证据**：
  - `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt:596-616`（RUNNING）/ `:618-640`（PAUSED）——只有 `暂停/继续` 与 `结束`；
  - `:281-306` 结束对话框——只有 `结束并保存`（调 `viewModel.finishRun()`）与 `继续跑`（只 `showFinishDialog = false`，见 `:304`）；
  - `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:357-399` `finishRun()` **无条件** 落盘；`:401-403` `resetToIdle()` 要求 `status == FINISHED`，且**不删**记录。
- **最小修复建议**：在 `RunViewModel` 增加 `abandonRun()`——`ticker?.cancel()`、`locationJob?.cancel()`、`locationProvider.stop()`、`track = RunTrack()`、`checkpointTracker.reset()`，把 `status` 置 `IDLE`、`elapsedMillis/distance/averagePace/currentPace/checkpointsPassed/samples/lastRun` 归零（照抄 `resetToIdle()` 的 body，但**去掉** `status != FINISHED` 的守卫，并且**不**调 `trackStore.append`）；
  在 `RunScreen.kt:281` 的 `AlertDialog` 增加第三个按钮「放弃本次」（`TextButton`，`testTag("discard_run")`），PAUSED 分支同时加一个 `OutlinedButton("放弃")`。
  单测：`abandonRun()` 后 `status == IDLE`、`savedRuns` 不变、`trackStore.append` **0 次调用**（用现有 `FakeRunTrackStore` 断言）。

### P2（观察，非本轮引入）`runModePolicy` / `distance` 在「切页返回」时会重发

- 口径澄清：单次挂载内确实是 **1 次**（`zoneJob?.isActive` 去重），但 `RunScreen` 在 `LifecycleResumeEffect` 里每次 resume 都 `refreshZone()`（`RunScreen.kt:135`），而切 Tab 会重建 `RunScreen`；16:21:26 就因为从「老师」页切回而再发了一轮 `runModePolicy` + `getGeoFenceForRun` + `distance/1500`。
- 影响：请求量 2×，不阻断功能；**不是回归**（round2 也是「两挂载两次」）。
- 建议（仅记录）：把 `refreshZone()` 的触发条件改成 `zone == null || zoneStale`，或把扰动阈值放到 widget 层；不着急。

### P3（观察）`服务端点位名 / 顺序在本轮变了`

- 本轮 IDLE 页 dump 到的点名是 `学生宿舍4` `学生宿舍6` `西南门旁` `主干道2` `田径场2/3`，与 round2 的 `教师公寓旁` `体育馆旁` `主干道1` `社工宿舍旁` `学生宿舍2` **不完全一致**，且「下一个点位」在跑动中从 `学生宿舍4 · 124 m` 变成 `社工宿舍旁 · 101 m`。
- 判断：服务端 `v560/get/1/distance/1500` 每次返回 len 683/686/687（round2 是 684），是**服务端按当前位置裁的**点位集，不是客户端 bug；记录备查。

### P4（已知，本轮未修）`am start` 冷启动会重写 `files/profileInstalled`

- 每次冷启动 `profileInstalled` 的 mtime 会刷新（`16:17` → `16:23`），内容长度恒为 24 B。与本轮验收无关，只影响「前后 ls 必须逐字节相同」这类严苛对比——所以 §5.5 用 `diff` 逐行解释了两处差异。

---

## 7. 与 round2 / gate-fixes 的对照

| 项 | round2 | 本轮 |
| --- | --- | --- |
| `run_start` 是否渲染 | ❌ 被「去绑定老师」整体替换 | ✅ 常驻 + `enabled=true` |
| `teacher_note` | 无（被判成门禁） | ✅ 「本学期课程已退出（2026-2027-1），成绩不会记录」+「去绑定」，不挡按钮 |
| 能否起跑 | ❌ | ✅ `16:18:30` 进入 RUNNING |
| 计时 | 无法验证 | ✅ `00:04 → 00:12 → 01:27 → 02:58 → 04:07` |
| 距离 | 无法验证 | 仍无法验证（真机无模拟定位，预期） |
| 请求只发一次 | 单挂载 1 次 | 单挂载 1 次（本次会话跨挂载共 2 次，见 P2） |
| 是否上传 | 否（没起跑） | 否（冷启动丢弃，三条证据见 §5） |

---

## 8. 结论

**「未绑定老师」门禁在真机上确认解除，起跑、计时、点位追踪全部跑通；由于客户端没有「放弃」路径，本轮用 `am force-stop` 冷启动丢弃了这次只存在于内存里的跑步，页面回到 IDLE、禁用端点 grep 全 0、`local_run_tracks.xml` 始终不存在——没有保存、没有上传。唯一需要跟进的 P1 是给 RUNNING/PAUSED 补一个「放弃本次」出口。**

---

## 附：证据文件

| 类型 | 路径 |
| --- | --- |
| APK | `client/build/sdk-out/app-debug-sdk.apk`（sha256 `a77c1937…b0df3`） |
| 截图（缩小，未入 git） | `analysis/findings/_shots/round3-idle-start-visible.png`（IDLE：`开始跑步` + `teacher_note`）、`round3-running.png`（RUNNING `03:09`）、`round3-after-abandon-idle.png`（放弃后 IDLE `00:00`） |
| 原始 dump | `/tmp/r3_idle2.xml`（IDLE 滚动后）、`/tmp/r3_run1.xml`（`00:04`）、`/tmp/r3_run2.xml`（`00:12`）、`/tmp/r3_run3.xml`（`01:27`）、`/tmp/r3_paused2.xml`（`03:32`）、`/tmp/r3_d2.xml`（结束对话框 `04:07`）、`/tmp/r3_idle_final.xml`（放弃后） |
| logcat 快照 | `/tmp/r3_lc_before.txt`（37 262 行）、`/tmp/r3_lc_run.txt`（75 144）、`/tmp/r3_lc_run2.txt`（229 391）、`/tmp/r3_lc_preabandon.txt`（231 003）、`/tmp/r3_lc_full.txt`（223 758） |
| prefs 前后 | `/tmp/r3_prefs_before.txt` / `/tmp/r3_prefs_after.txt` |

**脱敏**：经纬度未在本文出现（仅点位名）；token 显示为 `090e…1f31`、uid 显示为 `14***`、设备串完整保留仅用于定位本机（无第三方可识别信息）；`session_store.xml` 里的账号与 `autologin` 凭据均未写入本文。
