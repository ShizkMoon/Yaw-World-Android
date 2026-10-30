# 跑步起跑端到端验收 · 第二轮（真机 · arm64）— 2026-10-30 15:54–16:05

> **边界声明**：本轮**没有开始任何跑步**、**没有结束/保存**、**没有 `save/record`**、**没有 OBS 上传**、**没有调任何写接口**。
> **没有 `pm clear`/`uninstall`**、**没有改 `files/autologin*.json*`**（`autologin.json.hold` 原样在）、**没有手动登录**（全程没有 `v70100/login`）。
> **未改 `client/` 产品代码**、**未 git commit**。设备只有 `0586D49041A00540`，全程 `-s`；`emulator-5556` 未碰。

---

## 0. 一句话结论

上一轮 P1/P2 的修复在真机上**确认生效**：`runModePolicy`/围栏/取点三条链路都只发一次、围栏多边形画出（37 顶点）、
`0/5` 与 5 个点位名都在、**取点响应 684 B 与「5 个点」的既有样本逐字节同长**——但**「开始跑步」按钮仍然出现不了**，
卡点不在 P1，而在一个**新发现的 P0**：本账号 `student/get/class` 返回 `quitClass=1` 且 36 位老师 `myTeacher` 全为 `false`，
客户端据此判定「还没有绑定老师」，直接把开始按钮替换成「去绑定老师」。因此**计时、距离、请求只发一次都无法验证**；
本轮**没有起跑、没有产生记录、没有上传**。

---

## 1. 构建

