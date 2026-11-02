# 采样间隔对齐官方 5 秒（S1）

结论：官方连续定位只有一种节奏 —— `setInterval(5000L)`，没有按场景覆盖；客户端注册请求已对齐，
且暂停/恢复/重建都读同一个常量。全量单测 716 例 0 失败。

## 1. 官方取值核实（business dex）

`grep -rn "setInterval(" analysis/jadx-business/sources` 命中三处，全是 5000：

| 文件:行 | 用途 | 其它选项 |
| --- | --- | --- |
| `com/zjwh/map/gaode/Oooo0.java:102` | 地图/选点（`OooO0Oo(Context)` 里 `setLocationOption` 之前） | `Hight_Accuracy`、`gpsFirst(true)`、`setMockEnable(false)` |
| `p011o00Ooooo/o000O0Oo.java:105` | 跑步 provider A | 同上但 `setMockEnable(true)` |
| `p024o00Ooooo/o000O0Oo.java:105` | 跑步 provider B（两套实现，当前构建用哪个取决于 entry） | 同 A |

- `setMinTime` / `setFastestInterval` / `setSmallestDisplacement`：**全 dex 零命中**（grep 为空），
  官方没有「最快间隔」「最小位移」对应项。
- `setSensorEnable(false)`：三处连续定位 + `OooO.java` 4 处，均为 false；与节奏无关，保持现状。
- `setLocationMode`：连续定位三处都是 `Hight_Accuracy`；只有单次/逆地理 `OooO.java:54` 是
  `Battery_Saving` 且 `setOnceLocation(true)`。
- 单次定位路径 `OooO.java:58-59`、`com/zjwh/map/gaode/OooO0OO.java:24`
  （`setOnceLocation(true)`）**不调 `setInterval`**，一次性请求不受间隔约束。
- 没有「室内/首次定位/恢复」分支出不同值：最后三次 `setInterval` 调用都发生在构造
  `AMapLocationClient` 之前；之后的停/启只走 `Oooo0.OooO0o0()/OooO0o0()`
  （`Oooo0.java:88-94`）、跑步 provider `OooO()/OooOO0()` 与 `OooOO0.OooO0o(...)`
  （只在 client 为 null 时 `setLocationOption`），重启不会改选项。

## 2. 客户端改动

`client/app/src/main/java/com/campusrun/client/data/location/AndroidLocationSource.kt`

- 常量 `MIN_INTERVAL_MILLIS = 1_000L` → `LOCATION_INTERVAL_MILLIS = 5_000L`（`internal const val`，
  测试可锁）；`MIN_DISTANCE_METERS` 保持 `0f`（官方无最小位移项）。
- API 31+ 分支 `LocationRequest.Builder(LOCATION_INTERVAL_MILLIS)` +
  `setMinUpdateIntervalMillis(LOCATION_INTERVAL_MILLIS)`；API 26–30 分支
  `requestLocationUpdates(provider, LOCATION_INTERVAL_MILLIS, MIN_DISTANCE_METERS, …)`。
- 暂停/恢复/重建：`RunSessionController.startLocation()`、`resume()`、`startTicker()` 与 service
  重建都走 `provider.start()` → `AndroidLocationSource.start()`，每次重建请求都读同一个 companion
  常量，类里没有可变的间隔字段，因此不存在「某条恢复路径回到 1 秒」。
- 「刷新位置」`requestSingleFix()`（`getCurrentLocation` / `requestSingleUpdate`）**不**套 5 秒，
  对应官方 `setOnceLocation(true)` 的单次路径；已在 KDoc 写明。

## 3. 回归验证（代码证据）

- **`TenSecondSampler` 与采样间隔无关**：`TenSecondRow.kt:146-180` 的 `onElapsed` 只接收
  `runningElapsedMillis`、`stepsSoFar`、`distanceMeters`、`nowWallMillis` 四个参数，窗口边界由
  `nextBoundaryMillis = (runningElapsedMillis / intervalMillis + 1) * intervalMillis` 按**跑步秒**
  推进；全文件没有 fix 计数或按 fix 数等分的分支。调用点只有
  `RunSessionController.startTicker()`（`tickIntervalMillis = 1_000L`）与 `resume()`。
- 新增 `TenSecondSamplerCadenceTest`：5 秒 fix fixture 下仍是每 10 跑步秒一行（10/20 秒各一行，
  5/15 秒不写行）；同一段 60 跑步秒，1 秒与 5 秒 fix 粒度产出的 `TenSecondRows` **逐字段相等**。
- **行级配速**：`RunReportBuilder` 每段配速用 `sample.timestampMillis - previous.timestampMillis`
  （`RunReportBuilder.kt:544`）与整段 `elapsed`（`:496`），没有固定的 1 秒步长；`bdS` 用
  `step * 1000 / elapsed`，同样按实际 Δt。采样变 5 秒只改变 `elapsed` 的值，不改公式。
  `theCapturedRecordReproducesEveryDerivedNumber` 仍通过。
- **`RunSessionController` 的「每秒一个点」**：ticker 仍是 1 秒一拍，但它只做计时/持久化/窗口结算，
  不产生轨迹点；轨迹点只由定位回调产生。`tickIntervalMillis` 未改（改它会让 10 秒窗口结算延迟、
  持久化粒度变粗，与官方无关）。
- `TrackMath.MAX_HOP_METERS = 150.0`、`MIN_SAMPLE_SPACING_METERS = 0.5` 未改（后者 KDoc 已说明
  5 秒下基本不触发）。
- UI 层未插值：`RunMapView` 只画收到的点。

## 4. 测试

- 新增 `LocationSamplingIntervalTest`（6 例）：常量 = 5000；最小位移 = 0；官方 dex 仍写
  `setInterval(5000L)`；两条注册分支都用同一常量且不含 `1_000L`；间隔必须是 `const val`
  （重启不可改）；一次性刷新不绑定间隔。
- 新增 `TenSecondSamplerCadenceTest`（2 例，见上）。
- 全量：`./gradlew :app:testDebugUnitTest` → **716 tests, 0 failures, 0 errors**（基线 708 + 本轮 8；
  另有并行 agent 新增 `TrackPositionNormalisationTest` 等，计数以实际为准）。

## 5. 未做 / 已知差异

- UI 地图折线在 5 秒下变粗糙：这是官方行为，按要求未在 UI 层插值补偿。
- 官方 `setLocationProtocol(HTTP)`、`setWifiScan(true)`、`setHttpTimeOut(30000)`、
  `setLocationCacheEnable(false)`、`setNeedAddress(false)` 在平台 `LocationManager` 上没有等价项
  （那是高德 SDK 的网络/混合定位参数），无法对齐，也未伪造。
- 官方跑步 provider `setMockEnable(true)`（接受模拟点）与本客户端 `RunTrack` 拒收 mock 的差异
  属于既有设计，本任务未触碰。
