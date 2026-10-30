# P1-2 修复 — 跑步进行中冻结点集

日期: 2026-10-30 · 任务: 冻结点集（`refreshZone()` 不再换点） · 状态: 已修 + 单测覆盖

## §0 一句话结论

`RunViewModel.refreshZone()` 加了状态闸门：`RUNNING` / `PAUSED` 直接 return、一个请求都不发；
`IDLE` / `FINISHED` 行为不变。4 条新单测 + 原有 27 条全绿（43 classes / 327 tests / 0 failures），
并做了一次变异验证（撤掉闸门后新加 3 条立刻变红，`passed` 从 1 掉到 0），证明闸门确被测试守住。

## §1 依据

`analysis/findings/2026-10-30-run-abandon-and-order-e2e.md` §7 原文：

> **P1-2 ★ 服务端对**同一请求**返回不同的点位集合 —— 顺序跑的「第 N 个」在两次请求之间并不稳定。**
> 这是本轮最重的发现，证据是**完全相同的请求体连发三次**（`18:55:19`，探针，只读）：
> 同一坐标、同一 `uuid`、同一 `sign`、同一 `selectedUnid`，三次结果的点位集合**两两不同**

> **为什么这对 `policy=1` 是硬伤**：客户端每次页面 resume 都 `refreshZone()`（`RunViewModel.kt:174-190`），
> 拿到新点集后用 `rebuilt()`（`CheckpointTracker.kt:124-141`）按 **`id`** 搬运 `passed` 标记。点集整个换掉之后：
> - 已过的点可能**不在新集合里** → 该点直接消失，`passedCount` 回落……
> - 新集合里出现没去过的点，而 `order` 重新按新数组下标编 1..5，**「下一个（第 N 个）」的 N 会在跑动中跳变**；
> - 顺序跑要求「先过前面的」，集合一换，前面那个可能刚变成另一个点。

> 若会掉，可选修法：RUNNING/PAUSED 中令 `refreshZone()` 直接 return（顺便解决 P2-2）

> **P2-2 切换 tab 会重放 policy→fence→points 三段只读请求。**
> ……建议：RUNNING 中 `refreshZone()` 直接 return（`RunViewModel.kt:174` 现在无视状态，任何 resume 都拉）。

## §2 改动

只有两处，均在 `client/`：

### 2.1 `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:173-185`

`refreshZone()` 开头加闸门（原第 173-174 行是注释 + `if (zoneJob?.isActive == true) return`）：

```kotlin
    /** Re-pick the zone for the current position (called on page resume and before a run). */
    fun refreshZone() {
        // Frozen while a run is live: the server answers the *same* request body with a different
        // point set every time (three identical probe requests, three sets —
        // analysis/findings/2026-10-30-run-abandon-and-order-e2e.md §7 P1-2), and `rebuilt()` moves
        // pass flags by id, so a new set can drop a point the runner already reached, renumber
        // `order` 1..N under their feet, and — under policy=1, which only judges the first unpassed
        // point — leave the sequence unreachable. It also stops the tab-switch replay of
        // policy → fence → points (§P2-2). IDLE/FINISHED still load: the points are the `canStart`
        // precondition, so the start gate must be able to (re)load them.
        if (_uiState.value.status == RunStatus.RUNNING || _uiState.value.status == RunStatus.PAUSED) {
            return
        }
        if (zoneJob?.isActive == true) return
        _uiState.update { it.copy(zoneLoading = true, zoneError = null) }
        // …以下不变
```

要点：
- 闸门在最前、`zoneLoading = true` 之前 —— 被挡下的 resume 不会留下加载态、也不会闪 spinner。
- 早于 `zoneJob?.isActive` 检查：闸门是硬规则，不依赖别的 job 状态。
- 注释引用 findings 文件名与 §7 P1-2 / §P2-2，写清"服务端点集不稳定 + 顺序跑会锁死"这层原因，不是"为了性能"。

### 2.2 `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt` —— **未改**

`RunScreen.kt:137` 的 `viewModel.refreshZone()`（`LifecycleResumeEffect` 内）保持原样；闸门在 ViewModel 里，UI 层不需要知道。

### 2.3 明确没碰

