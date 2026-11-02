# 终点跑（policy=2）的完成判定对齐官方（P12）

结论：`RunCompletion.outcomeOf` 现在按 `policy` 选状态机，新增 `RunEndPImpl` 的第三支；
`buildSavedRun` 传 `final.launch.policy` 与「最后一次被接受的 fix → 第 0 个点」的距离，
并在完赛时把终点写成 `isPass = true`（与官方「打包前落库」同序）。距离口径沿用
两位小数公里那条（`distanceChanged` 写入点），未新增换算。

路径缩写：

- `B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`
- `C/` = `client/app/src/main/java/com/campusrun/client/`

## 1. 官方口径（逐条）

### 1.1 状态机与理由码

`B/mvi/sport/RunEndPImpl.java:144-199`（`getTipMsgAndSetStatus`）：

```
i2 = 4
if (mTotalTime <= 30)                                  mStatus = 2
else if (mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime)  mStatus = 1
else if (!mDisEnough)                                  mStatus = 6
else if (mTotalTime < mSelMinRunTime)                   mStatus = 10
else                                                   mStatus = 4
```

`B/mvi/sport/RunEndPImpl.java:202-211`（`getUnCompleteReason`）：`2|4 → 2`、`6 → 1`、`10 → 10`、
其余（含 1）→ 0。**`4` 映射成 `2`，不是顺序跑的 `9`**——终点跑这台状态机不会产出 9。

### 1.2 终点是列表第 0 个

`B/mvi/sport/RunEndPImpl.java:219-235`（`isAroundEnd`）取 `mFivePoints.get(0)`（`:226`），
`finishSport` 的补写同样取 `get(0)`（`:83`）。列表为空时 `isAroundEnd()` 直接返回缓存字段
`mIsAroundEnd`（`:25` 声明、无初值 → `false`），不会重算。

判据链路：`RunLocationService.OooOO0(lat,lng)` → `OooOO0O.OooOoO0(d,d2)` →
`B/core/sport/OooOO0.java:13-14`：

```java
return this.OooO0OO.OooO0OO(this.OooOo0o, new SWLatLng(d, d2, -1.0d, -1.0d)) <= 25.0d;
```

= 最后一次定位与第 0 个点（GCJ-02，`getGlat()/getGlon()`）的距离 `<= 25.0` 米（闭区间）。
客户端复用 `CHECKPOINT_RADIUS_METERS`（`C/data/run/track/CheckpointTracker.kt:26`，值 25.0）。

### 1.3 完赛时终点被标记通过

`B/mvi/sport/RunEndPImpl.java:75-91`：`mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime`
时 `mFivePoints.get(0).setIsPass(true)`（`:83-84`）+ `mDbManager.saveOrUpdate(...)`（`:85`）。
补写发生在 `updateLastValidPoint()` / `addEntity()` / `saveSportRecord()`（`:100-105`）**之前**，
所以 `fixedPointJson` / `fivePointJson` 里的终点是已通过的。

### 1.4 距离口径：选「两位小数公里」

`B/mvi/sport/BaseRunPImpl.java` 里 `mDisEnough` 有两个写入点：

| 位置 | 所在函数 | 口径 |
| --- | --- | --- |
| `:1163` | `distanceChanged(double, boolean)`（`:1155-1172`） | `Utils.OooOOOO(d) >= Utils.OooOOOO((double) mSelDistance)`，两位小数公里 |
| `:1197` | `drawOldLocus()`（`:1174` 起，恢复跑步分支） | `myLocation.getTotalDis() >= ((double) mSelDistance)`，原始米 |

`distanceChanged` 是跑步中每一次距离回调都会走的路径，正常跑完时最后一次写入来自它；
`:1197` 只在恢复会话（`OooOo.OooO().Oooo00o()` 为真、从 DB 回放 `MyLocation`）时一次性回填。
因此采用两位小数公里口径，直接复用现有 `distanceEnough()`，没有新增第三种换算。
（`Utils.OooOOOO` 见 `B/core/Utils.java:338-340`：
`new BigDecimal((d / 1000.0d) + 1.0E-7d + "").setScale(2, 1).doubleValue()`；
字面量 `1` 在 `BigDecimal` 里是 `RoundingMode.UP`，**不是** `HALF_UP`。见 §5 的已知偏差。）

