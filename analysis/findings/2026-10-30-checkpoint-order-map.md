# 顺序激活 + 地图序号（`policy` 驱动）— 2026-10-30

## 0. 依据

服务端 `RandomConfigBean.policy` 决定打卡判定方式。`docs/25-run-session-contract.md` §4.2 原文：

> 跑动过程中没有 per-point 请求，也没有"经过中间点就打卡"的逻辑。
> 对比：随机跑 `RunRandomPImpl.java:338-360`（遍历未过点，haversine ≤ 25 m 返回 2/1）、
> 顺序跑 `RunSequencePImpl`（只判首个未过点，`position == 999` 哨兵返回 0）、
> 插件版 `FivePointPlugin.java:256-273`（同样 25 m）。

即：

| `policy` | 判定 | 证据 |
| --- | --- | --- |
| 0（随机跑） | 遍历**所有**未过点，25 m 内即打卡 → 任意顺序 | `RunRandomPImpl.java:338-360`（静态） |
| 1（顺序跑） | 只判**首个未过点** → 必须按序 | `RunSequencePImpl`，`position == 999` 哨兵返回 0（静态） |
| 2（定点跑） | 无逐点打卡，线上不可用（路由 404） | `RunEndPImpl.java:130` 空实现；`docs/27` §1 |

改前客户端与该契约不一致：`CheckpointTracker.update()` 遍历全部点、`nextCheckpoint()` 取最近未过点，
完全不看 `policy` —— 顺序跑里可以先去第 3 个点把第 3 个翻成「已通过」，而官方实现不会。

## 1. 逐处改动（file:line）

### `client/app/src/main/java/com/campusrun/client/data/run/track/CheckpointTracker.kt`

| 行 | 改动 |
| --- | --- |
| `:25` | `CheckpointState` 新增 `order: Int = 0`（1-based，= `pointsResModels` 下标 + 1）。序号只存在于这一个模型里，`RunCheckpoint` / `RunUiState` 都没有加字段 |
| `:39-48` | 构造函数新增 `val sequential: Boolean = false`；Kdoc 写明它镜像 `policy`，两种模式都用既有半径（`RunSequencePImpl` / `RunRandomPImpl` 的 25 m 由服务端判定，客户端沿用原半径，见 §4） |
| `:50-59` | `states` 改用 `mapIndexed`，`order = index + 1` |
| `:75-91` | `update()`：先取 `candidate = firstUnpassedIndex()`（**一次判定**，同一 fix 最多推进一个点），每个点算距离但只有 `!sequential || index == candidate` 才可能翻 `passed`。非顺序模式行为与改前完全一致 |
| `:96-103` | `nextCheckpoint()`：顺序模式 = 第一个未过点；非顺序 = 最近的未过点（原逻辑） |
| `:109` | `firstUnpassedIndex()`：全过后返回 -1（不匹配任何下标） |
| `:124-141` | 新增 `rebuilt(checkpoints, sequential)`：按 `id` 把 `passed` / `distanceMeters` 搬到新 tracker。用于「页面 resume 重新拉点位」不把已过点清空 |
| `:145` | `empty(sequential)` 带上模式，重建时不会丢掉 `policy` |

（`passedCount` / `total` / `all` / `reset()` 语义未动。）

### `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt`

| 行 | 改动 |
| --- | --- |
| `:186-191` | `refreshZone()` 的成功分支：`sequential = data.policy.mode == RunMode.SEQUENCE`；tracker 为空则新建、否则 `rebuilt(...)` —— **`policy` 与点位是同一个响应到达的**，所以不存在「构造早于 policy」的时序问题 |
| `:199-203` | 重建后 `checkpointsPassed` 用 `passedCount`（不再是硬编码 0）、`nextCheckpoint` 用 `nextCheckpoint()`，否则 resume 后 UI 会显示 0/N |
| `:630` | 新增 `SEQUENCE_HINT = "按序号依次到达每个点"` |