`CheckpointTracker.rebuilt()`（语义保持"按 id 搬运、服务端不再发的点就消失"）、`CheckpointRepository`、
`EndpointProbe.kt`、`NeteaseCipher.kt`、服务端请求格式、`data/profile/`、`ui/profile/`、`data/teacher/`、
`ui/teacher/`、`docs/`、`analysis/`（本报告除外）。无 commit / push / checkout / stash，未碰设备。

### 2.4 测试侧脚手架 `client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt`

只加能力，不改已有调用方式：

- `FakeCheckpointRepository:1243` 新增 `pointSets: List<List<RunCheckpoint>> = listOf(TestGeo.zone.checkpoints)`
  （第 n 次 `load` 用第 n 套点集，末尾重复；用来模拟"同一请求第二次换集合"）与
  `var loadCalls: Int = 0; private set`（`load()` 开头自增，成功/失败都计）。
- 新增 `private class Harness(viewModel, repository)` + `private fun newHarness(...)`：直接拿仓库实例读 `loadCalls`。
- `newViewModel(...)` 签名不变（只多一个带默认值的 `pointSets` 参数），内部转调 `newHarness`，原有 27 条测试一行未动。
- `refreshingTheZoneMidRunKeepsThePointsAlreadyPassed`（原测试）注释更新：它断言的是用户可见承诺，
  现在由闸门保证而非 by-id rebuild。断言内容未改。

## §3 四条测试名与断言

| # | 测试 | 断言要点 |
| --- | --- | --- |
| 1 | `refreshingTheZoneWhileRunningDoesNotReloadPoints`（`:908`） | 起跑后过一个点（`passed=1`、`total=2`、`next=12`），记录 `loadCalls==1`；调 `refreshZone()` 后 `loadCalls` 仍为 1；`zoneLoading==false`；`checkpointsTotal` / `checkpointsPassed` / `checkpointStates` / `nextCheckpoint` 与刷新前**逐项相等** |
| 2 | `refreshingTheZoneWhilePausedDoesNotReloadPoints`（`:952`） | 暂停后 `loadCalls` 不变；`zoneLoading==false`；`checkpointsTotal` / `checkpointStates` / `passed==1` / `next==12` 不变 |
| 3 | `refreshingTheZoneWhileIdleStillReloadsPoints`（`:997`） | IDLE 下首载 `loadCalls==1`、`total==2`；`refreshZone()` 后 `loadCalls==2`、`total==3`、出现 `id==13`、`zoneLoading==false`、`zoneError==null`（证明闸门没有把起跑前的刷新也堵死） |
| 4 | `aSecondPointSetThatDropsAPassedPointCannotUnPassItMidRun`（`:1038`） | RUNNING 中服务端第二套点集**不含**已过的 `id=11`（换成 `12/21/22`）；resume 后 `passed==1`、`count{passed}==1`、`total==2`、id 列表仍为 `[11,12]`、`next==12`、`loadCalls==1` |

第 4 条同时是回归护栏，也顺带验证了 brief 里担心的情形：闸门撤掉时，`rebuilt()` 在这个输入下**确实会丢进度**
（变异验证实测 `expected:<1> but was:<0>`）。按 brief 要求没有改 `rebuilt()` 语义——只在源头保证那种输入在跑动中到不了它。

### 3.1 变异验证（额外做的一步）

临时删掉闸门那 3 行、`--rerun-tasks` 重跑，再逐字节恢复（`sha256 711cd9da…`）：

```
com.campusrun.client.ui.run.RunViewModelTest tests 31 failures 3 errors 0
   FAIL: aSecondPointSetThatDropsAPassedPointCannotUnPassItMidRun | … the passed point must not be lost expected:<1> but was:<0>
   FAIL: refreshingTheZoneWhilePausedDoesNotReloadPoints | … expected:<1> but was:<2>
   FAIL: refreshingTheZoneWhileRunningDoesNotReloadPoints | … expected:<1> but was:<2>
BUILD FAILED
```

（`refreshingTheZoneWhileIdleStillReloadsPoints` 在无闸门时照旧通过 —— 符合预期。）

## §4 未覆盖的风险

