# 31 真机 24 条全量统计：数据层结论

2026-11-23 这一轮把 `.tmp/official-samples/` 里 24 条真机记录的包体逐行数了一遍，反查生成器里
哪些常量只是头三条样本的巧合。24 条分成两个 cohort：2025-12 的 14 条是旧客户端，2026-05 之后的
10 条与我们要冒充的版本同期。**只有同期 cohort 的特征进生成器**，旧客户端独有的特征记在这里。

统计原始文件 `.tmp/official-samples/stat-real.txt`，样本齐套性见同目录 `MANIFEST.md`。

## 0. 结论

12 条反例里 8 条改了生成器（type 3、bdG 0、stepDistance 锁定段、count 上界、radius 长尾、
avgCadence 与 stepsNum 上界、flag 偏移窗口、type 7 的频率），4 条只记档（segment 256、type 8、
extension_json、status=1 的记录）。只有 segment 256（18 行）与 type 8（3 行）全部落在 2025-12 的
旧 cohort；extension_json 空 gzip 的 2 条与 `status = 1` 的 1 条在同期 cohort 里也有，所以这四个
现象都不是旧客户端的独有特征。

## 1. 两个 cohort

| cohort | 记录 | `allLocJson` 行数 | 行键数 | `detail.address` | `laps_json` | `segment_json.state = 256` | `type = 8` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 2025-12（旧） | 14 | 7603 | 33 | `null` | 无 | 18 行 | 3 行 |
| 2026-05 之后（同期） | 10 | 4877 | 43 | `"中山市"` | 有 | 0 行 | 0 行 |

同期 10 条的 rrid：1302342824、1303211015、1307621556、1309384093、1310057252、1310982334、
1311029149、1312394412、1348067741、1366964083。

行级分布（两个 cohort 合计 12480 行）：

| 列 | 同期 | 旧 | 合计 |
| --- | --- | --- | --- |
| `type = 0` | 4497 | 7401 | 11898 |
| `type = 3` | 230 | 67 | 297 |
| `type = -1` | 80 | 35 | 115 |
| `type = 2` | 45 | 63 | 108 |
| `type = 5` / `6` | 10 / 10 | 14 / 13 | 24 / 23 |
| `type = 7` | 5 | 7 | 12 |
| `type = 8` | 0 | 3 | 3 |
| `locType = 4` / `5` | 52 / 2 | 12 / 4 | 64 / 6 |
| `bdG = 0` | 7 | 1 | 8 |

## 2. 12 条反例的判定

| # | 现象 | 同期观测 | 旧观测 | 判定 | 落点 |
| --- | --- | --- | --- | --- | --- |
| 1 | `segment_json.state = 256` | 0 行 | 18 行 | 不改码 | 本文 §3.1 |
| 2 | `type = 3` 与 `type = 7` | 230 / 5 行 | 67 / 7 行 | 进枚举 | `TrackSample.TYPE_OUT_OF_FENCE`、`RunTrack.TYPE_OUT_OF_FENCE`、`ReportSample.row_type` |
| 3 | `bdG = 0` | 7 行 | 1 行 | 进规则 | 三档派生（`rows.rs` `gps_status()`、`RunReportBuilder.bdGOf()`） |
| 4 | `stepDistance` 非零 | 71 行 | 705 行 | 逐点字段 | `ReportSample.step_distance`、`TrackSample.stepDistance` |
| 5 | `count` 上界 | 82 | 77 | 扩上界 | `SATELLITES_MAX = 82` |
| 6 | `radius` 上界 | 260.45193（9 行 > 100） | 260.45193（4 行） | 长尾 0.2 % | `RADIUS_LONG_TAIL_*` |
| 7 | `laps.avgCadence` 上界 | 131.478 | 无 `laps_json` | 随窗口步数派生 | `MAX_WINDOW_STEPS = 36` |
| 8 | `stepsNum` 上界 | 36 | 33 | 抬上界 | `MAX_WINDOW_STEPS` 由 33 改 36 |
| 9 | `status = 1` 的记录 | 1 条 | 2 条 | 不改码 | 本文 §3.2 |
| 10 | `extension_json` 空而不缺 | 缺键 8、空 gzip 2 | 缺键 14 | 不改码 | 本文 §3.3 |
| 11 | `flag - startTime` | -3664..-2859 ms | -3533..-2686 ms | 改窗口 | `GenRunCommand.flagStamp()`、语料 `flag_millis` |
| 12 | `fivePointJson` 小数位 | 15 个 5 位、185 个 6 位 | 13 / 267 | 不改码 | `round6` 本来就保留 5 位 |

