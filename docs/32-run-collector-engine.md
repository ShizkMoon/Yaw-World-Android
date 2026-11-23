# 32 采集引擎：判定层在 Rust，适配层在 Kotlin

## 0. 结论

真跑的判定层现在只有一份实现，在 `core/src/collect/`。Kotlin 不再判收点、不再建行、不再算十秒窗口，它只把事件推过 JNI 并把引擎答的行挂回会话。原来那四个 Kotlin 类（`RunSessionMachine.ingest`、`RunTrack.append`、`TrackPointScore`、`TenSecondSampler`）连同它们的直接单测已删除，没有留兜底：`.so` 装不上就是起跑拒绝，不是悄悄退回旧路径。

行是 `ReportSample` 的 11 个键，与包体层读回的列同一份定义（`core/src/report/rows.rs:79-110`）。`bdG` 与 `speed` 不在其中，由包体层从已有的列算出，见 §3。

## 1. 分层

| 职责 | 位置 | 归属 |
| --- | --- | --- |
| 位置与传感器来源 | `client/.../data/location/AndroidLocationSource.kt`、`.../data/run/sensor/RunSensorRecorder.kt`、`.../data/run/session/RunSessionService.kt`、`.../data/location/DefaultLocationProvider.kt` | Kotlin，未改 |
| 事件编排、会话并回、打卡点、落盘、上传 | `client/.../data/run/session/RunSessionController.kt`、`RunCollector.kt` | Kotlin |
| 收点、建行、十秒窗口、围栏、屏幕列 | `core/src/collect/mod.rs`、`sampler.rs`、`score.rs`、`core/src/geo.rs` | Rust |
| 包体与派生列 | `core/src/report/rows.rs`、`core/src/track.rs` | Rust |

时钟归 Kotlin。每个入口都从调用方拿「现在」：`nowElapsedMillis` 是 `SystemClock.elapsedRealtime()`，`nowWallMillis` 是 `System.currentTimeMillis()`。引擎里没有任何一处读平台时钟，所以暂停的算术在 `cargo test` 里可重放。

Kotlin 侧的两个对象是这次切换唯一的接口面：`RunCollectorEngine`（八个 `String → String`）与 `NativeRunCollector`（转发到 `NativeCore.collectorXxx`）。控制器与单测都只认前者，桩可以整体替换（`client/app/src/test/.../session/FakeCollectorEngine.kt`）。

## 2. 八个 JNI 入口

`core/src/jni.rs:225-333` 的 `Java_com_campusrun_client_data_api_NativeCore_collectorBegin/Restore/Fix/Tick/ScreenState/Pause/Resume/Finish`，与 `core/src/ffi.rs` 的 C ABI 同源，都调 `core/src/collect/mod.rs` 的 `*_json`。

| 入口 | 请求键 | 应答 | 空会话/坏文档 |
| --- | --- | --- | --- |
| `collectorBegin` | `nowElapsedMillis`、`nowWallMillis`、`timeIntervalSeconds`、`fence`（可空，`[lat,lng]` 环） | `Snapshot` | `{"error":...}` |
| `collectorRestore` | §7 的 13 个键 | `Snapshot` | 同上 |
| `collectorFix` | `nowElapsedMillis`、`lat`、`lng`、`timestampMillis`、`accuracyMeters?`、`altitudeMeters?`、`satellites`、`provider`、`speedMetersPerSecond`、`isMock` | `FixAnswer`（`Snapshot` 平铺 + `appended`/`rejection`/`rowType`/`addedMeters`/`row?`） | 同上 |
| `collectorTick` | `nowElapsedMillis`、`nowWallMillis`、`stepsSoFar`、`timeIntervalSeconds?` | `TickAnswer`（`Snapshot` 平铺 + `wroteWindow`/`row?`） | 同上 |
| `collectorScreenState` | `screenOff`、`nowWallMillis` | `Snapshot` | 同上 |
| `collectorPause` / `collectorResume` / `collectorFinish` | `nowElapsedMillis` | `Snapshot` | 同上 |