### `client/app/src/main/java/com/campusrun/client/ui/run/CampusMap.kt`

| 行 | 改动 |
| --- | --- |
| `:51-53` | `CampusMap(..., sequential: Boolean = false)` |
| `:60-71` | 配色：非顺序未过点 `secondary`（原色）；顺序模式当前点 `primary`、后续点 `onSurfaceVariant`（中性灰＝待解锁）、已过点 `primary`；`activeId` = 第一个未过点 |
| `:94-111` | 每个点按状态取色；已过点 `alpha = 0.38`（变淡）；`highlighted` 只给顺序模式的当前点 |
| `:189-254` | `drawCheckpoint` 重写：半径 `5.5.dp.toPx()`（旧值 7 **px** 是原始像素，在 3x 屏只有 2.3 dp，而序号是 sp 字号，两者必须同密度缩放）；**未过点**在圆内画 `order`（1..N，8 sp）；**已过点**画对勾、不再画序号；`highlighted` 额外描一圈；序号颜色按填充色亮度取白/深墨（暗色主题下 `onSurfaceVariant` 是浅灰，白字看不见） |
| `:258-269` | `drawTick(offset, color, size, width)`：矢量对勾，尺寸由调用方按半径传，不再写死像素 |

### `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt`

| 行 | 改动 |
| --- | --- |
| `:68` | import `RunMode` |
| `:405-413` | `CampusMap(sequential = uiState.policyMode == RunMode.SEQUENCE)` |
| `:474` | `MetricsCard` 里 `val sequential = ...` |
| `:534` | 「下一个（第 N 个）：xxx · 124 m」仅顺序模式；非顺序仍是「下一个：xxx · 124 m」 |
| `:550-558` | 顺序模式下「下一个」行尾加一行 `RunViewModel.SEQUENCE_HINT`，`testTag("sequence_hint")`；非顺序不渲染 |

未新增点位列表 UI。未引入任何依赖（仍是自绘 Canvas）。

## 2. `policy` 如何传到 tracker

```
CheckpointRepository.load(anchor)                    (data/location/CheckpointRepository.kt:124)
  └─ RunPolicyRepository.fetch() → RunPolicy.mode    (v70103/runModePolicy → policy → RunMode.fromPolicy)
  └─ Result<RunZoneData(zone, checkpoints, policy, fence)>
        │
RunViewModel.refreshZone().onSuccess { data ->
        │  sequential = data.policy.mode == RunMode.SEQUENCE        RunViewModel.kt:186
        ├─ tracker.total == 0 → CheckpointTracker(checkpoints, radius, sequential)       :188
        └─ else              → checkpointTracker.rebuilt(checkpoints, sequential)        :190
        │      (rebuilt: passed/distance 按 id 搬过去)
        └─ _uiState.update { policyMode = data.policy.mode, checkpointStates = tracker.all,
                             nextCheckpoint = tracker.nextCheckpoint() }                 :199-203
              │
RunScreen: CampusMap(sequential = policyMode == RunMode.SEQUENCE)      RunScreen.kt:411
           MetricsCard: 「下一个（第 N 个）」+ SEQUENCE_HINT           RunScreen.kt:534/550
```

要点：**不需要「policy 就绪后重建 tracker」的两段式** —— `refreshZone()` 里 policy 与点位是同一个
`load()` 响应，tracker 天然带上模式。`rebuilt()` 只承担另一个职责：页面 resume 时重拉点位，
不能把已过点清空（原先该路径会把 `checkpointsPassed` 重置为 0，已过点也随之丢失）。

`policy=2`（DESTINATION）在 `RemoteCheckpointRepository` 更早的分支就 `RunChainUnavailable`
退出了，到不了 tracker；`UNKNOWN` 按非顺序处理（与官方「未知走随机视图模型」一致）。

## 3. 测试结果

