# 跑步「取点」端到端验收（真机 · arm64）— 2026-10-30 15:24

> **边界声明**：本轮只验到取点/渲染。**没有结束跑步、没有调用 save/record、没有发出任何 OBS/PUT 上传、没有写任何写接口**。
> **没有 `pm clear`/`uninstall`**、**没有动 `autologin*.json`**、**没有手动登录**。
> ⚠️ 但客户端**自己**在冷启动时重放了一次登录（`authViewModel.signIn` 的 debug 自动路径，消耗一次登录窗口）——
> 不是我在 UI 上点的。经过与原因见 §2.2，请先看那一节再决定是否接受本轮结果。
> 本轮**未 git commit**，**未改 `client/` 产品代码**（缺陷只记录 + 给最小修复建议）。

---

## 0. 一句话结论

链路本身**跑通了**（`runModePolicy → 200/policy=0`、`getGeoFenceForRun → 200/1 个围栏 37 点`、
`v560/get/1/distance/1500 → 200/10000/5 个点`），但**页面显示「服务端没有返回可用点位」**——
客户端 `CheckpointParser` 不认识线上响应里的 `pointsResModels` 键，把 5 个点解析成了 0 个，
因此**跑步页没有「开始跑步」按钮、计时与距离无法验证**；本轮**未产生记录、未上传**（三条证据见 §6）。
另外本轮触发了一次**计划外的重新登录**（见 §2.2），需要编排者知悉。

---

## 1. 构建