进程内只有一个会话：`static SESSION: OnceLock<Mutex<Option<Collector>>>`（`core/src/collect/mod.rs:673`）。`Collector::new()` 是空会话，`status = Idle`，任何入口在它上面都是无操作并回空快照。`FixAnswer` 的三态由 `(appended, rowType)` 说清：`rowType = -1` 被拒、`rowType = 7` 收下了但这一跳不计里程、其余是有效行。

## 3. 出口形状：11 键，不是 12 列

| 键 | 类型 | 来源 |
| --- | --- | --- |
| `lat` / `lng` | f64 | GCJ-02，调用方换好送达（datum 是平台的事） |
| `timestampMillis` | i64 | fix 自带的墙钟毫秒，原样回传 |
| `accuracyMeters` | f32? | `Location.getAccuracy()`，`NaN` 落 `null` |
| `altitudeMeters` | f64? | `Location.getAltitude()` |
| `satellites` | i32 | `GnssStatus.usedInFix` |
| `rowType` | i32 | `0` 有效 / `8` 恢复后首点 / `3` 围栏外 / `7` 跳变 / `-1` 被拒 |
| `startsNewSegment` | bool | 暂停恢复后第一行 |
| `locType` | i32 | `1` GPS、`4` 网络、`5` 缓存，按 provider 如实写 |
| `rowState` | i32 | `1` 亮屏、`2` 息屏、`3` 息屏超过 60 秒 |
| `stepDistance` | f64 | 恒 `0.0`，见 §6 第 5 条 |

`bdG` 与 `speed` 不在出口里。`bdG` 由 `locType` 加卫星数在包体层分三档派生（`core/src/report/rows.rs` 的 `gps_status()`），`speed` 由相邻两行的球面距离与时间差算出。引擎若自己写一列，就等于给同一件事造第二个来源，两边迟早对不上。

**别和生成器混。** `genRunTrack` 的 `fixes_json`（`core/src/track.rs:362`）吐的是伪造轨迹的 12 列：`bdG`、`speed` 是生成器有而采集行没有的（包体层自己派生，多一个来源就多一处漂移），`startsNewSegment` 是采集行有而生成器没有的；采集行是 11 键。两者服务不同的链路，键名相同不代表同一张表。

## 4. 一次 fix 判两次，两次不合并

判「这个点收不收」是官方的 `isValidPoint` 打分，判「这一跳算不算里程」是官方的配速门，后者在 `core/src/report/rows.rs:414` 的 `counts_toward_distance`，包体链复用同一个函数，所以两处不可能漂。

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
| 9 | 以上都不是 | 行 `0`（有效行在围栏外则改 `3`），加 haversine |

打分四维与阈值在 `core/src/collect/score.rs`：卫星 `<3/3-4/5-7/8-14/≥15` → `0/5/15/25/30`，精度 `<10/[10,50)/[50,100)/≥100` → `30/20/10/0`，速度 `>0` → `10`，`bdG` 固定 `15`（见 §6 第 8 条）。合计严格大于 `65` 才收。

被拒的行照旧进轨迹、照旧上传：官方 `getLocList` 没有类型过滤，包体少了这些行就和服务端的观察对不上。

## 5. 十秒窗口

`core/src/collect/sampler.rs` 的 `Sampler::on_elapsed` 只在跑步钟越过下一个 10 秒边界时结一行，一行 `StepRow` 加一行 `SpeedRow`，两边 `id` 相同：

- 步数是**差值**不是累计值：`(steps_so_far - window_steps).max(0)`，计数器回退（重启、清数据）写 0 而不是负数。
- 距离同理取差，钳零。
- `queueNum = analysisQueueNum(running_elapsed / 1000, timeInterval)`，`timeInterval < 10` 时时整场都是 0（不分段）。
- 一次调用跨过多个边界只结**一个**窗口：那段时间没有传感器读数，补出来的增量是编的。边界随后跳到 `running_elapsed` 之后的下一个 10 秒点。
- `min_diff = 1000.0`、`avg_diff = max_diff = 0.0` 是官方样本的形状，不是计算出来的值。