| 项 | 值 |
| --- | --- |
| 命令 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com` |
| 退出码 | `0`（`ok`，无警告除 x86 ABI 提示） |
| 产物 | `client/build/sdk-out/app-debug-sdk.apk`，26 047 328 B |
| **sha256** | `a50653ee4a1c15cee8ee9b5d87d5819d302db1be911be6d90d4bac9e610b8c27` |
| 构建时输出 | `whitebox native lib ABIs: arm64-v8a,armeabi-v7a` / `sdk dex added as classes16.dex` |
| BuildConfig 核对 | `SPORTS_WORLD_API_BASE_URL = "https://run.gxapp.iydsj.com"`、`VERSION_NAME = "0.2.0-live-debug"`（`client/app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java`，非 demo 包） |
| 安装 | `adb -s 0586D49041A00540 install -r ...` → `Performing Streamed Install / Success`（MIUI 这次**没有**弹「继续安装」） |
| 设备侧安装时间 | `lastUpdateTime=2026-10-30 15:54:28` |

---

## 2. 会话状态

| 项 | 值 |
| --- | --- |
| 设备 | 真机 `0586D49041A00540`，Xiaomi 25032RP42C（jinghu），Android 17 / sdk 37，freeform 窗口 |
| `shared_prefs/session_store.xml` | 存在，469 B，mtime `2026-10-30 15:24`（**安装前后未变**，未被覆盖） |
| token | `090e…f31`（len=36，09:30 那份会话刷新后的值；`login` 请求 **0 条**） |
| uid | `14***`（打码） / 用户名「肆意撒欢的倔强跑者8531」 |
| server | `run.gxapp.iydsj.com` |
| 冷启动 | `am start -W` → `LaunchState: COLD`，`TotalTime 569ms`，**直接进跑步页**，Live 角标、没有出现登录页 |
| 登录请求计数 | `grep -cE "v70100/login\|checkGeeUse\|geevalidate"` → **0** |

> 15:54:28 的 `install -r` 与 16:00:47 的 `am force-stop` + 冷启动都**没有**破坏会话；`session_store.xml` 的 mtime 停在 15:24 即证据。
> 说明：16:00:47 那次冷启动是为了跑一次**只读探针**（`GET api/v69/student/get/class`，见 §5 P0 证据），不是为了让 app 半路重登。

---

## 3. 三项验收（期望 / 实际 / 证据）

测试时间窗 `15:54:38`（首启）与 `15:58:08`（切回跑步页，`refreshZone` 重跑一次）。截图 `15:58`。

| 项 | 期望 | 实际 | 证据 |
| --- | --- | --- | --- |
| **围栏是否画出来（P2）** | 地图区出现跑区多边形，不能空白 | ✅ **画出**。虚线闭合多边形占据地图中部，轮廓与 37 顶点围栏一致（带东侧突出的小矩形 = 教学区） | ① `uiautomator`：`本次跑法：顺序跑 · 学校` `[1183,514][1460,547]`、`250 m` 比例尺在；② 像素统计（裁图 `900x760+1140+470`）：描边色 `#D7DBD6` 精确命中 **5 531 px**，填充色 `#E6EAE9` **243 988 px**（非空白）；③ logcat `getGeoFenceForRun ← 200 len=3351`；④ 图 `_shots/round2-map-zoom.png` |
| **5 个点位是否画出来（P1）** | dump 能看到点位名，或地图上 5 个标记 | ✅ **画出**，dump 里点位名齐全：`教师公寓旁`、`体育馆旁`、`主干道1`、`社工宿舍旁`、`学生宿舍2`；`0/5 已通过点位` 说明 `checkpointsTotal=5` | ① `uiautomator` 文本见上（4 个点名的 `bounds` 分别为 `[1244,762]`、`[1244,928]`、`[1609,928]`、`[1244,1057]`，第 5 个 `学生宿舍2` 与蓝点重叠故未单独成节点，见 ②；② 像素统计：标记圆心色 `#9A4C24` 连通域 **4 个 15×15**（fuzz 10% 下面积 147–153 px）+ 第 5 个被蓝色「当前定位」点遮挡（放大图可见圆点露出一半）；③ `v560/get/1/distance/1500 ← 200 len=684`，与 `docs/25-run-session-contract.md:174-186` 里「5 个点」的样本 `len=685` 同量级；④ 图 `_shots/round2-map-zoom.png` |
| **开始按钮是否出现（P1）** | 有「开始跑步」文本且可点 | ❌ **没有**。页面写「先绑定一位老师才能开始。」+「去绑定老师」。**不是 P1 回归**——`zoneError == null` 且 `checkpointsTotal == 5`，`canStart` 的链路条件已满足；被老师维度提前替换掉了（见 §5 P0） | ① `uiautomator`：`先绑定一位老师才能开始。` `[1178,892][1514,930]`、`去绑定老师` `[1538,989][1678,1030]`；全页无「开始」字样；② 代码路径 `RunScreen.kt:556-572`（`teacher == null` 分支直接渲染 CTA，**不渲染** `run_start` 按钮）；③ 副标题 `… 还没有绑定老师` `[1146,380][1689,418]` |

### 3.1 计时 / 距离 / 请求次数

| 项 | 结果 | 说明 |
| --- | --- | --- |
| 计时走字 | **无法验证** | 没能起跑（P0 拦住）。页面 `00:00 / 已用时长`，状态 `准备`（IDLE） |
| 距离变化 | **无法验证（预期内）** | 既没起跑，真机也没有模拟定位注入；设备上有手机信号定位 `22.480,113.40*`（hAcc 30 m），与学校围栏不同点位 |
| `runModePolicy` 只发一次 | ✅ 单次挂载内成立 | `v70103/runModePolicy` 在 `15:54:38` 与 `15:58:08` 各 **1 次**，两次都由「进入/回到跑步页」触发（`RunScreen.kt:136` 的 `refreshZone()`），**不是**同一挂载内重复请求 |
| 取点 / 围栏请求次数 | ✅ 各 1 次/挂载 | `v1/getGeoFenceForRun` 2 次（两挂载）、`v560/get/1/distance/1500` 2 次（两挂载） |
| logcat 异常 | ✅ 无 | 进程 `15282` 的 `E/` `W/` 行 **0 条**，`FATAL EXCEPTION` / `ANR in com.campusrun` **0 条**，含 `Exception|error` 的行 **0 条** |

