# 跑步起跑验收缺陷修复（P1/P2/P3）— 2026-10-30

> 依据：`analysis/findings/2026-10-30-run-start-e2e.md` §4。
> 未改 `data/api/EndpointProbe.kt`、`data/api/NeteaseCipher.kt`；未碰任何设备；未 commit。
> 验证：`cd client && ./gradlew :app:testDebugUnitTest`。

## 0. 测试结果

| 项 | 值 |
| --- | --- |
| 命令 | `./gradlew :app:testDebugUnitTest --rerun-tasks` |
| 结果 | **BUILD SUCCESSFUL** |
| tests / failures / errors / skipped | **280 / 0 / 0 / 0**（41 个测试类） |
| 新增用例 | P1 5 条、P2 3 条（repo 2 + VM 1）、P3 1 条（另 2 条旧用例随文案更新） |

## 1. P1 — `CheckpointParser` 不认 `pointsResModels`（阻断）

**根因**：`listKeys` 只有 `pointList/points/…`，线上键 `pointsResModels` 不在表里 → 5 点解析成 0 点 →
`zoneError` → `canStart=false`、没有「开始」按钮。

**改动**

| 文件:行 | 内容 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:320-324` | `listKeys` 首位加 `"pointsResModels"`，旧键全部保留 |
| `…/CheckpointRepository.kt:357-371` | `parsePoint` 改走 `gcj02(obj)`；新增读 `isFixed`（`int("isFixed","fixed")==1`，缺省 false） |
| `…/CheckpointRepository.kt:372-385` | 新增 `gcj02(obj)`：**先 `glat/glon`**（GCJ-02）；缺失时取 `lat/lon|lat/lng|latitude/longitude` 并**经 `CoordinateTransforms.wgs84ToGcj02` 转换**，不再把 WGS 数值直接标成 GCJ-02（否则静默偏 ~500–700 m，落到围栏外） |
| `…/CampusZone.kt:43-60` | `RunCheckpoint` 构造参数 `point` → **`gcj02`**（GCJ-02 语义命名），并新增 `isFixed: Boolean = false`；保留只读 `val point get() = gcj02`，既有调用点（CheckpointTracker、CampusMap、测试）无需改动 |
| `…/CampusZoneRepository.kt:196`、`client/app/src/test/.../CheckpointTrackerTest.kt:25` | 具名参数 `point =` 改为 `gcj02 =`（编译必需） |

**测试**（`client/app/src/test/java/com/campusrun/client/data/location/CheckpointParserTest.kt`，
JSON 键名/类型照抄 `2026-10-30-run-points-probe-authed.md` §E，值自造）

| 测试名 | 锁定什么 |
| --- | --- |
| `theLivePointsResModelsShapeIsParsed` | `data.pointsResModels[]` → 5 个点，`pointName` 入 `name` |
| `theGcjPairWinsOverTheWgsPair` | 第 4 个点（`学生宿舍4`, `isFixed=1`）取 `glat/glon`，不是 `lon/lat` |
| `aPointWithoutGlonGlatFallsBackToLonLatTransformed` | 缺 `glon/glat` → 回退 `lon/lat` 并做 WGS-84→GCJ-02 转换（断言位移 >100 m，防「原样拷贝」回归） |
| `isFixedIsReadAndDefaultsToFalse` | `isFixed` 读取正确，一轮恰好 1 个 |
| `legacyPointListKeysStillParse` | 旧 `pointList` 形状不回归 |

## 2. P2 — 围栏拿到了但地图不画跑区

**根因**：`RunViewModel` 失败分支无条件 `zone = RunZoneData.EMPTY`，把已取得的围栏一起丢掉。

**改动**

| 文件:行 | 内容 |
| --- | --- |
| `…/data/location/CheckpointRepository.kt:74-77` | `RunChainUnavailable` 新增 `partial: RunZoneData?`（只装围栏，永不装点位） |
| `…/CheckpointRepository.kt:82-87` | 新增 `pointsOnly()`：围栏在且 stage==POINTS 时文案变「跑区已拿到，<原句>」，否则原句 |
| `…/CheckpointRepository.kt:164-180` | 取到围栏后先构造 `fenceOnly = zoneData(policy, fence, emptyList())`；`fetchPoints` 抛错/空结果时把它挂到 `partial` 上 |
| `…/CheckpointRepository.kt:236-253` | 抽出 `zoneData(policy, fence, checkpoints)`，成功/失败两条路径共用（围栏与点位独立成败） |
| `…/ui/run/RunViewModel.kt:169-189` | 失败分支 `zone = chain.partial ?: EMPTY`，`zoneError = chain.pointsOnly()`；`checkpointsTotal` 仍为 0，`canStart` 逻辑未改（仍然要求 `zoneError == null && checkpointsTotal > 0`） |

**测试**

| 测试名 | 位置 | 断言 |
| --- | --- | --- |
| `aPointFailureStillCarriesTheFenceThatWasAlreadyFetched` | `RemoteCheckpointRepositoryTest.kt` | 点位失败 → `error.partial.fence.id == 1421`、boundary 非空、`checkpoints` 为空、`pointsOnly()` == 「跑区已拿到，服务端没有返回可用点位」 |
| `aFenceFailureHasNothingPartialToCarry` | 同上 | 围栏本身失败时 `partial == null`，文案不被加前缀 |
| `aPointFailureKeepsTheFenceSoTheMapCanDrawTheRunArea` | `RunViewModelTest.kt` | 37 顶点围栏 + 点位失败 → `state.zone.fence != null`、`zone.zone.boundary.size == 37`、`canStart == false` |

## 3. P3 — 应用级副标题「定点跑 · 第三方客户端」

**改动**

| 文件:行 | 内容 |
| --- | --- |
| `…/util/BuildLabels.kt:21-25` | 新增 `APP_TITLE = "校园跑"`、`APP_SUBTITLE = "校园跑 · 第三方客户端"`（文案提到已有单测覆盖的常量里，而不是埋在布局里） |
| `…/util/BuildLabels.kt:37-39` | footer 前缀 `定点跑` → `校园跑 ${version}` |
| `…/ui/CampusRunApp.kt:252,257` | 页眉标题/副标题改用 `BuildLabels.APP_TITLE` / `APP_SUBTITLE` |
| `…/ui/run/RunScreen.kt:159` | 跑步页标题同样改用 `BuildLabels.APP_TITLE`（防两处再次漂移） |
| `…/ui/run/RunScreen.kt:397` | `policy=2` 提示语由「本服务端的定点跑取点接口已下线……」改为用户可读的「这个校区暂时只开校园跑（随机/顺序），定点跑没有开放。」——不再用「顺序跑」这类内部术语作卖点 |

> 保留未动：`RunViewModel.modeLabel` 里的 `RunMode.DESTINATION -> "定点跑"`（服务端若仍下发 policy=2，需要如实显示跑法）、
> `CheckpointRepository` 里 policy=2 的失败文案（服务端 `message` 优先）。

**测试**（`client/app/src/test/java/com/campusrun/client/util/BuildLabelsTest.kt`）

| 测试名 | 断言 |
| --- | --- |
| `theAppHeaderNoLongerAdvertisesFixedDestinationRuns` | 副标题不含「定点跑」「顺序跑」且以「校园跑」开头；footer 不含「定点跑」 |
| `debugBuildAndLiveModeAreBothSpelledOutSeparately` | footer 前缀已更新为「校园跑 0.2.0 · …」（两条新断言） |

## 4. 改动文件清单

**产品代码**
- `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt`
- `client/app/src/main/java/com/campusrun/client/data/location/CampusZone.kt`
- `client/app/src/main/java/com/campusrun/client/data/location/CampusZoneRepository.kt`（仅具名参数 `point`→`gcj02`）
- `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt`
- `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt`
- `client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt`
- `client/app/src/main/java/com/campusrun/client/util/BuildLabels.kt`

**测试**
- `client/app/src/test/java/com/campusrun/client/data/location/CheckpointParserTest.kt`（新增）
- `client/app/src/test/java/com/campusrun/client/data/location/RemoteCheckpointRepositoryTest.kt`（+2 用例）
- `client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt`（+1 用例，Fake 支持 `partial`）
- `client/app/src/test/java/com/campusrun/client/util/BuildLabelsTest.kt`（+1 用例，2 条断言更新）
- `client/app/src/test/java/com/campusrun/client/data/run/track/CheckpointTrackerTest.kt`（具名参数 `point`→`gcj02`）

## 5. 未做 / 待真机复验

- 本轮只跑 JVM 单测，**未装包、未碰设备**。P1 修好后需要重跑一轮真机验收（`canStart` 是否变 true、5 个点是否渲染、围栏是否画出）。
- `isFixed` 目前只解析进模型，**页面上尚未标注固定点**（报告 §4 P1 第 3 条属于「顺手」，本轮只做到数据层；要显示需要再动 `CampusMap`/点位行 UI）。
- P4（`autologin.json` 保护后缀失效）不在本任务范围，未改。