## 3. 只记档的四条

### 3.1 `segment_json.state = 256`

256 是 `AnalysisStateBean.STATE_TYPE_SPEED_FAST`，18 行全部落在 2025-12 的 cohort，同期一条都没有。
`rows.rs` 的 `state` 是行级屏幕状态（1/2/3），与 `segment_json.state` 不是一列，两者不冲突。
生成器保持现在的取法。

### 3.2 `status = 1` 的记录

三条例外：同期 1 条、旧 2 条。同期是 1310982334（`complete = false`、`unCompleteReason = 9`，
4 m），旧的是 1238841885（`complete = true`，8598 m）与 1237958312（`complete = false`，17 m）。
同样一条 `type = 1` 的记录既能完成 8.6 km 也可能只有 4 m，`status` 与里程、完成度都不成函数关系，
是服务端结算标记。同期那条 4 m 的短记录说明这一版客户端也会留下 `status = 1` 的未完成记录，
所以生成器不拿 `status` 反推里程或完成度。

仓库里没有“`status = 1` ⇒ 这条记录是我们上传的”这种断言：`status` 出现在
`RunBodyBuilder` 的报告体里，语义是 `useMobilityTools == 1` 时写 1（selftest
`status: 1 exactly when useMobilityTools is 1`），与记录详情的 `status` 同名不同义。

### 3.3 `extension_json`

22 条缺键（同期 8、旧 14），2 条是 `"H4sIAAAAAAAA/wMAAAAAAAAAAAA="`，base64 解出来是 20 字节的
gzip 头，解压后 0 字节，即空载荷。这两条是 1348067741 与 1366964083，都在同期 cohort（不是旧
cohort），都在服务端正常结算，说明空 gzip 与缺键两种形态都收。我们的包不写这个键，落在缺键那
8 条同形，行为不改。

### 3.4 `type = 8`

3 行全在旧 cohort。我们的轨迹没有 resume 段（`starts_new_segment` 恒假），生成器不产出 8，
与同期观测一致。

## 4. 改了码的八条

### 4.1 `type = 3`（`changeInArea(false)`，出了围栏）

同期 230/4877 = 4.7 %，旧 0.9 %，每条记录 1..96 行连成一段，全部是 `locType = 1` 的 GPS 行，
`totalDis` 照常累加。生成器把一段场内定的行标成 3，几何不动：真机那些点确实在围栏外，但我们
的轨迹是内缩生成的，“每点都在围栏内”是 `PointFilter` 与 selftest 依赖的硬约束。

### 4.2 `type = 7`（本跳 0 距离）

12 行里同期 5 行。`rows.rs` 的派生规则（本跳 0 米且不是首尾行、不是收尾段）已经覆盖这个形态，
这一轮只确认频率（0.1 %）落在生成器产出的范围内。

### 4.3 `bdG = 0`

8 行全部是 `type = -1` 且 `locType = 1` 的弱 GPS 定点，`count` 只有 2 或 3。同期 7 行、旧 1 行。
逐格数 12480 行：非 GPS 的 70 行 `bdG` 全是 -1，GPS 且 `count > 3` 的 12401 行全是 1，GPS 且
`count <= 3` 的 9 行里 8 行是 0、1 行是 -1。所以规则写成三档：`locType != GPS` 取 -1，
`satellites < 4` 取 0，其余取 1。弱定点的 0 与 -1 两种写法我们只产 0。

### 4.4 `stepDistance`

22 条整场 0.0；1232250725 从第 19 行（id 3254）起 705 行锁成 8.97610263824463，1311029149
从第 441 行（id 3344）起 71 行锁成 99.94087409973136，其余 11,704 行是 0.0（776 = 71 + 705）。
两条都跟里程、步数、配速不成比例（不是真步长），是接收机的值直接落库。字段改成逐点字段，
生成器按 8 % 的概率从 8..100 米里抽一个值从某行起整段锁定。