命令：`cd client && ./gradlew :app:testDebugUnitTest --console=plain --offline --rerun-tasks`
（`--rerun-tasks` 是为了让 UP-TO-DATE 缓存不吞掉测试执行；`--offline` 只因这台机器并行构建多，避免去网上取依赖）

- 执行时刻：**2026-10-30T10:13:51Z（= 北京时间 18:13:51）**，结果 XML 时间戳即此窗口
  （最终一次改动：地图标记半径改成 dp 后重跑，`--rerun-tasks` 强制全量执行）。
- 构建输出原文：`BUILD SUCCESSFUL in 5s`
- 全量：**43 个测试类 / 323 个用例 / 0 failures / 0 errors / 0 skipped**。
- 本任务相关的两个测试类（独立 XML，可单独核对）：

| 测试类 | 用例数 | 失败 | 本任务新增 |
| --- | --- | --- | --- |
| `com.campusrun.client.data.run.track.CheckpointTrackerTest` | 14 | 0 | 6 |
| `com.campusrun.client.ui.run.RunViewModelTest` | 27 | 0 | 3 |

即本任务新增 9 个用例，全部通过；两个类里其余 26 个是既有用例，也全部通过（含
`abandonRunFromPausedReturnsToIdleWithoutSavingAnything` 等 abandon 用例）。

> 过程记录：第一版 `refreshingTheZoneMidRunKeepsThePointsAlreadyPassed` 在运行中用
> `advanceUntilIdle()` 等 `refreshZone()`，而 `startTicker()` 每 200 ms 重新起一个 `delay`，
> 虚拟时间永不排空 → 测试线程空转、Gradle 挂死（不是断言失败）。已改为 `runCurrent()`；
> 另把新用例改成「先 `pauseRun()` 再断言」，否则断言失败时 ticker 仍在跑，`runTest` 的收尾同样会空转，
> 失败会表现成卡死而不是报错。

新增测试：

`client/app/src/test/java/com/campusrun/client/data/run/track/CheckpointTrackerTest.kt`

| 测试 | 覆盖需求 |
| --- | --- |
| `aSequentialRunRefusesToPassASkippedCheckpoint` | ① 顺序模式下站到第 3 个点不翻；站到第 1 个只翻第 1 个 |
| `aRandomRunPassesWhicheverPointTheRunnerReaches` | ② 非顺序模式下站到第 3 个点 → 第 3 个翻 |
| `sequentialNextIsTheFirstUnpassedPointNotTheNearest` / `randomNextIsTheNearestUnpassedPoint` | ③ `nextCheckpoint()` 两种语义 |
| `orderIsTheOneBasedServerArrayIndex` | ④ 第 0 个元素 `order=1`、第 4 个 `order=5` |
| `rebuildingKeepsPassesByIDAndCanSwitchMode` | 重建保留已过点 + 模式可切换 |

`client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt`（端到端：policy → tracker → UI state）

| 测试 | 覆盖 |
| --- | --- |
| `aSequentialPolicyMakesTheRunRefuseOutOfOrderCheckpoints` | `policyMode=SEQUENCE` → tracker.sequential 为真；先站第 2 个点 0 通过、`nextCheckpoint` 是 1 号点（order=1）；再站第 1 个点通过 1 个、next 变 2 号点（order=2） |
| `aRandomPolicyPassesAnyCheckpointInAnyOrder` | `policyMode=RANDOM` → 站第 2 个点即通过 |
| `refreshingTheZoneMidRunKeepsThePointsAlreadyPassed` | 运行中 `refreshZone()` 不清空已过点（`rebuilt`） |

测试替身 `FakeCheckpointRepository` 现在接受 `policyMode`，`newViewModel(policyMode = ...)` 可注入。

## 4. 未做与风险