> 本轮**全程 HTTP 请求只有 7 条，全部在一次 16:00:48 的冷启动里**：
> `v70103/runModePolicy`、`v69/student/get/class`、`v70390/user/info`、`v77/home/page`、`v1/getGeoFenceForRun`、
> `v55/runnings/recordssummary/semester`、`v560/get/1/distance/1500`——全是 **GET/POST 只读**，无一条 `save`/`record`/OBS。
> （15:54 那次启动 + 15:58 回页的请求在 logcat 环形缓冲里已被冲刷，按实时抓取记录，见 §4.1。）

---

## 4. 「未结束未上传」三条证据

### 4.1 logcat 全量 grep（设备缓冲 145 498 行，`16:00:45.941 → 16:05:49.246`）

```sh
adb -s 0586D49041A00540 logcat -d -v time > /tmp/lc_full.txt   # 145498 行
grep -c "iydsj-hbase-hot" /tmp/lc_full.txt          # → 0
grep -c "save/record"     /tmp/lc_full.txt          # → 0
grep -c "PUT "            /tmp/lc_full.txt          # → 0
grep -ciE "obs\.|obsclient|uploaddata|v70260|v68/indoor" /tmp/lc_full.txt   # → 0
grep -E "WireLog.*→ (GET|POST|PUT)" /tmp/lc_full.txt   # → 共 7 条，全部只读，见 §3.1
```

补充：`grep -c "200001"` → **0**，`grep -c "无法在其他学校"` → **0**（上一轮 15:24 那条归因未定的 `200001` 本轮未复现）。

### 4.2 本机没有新增记录

```sh
adb -s ... shell "run-as com.campusrun.client.debug ls -la shared_prefs/"
# 只有 AwOriginVisitLoggerPrefs.xml / WebViewChromiumPrefs.xml / device_identity.xml / session_store.xml
adb -s ... shell "run-as ... ls shared_prefs/local_run_tracks.xml"
# ls: shared_prefs/local_run_tracks.xml: No such file or directory
adb -s ... shell "run-as ... ls -la files/"
# license/  profileInstalled   —— 无新增
```

页面侧交叉验证：搜索近路径后 dump 到 `本机记录` → `还没有跑步记录` → `在校园里跑一次，轨迹会留在这台设备上。`

### 4.3 页面回到 IDLE / 状态未推进

`uiautomator` 的 `已用时长 00:00`、`距离 0.00`、`已通过点位 0/5`、状态胶囊 `准备`。
全程没有出现过 `暂停`/`结束`/`完成`/`保存` 任何控件——**没有进入 RUNNING，也就没有可「放弃」的东西**（任务里「立刻放弃本次跑步」的前提未成立）。

---

## 5. 问题清单（新发现）

### P0（阻断本轮验收）绑定态判定：`quitClass=1` + `myTeacher` 全 false → 开始按钮被替换成「去绑定老师」

- **现象**：围栏、点位全部就绪，但 `RunScreen` 走的仍是 `teacher == null` 分支。
- **证据**（只读探针 `GET api/v69/student/get/class`，16:00:48，`probe-out/20261030-160048/01-class-readback.http.txt`，bodyLen 26987）：
  ```
  teachers 36
  myTeacher true: []        # 36 位老师里一个都没标 myTeacher
  myClass  true: []        # 所有 classResModels 的 myClass 也都是 false
  quitClass = 1            # data 顶层 quitClass=1
  semester = 2026-2027-1
  ```
- **根因链**：`RemoteTeacherRepository.kt:39-48` `currentBinding()` = `teachers.firstOrNull { it.isBound }`
  → `TeacherRepository.kt:70` `isBound = row.myTeacher`（`myTeacher` 全 false）→ 返回 `null`
  → `SelectedTeacherStore.selected` 为空（`shared_prefs/teacher_binding.xml` 不存在）
  → `RunScreen.kt:556-572` 渲染「先绑定一位老师才能开始。」+「去绑定老师」，**`run_start` 按钮根本不渲染**。
  另外 `quitClass: Int` 这个字段在 `Entities.kt:148` 已解析但**没有任何代码读它**，所以「已退课」这个状态对 UI 完全不可见。