### 4.5 `count` 与 `radius`

`count` 上界 82（同期 1307621556 是 8..82、1302342824 是 11..81），原常量 71 只到最初三条样本的
最大值。`radius` 上界 260.45193，超过 100 米的 13/12480 行不到 0.2 %（同期 9 行），所以按 0.2 %
抽长尾，写 2 位小数（真机的 260.45193 是 float 展开，生成器写 260.45 量级）。

### 4.6 `stepsNum` 与 `laps.avgCadence`

`stepsNum` 0..36（同期上界 36，旧上界 33），10 秒 36 步 = 216 步/分。`avgCadence` 由窗口步数派生
（60 × step / duration），上界跟着从 128.2 抬到 131.478。三条整场没有 0 步窗口的记录说明
“每场必有 0 步窗口”不是真机规律，生成器本来也没有这条硬规则，`MIN_WINDOW_STEPS` 保持 6。

### 4.7 `flag - startTime`

24 条全部落在 -3664..-2686 ms（同期 -3664..-2859，均值约 -3180）。原窗口 `start - 3450 ± 300`
上沿只到 -3150，同期 3 条和旧 cohort 一大半都在窗口外。改成 `start - 3175` 加 ±489 ms 的
确定性抖动，整段覆盖 -3664..-2686。runner 的 `GenRunCommand.flagStamp` 与客户端的
`RunUploadPacket.flagStamp` 是同一式（客户端之前直接取原始 `startedAtEpochMillis`，偏移 0）。

### 4.8 `fivePointJson` 小数位

5 位与 6 位并存（同期 15 个 5 位、185 个 6 位），比赛约定是 `glat` 5 位、`lat` 6 位。`round6`
不会把 5 位补成 6 位，行为不变；语料里放了一个 5 位坐标把这个性质钉住。

## 5. 语料与三方校验

`core/fixtures/run_report_corpus.json` 版本 1 升到 2（样本形状多了 `stepDistance` 键），六组：

| 组 | 钉住的观测 |
| --- | --- |
| `all_qualified_baseline` | 全合格基线 |
| `closing_partial_lap` | 收尾残圈写真实统计 |
| `queue_num_switches` | `queueNum` 分段跳变 |
| `mixed_unqualified_segments` | 合格与不合格段混排 |
| `unqualified_segment_status1` | 不合格段且报告 `status = 1` |
| `same_version_anomalies` | `type = 3` 段、`count = 78`、`avgCadence = 129.6` 与 `128.2388`、`satellites = 2` 且 `bdG = 0` 的弱定点、`radius = 260.45193`、`stepDistance = 99.94087409973136` 的锁定段、`flag = start - 3175`、5 位小数坐标 |

三方钉同一份语料：core 的 `corpus.rs` 重生成测试、Kotlin 的 `RunReportCorpusParityTest`、runner
的 `TrackParityTest`（`corpusParity`）。这一轮的验证数字：core `cargo test` lib 194 项 + api_pipeline
8 项全过，runner selftest 353 项全过，client `:app:testDebugUnitTest` 898 项全过。

## 6. 已知缺口

- 轨迹生成两边已经一致：`core/src/track.rs` 把 Kotlin `TrackFabricator` 的形态层移植成
  `blend_row_shape`（被拒行、`type = 2`/`3`、屏幕状态 1→2→3、锁定步距），`SATELLITES_MIN = 6`、
  `SATELLITES_MAX = 82`。JNI `genRunTrack` 的每行现在是 12 列（多了 `bdG`、`locType`、`rowState`、
  `stepDistance`），客户端 `parseTrackSamples` 与 `TrackStore` 逐列接住，进程重启不再拍平。
  这 12 列是**生成器**的出口；真跑的采集行是 11 键，没有 `bdG` 与 `speed`，两列由包体层派生
  （`docs/32-run-collector-engine.md` §3）。
- Kotlin 与 Java 的生成器没有 resume 段，`type = 8` 与 `startsNewSegment` 只在 core 的语料里出现。
  同期 cohort 没有 8，不影响冒充。
- `avgCadence` 131.478 与 `stepsNum` 36 是同一个上界的两种写法，语料用 129.6 与 128.2388 两个值
  覆盖，不钉 36 步窗口的极端组合。
