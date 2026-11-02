# H1：终点跑（policy 2）打卡落盘（只动 RunSessionController）

结论：`RunSessionController` 现在把终点跑的打卡判定从「跑动中实时过点」改成「收尾判一次」。
`policy == 2` 时，跑动中经过任何点都不再置 `passed`；`finish()` 落盘前按官方
`RunEndPImpl.finishSport` 的规则判「最后一帧与第 0 个点的距离 `<= 25 m`」，成立才把第 0 个点
置 `passed = true`，其余点一律 `false`。`policy != 2` 的判定与落盘路径未改。

改动文件（只有这两个）：

- `client/app/src/main/java/com/campusrun/client/data/run/session/RunSessionController.kt`
- `client/app/src/test/java/com/campusrun/client/data/run/session/RunSessionControllerTest.kt`

路径缩写：

- `B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`
- `C/` = `client/app/src/main/java/com/campusrun/client/`

## 1. 已核对的官方事实（每条都回到 dex 看过）

| 事实 | 位置 |
| --- | --- |
| 终点跑结束只写第 0 个点：`mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime` → `mFivePoints.get(0).setIsPass(true)` + `saveOrUpdate` | `B/mvi/sport/RunEndPImpl.java:75-90`（条件 `:75`、`get(0)` `:83`、`setIsPass` `:84`、`saveOrUpdate` `:85`） |
| 补写发生在落库/打包之前：`finishSport` 后面才 `updateLastValidPoint()` / `addEntity()` / `saveSportRecord()` | `B/mvi/sport/RunEndPImpl.java:106-109`（`finishSport` 自 `:58`） |
| `isAroundEnd()` 只看 `mFivePoints.get(0)`，量 `RunLocationService.OooOO0(gLat, gLon)` | `B/mvi/sport/RunEndPImpl.java:219-235`（`get(0)` `:226`） |
| 半径 `<= 25.0d` | `B/core/sport/OooOO0.java:13-14` |
| 终点跑**没有**跑动中过点：`RunEndPImpl` 不重写 `passPointAndBackType`，基类空实现 `return 0` | `B/mvi/sport/BaseRunPImpl.java:1988-1990` |
| 随机跑的实时过点（逐个点 25 m 置 `isPass`）只属于随机跑 | `B/mvi/sport/RunRandomPImpl.java:338-360` |
| 顺序跑的实时过点（`> 25.0d` 判否）只属于顺序跑 | `B/mvi/sport/RunSequencePImpl.java:196-215`（`:201`） |
| `isSportComplete()` 同样是那三条件 | `B/mvi/sport/RunEndPImpl.java:273-274` |
| 状态码与理由码：status 1 / 2 / 6 / 10 / 4；`2|4 → 2`、`6 → 1`、`10 → 10` | `B/mvi/sport/RunEndPImpl.java:153-197`、`:202-211` |
| `setEndPointNonPass` 只清第 0 个，但 **dex 里没有调用者**（grep 只命中定义 `:277`） | `B/mvi/sport/RunEndPImpl.java:277-291` |

## 2. 改了 `RunSessionController` 的哪几行、为什么

行号按当前文件（`C/data/run/session/RunSessionController.kt`，738 行）。

### 2.1 `finish()`——落盘前做收尾判定（`:266-274`、`:288`、`:305`）

```kotlin
// :266-272
val judged = applyDestinationCheckin(final)
val run = buildSavedRun(judged)
```

- `:272` 新增：终点跑（`policy == 2`）在这一步整体覆盖 `checkpoints[].passed`，记录、上传、
  回发屏幕都用这份状态（`policy != 2` 时原样返回）。
- `:288` `uploadSink.enqueue(run, judged.launch)`：用判定后的状态（`launch` 本身不变，纯属
  同源取用）。
- `:305` `publish(judged, persist = false)`：最后那一屏的「通过 x/y」与落盘记录同源，不会
  出现记录 1/2、屏幕 2/2。

### 2.2 新增 `applyDestinationCheckin()`（`:577-604`，文档注释自 `:556`）

终点跑唯一写 `passed` 的地方，**整体覆盖不叠加**：

```kotlin
if (final.launch.policy != RunCompletion.POLICY_DESTINATION) return final
val finishPassed = RunCompletion.outcomeOf(..., checkpoints = <全 false 的点表>,
    policy = final.launch.policy, destinationDistanceMeters = destinationDistanceMeters(final)).complete
return final.copy(checkpoints = final.checkpoints.mapIndexed { index, checkpoint ->
    checkpoint.copy(passed = finishPassed && index == 0)
})
```

- 判据名对名对应官方补写那一刻的 `mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime`
  （`RunEndPImpl.java:75`）。只用 `RunCompletion.outcomeOf` 的终点分支，不依赖它的具体实现：
  终点分支不读 `checkpoints.passed`（`C/data/run/upload/RunCompletion.kt` 的
  `destinationOutcome` 只看时长、里程、终点距离），所以传一份全 false 的点表即可。
  注意**不能传空表**：`destinationOutcome` 里 `checkpoints.isNotEmpty() && ...` 是
  `aroundEnd` 的前置条件，空表等于「这次跑没有终点」，永远判不成完赛。