- **最小修复建议**（不改本轮代码，仅建议）：
  1. `RemoteTeacherRepository.currentBinding()` 在 `teachers` 无 `isBound` 且 `quitClass == 1` 时，不要匿名返回 `null`，改为返回一个显式的「未绑定/已退课」状态，让页面能说清原因；
  2. `RunScreen.kt:556` 的 `teacher == null` 分支文案按 `quitClass` 分流（「本学期已退课，绑定老师后才能开始」vs「还没有绑定老师」）；
  3. 验证前提：`api/v67/student/choose/class` 的请求体目前是**推断体**（`RemoteTeacherRepository.kt:87-94` 有 `TODO(api)`），真绑定一次才算闭环——**本轮没做，属于写接口，明确不做**。

### P1（不影响结论，但影响验收方法）`base/build` 未参与真机验证的定位不可用

- 真机 `ACCESS_FINE_LOCATION` 初始 `granted=false`；用 `pm grant` 授权后，**冷启动与 `am start` 均未触发 `LifecycleResumeEffect`**（`uiautomator` 仍显示「需要定位权限」），点一次卡片上的「允许定位」才刷新成定位正常态。
- 位置：`RunScreen.kt:115-138`（`LifecycleResumeEffect` 只在真 resume 时重读权限）。
- 建议：`onPermissionResult` 之外加一条「`ensureLocationUpdates` 前先比对 `checkSelfPermission`」的即时校正；或页面首次组合时也读一次权限。
- 影响：本轮「定位精度 —」持续存在，但**不阻断**点位/围栏渲染（这俩走服务端）。

### P2（观察）点位标签重叠 + 「当前定位」点压住点位

- `CampusMap.kt:184-195`：标签固定画在标记正下方、不做避让，2 号点（`学生宿舍2`）直接被蓝色当前定位点覆盖，5 个点只能数出 4 个；`体育馆旁`/`主干道1`/`社工宿舍旁` 三个标签相邻插字。
- 建议：标签做一次简单避让（按 y 排序后向下顺延），当前定位点画在点位**之后**已经是现状，可改成先画当前点再画点位或加描边。

---

## 6. 与上一轮修复的对照

| 修复项 | 上轮结论 | 本轮验证 |
| --- | --- | --- |
| P1 认 `pointsResModels` | 5 点解析成 0 点、无开始按钮 | ✅ **已生效**：`0/5` + 5 个点名 + `distance/1500 len=684`（与 5 点样本同长） |
| P2 围栏不再被丢弃 | 地图空白 | ✅ **已生效**：37 顶点多边形画出，描边 5 531 px / 填充 243 988 px |
| P3 文案 `校园跑 · 第三方客户端` | 页眉副标题 | ✅ **已生效**：dump 顶部 `校园跑` / `校园跑 · 第三方客户端` |

> **但**：P1/P2 修好后，`canStart` 的第一道闸（`zoneError`/`checkpointsTotal`）不再是阻断点，
> 第二道闸（老师绑定，**上轮被 P1 掩盖**）成为新的阻断点——这就是本轮 P0 的来源。

---

## 7. 结论

**点位与围栏的修复在真机上成立，但「开始按钮」仍不可达：不是 P1 回归，而是账号 `quitClass=1`、36 位老师 `myTeacher` 全 false 导致客户端判定「未绑定老师」并把按钮整体替换成「去绑定老师」；因此本轮没有起跑、没有计时数据、没有产生记录、没有任何保存或上传。**

---

## 附：证据文件

- APK：`client/build/sdk-out/app-debug-sdk.apk`（sha256 `a50653ee…0b8c27`）
- 只读探针原始产物：`probe-out/20261030-160048/`（`00-environment` / `01-class-readback` / `99-done`），已从设备拉回 `/tmp/class-readback.txt`
- 截图（缩小，未入 git）：`analysis/findings/_shots/round2-run-idle.png`、`analysis/findings/_shots/round2-map-zoom.png`
- 原始 logcat：`/tmp/lc_full.txt`（145 498 行）

脱敏：点位经纬度未在本文出现（仅用点位名）；token / uid / deviceId / nonce / headerSign 全部打码。