暂停冻结步数靠两处配合：控制器 `pause()` 后跑步钟不再推进，边界过不去；适配层的 `StepCounterAccumulator` 在 `RunSensorRecorder.start()` 时重取基线，暂停期间走的步进不了累计值。恢复后第一个窗口的差值被钳到 0，不会把暂停的步数补进来。

## 6. 八个缺口的处置

| # | 官方口径 | 本仓做法 | 落点 |
| --- | --- | --- | --- |
| 1 | 暂停后步数不计 | 补。跑步钟冻结 + 适配层重取基线 + 差值钳零 | `mod.rs:563`、`sampler.rs:173` |
| 2 | `locType` 1/4/5 | 补。按 provider 如实写，网络点 `4`、缓存点 `5` | `score.rs`、`mod.rs` 的 `loc_type` 分支 |
| 3 | `MyLocation.state` 1/2/3 | 补。只进不退：亮屏后永远不再写回 `1`，息屏满 60 秒升 `3` | `mod.rs:596` 的 `promote_row_state` |
| 4 | `changeInArea(false)` → `type 3` | 补。`point_in_ring` 射线法判围栏，只有有效行会被改标 | `core/src/geo.rs`、`mod.rs:619` |
| 5 | `stepDistance` | 不补。Android 没有等价 API（没有「计步器给出的距离」），写 `0.0` 而不是从步数推 | 见下 |
| 6 | `type 2` | 悬置。24 条真机记录里 12 行、口径未定，引擎不产这个类型 | — |
| 7 | mock 点 | 继续丢。不建行、不上传，跑者仍能看到告警（`usedMockFix`） | `mod.rs:471` |
| 8 | 卫星 0 全拒、`bdG` 固定 15 | 维持官方口径。0 卫星落在 0 分档，最理想情况 55 分也不够；`bdG` 取官方 `other` 档 15，不从精度二次推导 | `score.rs` 模块注释 |

第 5 条的后果是上传的 `stepDistance` 恒为 0，与服务端样本里两条锁值记录（`99.94087409973136`、`8.97610263824463`）不同形。这是记录在案的口径差，不是漏算。

第 8 条的方向性：三维真值只会把总分压到官方值或以下，所以这道闸可能漏收官方会收的点，不可能反过来。

## 7. 进程死而复生

`RunSessionState` 每 5 秒（以及每次状态变化）落盘，恢复走 `collectorRestore`：

| 键 | 含义 |
| --- | --- |
| `nowElapsedMillis` / `nowWallMillis` | 恢复这一瞬的两个钟 |
| `status` | `RUNNING` / `PAUSED` |
| `accumulatedMillis`、`savedAtElapsedMillis` | 落盘时的跑步钟与落盘时刻 |
| `startedAtEpochMillis` | 起跑的墙钟，每行 `flag` |
| `distanceMeters`、`stepsSoFar`、`timeIntervalSeconds` | 累计值与分段参数 |
| `rowState` | 屏幕列的当前值（可空，空则取最后一行的） |
| `fence` | 围栏环 |
| `samples`、`stepRows`、`speedRows` | 已有的行，恢复后接着往后写 |

死着的那段不计入跑步时间：`RUNNING` 从 `now` 重新起算、累计值只加到 `savedAt` 那一刻；`PAUSED` 本来就不走，恢复了也还是停着。恢复后第一条有效 fix 是行 `8`（`startsNewSegment = true`），这一跳不计里程。

`rowState` 单列一个键，是因为最后一行可能比最后一次屏幕广播更早：息屏后进程就死了的话，磁盘上最后一行的 `rowState` 还是 `1`，只有会话自己的列记着 `2`。语料用例 `restore_after_screen_off` 钉的就是这条。恢复时探针给 `row_state` 优先，缺了才退回最后一行的值。

## 8. 金标语料

删除 Kotlin 判定层之前，先让它跑出一份金标：`client/app/src/test/.../collect/CollectorCorpusGeneratorTest.kt` 用真 Kotlin 状态机驱动 11 个场景，把每一步的入口文档和出口快照写成 `core/fixtures/collector_corpus.json`（11 例、135 个 op），Rust 侧 `core/tests/collector_corpus.rs` 逐 op 重放，逐字段比对。生成器随后删除，出处留在 git 历史里。