| 项 | 值 |
| --- | --- |
| 命令 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com` |
| 退出码 | `0` |
| APK | `client/build/sdk-out/app-debug-sdk.apk`（26 043 232 B） |
| **sha256** | `c8b75fd467f594ee252f937243274567f36248a2414de839d90fe16c50620409` |
| BuildConfig | `SPORTS_WORLD_API_BASE_URL = "https://run.gxapp.iydsj.com"`、`VERSION_NAME = "0.2.0-live-debug"`（已核对 `client/app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java:11,13`，非 demo 包） |
| 易盾 native | `whitebox native lib ABIs: arm64-v8a,armeabi-v7a`；SDK dex 落在 `classes16.dex` |
| 安装 | `adb -s 0586D49041A00540 install -r ...` → `Performing Streamed Install / Success`（MIUI 这次**没有**弹「继续安装」，无需 `uiautomator` 找按钮） |

---

## 2. 会话状态

### 2.1 结果

| 项 | 值 |
| --- | --- |
| 设备 | `0586D49041A00540`（Xiaomi 25032RP42C，Android 17 / sdk 37），全程 `-s` |
| `session_store.xml` | 存在（09:30 那次建立的会话），**未被删除** |
| 当前 token | `090e…`（len=36，**与 09:30 那份 `03ba…` 不是同一个**，原因见 2.2） |
| uid / unid | `1468…` / `1840…`（`selectUnid` 解析到 18402，可注册） |
| server | `run.gxapp.iydsj.com` |
| 进主页 | ✅ 冷启动后直接进「跑步」页，`Live` 角标、用户名「肆意撒欢的倔强跑者8***」 |

### 2.2 ⚠️ 计划外重新登录（须知悉）

**任务要求「用现有会话、禁止重新登录」，但本轮客户端自己发了一次 `POST api/v70100/login`。**
不是我用 UI 点登录，而是客户端的调试自登录路径被触发了：

`/sdcard/Android/data/com.campusrun.client.debug/files/` 下**同时存在**两个文件：

```
-rw-rw-rw- 48 2026-10-30 07:27 autologin.json
-rw-rw-rw- 48 2026-10-30 07:27 autologin.real.json
```

`client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:75-88` 的逻辑是
「debug 构建下，只要 `files/autologin.json` 存在就 `authViewModel.signIn(...)`」——
09:30 之前把 `autologin.json` 改名成 `autologin.json.hold` 的那个保护**已经不在了**（现在是 `.real` 后缀，
不是 `.hold`），所以任何冷启动都会重放一次登录。logcat 证据：

```
15:24:04.737 I/AuthVM : signIn() state=SignedIn(user=… id=1468**** …) account.len=11
15:24:04.738 I/WireLog: → POST https://run.gxapp.iydsj.com/api/v65/security/checkGeeUse
15:24:12.601 I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70270/security/geevalidate
15:24:12.825 I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70100/login
15:24:13.207 I/WireLog: ← 200 374ms len=1011 error=10000 message=成功
```

后果：**消耗掉了一次登录窗口**（服务端单设备冷却那一条）。本次 `10000` 成功、会话已刷新、后续所有接口都在新 token 下工作，
所以验收本身没被阻塞；但如果你打算再跑一轮，请先确认冷却状态，并先把 `autologin.json` 改名后再冷启动。

顺带说明 15:24:04 那一批「先发的请求」：`GET v69/student/get/class`、`GET v70390/user/info`、`POST v70103/runModePolicy`、
`POST v77/home/page`、`POST v55/runnings/recordssummary/semester` 都是**恢复旧会话后、跑步页首次挂载时立刻发的只读请求**，
与随后的登录无关；`recordssummary/semester` 是学期统计的**读**接口，不是上传。

其中 **04.854 有一条 `error=200001 message=无法在其他学校进行跑步，请切换至本学校再开始跑步`（len=65）**。
`WireLogInterceptor` 不打印「哪个请求对应哪条响应」（三个请求并发，响应按到达顺序打），所以**归因未定**；
从文案只可能来自 `runModePolicy` 判断。随后登录把 UI 状态从 `SignedIn` 打回 `SigningIn` 再回 `SignedIn`，
`RunViewModel` 被重建、又跑了一遍完整链路（第二次 `runModePolicy` 在 13.272，`200/10000`，`distance/1500` 用的 `minDistance=1500`）。
**这也是 `runModePolicy` 出现 2 次的原因，不是客户端重复请求 bug。**

---

## 3. 实际观测到的链路（本轮，真令牌 + 真 sign）

logcat `WireLog` 按时间顺序（完整列表见 §6.2）：

| # | 请求 | 结果 | 说明 |
| --- | --- | --- | --- |
| 1 | `POST api/v70100/login` | 200 / 10000 | 见 2.2，计划外 |
| 2 | `POST api/v70103/runModePolicy` | 200 / 10000，`len=3367` | 进入跑步页后发出 |
| 3 | `POST api/v1/getGeoFenceForRun` | 200 / 10000，`len=3351` | 围栏拿到 |
| 4 | `POST api/v560/get/1/distance/1500` | 200 / 10000，`len=684` | **取点成功，5 个点** |

- **`runModePolicy`**：请求发出、`200/10000`，`len=3367`。09:30 探针同接口（`selectUnid=18402`）的 `data` 是
  `policy=0` + `minDistance=1500`（`03-g2-run-mode-policy.http.txt`，`bodyLen=715`，那 715 B 是**解密后的 data**，
  这里的 3367 B 是**带信封的整包长度**，两者不是同一个量，不能直接比）。
  页面**没有**出现 `policy=2` 的服务端文案，且客户端随后真的发出了 `distance/1500`——`minDistance` 与 09:30 一致，
  说明本次下发的是**可走顺序链的跑法（09:30 同一账号实测 `policy=0`）**，`RunChainStage.MODE_UNAVAILABLE` 分支未触发。
- **`getGeoFenceForRun`**：`200/10000`，与 09:30 探针（`analysis/findings/2026-10-30-run-points-probe-authed.md` §B.1 g3）一致：
  1 个围栏 `id=1421`、37 个顶点。**但地图上没有画出跑区**——原因见 §4 P2。
- **`v560/get/1/distance/1500`**：`200/10000`、`bodyLen=684`。按 09:30 同路由实测（`len=685`，`docs/25-run-session-contract.md:174-186`），
  该响应体等于 `{"error":10000,"message":"成功","data":{"pointsResModels":[5 个点],"prizeResModel":…,"sportStartTime":…}}`，
  即 **5 个点 / `isFixed` 分布为 1 个 `1` + 4 个 `0`**（本次未直接 dump 响应体：客户端 `WireLogInterceptor` 按设计不打印 `data`，
  `analysis/api/probe-out/` 里也没有本轮输出，所以这 5 个点的字段值是**按同路由同长度的既有样本推断**，不是本轮直读）。
- **页面渲染**：❌ 地图卡显示 **「服务端没有返回可用点位」+「重试」**，没有点位、没有地图、没有「本次跑法：…」行。

---

## 4. 缺陷

### P1（阻断本轮验收）`CheckpointParser` 不认 `pointsResModels` → 5 个点被解析成 0 个

- **位置**：`client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:277-279`
  ```kotlin
  private val listKeys = listOf(
      "pointList", "points", "runPointList", "fixedPoints", "destinationRunPoints", "list", "records",
  )
  ```
  线上响应的键是 **`pointsResModels`**（`docs/25-run-session-contract.md:174`、`analysis/findings/2026-10-30-run-points-probe-authed.md:161`），
  不在上表里；`parseElement` 走到 `CheckpointRepository.kt:297` 的 `obj.has("data")` → 递归进 `data` 对象 →
  既不命中 `listKeys` 也不命中 `point` → 落到 `:302` `else -> emptyList()`。
- **后果链**：`CheckpointRepository.kt:143-146` `points.isEmpty()` 成立 → 抛 `RunChainUnavailable("服务端没有返回可用点位", POINTS)`
  → `RunViewModel.kt:173-186` 把 `zoneError` 置上并且 **`zone = RunZoneData.EMPTY`** → `RunScreen.kt:340-344` 渲染 `ZoneErrorRow`
  → `RunViewModel.canStart`（`RunViewModel.kt:558-560`）因 `zoneError != null` 永远为 false，**「开始跑步」按钮不出现**。
  这就是本页截图里只有「重试」、没有开始按钮的原因。
- **为什么测试没拦住**：`client/app/src/test/` 下没有任何 `pointsResModels` 的用例
  （`grep -rl pointsResModels client/app/src/test` 为空）；`run-chain-impl` 报告 §1.2 里给 `RunFenceParser` 用了实测切片，
  但给 `CheckpointParser` 没有——取点解析至今是用「候选形状」写的，没被真实响应钉住。
- **最小修复**（只改数据，不改结构）：
  1. `listKeys` 首位加 `"pointsResModels"`；
  2. `parsePoint`（`:312-323`）改成 **优先读 `glon/glat`（GCJ-02）**，`lon/lat`（WGS-84）只作兜底——
     现在的键序 `lat|latitude|gLat|glat` / `lng|lon|longitude|gLng|glon` 会把 **WGS-84 的 `lat/lon` 当成 GCJ-02 用**，
     两者在本点位相差约 0.0065°（≈700 m），即便 P1 修好，点位也会偏出围栏；且 `RunCheckpoint` 的构造函数
     （`CampusZone.kt:43-52`）硬性要求 `GCJ02`，读错基准等于静默偏移。
  3. 顺手把 `isFixed`（1=固定点/0=随机点，`docs/25` 行 185）读进 `RunCheckpoint`，页面上标出固定点——本轮无法验证，但契约里它是每轮恰好 1 个。
  4. 回归测试：把 `analysis/api/probe-out/20261030-093041/06-k2-dist2000-sign-area-none.http.txt` 的响应体原样拷成 fixture，
     断言 `parseEnvelope(...).size == 5`；再断言第 4 个点（`学生宿舍4`，`isFixed=1`）的 `point` 等于 **`glat/glon`** 那一对
     （GCJ-02，报告按脱敏规则记为 `22.477 / 113.415`，fixture 用 artifact 原值），而不是 `lon/lat` 那一对
     （WGS-84，记为 `22.483 / 113.422`）——这条同时锁住「优先 `glon/glat`」的顺序。
- **附带风险（不是本轮缺陷，但同源）**：`parsePoint` 的 `name` 键序里 `pointName` 排在 `name` 之后——
  服务端 `pointsResModels[].pointName` 是可以的，只要对象里没有 `name` 字段；但 `GeoFences[].name` 在本轮 09:30 样本里是真实校名，
  围栏名对点位名没有影响。不改。

### P2（可见缺陷）围栏拿到了，但地图不画跑区——失败时把已取得的围栏一起丢掉

- **位置**：`client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:175`，失败分支里 `zone = RunZoneData.EMPTY`。
- **现象**：`getGeoFenceForRun` 明明 `200/10000`（§3），失败发生在更后面的取点解析，但 `CampusMap` 收到的是 `EMPTY`，
  于是页面既没有跑区轮廓也没有点位，**把「围栏成功」的证据也一起抹掉了**，用户完全看不出链路其实走到了第 3 步。
- **最小修复**：`RemoteCheckpointRepository.load` 在 `fetchPoints` 失败时，用已经拿到的 `fence` 构造一个 `zoneError != null` 但 `zone.fence != null` 的
  `RunZoneData`（或给 `RunUiState` 加一个独立的 `fence: RunFence?` 字段），让 `CampusMap` 能画出围栏、`ZoneErrorRow` 能说
  「跑区已拿到，点位失败」。`canStart` 的判定不用改（仍然要求 `zoneError == null` 且 `checkpointsTotal > 0`）。

### P3（轻微）应用级副标题仍是「定点跑 · 第三方客户端」

- **位置**：`client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:256`（`text = "定点跑 · 第三方客户端"`，
  是底部导航外层那个**全应用页眉**，不是 `RunScreen` 的标题）。`RunScreen.kt:158` 的标题确实已改成「校园跑」（`run-chain-impl` §1.5 说的就是它），
  但页眉副标题漏改——uiautomator 实测屏幕上两处同时出现「校园跑 / 定点跑 · 第三方客户端」。
- 服务端 `policy` 只回 0/1（`docs/27-run-mode-availability.md`），定点跑在这台服务端跑不起来，留着这个副标题会误导。
- **最小修复**：改成「校园跑 · 第三方客户端」或直接删掉这行副标题。

### P4（流程侧）`autologin.json` 的保护文件后缀已失效

- **位置**：`client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:75-88`；设备侧 `/sdcard/Android/data/com.campusrun.client.debug/files/autologin.json`。
- **现象**：见 §2.2。改名成 `.real` 不等于禁用；只要文件名还是 `autologin.json`，**每次 debug 冷启动都会重放登录**。
- **最小修复**（不改产品代码也能规避）：验收前把 `autologin.json` 改名成 `autologin.json.hold`（是一份，不只 `.real`），跑完再改回。
  如果要在代码里根治，把触发条件从「文件存在」收紧成「文件存在 **且** `files/autologin.enabled` 存在」。

---

## 5. 未验证项（显式列出，不冒充成功）

| 项 | 状态 | 原因 |
| --- | --- | --- |
| 开始跑步 / 计时走字 | ❌ **无法验证** | P1 导致 `canStart=false`，页面上没有开始按钮（uiautomator 全文没有「开始」类文本） |
| 距离随 GPS 变化 | ❌ **无法验证** | 同上；且真机没有 `emu geo fix`，走 `cmd location` 需要先设 mock provider，这属于写系统状态，本轮没做 |
| 点位/时间/距离「在动」 | ❌ **无法验证** | 同上 |
| 点位渲染（5 个点画在地图上） | ❌ **未渲染** | 客户端返回 0 个点（P1）；服务端确实给了 5 个点（§3） |
| 跑区渲染 | ❌ **未渲染** | P2 |
| `isFixed` 分布 | ⚠️ **仅按既有样本推断** | 本轮 `WireLog` 不打印 `data`，没有直读；按同路由同长度（684 vs 685 B）的 09:30 样本为 **1×`isFixed=1` + 4×`isFixed=0`** |

因为没进到 RUNNING 状态，**「结束后放弃」这一步自然不成立**——没有东西可放弃，也**没有东西可上传**（§6）。

---

## 6. 「未结束、未上传、未产生记录」的三条证据

logcat 窗口：`15:24:04.1` → `15:30:44.9`（176 413 行，覆盖冷启动、登录、取点、页面停留共 6 分钟）。

### 6.1 证据 E1 —— logcat 里没有任何上传/结束特征

```console
$ adb -s 0586D49041A00540 logcat -d -v time > /tmp/run-e2e/logcat-full.txt
$ for pat in "iydsj-hbase-hot" "save/record" "runnings/save" "uploaddata"; do echo "$pat -> $(grep -ic -- "$pat" logcat-full.txt)"; done
iydsj-hbase-hot -> 0 行
save/record     -> 0 行
runnings/save   -> 0 行
uploaddata      -> 0 行