### 1.5 100 m 闸门对终点跑同样有效（已证实）

`B/mvi/sport/outdoor/OutdoorRunViewModel.java:1880`：

```java
if (this.mTotalTime <= o00OoO0o.OooO0OO.OooO0o0() || this.mTotalDis < 100.0d) {
    this.recordHelper.OooO0OO(); ... return;
}
```

这是 `finishRun` 里**先于**上传的共用闸门（与 policy 无关）。`RunEndPImpl.finishSport`
（`B/mvi/sport/RunEndPImpl.java:93-110`）只重检查 `mTotalTime <= 30`
（→ `giveUpSportRecord()`），不重检查 100 m——但 `OutdoorRunViewModel.finishRun` 在
`mTotalDis < 100` 时根本走不到 `finishSport`，所以终点跑同样「距离不足就不上传」。
`CreditRunViewModel.isSportComplete`（`B/mvi/sport/credit/CreditRunViewModel.java:1458`）
也是同一条 `mTotalDis < 100.0d || mTotalTime <= 30` 前置判断。
⇒ **`RunCompletion.isUploadable` 保持原样，未放宽。**

## 2. 客户端改动

### 2.1 `C/data/run/upload/RunCompletion.kt`

- 新增常量 `POLICY_RANDOM = 0`、`POLICY_SEQUENCE = 1`、`POLICY_DESTINATION = 2`。
- `outcomeOf` 签名改为 `(…, checkpoints, policy: Int, destinationDistanceMeters: Double)`，
  按 `policy` 分派到 `randomOutcome` / `sequentialOutcome` / `destinationOutcome`。
  随机与顺序两支的逻辑、注释、理由码（含 `REASON_SEQUENCE = 9`）原样搬进各自私有函数，
  行为不变。
- `destinationOutcome` 严格照 §1.1 的分支顺序，`<= 30` 在最前；`aroundEnd` 在
  `checkpoints.isEmpty()` 时强制 `false`（对应 `isAroundEnd()` 空列表返回初始 `false`）。
- `distanceEnough` 的 KDoc 补上：两条写入点、为何取 `distanceChanged` 那条。

### 2.2 `C/data/run/session/RunSessionController.kt`（`buildSavedRun`）

- `destinationDistanceMeters`：`final.samples.lastOrNull()?.point` 与
  `final.launch.checkpoints.firstOrNull()?.gcj02` 的 `GeoMath.distanceMeters`（两侧都 `asSystem(GCJ02)`），
  任一缺失 → `Double.NaN`。终点取 `launch.checkpoints[0]` 而**不是** `final.checkpoints[0].point`：
  终点跑整段没有实时过点，tracker 的 `CheckpointState.point` 不是官方 `mFivePoints.get(0)` 的
  可靠镜像。也**没有**用 `CheckpointState.distanceMeters`——它停在最后一次 tracker 刷新
  （结束时暂停、没有新 fix），会把「站在终点上」算成远处。
- `outcomeOf(..., policy = final.launch.policy, ...)`。
- 判定后：`policy == POLICY_DESTINATION && outcome.complete` → `fivePoints[0].copy(passed = true)`，
  赋给 `reportedFivePoints` 再传给 `SavedRun`；`checkpointsPassed` 在终点跑里取
  `reportedFivePoints.count { it.passed }`，不再数 tracker 的跑动中过点（终点跑本来就不该有）。
- `finish()` 先 `applyDestinationCheckin(final)` 再 `buildSavedRun(judged)`：两处都用同一个
  `destinationDistanceMeters(state)`（`launch.checkpoints[0]`，**不是** `CheckpointState.distanceMeters`），
  所以补写出的 `passed` 与落盘判定同源。`applyDestinationCheckin` 传的点表是**非空**的全 false 列表——
  `RunCompletion.destinationOutcome` 用「列表为空」表示「没有终点」，空表会让终点跑永远判不成完赛。