1. **`FINISHED` 后 resume 仍会换点集。** 这是按 brief 保留的行为。实测影响面很小，但有两点要知道：
   结果卡与记录列表都不读 `uiState.checkpointStates`——结果卡用快照 `lastRun.checkpointsPassed/Total`
   （`RunScreen.kt:737`，`RunViewModel.kt:379-390` 在 `finishRun()` 里拍下），记录列表用 `SavedRun` 的同一对字段。
   因此**已完成记录不会被改写**。但 `FINISHED` 页面顶部的 `已通过点位 N/M` 小指标（`RunScreen.kt:506`）读的是实时
   `uiState`，换点集后这里会跳成新集合的值，与下面结果卡的数字不一致；`RunScreen.kt:182` 在 `FINISHED` 时确实隐藏了
   LocationGate，但指标行没隐藏。若要消掉这个不一致，可在 `finishRun()` 里把 `checkpointsPassed/Total` 从 tracker 复制成
   冻结值，或让 `FINISHED` 的指标行改读 `lastRun` —— 两处都在本 brief 范围外，未做。
2. **`IDLE` 下的点集仍会每次 resume 重载**，这是必须的（`canStart` 依赖点数），代价是每次 resume 仍有 3 段只读请求；
   P2-2 只解决了"跑动中"的那一份。若还想省 IDLE 的流量，需要另开一题（例如按位置/时间做缓存失效）。
3. **闸门不知道"这次 resume 是否换了跑区"**。理论上 runner 暂停后走到另一个校区再 resume，点位不会更新；但换跑区意味着
   已过点本来就该作废，那是"结束本次 + 重开"的语义，不是原地刷新。当前设计接受这一点。
4. **本修复只是客户端侧兜底**。服务端"同一请求三套点集"的随机性/时间桶仍在，任何直接调
   `runModePolicy→getGeoFenceForRun→distance/{d}` 的外部客户端仍会遇到 §P1-2 的跳变；客户端只能保证自己不出错。
5. **无真机验证**。本轮按 brief 不碰设备，只到单测层。真机验收路径（模拟定位过第 1、2 个点 → `am start` 触发 resume
   → 看 `已通过点位` 是否仍为 `2/5`）仍需下一轮执行。
6. `RunViewModelTest` 总数从 27 → 31（+4），全量 327 条；未发现既有测试因闸门失效。

## §5 测试结果原文

命令：`cd client && ./gradlew :app:testDebugUnitTest --console=plain --rerun-tasks`

```
> Task :app:compileDebugKotlin
w: file:///home/shizuku/Repo/sports-world-campus-analysis/client/app/src/main/java/com/campusrun/client/data/api/ApiErrorText.kt:22:66 Unnecessary non-null assertion (!!) on a non-null receiver of type 'Int'.
w: file:///home/shizuku/Repo/sports-world-campus-analysis/client/app/src/main/java/com/campusrun/client/data/location/AndroidLocationSource.kt:169:25 'fun requestSingleUpdate(p0: String, p1: LocationListener, p2: Looper?): Unit' is deprecated. Deprecated in Java.
w: file:///home/shizuku/Repo/sports-world-campus-analysis/client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:243:53 'val Icons.Rounded.DirectionsRun: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Rounded.DirectionsRun.
w: file:///home/shizuku/Repo/sports-world-campus-analysis/client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt:272:42 'val Icons.Rounded.DirectionsRun: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Rounded.DirectionsRun.
（其余为同类 deprecation / 可疑非空断言告警，均与本改动无关）

> Task :app:compileDebugUnitTestKotlin
> Task :app:testDebugUnitTest

BUILD SUCCESSFUL in 4s
26 actionable tasks: 26 executed
```

聚合（解析 `app/build/test-results/testDebugUnitTest/*.xml`）：

```
classes 43  tests 327  failures 0  errors 0  skipped 0
RunViewModelTest tests 31  failures 0  skipped 0
```

`date`：`2026-10-30 20:04:09 CST`

改动文件 sha256（复核用）：

```
711cd9da2adcc006c6b201490433291cbeb5498159b7a90a2761996276bc35d8  app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt
1f745a6e0cf60ace4dd5519ef3069f97a132bc0510b7d1dd7c6e0fc55858cff4  app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt
```
