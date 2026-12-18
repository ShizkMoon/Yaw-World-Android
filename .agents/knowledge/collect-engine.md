---
name: collect-engine
description: 采集判定引擎规则（yaw-world-core/protocol/src/collect/ 唯一规则文档）：八入口、11 键出口、拒因顺序、打分表、十秒窗口、恢复语义
updated: 2026-12-14
---

# 采集判定引擎（`yaw-world-core/protocol/src/collect/`）

真跑的判定层只有这一份实现：收点、建行、十秒窗口、围栏、屏幕列全在 Rust。Kotlin 只剩事件编排与适配，接口面是 `RunCollectorEngine`（八个 `String → String`）与 `NativeRunCollector`（转发 JNI）；控制器与单测都只认前者，桩可整体替换。**时钟归 Kotlin**：每个入口从调用方拿「现在」（`nowElapsedMillis` / `nowWallMillis`），引擎不读平台时钟，暂停算术在 `cargo test` 里可重放。`.so` 装不上就是起跑拒绝，没有兜底。

## 八个 JNI 入口

`collectorBegin / Restore / Fix / Tick / ScreenState / Pause / Resume / Finish`（`yaw-world-core/protocol/src/jni.rs`），门面在 `yaw-world-core/protocol/src/ffi/run.rs`（`collector*_json`），引擎是 `collect/mod.rs` 的 `Collector` 与 `pub(crate) live_run()` 单槽。进程内单会话（`static SESSION: OnceLock<Mutex<Option<Collector>>>`）；空会话上任何入口都是无操作并回空快照。各入口请求键：Begin 要 `nowElapsedMillis/nowWallMillis/timeIntervalSeconds/fence(可空)`；Restore 要 13 键（见下「恢复」）；Fix 要定位点九键；Tick 要 `stepsSoFar` 等；其余只要时钟。

## 出口形状：11 键，不是 12 列

| 键 | 来源 |
| --- | --- |
| `lat` / `lng` | GCJ-02，调用方换好送达（datum 是平台的事） |
| `timestampMillis` | fix 自带的墙钟毫秒，原样回传 |
| `accuracyMeters` | `Location.getAccuracy()`，NaN 落 null |
| `altitudeMeters` / `satellites` | 平台值 |
| `rowType` | `0` 有效 / `8` 恢复后首点 / `3` 围栏外 / `7` 跳变 / `-1` 被拒 |
| `startsNewSegment` | 暂停恢复后第一行 |
| `locType` | `1` GPS、`4` 网络、`5` 缓存，按 provider 如实写 |
| `rowState` | `1` 亮屏、`2` 息屏、`3` 息屏超 60 秒。**官方原语义是「3 = 解锁（USER_PRESENT）」**——收集器没有解锁广播源，用「息屏超 60 秒」近似，是有意设计偏离，不是笔误 |
| `stepDistance` | 恒 `0.0`（见下缺口表） |

**`bdG` 与 `speed` 不在出口里**：由包体层从已有列派生（`yaw-world-core/protocol/src/report/rows.rs` 的 `gps_status()` 与相邻行球面距离）。引擎自己写一列等于给同一件事造第二个来源。**别和生成器混**：simRun 生成的 RunRecord（`fixes` 相对秒 + 累计步数，经 `SimRecordBuilder` 转 TrackSample 与 10 秒行）与采集行是两张表，键名相同不代表同一张表（见 [[record-generate-upload]]）。

## 一次 fix 判两次，两次不合并

判「收不收」用官方 `isValidPoint` 打分（见 [[run-session-contract]] 权重表），判「这跳算不算里程」用配速门（`counts_toward_distance`，包体链复用同一函数，两处不可能漂）。拒因按序判定，命中即停：

| 顺序 | 条件 | 结果 |
| --- | --- | --- |
| 1 | `isMock` | 不建行，`rejection = "MOCK"` |
| 2 | 坐标不可信（非有限、越界） | 行 `-1`，`"IMPLAUSIBLE"` |
| 3 | `provider != "gps"` | 行 `-1`，`"SIGNAL"` |
| 4 | 打分 ≤ 65 | 行 `-1`，`"SIGNAL"` |
| 5 | 第一点 | 行 `0`，加 0 米 |
| 6 | 恢复后首点 | 行 `8`，加 0 米，清恢复标志 |
| 7 | 与上一有效点坐标完全相同 | 行 `-1`，`"SAME_AS_LAST"` |
| 8 | 配速门不过（>150 m 或 <2.0 min/km） | 行 `7`，加 0 米，基线推进 |
| 9 | 都不是 | 行 `0`（围栏外改 `3`），加 haversine |

**被拒的行照旧进轨迹、照旧上传**：官方 `getLocList` 没有类型过滤，包体少了这些行就和服务端的观察对不上。

## 十秒窗口（`collect/sampler.rs`）

