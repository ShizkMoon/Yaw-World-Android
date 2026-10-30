# 跑步真机验收 · 第四轮（起跑 → 取点 → 地图序号 → 放弃本次）

> **边界声明**：本轮**启动了跑步**（`18:43:38` → `02:51`），**没有结束**、**没有「结束并保存」**、
> **没有 `save/record`**、**没有 OBS 上传**、**没有任何写请求**。
> `18:47:17` 走完「暂停 → 放弃本次 → 确认放弃」，回到 IDLE `00:00` / `0/5`。
> 全程**没有 `pm clear`**、**没有 uninstall**（只有一次 `install -r` 覆盖安装，`firstInstallTime` 保持 `05:29:21`）；
> **没有改 `files/autologin*.json*`**（`autologin.json.hold` 与 `autologin.real.json` 原样，外部目录列表末尾可见）；
> 全程 **0 次 `v70100/login`**；**没有 git commit/push**；`client/` 产品代码**一字未改**。
> 设备只用了 `0586D49041A00540`，全程 `-s`；`emulator-5556` 未碰。

**三句话结论**

1. **取点与序号：真机成立。** `下一个（第 1 个）：体育馆旁 · 159 m` + `按序号依次到达每个点` 三次 dump 全稳定，`已通过点位` 全程 `0/5`；
   `N = 服务端数组下标 + 1` 由代码（`CheckpointTracker.kt:57`）与单测（`CheckpointTrackerTest.kt:196`）确证，但 **Canvas 上的数字本身抓不到**（§2.2）。
2. **顺序激活：真机验不了。** `policy=1` 实测拿到（§3），但设备原地不动、最近下发点也在 ~102 m 以外（半径 30 m），
   本机造不出「站到第 3 个点上」的场景；brief 不许装 mock location，故只留单测证据（§4）。
3. **零写入：确认。** `local_run_tracks.xml` 全程不存在；WireLog 10 条全是读接口、最后一条在 `18:45:16`（暂停/放弃之前）；
   `session_store.xml` md5 `9e90c145…a806` 逐字节不变（§6）。

**另有一条需要编排者关注的真实问题**：同一请求体连发三次，服务端返回三套不同点位（§7 P1-2），
这对 `policy=1` 的「第 N 个」稳定性是硬伤，但**本轮没有暴露**（进度始终 0），建议下一轮专门验。

---

## 0. 设备 / 包 / sha256 / 时间线

| 项 | 值 |
| --- | --- |
| 设备 | `0586D49041A00540`（Xiaomi 25032RP42C / Android 17 / sdk 37），freeform 栈 `[1570,70][2515,1750]` |
| 包 | `com.campusrun.client.debug`，`versionName=0.2.0-live-debug`，`firstInstallTime=2026-10-30 05:29:21`，`lastUpdateTime=2026-10-30 18:21:40` |
| 构建源改动 | `CampusMap.kt` mtime `18:13` **晚于**旧包 `16:15` → 按 brief 步骤 1 **重出包** |
| 构建命令 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com` |
| 构建尾部 | `whitebox native lib ABIs: arm64-v8a,armeabi-v7a` / `sdk dex added as classes16.dex` / `EXIT=0`（`18:20:32`→`18:20:35`） |
| 产物 | `client/build/sdk-out/app-debug-sdk.apk`，**26 084 192 B**，mtime `2026-10-30 18:20` |
| **sha256** | `ed73084d6c696ba9c106b1ee0828a1bef42c7597411455385e4faad74bf68c10` |
| BuildConfig | `SPORTS_WORLD_API_BASE_URL = "https://run.gxapp.iydsj.com"`、`VERSION_NAME = "0.2.0-live-debug"`（`client/app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java:11,13`） |
| 新串入包核对 | `放弃本次跑步` / `按序号依次到达每个点` / `run_abandon` 均在 `classes13.dex`（UTF-8 字节计数 1/1/1） |
| 安装 | `adb -s … install -r` → `Performing Streamed Install` / `Success`（MIUI 本次**未**弹「继续安装」） |
| 会话 | 复用 `shared_prefs/session_store.xml`（469 B，md5 `9e90c145…a806`，全程未变）；token `090e…1f31`（len=36）/ uid `146***78`（打码） |

### 0.1 时间线（可复核）

| 时刻 | 事件 | 证据 |
| --- | --- | --- |
| `18:18:29` | 开工，`adb devices` 两台在线 | — |
| `18:20:06`→`18:20:11` | 单测（首跑） | §1 |
| `18:20:32`→`18:20:35` | 重出包 | sha256 见上 |
| `18:21:37` | 安装前快照 `shared_prefs/` + `files/` md5 | `/tmp/r4/content_md5_before.txt` |
| `18:21:40` | `Success` | `lastUpdateTime` |
| `18:21:55` | 冷启动 `LaunchState: COLD`，`TotalTime 627ms`，直接进跑步页，**无登录页** | logcat pid 13290 |
| `18:22:01` | IDLE dump：`本次跑法：顺序跑 · 学校`、`0/5`、`00:00` | `r4_01_idle.xml` |
| `18:24:06` | 探针单独复采 `runModePolicy` | §3 |
| `18:25:43`→`18:42` | **点击注入失效**（见 §7 P0），多次 `input tap`「开始跑步」无响应 | logcat MotionEvent 有、无 UI 变化 |
| `18:43:38` | 改用键盘焦点激活「开始跑步」→ RUNNING | `r4_run_1/2/3.xml` |
| `18:43:51` / `18:43:59` / `18:44:07` | 计时 `00:15` → `00:22` → `00:31` 走字 | 同上 |
| `18:45:15` | 从「老师」页回到跑步页，RUNNING 中重放 policy→fence→points（只读） | WireLog |
| `18:46:28` | 暂停成功，`02:51`，「放弃本次」出现 | `r4_paused1.xml` |
| `18:47:14`→`18:47:17` | 确认对话框 → 点「放弃」 → IDLE | `r4_abandon_dialog.xml` / `r4_after_abandon.xml` |
| `18:49:21` | 探针以设备当前坐标复采点位（**只读**） | §4 |
| `18:55:19` | 探针**同一请求连发三次**，点位集合三次不同（P1-2） | `/tmp/r4/probe3/` |
| `18:52:59`→`18:53:04` | 单测（复跑，`--rerun-tasks`） | §1 |

---

## 1. 单测

```
$ date            # 开始
2026年 10月 30日 星期五 18:52:59 CST
$ cd client && ./gradlew :app:testDebugUnitTest --console=plain --rerun-tasks
…
> Task :app:compileDebugUnitTestKotlin
> Task :app:compileDebugUnitTestJavaWithJavac NO-SOURCE
> Task :app:processDebugUnitTestJavaRes
> Task :app:testDebugUnitTest