1. **`policy=0` 是否真的任意顺序，只有静态证据。** `RunRandomPImpl.java:338-360` 是我们反编译读出来的判定，
   本任务**没有**在线上跑一次随机跑做实测（硬约束：不碰设备）。若服务端实际对随机跑也隐藏了顺序约束，
   客户端会与服务端不一致（客户端宽松）。要证伪需要一次真机随机跑。
2. **半径不一致。** 官方判定是 25 m（`RunRandomPImpl` / `RunSequencePImpl` / `FivePointPlugin` 三处一致），
   客户端沿用 `DEFAULT_CHECKPOINT_RADIUS_METERS = 30.0`，且服务端点位若带 `radius` 字段则以它为准。
   本任务没有改半径（不在 brief 范围内，且 `docs/17` 说服务端值未确认）。影响：客户端在 25–30 m 环带里
   会比服务端早判定通过；顺序模式下这也意味着客户端会先推进到下一个点，而服务端仍停在原点。
3. **判定方向仍不同：客户端是本地判定，官方是逐点问服务端。** 顺序模式下客户端只在本地把「首个未过点」
   翻成已通过，不发 `getFivePoint`。本任务没改协议层（`data/api/` 不动）。
4. **`isFixed`（`policy=2` 的固定点）未在地图上标注。** 线上不下发 `policy=2`，本任务不涉及。
5. **已完成/收尾的边界**：全部点已过时 `nextCheckpoint()` 返回 null、`activeId` 为 null，地图上
   5 个点全部打勾变淡，「下一个」行消失、提示语仍在（顺序模式）——没有做「全部完成」的额外文案。
6. **`abandonRun()` 未改动**，语义仍是「只有 PAUSED 能放弃、不写 trackStore」；`rebuilt()` 只影响
   `refreshZone()`，与 abandon 的 `reset()` 路径没有交叉，测 `abandonRunFromPausedReturnsToIdleWithoutSavingAnything`
   仍然通过（见 §3）。

## 5. 与 abandon-run worker 的冲突处理

协调者提醒：`abandon-run` worker（`ctx_1a40d78f0fbe`）正在改同一个 `RunViewModel.kt` 的
`startRun()` 老师绑定段落与 `RunUiState`。本任务按以下方式避让：

1. **先做无人碰的三处**：`CheckpointTracker.kt`、`CampusMap.kt`、新测试。
2. **新参数全部加在末尾并带默认值**，不插中间：
   - `CheckpointTracker(checkpoints, defaultRadiusMeters, sequential = false)`
   - `CheckpointState(..., order = 0)`
   - `CampusMap(..., sequential: Boolean = false, modifier)`
   → 任何既有调用点（含另一 worker 的）不传新参也能编译。
3. `CheckpointTracker` 里**没有**新增任何 `Log.*`。
4. `RunViewModel.kt` 只动 `refreshZone()` 的成功分支（`:186-203`）与 `companion object` 的
   `SEQUENCE_HINT`（`:630`）。**没有**碰 `startRun()` 的老师绑定段落、`TeacherBindingStatus`、
   `abandonRun()`。
5. **`RunUiState` 未加字段。** 协调者建议加 `sequential` / `nextCheckpointOrder`，但：
   - 这两个值都能从现有状态直接得到（`policyMode == RunMode.SEQUENCE`；`nextCheckpoint?.order`），
     加进 `RunUiState` 会变成两份真相；
   - `RunUiState` 正是另一 worker 的战场，动它没有任何功能收益。
   若协调者坚持，可以加两个末尾带默认值的字段，无需改任何逻辑。**这是本任务唯一偏离协调指示的地方。**
6. 全程未执行 `git checkout` / `git stash` / `git restore`。
7. 改动落盘后重新 `Read` 过 `RunViewModel.kt` 确认未被并行覆盖（`RunUiState` 仍是原样、`startRun()`
   仍是原样板）。若提交前发现被覆盖，以磁盘内容为准重放本任务的 `refreshZone()` 改动。