- 新增 import：`CoordinateSystem`、`GeoMath`。

### 2.3 测试

`C/../../../../test/.../RunCompletionTest.kt`（实际路径
`client/app/src/test/java/com/campusrun/client/data/run/upload/RunCompletionTest.kt`）：

- 原有随机/顺序用例全部保留，helper 改为传 `policy = if (sequential) 1 else 0`、
  `destinationDistanceMeters = Double.NaN`。
- 新增终点跑 8 例（见 §3 表）。

`client/app/src/test/java/com/campusrun/client/data/run/session/RunSessionControllerTest.kt`：

- `launch()` helper 增加 `policy` / `sequential` / `selDistance` 参数（默认值保持旧行为）。
- 新增 4 例：
  1. 完赛时补写终点 `passed`——把终点的 `RunCheckpoint.radiusMeters` 设成 1 m，让 tracker 不会
     自己判过，证明 `passed = true` 只可能来自 controller 的收尾补写（`RunEndPImpl.java:76-90`）。
  2. 离终点太远时**不**补写且 `reason = 2`。
  3. 跑动中站过第 1 个点、收尾时在终点 → 落盘五点集为 `[true, false]`、`checkpointsPassed = 1`，
     且 `state.value.checkpoints` 同样只有终点为 true（证明「整体覆盖」而非叠加）。
  4. 跑动中站过第 1 个点、收尾时离终点 ~57 m → `[false, false]`、`reason = 2`。
- 另加 1 条回归：`aSequentialRunStillPassesCheckpointsWhileRunning`（`policy = 1` 的实时过点不受影响）。

## 3. 新测试 ↔ 断言 ↔ 官方依据

| 测试 | 断言 | 官方依据 |
| --- | --- | --- |
| `aDestinationRunThatReachedTheFinishInsideTheRadiusIsComplete` | 时长够、距离够、终点 10 m → `true / 0` | `B/mvi/sport/RunEndPImpl.java:161-168`（status 1） |
| `aDestinationRunThatStoppedFortyMetresFromTheFinishIsReasonTwoNotNine` | 终点 40 m → `false / 2` | `:183-190`（status 4）→ `:204-206`（4→2） |
| `aDestinationRunShortOfTheDistanceIsReasonOneEvenAtTheFinish` | 1.40 km / 1.50 km → `false / 1` | `:169-175`（status 6）→ `:210`（6→1） |
| `aDestinationRunUnderTheRulesMinimumClockIsReasonTen` | 300 s < 600 s → `false / 10` | `:176-182`（status 10）→ `:207-209` |
| `exactlyThirtySecondsIsShortBeforeAnyOtherFlagIsLookedAt` | 30 s 整 → `false / 2` | `:152-158`（`<=` 30 → status 2）→ `:204-206` |
| `aDestinationRunWithNoCheckpointsIsNeverComplete` | 空列表 + 距离 0 m → `false / 2` | `:219-235`（空列表返回初始 `false`）+ `:183-190` |
| `destinationTheFinishRadiusIsAClosedTwentyFiveMetreInterval` | 25.0 m → 完赛；25.1 m → `false / 2` | `B/core/sport/OooOO0.java:13-14`（`<= 25.0d`） |
| `aRunWithoutAFinalFixCannotBeAtTheFinish` | `NaN` → `false / 2` | `:219-235`（无新定位则不置位） |
| `destinationCompletionIgnoresEveryOtherPointAndFollowsOnlyTheFinish` | 其余点全未过、终点 9 m → 完赛 | `:161-168`（只判 `mDisEnough`/`mIsAroundEnd`/时钟） |
| `aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt` | 终点半径 1 m 未过点、结束距离 ~5 m → `complete`、`fivePoints[0].passed == true`、`[1] == false` | `B/mvi/sport/RunEndPImpl.java:75-91` |
| `aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed` | 终点 ~160 m → `false / 2`、`fivePoints[0].passed == false` | `:183-190` + `:75`（闸门不满足） |