BUILD SUCCESSFUL in 4s
26 actionable tasks: 26 executed
$ date            # 结束
2026年 10月 30日 星期五 18:53:04 CST
```

`app/build/test-results/testDebugUnitTest/*.xml` 聚合（`--rerun-tasks` 后全部重写，mtime `18:53:04`）：

```
suites=43  tests=323  failures=0  errors=0  skipped=0
```

> 唯一告警是 `ProfileDegradationTest.kt:128:46 Unnecessary non-null assertion (!!)`（既有告警，非本轮引入）。
> 首跑（`18:20:06`）是 `UP-TO-DATE`（Gradle 输入哈希命中），故加 `--rerun-tasks` 强制重跑，两次都是 323/0/0。
> 与本轮直接相关的用例：`CheckpointTrackerTest.aSequentialRunRefusesToPassASkippedCheckpoint`（`…TrackerTest.kt:132`）、
> `sequentialNextIsTheFirstUnpassedPointNotTheNearest`（`:173`）、`orderIsTheOneBasedServerArrayIndex`（`:196`）。

---

## 2. A. 地图序号与顺序激活（能验到什么、验不到什么）

### 2.1 dump 里能拿到的（成立）

RUNNING 三连拍（`r4_run_1.xml` `18:43:51`、`r4_run_2.xml` `18:43:59`、`r4_run_3.xml` `18:44:07`）文本完全稳定：

| 元素 | 实际文本 | testTag / 源码 |
| --- | --- | --- |
| 跑法行 | `本次跑法：顺序跑 · 学校` | `RunScreen.kt:397-400`（`modeLabel(SEQUENCE)="顺序跑"`，`RunViewModel.kt:681`） |
| 已用时长 | `00:15` → `00:22` → `00:31` | `metric_time` |
| 已通过点位 | **`0/5`（三次都不变）** | `metric_points`，`RunScreen.kt:503-509` |
| 定位精度 | `±30 m`（三次都是，network provider） | `metric_accuracy` |
| **下一个（第 N 个）行** | **`下一个（第 1 个）：体育馆旁 · 159 m`**（三次都是 159 m）→ 暂停前 `129 m` | `next_checkpoint`，`RunScreen.kt:529-550` |
| 顺序提示行 | **`按序号依次到达每个点`** | `sequence_hint`，`RunScreen.kt:552-558`；常量 `RunViewModel.kt:630` |

**N=1 合理**：这是起跑后第一个未过点，`sequential=true` 时 `nextCheckpoint()` 取 `states.firstOrNull{!passed}`（`CheckpointTracker.kt:99-106`），而 `order = index + 1`（`:57`）。
「第 N 个」前缀只在 `sequential` 为真时拼出（`RunScreen.kt:534`），随机跑只会显示「下一个：」。

### 2.2 抓不到的（如实记录）

- **Canvas 自绘的 5 个序号抓不到**。序号是 `drawCheckpoint()` 里 `textMeasurer.measure(state.order.toString())` 直接画进 Canvas 的（`CampusMap.kt:227-237`），
  `uiautomator dump` 只暴露 `testTag("campus_map")` 这一个 `View` 节点，节点内无文本、无 `content-desc`。
  本轮**没有**为取证往产品代码加 `Log.d`（brief 允许但要求留痕，实际一行未加）。
- 因此 §2 的结论分两半：
  1. **文案与逻辑成立**——dump 证到「下一个（第 1 个）：体育馆旁 · 159 m」存在、N 与 `order=index+1` 一致、顺序提示行同时出现；
  2. **Canvas 上的数字本身无法从 UI 层取证**——只验了逻辑（`orderIsTheOneBasedServerArrayIndex`）与文案（`sequence_hint`），
     没有像素级证据。这是 canvas 绘制的固有边界，不是本轮遗漏。

### 2.3 顺带证到的三条

- **顺序模式配色分支被走到**：`activeId = firstOrNull{!passed}?.id`（`CampusMap.kt:71`），只有 `sequential=true` 才会给「下一个」画外环（`:208-215`）。
  dump 无法证实环，但 `sequential` 的取值来自 `policyMode == RunMode.SEQUENCE`（`RunScreen.kt:411`），而 §3 实测 `policy=1`，链路一致。
- **`0/5` 不是没在算**：`next_checkpoint` 的距离从 `159 m` 走到 `129 m`（`18:44` 一组 → `18:45` 回来时），
  说明 `checkpointTracker.update()` 在跑（`RunViewModel.kt:541`），只是没一个点进 25/30 m 半径。
  但注意两组 RUNNING dump 内部距离**三次完全一样（都是 159 m）**：network provider 在这 16 s 内没有给出新 fix，
  `ingest()` 没被调用，所以距离也不会每帧变——**别把「距离不变」当成 tracker 没跑**（§2.2 的 `0/5` 同理）。
- **顺带把「159 m」对上了账**（这也是一条正向证据）：`159 m` 只有在**先把 WGS-84 fix 转成 GCJ-02** 之后才对得起来。
  原始 fix（WGS）不加换算直接量 `体育馆旁 glat/glon` 是 491.0 m；按 `wgs84ToGcj02` 转成 GCJ 后是 **161.4 m**，
  与 UI 上的 `159 m` 差 2 m（fix 在两小时内有小幅漂移，`18:45` 那组变成 `129 m` 同理）。
  即 `ingest()` 传进 tracker 的确实是 `fix.gcj02`（`RunViewModel.kt:536`、`LocationFix.kt:20`），**datum 没有串**。详见 §4 的坐标说明。

---

## 3. B. `policy` 的实际取值

**`policy = 1`**（顺序跑）。

用 debug 客户端自带的 `EndpointProbe`（`client/app/src/main/java/com/campusrun/client/data/api/EndpointProbe.kt`）单独复采一次，
走的是**与业务完全相同的拦截器栈**（`SecureHeadersInterceptor` + `CryptoBodyInterceptor`），请求体与 `RemoteRunPolicyRepository` 一字不差
（`RunPolicy.kt:118-126`：`runMode=1, ruleUpdateTime=0, geoFenceUpdateTime=0, selectUnid=18402, operateType=0`）。

```
POST https://run.gxapp.iydsj.com/api/v70103/runModePolicy
{"runMode":1,"ruleUpdateTime":0,"geoFenceUpdateTime":0,"selectUnid":18402,"operateType":0}
→ http=200 OK elapsedMs=337 bodyLen=3367
→ {"error":10000,"message":"成功","data":{"policy":1, … }}
```

（原文 `analysis/api/probe-out/20261030-182406/01-r4-run-mode-policy.http.txt`，token/uid/DeviceId/nonce/uuid 已由探针打码。）

同一响应里顺带确认的几个值：

| 字段 | 值 | 用途 |
| --- | --- | --- |
| `data.policy` | **1** | `RunMode.SEQUENCE`（`RunPolicy.kt:25`），`sequential=true` |
| `data.runRuleModel.minDistance` | `1500` | 点位路由 `api/v560/get/1/distance/1500` |
| `data.geoFence.geoFences[0].id` / `updateTime` | `1421` / `1733276813000` | 围栏 |
| `data.runAreaModels` | **`null`** | 没有跑区列表 → `runAreaId=-1`（`RunPolicy.kt:84`） |
| `data.runRuleModel.runningPauseTime` | `900` | 单次暂停上限 900 s |

**页面表现与 `policy=1` 相符**：跑法行 `顺序跑`、`next_checkpoint` 带「第 N 个」前缀、`sequence_hint` 存在、点到点要求「先过前面的」——见 §2.1。
`policy` **不是** 0 或 1 之外的异常值，无需按 brief 停下来。

> 对照组：上一轮（`2026-10-30 05:58` 探针）同一端点返回 `policy:0`（`analysis/api/probe-out/20261030-055827` 附近）——说明这个值确实是**服务端随账号/跑区状态变的**，
> 客户端没有本地常量兜底。本轮窗口内是 `1`，前后两次业务请求（`18:43:16`、`18:45:15`）也都是 200，页面同步显示「顺序跑」。

---

## 4. C. 顺序激活的负向验证 —— **本轮未能制造，如实记录「验不了」**

### 4.1 结论

**本机无法制造「站到后面点位上」的场景，顺序激活没有在真机上被负向证伪。**

理由是可量化的，不是推脱。**先修正一个坐标系**（这条重要，第一版算错过一次）：

- `dumpsys location` 给的设备坐标是 **WGS-84**（`AndroidLocationSource.kt:221` 打的就是 `CoordinateSystem.WGS84`）；
- 点位接口的 `glat/glon` 是 **GCJ-02**（`CheckpointRepository.kt:373-377` 优先读这一对）；
- 两者直接算距离是错的。正确做法先把 fix 过 `wgs84ToGcj02`（`CoordinateTransforms.kt:22`，`LocationFix.kt:20` 的 `gcj02` getter 做的就是这件事），
  在这个纬度上偏移约 **637 m**（比校园尺度还大，不换算会把整张表算歪）。

1. 设备停在原地不动，系统给的是 **network provider** 的 `hAcc=30 m` 粗略定位。三次 dump 的「定位精度」都是 `±30 m`，显示里程 `0.00 km`。
2. 用 fix 的 GCJ 坐标去量服务端返回的点位（`POST api/v560/get/1/distance/1500`，`18:49:21`，**只读**）：

| #（order） | 点位名 | 到本机距离（fix→GCJ 后，GCJ-02 球面距离） |
| --- | --- | --- |
| 1 | 田径场4 | 260.4 m |
| 2 | 学生宿舍2 | 103.4 m |
| 3 | 田径场1 | 189.7 m |
| 4 | 社工宿舍旁 | **102.3 m** ← 最近 |
| 5 | 学生宿舍7 | 144.6 m |

3. 过点半径取服务端 `radius`（该字段本轮所有点都**没有**），缺省 `DEFAULT_CHECKPOINT_RADIUS_METERS = 30.0`
   （`CheckpointTracker.kt:9`、`:51`）。**最近点 102.3 m ≫ 30 m**，本机连「误入某点 25/30 m 内」都做不到。
4. 这不是「运气不好抽到一套远点」：本轮一共采到 **4 套点集**（`probe3` 的 a/b/c + `probe2` 的 anchor），
   把 12 个不重复点全并起来，离本机最近的仍然是上面这套里的「社工宿舍旁 · 102.3 m」；四套（a / b / c / anchor）里各自最近的点分别是
   `体育馆旁 161.4` / `主干道1 133.6` / `社工宿舍旁 102.3` / `社工宿舍旁 102.3`（单位 m）—— **没有任何一套能落到 30 m 内**。
5. 但**「102 m」这个数字不宜当成精确值**：它依赖 `wgs84ToGcj02` 的算法与服务端所用地基一致。
   反证在响应里就摆着——每个点服务端都同时给了 `lon/lat` 与 `glon/glat` 两对坐标，
   但用标准 GCJ 算法在两者之间做换算（任一方向）都差 **约 1–1.3 km**，两对坐标对不上同一套 GB 偏移。
   （具体数值见探针原文 `analysis/api/probe-out/20261030-185519/01-*.http.txt`，本报告不复述经纬度。）
   **所以本轮不裁定哪一套是准的，只给区间**：
   - 若 fix 按 WGS 直接量（不转换，即 UI 若真的错了）：最近 `田径场1 · 486.0 m`；
   - 若 fix 转 GCJ 再量（`LocationFix.gcj02` 的正确用法）：最近 `社工宿舍旁 · 102.3 m`。

   **两种假设下所有点都远在 30 m 半径之外**（最小 102 m vs 最大 30 m），所以 C 的结论不受坐标系争议影响。
   顺带一个独立佐证：UI 自己显示 `159 m`，恰好落在 161.4 m（GCJ 换算）附近而远离 491.0 m（不换算），
   说明**客户端内部是把 fix 转成 GCJ 再算的**，只是服务端两对坐标本身不自洽。
6. brief 里 C 的两种分支：
   - 「当前位置恰好在某点 25 m 内」→ **不成立**（最近 102 m 量级）；
   - 「若无任何点在 25 m 内 → 如实写验不了」→ **这一支成立**。

### 4.2 需要什么才能验

- **模拟定位**（mock location）把坐标钉到第 3 或第 5 个点上，确认 `已通过点位` 保持 `0/5`、`next_checkpoint` 仍是「第 1 个」。
  brief 明确不允许为此装 mock 工具，本轮**没有装、没有开开发者选项里的「选择模拟位置信息应用」**。
- 或者用第 1 个点的坐标做一次「合法到达」对照，再跳到第 4 个点验证「不算过」——同样需要模拟定位。

### 4.3 目前唯一可采信的替代证据（单测，不是真机）

`client/app/src/test/java/com/campusrun/client/data/run/track/CheckpointTrackerTest.kt:132`
`aSequentialRunRefusesToPassASkippedCheckpoint()`：站在第 3 个点上、第 1 个未过 → `update()` 返回空、`passedCount == 0`；
先过第 1 个，再回第 3 个位置 → 过的是第 2 个，**第 3 个不过**。对应实现 `CheckpointTracker.kt:82-91`
（`candidate = firstUnpassedIndex()`，`eligible = !sequential || index == candidate`）。
`policy=0` 的对照在 `:154`（任一未过点进半径即过）。

> 结论措辞必须精确：**「顺序激活的规则在单测里被证伪过，本轮真机无法复现负向场景；真机只证到 `policy=1`、UI 走顺序分支、`0/5` 没被乱加。」**

---

## 5. D. 「放弃本次」出口 + 零写入（交互逐步）

| # | 时刻 | 操作 | dump 观察 | 判定 |
| --- | --- | --- | --- | --- |
| 1 | `18:43:51`–`18:44:07` | RUNNING（三次 dump） | 只有 `暂停` `结束`，**`放弃` 字样 0 命中** | ✅ RUNNING 无 `run_abandon` |
| 2 | `18:46:26` | 焦点移到 `暂停`（bounds `[1643,767][2031,884]`）→ Enter | — | — |
| 3 | `18:46:28` | 暂停生效 | 计时停在 `02:51`；`定位精度` 从 `±30 m` 变 `—`；按钮变 `继续` / `结束`；**底部出现 `放弃本次`（`[1987,816][2099,854]`）** | ✅ PAUSED 才出现 `run_abandon`（`RunScreen.kt:687-726`） |
| 4 | `18:47:12` | 焦点移到 `放弃本次`（`[1960,781][2126,889]`）→ Enter | 弹窗出现 | — |
| 5 | `18:47:14` | 读弹窗 | 标题 `放弃本次跑步？`；正文 **`放弃后本次记录不会保存。计时、距离和点位进度会清零。`**；按钮 `继续跑` / `放弃` | ✅ 文案与 brief 要求一致（`RunScreen.kt:337-338`，`confirm_abandon` 在 `:345`） |
| 6 | `18:47:15` | 焦点移到 `放弃`（`[2217,976][2348,1084]`）→ Enter | — | — |
| 7 | `18:47:17` | 放弃生效 | 计时 **`00:00`**、距离 `0.00`、**`已通过点位 0/5`**、`定位精度 —`、`下一个…` 行消失、状态回 IDLE（`开始跑步` 重新出现，`去绑定` 提示行回来）、`本机记录` 仍是 `还没有跑步记录` | ✅ 完整复位 |

`abandonRun()` 源码行为与实测一致（`RunViewModel.kt:422-456`）：只接受 `PAUSED`，取消 ticker / locationJob、
停 provider、清零 `accumulatedMillis/track/checkpointTracker`、`_uiState` 回 IDLE，**全程不碰 `trackStore`、不调网络**。

### 5.1 一个被顺带证到的小事实

暂停之后再「继续跑」不会让计时跳变：`02:37`（RUNNING）→ 暂停 `02:51` → 放弃 `00:00`。
中间 `18:44:50` 我误把焦点留在「我的」tab 上按了 Enter，页面切走了，但 **RUNNING 期间切 tab 计时继续走**
（`02:18`→`02:27`→`02:37` 三次 dump），回来时仍是 RUNNING（`进行中` 状态胶囊、`199 m` 距离在缩）。
这是 round3 就有的行为，本轮再次确认。

### 5.2 「开始跑步」的点击热区比按钮低约 22 px（真机实测，非本轮改动）

`18:57` 为了复测又开了一次 IDLE dump，此时布局比 `18:43` 整体下移了 22 px（`开始跑步` 文本 `[2019,828][2131,869]`，按钮 `[1643,789][2442,906]`）。
按 `18:43` 的坐标 `(2042, 825)` 激活时，**815–826 这段落在了按钮外的容器上**（该容器 `clickable=true`）——回车没有任何反应。
这是本次布局下真实存在的 22 px 错位（Compose `NavigationBar` 高度/滚动位置差异导致），不是产品 bug，
但说明**验收脚本不能缓存按钮坐标**，每次激活前必须重新 dump 取 `bounds`。本轮后半程已改为此法。
（这段没有耗到本轮结论：§5 的有效交互全部发生在 `18:43:38`–`18:47:17`，坐标是当次 dump 取到的。）

---

## 6. 三条零写入证据

### 6.1 `TrackStore` 落盘文件：前后一致（都不存在）

`TrackStore` 的文件名先经代码确认：`PREFS_NAME = "local_run_tracks"`（`client/app/src/main/java/com/campusrun/client/data/run/track/TrackStore.kt:81`），
`MODE_PRIVATE` SharedPreferences → 设备侧路径 `/data/data/<pkg>/shared_prefs/local_run_tracks.xml`。
全仓库只有 `RunViewModel.kt:402`（`finishRun` 里 `trackStore.append(run)`）会写它。

| 时点 | `shared_prefs/local_run_tracks.xml` |
| --- | --- |
| 安装前 `18:21:37` | 不存在（`shared_prefs/` 只有 4 个文件） |
| 起跑前 `18:25:43` | 不存在 |
| 起跑后 `18:45` | 不存在 |
| 放弃前 `18:46` | 不存在 |
| 放弃后 `18:47:20` | **不存在**（`ls: No such file or directory`） |

> 说明：`ls -la` 与 `md5sum` 都做了，「一致」的形态是**前后都不存在**，不是内容相同。

### 6.2 logcat 全量 grep 禁用端点：0 命中

样本：`adb logcat -d -v threadtime`（起跑 `18:43:15` → 放弃后 `18:48`，**219 572 行**，`/tmp/r4/logcat_full_after_abandon.txt`）。

| 关键词 | 全量命中 | 只看 `WireLog` 行 |
| --- | --- | --- |
| `save/record` | **0** | **0** |
| `upload` | 36（全是 `SKIA`/`libc` 的 `MiPipelineUploadCounter`、`ro.vendor.net.upload.mark.default` 属性读取） | **0** |
| `obs` | 59（全是 `MultiScreenObserver` / `AppLifecycleObserver` / `WifiThermalObserver` 等系统 tag） | **0** |
| `OBS` | **0** | **0** |
| `run/calendar/add` | **0** | **0** |
| `choose/class` | **0** | **0** |
| `cancel/class` | **0** | **0** |
| `university/campusid` | **0** | **0** |

**整段会话 app 一共只发了 20 条请求（10 个请求 + 10 条响应），全部是读接口**：

```
GET  api/v69/student/get/class
GET  api/v70390/user/info
POST api/v70103/runModePolicy          ×2（18:43:16 冷启动；18:45:15 从老师页回跑步页）
POST api/v77/home/page
POST api/v1/getGeoFenceForRun          ×2（同上两次）
POST api/v560/get/1/distance/1500      ×2（同上两次）
POST api/v55/runnings/recordssummary/semester
```

全部 `← 200`，**没有一条 `← 4xx/5xx`**。**最后一条网络请求是 `18:45:16**`**，之后（暂停 `18:46:28`、放弃 `18:47:17`）**零网络活动** ——
放弃这条路径在网络上完全静默。
另外 `grep -c "v70100/login"` = **0**（会话复用，没有重新登录）。

> 采样窗口只到 `18:48`。`18:49:21` 与 `18:55:19` 的三次探针请求是**我手工触发的只读采样**（§4 / §7 P1-2），不在这个窗口里，
> 原文在 `analysis/api/probe-out/20261030-184921/`、`…-185519/`。它们同样只有 `POST … /distance/1500` 一条路径，无任何写端点。

### 6.3 `shared_prefs/session_store.xml` 与 `files/` 内容逐字节 diff

| 文件 | 安装前 `18:21:37` | 起跑前 `18:25:43` | RUNNING 中 | 放弃后 |
| --- | --- | --- | --- | --- |
| `shared_prefs/AwOriginVisitLoggerPrefs.xml` | `cce83bfd…0298` | 同 | 同 | **同** |
| `shared_prefs/WebViewChromiumPrefs.xml` | `edb5e5ee…8e88` | 同 | 同 | **同** |
| `shared_prefs/device_identity.xml` | `febce6d1…f04` | 同 | 同 | **同** |
| `shared_prefs/session_store.xml` | `9e90c145…a806` | 同 | 同 | **同（逐字节不变）** |
| `shared_prefs/local_run_tracks.xml` | 不存在 | 不存在 | 不存在 | **不存在（无新增）** |
| `files/profileInstalled` | `06914658…5d11` | `4a3649eb…8e87` | `8988c547…902c` | `8988c547…902c`（**放弃前后一致**） |

`files/` 清单：起跑前 `license/` + `profileInstalled` → 放弃后 `license/` + `profileInstalled`，**无新增、无删除**。
外部目录 `/sdcard/Android/data/com.campusrun.client.debug/files/`：`autologin.json.hold`、`autologin.real.json`、`probe-out/`，**两个 autologin 文件 mtime 仍是 `07:27`**。

> **一个必须说清的现象**：`files/profileInstalled` 的 md5 在四次冷启动之间**确实变了**（`0691…` → `4a36…` → `8988…`），
> 内容是一个 24 B 的二进制时间戳标记。这是 round3 §P4 记过的已知现象（每次冷启动重写），与跑步/放弃**无关**：
> 起跑前（`18:25:43`）与放弃后（`18:47:20`）**是同一个 `8988c547…`**，中间跨了起跑和放弃两个动作都没变。
> 换句话说，「冷启动会重写它」成立，「跑步或放弃会写它」**不成立**。

---

## 7. 问题清单

### P0 —— 本轮取证方式的根因（环境级，非产品 bug，但会挡住一切真机点击验收）

**`input tap` / `input swipe` 的同点注入在此 MIUI freeform 场景下调不起 Compose 的点击。**

- 受影响窗口：`com.campusrun.client.debug/com.campusrun.client.MainActivity`。
- 反证 ①（同一台设备、同一条 `adb shell input tap`）：系统设置页 `18:37` 里 `input tap 1320 1012` 点 `WLAN` **立刻跳转**；
  所以 `input` 本身、坐标、屏幕都是好的。
- 反证 ②（同一个 app）：`input swipe` **能滚动**（`18:25`、`18:29`、`18:34` 多次 dump 的坐标整体位移），说明触摸事件确实送达 app。
- 关键日志：`dumpsys input` 的 `TouchStatesByDisplay` 里目标窗口带
  `targetFlags=FOREGROUND | SPLIT | WINDOW_IS_OBSCURED_BY_HANDWRITING_WINDOW`；
  系统侧存在 `5: name=stylus-handwriting-event-receiver-0 … INTERCEPTS_STYLUS, touchableRegion=[0,0][2136,3200], touchOcclusionMode=BLOCK_UNTRUSTED`。
  即 MIUI 的手写笔浮层把「点击」判为潜在笔触并拦掉，把「拖动」放行。
- 复现：`adb shell input tap 2042 825`（IDLE 页「开始跑步」中心）→ dump 无任何变化；`input swipe 2042 825 2050 833 40` 同样无效；
  而 `input keyevent KEYCODE_TAB` + `KEYCODE_ENTER` 把焦点移到同一个按钮后按回车，**立刻进入 RUNNING**。
- 影响：本轮 §5 的全部点击改用**键盘焦点驱动**（TAB 遍历 → dump 读 `focused=true` 的 bounds 核对目标 → ENTER），
  每一步都留了焦点 bounds 作为「我确实点的是那个控件」的证据。
- 建议（给后续轮次）：真机点触验收先跑一次 `input tap` 探针；不通就走「TAB+ENTER」，别在点击上耗 15 分钟。

### P1

**P1-1 地图序号只能靠逻辑取证，没有 UI 层证据。**
`CampusMap.kt:227-237` 用 `textMeasurer.measure(state.order.toString())` + `drawText` 把序号画进 Canvas，
`campus_map` 这个节点在 dump 里没有任何子文本。若后续要断言「第 3 个点画的是 3」，需要：
(a) 语义化——给每个可见序号加一层不可见 `Text` 节点（会引入无障碍噪音，不推荐）；或 (b) 截图 + 局部裁剪比对（本轮 brief 禁止）。
`order` 本身的正确性有单测 `orderIsTheOneBasedServerArrayIndex`（`CheckpointTrackerTest.kt:196`），实现在 `CheckpointTracker.kt:57`。

**P1-2 ★ 服务端对**同一请求**返回不同的点位集合 —— 顺序跑的「第 N 个」在两次请求之间并不稳定。**

这是本轮最重的发现，证据是**完全相同的请求体连发三次**（`18:55:19`，探针，只读）：
同一坐标、同一 `uuid`、同一 `sign`、同一 `selectedUnid`，三次结果的点位集合**两两不同**：

| 请求 | order 1→5 |
| --- | --- |
| a | 体育馆旁 / 田径场3 / 教师公寓旁 / 田径场1 / 田径场2 |
| b | 体育馆旁 / 田径场3 / 教师公寓旁 / **主干道1** / 田径场1 |
| c | 体育馆旁 / **学生宿舍3 / 学生宿舍4** / 田径场1 / **社工宿舍旁** |

（原文 `analysis/api/probe-out/20261030-185519/01..03-r4-points-{a,b,c}.http.txt`；`18:49:21` 那次设备锚点采样又是第三套
「田径场4 / 学生宿舍2 / 田径场1 / 社工宿舍旁 / 学生宿舍7」。）

**这是对 `2026-10-30-run-start-e2e-round3.md` §P3 的补强，不是重复**：round3 观察到点名/顺序跨轮变了，当时的解释是
「服务端按当前位置裁点位」——位置变了，可以解释。本轮把这个解释**排除掉**：三发请求体逐字节相同
（探针对凭据字段是确定性打码，同一值同一掩码，所以三份 `-- plaintext JSON body --` 文本完全一致即可判等；
`18:49:21` 的 anchor 采样与其中两次请求体也相同）。**同一个输入产生三套输出，说明点集选择里有服务端随机性或时间桶**，
而不只是「按位置裁」。

**为什么这对 `policy=1` 是硬伤**：客户端每次页面 resume 都 `refreshZone()`（`RunViewModel.kt:174-190`），
拿到新点集后用 `rebuilt()`（`CheckpointTracker.kt:124-141`）按 **`id`** 搬运 `passed` 标记。
点集整个换掉之后：
- 已过的点可能**不在新集合里** → 该点直接消失，`passedCount` 回落（`rebuilt` 的注释自己写了「server 不再发的点就消失」）；
- 新集合里出现没去过的点，而 `order` 重新按新数组下标编 1..5，**「下一个（第 N 个）」的 N 会在跑动中跳变**；
- 顺序跑要求「先过前面的」，集合一换，前面那个可能刚变成另一个点。

本轮之所以没暴露：`passedCount` 全程是 `0`，没有进度可丢。**这是必须下一轮专门验的路径**——
用模拟定位过掉第 1、2 个点，然后 `am start` 让页面 resume 触发 `refreshZone()`，看 `已通过点位` 是否还是 `2/5`。
若会掉，可选修法：RUNNING/PAUSED 中令 `refreshZone()` 直接 return（顺便解决 P2-2）；或 `rebuilt()` 在点集变化时保留旧点而不是丢弃。

### P2

**P2-1 `files/profileInstalled` 每次冷启动重写（已知，round3 §P4 已记）。**
本轮 4 次冷启动里它的 md5 变了 2 次（`0691…`→`4a36…`→`8988…`），内容长度恒 24 B，是二进制时间戳。
它让「前后 `ls -l` 必须全等」这类严苛对比失效；本轮用**内容 md5** 而非 mtime，并把「起跑前 vs 放弃后」单独对齐才得出结论（§6.3）。
代码里搜不到写它的地方（`grep -rn profileInstalled client/` 无命中），推测在 native/白盒层。

**P2-2 切换 tab 会重放 policy→fence→points 三段只读请求。**
`18:45:15` 从「老师」页切回跑步页，WireLog 立刻出现 `runModePolicy` + `getGeoFenceForRun` + `distance/1500` 各一条。
三段都是 POST（但语义只读），在 RUNNING 中重放意味着**每秒计时之外还多三次网络往返**；校园网抖动时会拖慢 map 刷新。
建议：RUNNING 中 `refreshZone()` 直接 return（`RunViewModel.kt:174` 现在无视状态，任何 resume 都拉）。

**P2-3 IDLE 页「开始跑步」在滚动后位于视口下方，`uiautomator dump` 默认不含。**
首次 dump（`18:22:01`、`18:30`、`18:43`）都看不到按钮，必须先滚一次才出现在 `[1643,767][2442,884]`。
不是 bug（`LazyColumn` 正常行为），但会让「按钮存在吗」这类断言在没滚动时假阴性。建议验收脚本统一先滚到底再断言。

**P2-4 `v560/get/1/distance/{d}` 每个点同时下发 `lon/lat` 与 `glon/glat`，两对坐标不是同一位置的两种基准表示（相距约 1 km，且经度偏移方向相反）。**

`docs/24-api-reference.md:1022`、`:1037` 写「`glon/glat` 是 GCJ-02、`lon/lat` 是 WGS-84」——**本轮实测与该描述矛盾**：

- 以 `体育馆旁` 为例，两对坐标相距 **962.5 m**（同一个点不可能差这么多）；
- 标准 GCJ 算法在本纬度给出：GCJ 相对 WGS **偏东约 563 m、偏南约 300 m**（合 637 m）；
  而服务端这一对是 `glat/glon` 在 `lat/lon` **偏西约 665 m、偏南约 694 m**（合 962 m）——**经度方向相反**；
- 正着换、反着换，结果都差 1 km 量级。

客户端优先取 `glat/glon`（`CheckpointRepository.kt:373-377`），所以**当前行为不受影响**；
但 `docs/24` 的那句描述应改成「`glon/glat` 是 GCJ-02（客户端使用）；`lon/lat` 来源未确认，与前者不是标准 GB 偏移关系」。
要定论得知道服务端两列各自的来源，本轮条件不足（只读、两小时窗口）。

> **（2026-10-30 补充，已定论）** 后续用 257 个点（含围栏顶点）重算，`lon/lat` 是**稳定的常数偏移**
> `+0.006471°` 经 / `+0.006246°` 纬（σ 0.4 m / 2.5 m），即 BD-09 量级、但不含 BD-09 的旋转项，
> 与标准 BD-09 还差 25–35 m；WGS-84 假设被证否（转了反而偏 1289 m）。
> 结论、改动与测试见 `analysis/findings/2026-10-30-coordinate-pair-glon-lat.md`。

---

## 附录 · 证据路径

**截图/dump（已入仓库）**：`analysis/findings/_shots/r4/`
- `r4_04_running.xml`、`r4_back_to_run.xml`（RUNNING：`0/5`、`下一个（第 1 个）…`、`按序号依次到达每个点`、`暂停`/`结束`、**无「放弃」**）
- `r4_paused1.xml`（PAUSED：`02:51`、`放弃本次` 出现）
- `r4_abandon_dialog.xml`（`放弃本次跑步？` / `放弃后本次记录不会保存…` / `继续跑` / `放弃`）
- `r4_after_abandon.xml`（IDLE：`00:00`、`0/5`、`还没有跑步记录`）

**设备侧原始快照**：`/tmp/r4/`
- `content_md5_before.txt`（安装前基线）、`state_before_run.txt`、`state_during_run.txt`、`state_before_abandon.txt`、`state_after_abandon.txt`
- `logcat_full_after_abandon.txt`（`18:43:15`–`18:48`，219 572 行，零写入 grep 的样本）
- `logcat_run_session.txt`、`logcat_tap.txt`（点击注入无效的 MotionEvent 证据）
- `r4_01_idle.xml`、`r4_12_fresh.xml`（IDLE）、`r4_run_1/2/3.xml`、`r4_paused1.xml`、`r4_abandon_dialog.xml`、`r4_after_abandon.xml`

**探针原文（已入仓库，token/uid/DeviceId/nonce/uuid 由探针确定性打码——同一值必得同一掩码，故三次请求的掩码文本全等即证明请求体逐字节相同）**：
- `analysis/api/probe-out/20261030-182406/01-r4-run-mode-policy.http.txt`（`policy=1`，bodyLen 3367）
- `analysis/api/probe-out/20261030-184921/01-r4-points-anchor.http.txt`（设备锚点下的 5 个点，用于 §4 的「最近 ~102 m」）
- `analysis/api/probe-out/20261030-185519/01..03-r4-points-{a,b,c}.http.txt`（同一请求三连发，三套不同点集，§7 P1-2）
- 各目录另有 `00-environment.http.txt`（时间、机型、SDK、APK sha256、会话摘要均为明文，掩码只作用于凭据类字段）

**构建/测试**：
- `client/build/sdk-out/app-debug-sdk.apk` sha256 `ed73084d…6c10`，26 084 192 B，mtime `18:20`
- `client/app/build/test-results/testDebugUnitTest/*.xml`（43 份，`18:53:04`，323/0/0）

**未改动**：`client/` 产品代码、`docs/`、`analysis/` 以外的任何文件；没有 git commit/push。