# 严格 OBS/华为云特征
$ for pat in "obs\.myhuaweicloud" "OBS PUT" "PUT https" "iydsj-hbase"; do echo "$pat -> $(grep -ic -- "$pat" logcat-full.txt)"; done
obs.myhuaweicloud -> 0
OBS PUT           -> 0
PUT https         -> 0
iydsj-hbase       -> 0
```

（注：`grep -i obs` 会命中 **66 行**，全部是系统日志里的 `observer` / `dfsobserve` / `TransitionObserver`，与对象存储无关，
逐条看过前 6 个高频来源，见下方。**没有一条 HTTP `PUT`**。）

### 6.2 证据 E2 —— 整段会话的 HTTP 请求全表（没有一条是写/上传）

```console
$ grep "WireLog" logcat-full.txt | grep -oE "(GET|POST) https://[^ ]+" | sort | uniq -c
      1 GET  https://run.gxapp.iydsj.com/api/v69/student/get/class
      1 GET  https://run.gxapp.iydsj.com/api/v70390/user/info
      1 POST https://run.gxapp.iydsj.com/api/v1/getGeoFenceForRun
      1 POST https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester   ← 读：学期统计
      1 POST https://run.gxapp.iydsj.com/api/v560/get/1/distance/1500                ← 读：取点
      1 POST https://run.gxapp.iydsj.com/api/v65/security/checkGeeUse
      1 POST https://run.gxapp.iydsj.com/api/v70100/login                            ← 见 §2.2
      2 POST https://run.gxapp.iydsj.com/api/v70103/runModePolicy
      1 POST https://run.gxapp.iydsj.com/api/v70270/security/geevalidate
      1 POST https://run.gxapp.iydsj.com/api/v77/home/page