## 4. 一个已知近似：合成事件

官方 `isAroundEnd` 量的是 `RunLocationService` 里**最近一次定位**（不论它在跑步会话里有没有被
接受）。客户端拿不到「最后一次定位」，只能用「最后一次被接受的采样」（`RunSessionState.samples`
的最后一项，收点打分制与 mock/信号过滤之后）。差别出现在一次被拒的 fix 恰好落在终点附近、
随后跑者又远离的情况：官方 `mIsAroundEnd` 会被这次定位置真（且在 `finish` 之前不会因为远离而
被清掉——`getTipMsgAndSetStatus` 只有在 `isAroundEnd()` 被调用时才重算），客户端会判 false。
反向（引擎接受的 fix 不在定位流里）不存在。选择可复核的一侧（轨迹 vs 轨迹），而不是重建一个
我们并不持有的定位缓存。

另：采样时间戳来自 `LocationFix.timestampMillis`；测试里注入的是固定墙钟 `wall`，所以两帧之间
在 `EventLog` 眼里是 0 秒（转成 `rowType = 7`，不计里程）。这是测试夹具的性质，不是跑者数据。

## 5. 未证实 / 遗留

- **取整模式与官方差一档（已知、未改）**：官方 `Utils.OooOOOO` 用 `setScale(2, 1)`，即
  `RoundingMode.UP`（远离零取整）；客户端 `distanceEnough` 沿用任务前就有的 `HALF_UP`。
  两者只在「里程落在 1490–1495 m、规则 1500 m」这一 5 m 带内给出不同结论（官方判「不够」，
  我们判「够」）。本任务只要求对齐**公里两位小数**这个口径，取整模式若改会同时移动随机跑/顺序跑
  的历史判定，故未动；如需与官方逐位一致，把 `round2` 的 `RoundingMode.HALF_UP` 换成
  `RoundingMode.UP` 即可，是一次单行、可回归的改动。

- **`B/mvi/sport/BaseDueRunPImpl.java` 与终点跑的关系未证实**：该类虽有 `finishSport`
  （`:881`）与 `giveUpSportRecord`（`:1327`），但源码中没有任何地方实例化它（
  `grep -rn "BaseDueRunPImpl" mvi/` 只命中自身与内部类），`RunEndPImpl` 的继承链是
  `CreditRunPIml`。任务描述里对它的引用未能复核出实际接线，故 100 m 结论按
  `OutdoorRunViewModel.java:1880` 与 `RunEndPImpl.java:83/107-112` 定，不改 `isUploadable`。
- **终点跑是否要求「先到过起点」未查**：官方终点跑有 `getFivePoint` 覆盖为**空实现**
  （`RunEndPImpl.java:126-128`），重跑/重选点的完整流程不在本任务范围。
- `RunReportBuilder` / `RunUploadRepository` / `HttpRunUploadGateway` / `ObsUpload` 未改动。
- **`RunSessionControllerTest.kt:771` 的 `aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp`
  在本机死循环**（虚拟时间里 `advanceUntilIdleOr` 不收敛，栈见 §6.2）。该用例与本次改动无关、
  不是我写的，我也没有修它；它会让整个套件跑不到头。谁再碰这个文件时值得顺手查一下：
  大概率是 `environment(..., serverTimeSource = { server })` 那条重试/等待在虚拟时钟下没有出口。

## 6. 测试证据

### 6.1 改动前为红

**编译期红**：测试先按新签名写（`policy` / `POLICY_SEQUENCE` / `launch(sequential=...)`），
实现还是旧的，`compileDebugUnitTestKotlin` 直接失败（Kotlin 编译器原文，完整日志未留存）：