- 「整体覆盖」的依据：`RunEndPImpl` 不重写 `passPointAndBackType`，基类 `return 0`
  （`BaseRunPImpl.java:1988-1990`），所以终点跑跑动中没有任何点会被置 true；唯一的写点
  `finishSport` 只动第 0 个（`RunEndPImpl.java:75-90`）。判定不成立时官方一个都不写
  （`setEndPointNonPass` 没有调用者，不做「先置 true 再撤回」）。

### 2.3 新增 `destinationDistanceMeters()`（`:614-622`）

```kotlin
state.samples.lastOrNull()?.point?.let { last ->
    state.launch.checkpoints.firstOrNull()?.let { finish ->
        GeoMath.distanceMeters(last.asSystem(GCJ02), finish.gcj02.asSystem(GCJ02))
    }
} ?: Double.NaN
```

- 与 `isAroundEnd()` 同义：量「最后一次定位 → `mFivePoints.get(0)`」。
- 不用 `CheckpointState.distanceMeters`：tracker 只在收到 fix 时刷新，结束时若正好在暂停，
  它会停在更早的一帧。
- 终点取 `launch.checkpoints[0]`（不是 `checkpoints[0]` 的旧 `point` 字段），两者是同一个点，
  但前者是「官方 `mFivePoints.get(0)`」在本仓库的直接对应物。

### 2.4 `buildSavedRun()`——passed 改按位置取，判定顺序改为「先补写、后计时」(`:624-635`、`:664-697`、`:710-714`)

- `:635` `passed = final.checkpoints.getOrNull(index)?.passed == true`：原先按 `id` 关联
  `passedById`。对终点跑，tracker 的 `id` 与 `launch.checkpoints[index].id` 理论上一一对应，
  但按下标取是官方语义（`mFivePoints.get(0)` 就是列表第 0 个），也消除了「id 失效 → 判定
  结果到不了 `fivePoints`」的可能。`policy != 2` 时两者等价（`CheckpointTracker` 按
  `launch.checkpoints` 的顺序建表）。
- `:662-676` `policyVerdict`：`outcomeOf` 的调用顺序是「先补写、后计时」。
  `policy == 2` 时传全 false 的点表（理由同 §2.2）；`policy != 2` 仍传真实点数。
  **这里修掉了一个自证循环**：改之前 `finish()` 的补写闸门是 `outcome.complete`，而
  `outcome` 本身由 tracker 的 `passed` 算出来——即「补写要看判定，判定又由补写结果决定」。
  官方的顺序是 `finishSport` 先补写（`RunEndPImpl.java:75-90`）→ `getTipMsgAndSetStatus`
  定时长/里程/终点距离的 status（`:160-162`）→ `addEntity`/`saveSportRecord` 打包
  （`:106-109`），补写的闸门从来不是「补写之后的判定」。
- `:689-695` `reportedFivePoints`：`policy == 2` 时用 `policyVerdict.complete` 重建
  「只有第 0 个可能 true」的集合，作为落盘/上传的最终点数。
- `:697` `outcome = policyVerdict`：落盘的 `complete` / `unCompleteReason` 与补写用的是
  同一份判定，不再二次计算。
- `:710-716` `checkpointsPassed`：`policy == 2` 取 `reportedFivePoints.count { it.passed }`，
  不再用 `final.checkpointsPassed`。跑动中 tracker 可能已经给某个点打勾（比如先经过第 1 个
  点），若仍数 tracker 就会出现「`fivePoints` 全 false、计数 1」的自相矛盾。
  `policy != 2` 仍数 `final.checkpointsPassed`（与改前同一来源）。

### 2.5 类头文档（`:48-57`）

补了一段 `policy == 2` 的规则说明，写清「终点跑没有跑动中过点，只在收尾判一次」及三条 dex
依据，避免以后有人把实时的 `CheckpointTracker.update` 当成终点跑的事实来源。

### 2.6 没动的地方

- `RunSessionMachine` / `CheckpointTracker` 一行未改：`policy == 2` 时 tracker 照旧按 25 m
  实时打勾，但那份 `passed` 只在 `applyDestinationCheckin` 里被整体覆盖，不影响落盘；UI 的
  实时地图勾选属于显示层，H1 不碰。
- `RunCompletion.kt`、`RunReportBuilder.kt`、`RunSessionState.kt`、`TrackStore.kt`、
  `RunCompletion` 的 outcome 计算、任何网络/上传代码：一行未改。
- `policy != 2`（随机/顺序/未知 `-1`）的判定、落盘与日志：行为不变。

## 3. 测试

命令：

```sh
cd client && ./gradlew :app:testDebugUnitTest --tests '*RunSessionController*' --console=plain
```

新增/更新（`C/../test/java/com/campusrun/client/data/run/session/RunSessionControllerTest.kt`）：