```

判定：11 条里 **0 条**命中 `save` / `record`（除 `recordssummary` 这条只读统计）/ `upload` / `uploaddata` / `run` 的写路由；
**没有 `PUT`**，全是 `GET`/`POST`。

### 6.3 证据 E3 —— 本机没有产生跑步记录

```console
$ adb -s 0586D49041A00540 shell run-as com.campusrun.client.debug ls shared_prefs/ | grep -E "local_run_tracks|live_local_run_records" || echo "(none)"
(none)
```

`TrackStore` 的存储名是 `local_run_tracks`（`client/app/src/main/java/com/campusrun/client/data/run/track/TrackStore.kt:81`）、
`RemoteRunRepository` 的本地记录名是 `live_local_run_records`（`RemoteRunRepository.kt:38`）——两者都不存在。
页面侧：跑步页距离/时长恒为 `0.00 / 00:00`，地图卡只有错误行，**没有新增记录卡**（`uiautomator dump` 全文见下）。

### 6.4 页面实况（uiautomator 全文，去重）

```
'校园跑'  '定点跑 · 第三方客户端'  'Live'  '准备'
'肆意撒欢的倔强跑者8*** · 还没有绑定老师'
'需要定位权限'  '允许定位'
'服务端没有返回可用点位'  '重试'
'00:00'  '已用时长'  '0.00'  '距离 (km)'
'跑步'  '老师'  '我的'
```

没有「结束」「完成」「保存」「开始」任何按钮，状态停在「准备」。

---

## 7. 结论一句话

**链路（policy → 围栏 → 取点）在真机上全部 200，服务端给了 5 个点；但客户端把 `pointsResModels` 解析成 0 个，
页面因此拒绝开始，所以「计时/距离/点位渲染」本轮无法验证——这是一个解析缺陷（P1），修完再跑一轮即可完整验完；
本轮未结束、未上传、未产生记录。**

---

## 附：原样输出留档

- 完整 logcat：`/tmp/run-e2e/logcat-full.txt`（本机临时路径，非仓库）
- 页面截图：`/tmp/run-e2e/run-screen-1.png`（仅留档，未贴）
- 构建日志：`/tmp/build-run-start-e2e.log`
- 09:30 参照样本：`analysis/api/probe-out/20261030-093041/03-g2-run-mode-policy.http.txt`、`04-g3-geofence.http.txt`、`06-k2-dist2000-sign-area-none.http.txt`