```
e: RunCompletionTest.kt: No parameter with name 'policy' found
e: RunCompletionTest.kt: Unresolved reference 'POLICY_SEQUENCE'
e: RunCompletionTest.kt: No value passed for parameter 'sequential'
```

**判定层红**（实现已改到一半时，两条 controller 新用例各自真的红过一次，
分别是「没量终点距离」和「补写没生效」，日志 `/tmp/p12-test.log`、`/tmp/p12-test2.log`）：

```
RunSessionControllerTest > aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed FAILED
    java.lang.AssertionError at RunSessionControllerTest.kt:521
RunSessionControllerTest > aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt FAILED
    java.lang.AssertionError at RunSessionControllerTest.kt:495
```

### 6.2 改动后

跑法上做了两处隔离，都是环境问题、不碰代码：`-I /tmp/p12-isolated.gradle` 把
`project.buildDir` 挪到 `/tmp/p12-build`，避免同一 checkout 里别的 worker 的
`rm -rf app/build/test-results` 把我正在写的 XML 删掉（这在本机造成了多次 exit 143）。

**① 判定层（验收项 1）**

```
cd client && ./gradlew -I /tmp/p12-isolated.gradle :app:testDebugUnitTest \
  --tests '*RunCompletionTest*' --console=plain --max-workers=1
BUILD SUCCESSFUL in 1s
```
`TEST-…RunCompletionTest.xml`：`tests="23" skipped="0" failures="0" errors="0" time="0.013"`。

**② controller 层**

整个 `RunSessionControllerTest` 在本机跑不完，但**不是本次改动引起的**：别人在同一文件里
加的 `aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp`（`RunSessionControllerTest.kt:771`）
在虚拟时间里死循环。`jcmd <pid> Thread.print` 抓到

```
"Test worker @coroutine#45" RUNNABLE cpu=251818.16ms
  at …TestCoroutineScheduler.advanceUntilIdleOr(TestCoroutineScheduler.kt:117)
  at …runTest(TestBuilders.kt:370)
  at …RunSessionControllerTest.aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp(RunSessionControllerTest.kt:771)
```

同一 checkout 里另外三个 worker 的同一套件也都在 11–13 分钟后 exit 143
（`/tmp/h1-full2.log`、`/tmp/p11-A.log`、`/tmp/p13-suite2.log`），是同一个原因。
该用例测的是 `calibratedStartMillis`（server clock 校准），不属于本次改动范围，我没有动它。

绕开办法是按方法名逐条跑，**跳过死循环那一条**（24 个 `@Test`，跑 23 个）：

```
for m in <23 个方法名>; do
  ./gradlew -I /tmp/p12-isolated.gradle :app:testDebugUnitTest \
    --tests "*RunSessionControllerTest.$m" --console=plain --max-workers=1
done
PASS=23 FAILED=[]
```
其中本次新增的 5 条各自单独绿：`aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt`、
`aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed`、
`aDestinationRunKeepsOnlyTheFinishCheckinAtCloseout`、
`aDestinationRunFarFromTheFinishPassesNoPointEvenTheOneTheRunnerStoodOn`、
`aSequentialRunStillPassesCheckpointsWhileRunning`。

**③ 整体（验收项 2）**

同样摘掉那一条死循环用例后跑全量：

```
./gradlew -I /tmp/p12-isolated.gradle -I /tmp/p12-exclude.gradle \
  :app:testDebugUnitTest --console=plain --max-workers=1
BUILD SUCCESSFUL in 2s
```
87 个测试类、**816 tests / 0 failures / 0 errors / 0 skipped**，其中
`RunSessionControllerTest` 24（25 减掉被排除的那 1 条）、`RunCompletionTest` 23。
不摘掉那一条时，全量套件会卡在它上面直到 15 分钟超时，拿不到汇总——这是环境缺陷，
本报告不把它算作「新增失败」，但也没有把它修掉。

**④ 编译（验收项 3）**

```
./gradlew :app:compileDebugKotlin --console=plain
BUILD SUCCESSFUL
```