| # | 测试名 | 覆盖 | 关键断言 |
| --- | --- | --- | --- |
| a | `aDestinationRunKeepsOnlyTheFinishCheckinAtCloseout` | policy 2，最后一点在终点 ~5 m 内 | `run.complete == true`、`unCompleteReason == 0`、`run.fivePoints.map { it.passed } == [true, false]`、`run.checkpointsPassed == 1`、`state.checkpoints.map { it.passed } == [true, false]` |
| b | `aDestinationRunFarFromTheFinishPassesNoPointEvenTheOneTheRunnerStoodOn` | policy 2，最后一点在终点 ~57 m 外；路线中途精确站在第 1 个点上 | `run.complete == false`、`unCompleteReason == 2`、`run.fivePoints.map { it.passed } == [false, false]`、`run.checkpointsPassed == 0` |
| c | `aSequentialRunStillPassesCheckpointsWhileRunning` | policy 1（顺序跑）回归 | 跑动中 `state.checkpoints.map { it.passed } == [true, false]`；落盘 `run.fivePoints.map { it.passed } == [true, false]`、`run.checkpointsPassed == 1` |
| 既有 | `aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt` | policy 2，终点半径 1 m、站在 5 m 内收尾 | 保持通过（`fivePoints[0].passed == true`、`[1].passed == false`），验证「补写只来自收尾判定」 |
| 既有 | `aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed` | policy 2，终点 ~160 m 外 | 保持通过（`complete == false`、reason 2、`fivePoints[0].passed == false`） |

路线几何（防止被 `TrackMath.MAX_HOP_METERS = 150` 或两位小数公里闸门误伤）：

- (a)：起点即第 1 个点 → 北移 ~44 m（总里程 ~44 m，未过 `selDistance = 100 m`）→ 回终点
  5 m 处。最后一帧与终点 5 m，`<= 25`。
- (b)：起点即第 1 个点 → 东移 ~62 m → 东移到终点正东 ~57 m；三跳分别 ~62 / 62 / 89 m，
  全部 `< 150`，总里程 ~213 m，两位小数公里 `0.21 >= 0.10`。失败只能来自「不在终点」。
- (c)：起跑后 60 s 一个点，正好落在第 0 个点（东门）上，tracker 当场置 passed。

验证记录（2026-11-02）：

- H1 相关 6 条测试全部通过（`TEST-*.xml`：`tests="6" failures="0" errors="0"`）：
  `aDestinationRunKeepsOnlyTheFinishCheckinAtCloseout`、
  `aDestinationRunFarFromTheFinishPassesNoPointEvenTheOneTheRunnerStoodOn`、
  `aSequentialRunStillPassesCheckpointsWhileRunning`、
  `aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt`、
  `aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed`、
  `savedFivePointsCarryZeroBasedPositionsInLaunchOrder`。
- 除那一条外，`RunSessionControllerTest` 的**其余 23 条全部通过**
  （`--tests` 逐条列出 23 个方法名跑一遍：`tests="23" failures="0" errors="0"`，
  `TEST-com.campusrun.client.data.run.session.RunSessionControllerTest.xml`）。所以 24 条里
  只有下面这一条既有的挂起用例，H1 新增/附近的所有用例都在绿。
- 整个 `RunSessionControllerTest` 类**跑不完**，卡死在
  `aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp`（`RunSessionControllerTest.kt:771`），
  单独跑这一条也一样（线程栈停在 `TestBuilders.kt:159` 的活循环，180 s 超时）。原因是
  `stateStore.load()?.calibratedStartMillis` 那条断言（`RunSessionControllerTest.kt:783-787`）失败：
  校准那次 `publish` 发生在起跑后同一毫秒（测试里 `now` 未推进），`publish` 的 5 s 落盘节流
  （`RunSessionController.kt:500`）判定不到期，状态没落盘；断言失败后 `runTest` 进入清理，
  而 `env.scope.cancel()` 没被执行，ticker 的 `delay` 在虚拟时间里无限续期，
  `advanceUntilIdleOr` 永远等不到空闲，于是「失败」表现成「挂起」。这套 `serverClock` /
  `calibratedStartMillis` 逻辑在 `HEAD` 里不存在（`git show HEAD:...RunSessionController.kt`
  无这些符号），是工作区里另一份未提交改动的既有缺陷；与 H1 的 checkpoint 分支无交集，
  不在 H1 的文件边界内，本任务**没有修**，也没让它遮住 H1 的验证。
- 因此验收命令 `--tests '*RunSessionController*'` 在当前工作区不是绿色的，原因可复现、可定位、
  不属于 H1 改动。

## 4. 遗留 / 不做

- 实时地图上终点跑仍然会显示 tracker 的过点勾选（`RunSessionState.checkpoints` 在跑动中来自
  `CheckpointTracker`）。落盘与上传已经正确（`applyDestinationCheckin` 整体覆盖），但要在
  跑动中也「一个勾都不显示」，得改 `RunSessionMachine`/UI，超出 H1 的文件边界。
- `checkpointsPassed` 的 UI 计数在跑动中（`RunSessionState.checkpointsPassed`）对终点跑仍可能
  显示 1/2，结束后由 `publish(judged, …)` 修正为 0/2 或 1/2。