只在跑步钟越过下一个 10 秒边界时结一行（`StepRow` + `SpeedRow`，`id` 相同）：

- 步数与距离都是**差值不是累计值**：`(steps_so_far - window_steps).max(0)`，计数器回退写 0 不写负数。
- `queueNum = analysisQueueNum(running_elapsed / 1000, timeInterval)`；`timeInterval < 10` 时整场都是 0（不分段）。
- 一次调用跨过多个边界**只结一个窗口**——那段时间没有传感器读数，补出来的增量是编的；边界跳到 `running_elapsed` 之后的下一个 10 秒点。
- `min_diff = 1000.0`、`avg_diff = max_diff = 0.0` 是官方样本的形状，不是计算值。
- 暂停冻结靠双机制：控制器 `pause()` 后跑步钟不再推进（边界过不去）+ 适配层 `StepCounterAccumulator` 重取基线（暂停期间的步进不了累计值）。

## 八个缺口的处置

| # | 官方口径 | 本仓做法 |
| --- | --- | --- |
| 1 | 暂停后步数不计 | 补（见上双机制） |
| 2 | `locType` 1/4/5 | 补，按 provider 如实写 |
| 3 | `rowState` 1/2/3 | 补，**只进不退**：亮屏后不再写回 1，息屏满 60 秒升 3。官方 3 是解锁，见出口表注 |
| 4 | 围栏外 → type 3 | 补，射线法判环，只有有效行改标 |
| 5 | `stepDistance` | **不补**：Android 没有等价 API，写 `0.0` 而不是从步数推。官方口径是**累计位移累加器**（double 米不取整，每有效点按 4 个互斥分支写；伪步补偿 `0.8×Δ步数`、cap `0.2×selDistance`；dex 里**不存在步幅系数**，「步数×0.7」是早期误判）；不上传、不进签名。与服务端样本两条锁值记录不同形，是记录在案的口径差 |
| 6 | `type 2` | 悬置：24 条真机记录里 12 行、口径未定，引擎不产 |
| 7 | mock 点 | 继续丢（不建行不上传），跑者仍看到告警。官方 `setMockEnable(true)` 照收 mock 点、`isValidPoint` 不看 mock 标记 |
| 8 | 卫星 0 全拒、`bdG` 固定 15 | 维持官方口径；方向性：三维真值只会压低总分，这道闸可能漏收官方会收的点，不会反向 |

## 恢复（进程死而复生）

`RunSessionState` 每 5 秒（及每次状态变化）落盘，恢复走 `collectorRestore` 的 13 键：两个钟、`status`、`accumulatedMillis`/`savedAtElapsedMillis`、`startedAtEpochMillis`、`distanceMeters`/`stepsSoFar`/`timeIntervalSeconds`、`rowState`（单列一键：磁盘上最后一行可能比最后一次屏幕广播更早）、`fence`、`samples`/`stepRows`/`speedRows`。

死掉的那段**不计入跑步时间**：RUNNING 从 `now` 重新起算、累计值只加到 `savedAt` 那刻；PAUSED 恢复了还是停着。恢复后第一条有效 fix 是行 `8`（`startsNewSegment=true`），这一跳不计里程。

## 引擎正确性的判据

规则的逐字段断言钉在 `yaw-world-core/protocol/src/collect/` 各模块的单测里；设备接线由 androidTest 的 `CollectorEngineSmokeTest`（真 `.so` 跑一整场）验证。曾经的金标语料对拍（`yaw-world-core/protocol/fixtures/collector_corpus.json` + `core/tests/collector_corpus.rs`，迁移前 Kotlin 状态机跑出的 11 例 135 op 金标）于 2026-11-28 整体删除：用户拍板黑箱字节对拍由数据可视化复检替代——对人眼黑箱的语料换成人可读的现场复查，bug 修复更依赖 app 的数据与日志本地存档（`TrackStore` / `RunSessionStateStore` / `DiagnosticsStore`）。

`Math.toRadians(x)` 在该 JDK 与 `x * (PI / 180)` 逐位相同（Rust `to_radians` 用后者）；写成 `x / 180 * PI` 可能差 1 ULP。距离或配速出现末位漂移先查这里。

## 未决

`stepDistance` 恒 0 与服务端样本不同形；`type 2` 未实现；卫星 0 全拒会让网络点、冷启动点在户外也收不进来（要改得先有官方那侧的证据）。

## 官方采样与判定环境

官方连续定位只有一种节奏：`setInterval(5000L)`（三处 provider 一致），没有按场景覆盖；`setMinTime`/`setFastestInterval`/`setSmallestDisplacement` 全 dex 零命中；单次定位路径（逆地理等）不调 `setInterval`、不受间隔约束。距离计算用 `AMapUtils.calculateLineDistance`（球面弦长，R=6 371 000，与 haversine 的 R=6 371 008.8 差一个口径）。