场景覆盖：直行 GPS、暂停恢复、被拒点、跳变、围栏外、十秒窗口与 `queueNum`、冻结的计时轴、屏幕列单调、恢复（跑动中／暂停中／息屏后）。比较器按 `expected` 里出现的键名逐个比，`row`／`steps`／`speed` 整结构比，没有容差。

**一次差点被误判成浮点分叉的事故**：第一轮语料报 14 处 `fix.addedMeters` 差 1-2 ULP。两侧把中间量打成 bits 对过（`lat1`、`lat2`、`dLat`、`dLng`、`h`、`sqrt(h)`、`asin`、`dist`），JVM 与 Rust 逐位一致：`straight_gps_run` 第 15 个 op 两侧都是 `dist 40263edf58f5b966`，即 `11.122797756190902`。真正的差在生成器：它记的是 `state.distanceMeters - before`，累计值的减法在这里没有抵消保护（两个操作数不在 2 倍以内），`33.36838994273444 - 22.245592186543533` 恰好是语料里的 `11.122797756190906`。改成引擎答的 `addedMeters`（纯跳距）后 19 处分歧全消（另 5 处是同一批 hop 连带出来的 `distanceMeters` 等字段，随 `addedMeters` 一起对齐），没有加任何容差。结论：两平台的三角调用在这批输入上没有分叉，`docs/28` §8 关于 x64 三角的表述不需要修改，`core/src/report/rows.rs` 里 `haversine_matches_the_java_oracle_bit_for_bit` 继续钉着位级一致。

顺带记一笔：`Math.toRadians(x)` 在这个 JDK 上与 `x * (PI / 180)` 逐位相同（Rust 的 `to_radians` 用后者）；写成 `x / 180 * PI` 则可能差 1 ULP。以后看见 `lat2` 的 bits 变了，先查这里。

## 9. 客户端切换

删掉的是判定层和它的直接单测：`RunSessionMachine.kt`、`RunTrack.kt`、`TrackPointScore.kt`、`TenSecondSampler`（`TenSecondRow.kt` 只留数据类）以及 `RunTrackTest`、`TenSecondRowTest`、`TenSecondSamplerCadenceTest`、`TrackPointScoreTest`。`TrackSample`、`TrackMath`、`SampleRejection` 迁到 `TrackSample.kt`：它们描述行的形状，下游（`RunReportBuilder`、`CoreRunPacket`、`TrackStore`）还在用。

新增 `RunCollector.kt`（接口、真实现、JSON 编解码、围栏环提取）、`RunSessionState.rowState`（屏幕列要跨进程活着）、`RunSessionEvent.EngineUnavailable`（`.so` 起不来时明说，而不是悄悄起一个 0 公里的跑）。`RunSessionService` 注册 `ACTION_SCREEN_ON/OFF` 广播转进 `onScreenState`。

下游一行没改：`buildSavedRun` → `RunUploadQueue` → `build_run_packet` 走的是同一条链，采集行只是换了个生产者。测试用 `FakeCollectorEngine` 复刻可观察契约（钟怎么走、出口形状、十一键怎么填），判定规则不在桩里复刻——那些有 Rust 单测与金标语料。

一个坑记在这里：桩若不实现「mock 点不建行」，`mockFixesAreFlaggedAndNeverCounted` 会挂在 `samples.size` 上，然后 `runTest` 清场时会无限推进虚拟时间去跑还活着的 ticker，把断言失败变成 OOM。桩现在按一小时的拍数上限自己收掉会话（`TICK_BUDGET`），失败就不再被掩盖。

## 10. 未决

- `stepDistance` 恒 0 与服务端样本不同形，见 §6 第 5 条。
- `type 2` 没有实现，24 条真机记录里那 12 行的语境还没定。
- 卫星 0 全拒会让网络点、冷启动点在户外也收不进来；要改就得先有官方那侧的证据。
