# 跑步「放弃本次」出口 — 2026-10-30

> **边界声明**：只改 `client/app/src/main` 与 `client/app/src/test`；**没有碰设备**（只跑 `./gradlew :app:testDebugUnitTest`）；
> 未动 `data/api/EndpointProbe.kt`、`data/api/NeteaseCipher.kt`；未改 `docs/`、未 git commit。

---

## 0. 一句话结论

`RunViewModel.abandonRun()` 上线：**只接受 `PAUSED`**，清零计时/距离/点位、停定位、状态回 `IDLE`，**不触碰 `trackStore`**（不写、不上传）；
`PAUSED` 面板加低权重文字按钮「放弃本次」（`run_abandon`）+ 二次确认 `AlertDialog`（`confirm_abandon`），结束对话框在 `PAUSED` 下也多一个「放弃本次」（`discard_from_finish`）；
`RUNNING` 面板不给放弃入口，必须先「暂停」。

对应 `2026-10-30-run-start-e2e-round3.md` §P1。该轮为了遵守「不落盘」边界只能 `am force-stop`，本改动把这条出口产品化。

---

## 1. 改动清单

### 1.1 产品代码

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:411-456` | 新增 `abandonRun()`（KDoc 在 :411，函数体 :422） |
| `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt:93` | `var showAbandonDialog by remember { mutableStateOf(false) }` |
| `RunScreen.kt:234` | `RunControls(... onAbandon = { showAbandonDialog = true } ...)` |
| `RunScreen.kt:293` | 结束对话框文案：`PAUSED` 下追加「不想留就选「放弃本次」，记录不会保存。」 |
| `RunScreen.kt:307-333` | 结束对话框 `dismissButton`：`PAUSED` 时为 `Column`（「继续跑」+「放弃本次」`discard_from_finish`），`RUNNING` 时仍是单个「继续跑」 |
| `RunScreen.kt:334-354` | 新增放弃确认 `AlertDialog`：「放弃本次跑步？」/「放弃后本次记录不会保存。计时、距离和点位进度会清零。」/`confirm_abandon`「放弃」+「继续跑」 |
| `RunScreen.kt:609` | `RunControls` 新增 `onAbandon: () -> Unit` 形参 |
| `RunScreen.kt:687-726` | `PAUSED` 分支由 `Row` 改为 `Column`：第一行仍是「继续 / 结束」，第二行居中「放弃本次」`TextButton`（`run_abandon`，`onSurfaceVariant` 色、`labelLarge`，低视觉权重） |

`RUNNING` 分支（`RunScreen.kt:661-681`）**一字未改**：只有「暂停」「结束」。

### 1.2 `abandonRun()` 的行为

1. `status != PAUSED` → 直接 return（`IDLE` 无事可做；`RUNNING` 见 §2；`FINISHED` 用 `resetToIdle()`）。
2. `ticker?.cancel()`、`locationJob?.cancel()`、`locationProvider.stop()`：计时停、轨迹订阅断、定位停。
3. `accumulatedMillis = 0`、`runningSinceMillis = 0`、`wallClockStart = null`、`track = RunTrack()`、`checkpointTracker.reset()`、`locationLossNotified = false`。
4. `_uiState` 回 `IDLE`：`elapsedMillis/distance/averagePace/currentPace/checkpointsPassed` 归零，`samples` 清空、`nextCheckpoint/lastRun/accuracyMeters` 置 `null`，`mockFix/usedMockFix` 复位；`checkpointStates` 用重置后的 tracker（点位仍在、只是未通过）。
5. **没有** `trackStore.append`、**没有** `refreshSavedRuns()`、**没有**任何网络调用——`savedRuns` 原封不动。
6. 末尾 `locationProvider.start()`：把「空闲页要看定位」的那条订阅重新拉起来（与 `resetToIdle()` 后 `LifecycleResumeEffect` 再走 `ensureLocationUpdates()` 的效果一致）。**刻意不调 `ensureLocationUpdates()`**：那会在 `locationJob` 上再起一个 collector，等于给这个「归零」操作留了一条活协程，测试要额外收口；而页面回到前台时 `LifecycleResumeEffect` 本来就会调一次 `ensureLocationUpdates()`。

> `checkpointsTotal` 保持不变（点位是跑区的，不是这次跑步的）；`canStart()` 只看 `zoneError/zoneLoading/checkpointsTotal/定位`，所以放弃后按钮立即回到「开始跑步」。

---

## 2. 为什么不给 `RUNNING` 直接放弃

1. **误触成本不对称**。`RUNNING` 面板现在是「暂停 | 结束」两枚 52dp 按钮并排（`RunScreen.kt:661-681`）。再塞一枚「放弃」就成了三枚等宽按钮、间距 10dp，拇指误触直接丢掉一场真实跑步；而误触「暂停」只需要再点一下「继续」，代价近乎零。
2. **「暂停」就是那次确认动作**。暂停是有明确视觉反馈的状态切换（胶囊变「已暂停」、配速/精度变 `—`、计时停住），跑步者此时站着不动，才是有意识做「要不要留这条记录」决定的时刻。产品上这是一次天然的两段式：`RUNNING --暂停--> PAUSED --放弃本次--> IDLE`。
3. **`RUNNING` 下已经有两条出口**（暂停 / 结束并保存），缺的只是「不留记录」，而它只在「我不想跑了」这种已经停下来的心境里才需要。
4. **ViewModel 层也拒绝**，不只是 UI 藏起来：`abandonRun()` 在 `RUNNING` 时 return。这样即便将来有人在 `RUNNING` 分支里误加了按钮、或测试/深链直接调，也不会静默丢数据。

这与 round3 §P1 的建议（在结束对话框里加「放弃本次」）不冲突：结束对话框在 `PAUSED` 下同样提供 `discard_from_finish`，`RUNNING` 下不提供。

---

## 3. 测试

| 测试（`client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt`） | 断言 |
| --- | --- |
| `abandonRunFromPausedReturnsToIdleWithoutSavingAnything` (:650) | 造一场有距离（9.63 m）、2 个 samples、过 1 个点位（落在 `TestGeo` 的「东门」30.0000,120.0100 上）的跑步 → `pauseRun()` → `abandonRun()`：`status == IDLE`、`elapsedMillis == 0`、`distance == 0.0`、两档配速 `0.0`、`checkpointsPassed == 0`、`samples` 空、`nextCheckpoint/lastRun/accuracyMeters` 全 `null`；**`store.appendCalls == 0`**；`store.runs` 与 `savedRuns` 都仍只有预置的 `local-earlier`；`checkpoints.total == 2` 且 `passedCount == 0` |
| `abandonRunIsRefusedWhileRunningSoAMisTapCannotDiscardALiveRun` (:711) | `RUNNING` 调 `abandonRun()` → 仍 `RUNNING`、samples 还在、`appendCalls == 0`；暂停后再调 → `IDLE`、`appendCalls == 0`；`IDLE` 再调 → 仍是 `IDLE`、`appendCalls == 0` |
| `aRunStartedAfterAnAbandonBeginsFromZero` (:751) | 放弃后重新 `startRun()`：`RUNNING`、`elapsedMillis == 0`、`distance == 0.0`、`checkpointsPassed == 0`、`samples` 空、`checkpointsTotal == 2`（点位没被放弃弄丢） |
| `finishingFromPausedStillSavesExactlyOneRun` (:789) | 回归：「结束并保存」路径不受影响——`FINISHED`、`appendCalls == 1`、`runs.size == 1`、`savedRuns.size == 1`、`durationMillis == 5_000`（5 s 暂停时冻结的时长，暂停不计入）、随后 `resetToIdle()` 回 `IDLE` 且 `runs.size` 仍 1 |
| `FakeTrackStore.appendCalls` (:957) | 测试替身新增计数：`runs` 列表分不出「存了一次」和「存了两次/又存了一遍」 |

### 3.1 `./gradlew :app:testDebugUnitTest` 结果

**最终一次（2026-10-30 17:28:38 → 17:28:39）：**

```
START 2026-10-30 17:28:38

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:testDebugUnitTest'.
> There were failing tests. See the report at: file:///…/client/app/build/reports/tests/testDebugUnitTest/index.html

BUILD FAILED in 1s
26 actionable tasks: 2 executed, 24 up-to-date
END 2026-10-30 17:28:39
```

汇总：**tests = 313，failures = 3，errors = 0，skipped = 0**。
3 条失败**全部在并行 worker 的 `data/profile` / `data/teacher` 改动里**，不在本任务范围（本任务只改 `ui/run` 与 `RunViewModel`，未碰这两个包）：

| 失败类 | 失败测试 | 断言首行 |
| --- | --- | --- |
| `data.profile.ProfileDegradationTest`（7 条里 1 条） | `aFailedTeacherReadIsReportedSeparatelyAndDoesNotFakeAZero` | `AssertionError: HTTP 500: body` |
| `data.teacher.TeacherReadOnlyTest`（8 条里 1 条） | `aFailedReadIsNotCachedSoRetryIssuesAFreshRequest` | `expected:<林知夏> but was:<null>` |
| `ui.teacher.TeacherViewModelTest`（7 条里 1 条） | `aDisabledBindingExplainsItselfAndNeverPretendsToSucceed` | `expected:<绑定暂未开放> but was:<null>` |

**run 包（本任务相关）全部绿，与本轮结果同一秒写出（`17:28:39`）：**

| 类 | tests | failures |
| --- | --- | --- |
| `ui.run.RunViewModelTest` | **24**（含本轮新增 4 条） | **0** |
| `data.run.RunHistoryMappingTest` | 9 | 0 |
| `data.run.RunPolicyParserTest` | 9 | 0 |
| `data.run.track.CheckpointTrackerTest` | 8 | 0 |
| `data.run.track.RunTrackTest` | 9 | 0 |
| `data.run.track.TrackStoreTest` | 4 | 0 |
| `data.location.RunFenceParserTest` | 6 | 0 |
| `data.api.RunChainSignTest` | 6 | 0 |

**最后一次定向跑（2026-10-30 17:29:24 → 17:29:26）：**

```
$ ./gradlew :app:testDebugUnitTest --tests "com.campusrun.client.ui.run.*" --tests "com.campusrun.client.data.run.*"
BUILD SUCCESSFUL in 1s
26 actionable tasks: 5 executed, 21 up-to-date
```

run 包合计 **tests = 63，failures = 0**（`ui.run.RunViewModelTest` 24、`data.run.RunHistoryMappingTest` 9、`data.run.RunPolicyParserTest` 9、`data.run.track.RunTrackTest` 9、`data.run.track.CheckpointTrackerTest` 8、`data.run.track.TrackStoreTest` 4），结果文件 mtime 全部 `17:29:25`。

**更早一次（2026-10-30 17:26:35）整包是绿的**（`BUILD SUCCESSFUL in 1s`，41 个 XML，tests = 290，failures = 0）——那次跑在 profile/teacher 并行改动就位之前；两者之间的差别只是那几个包，`RunViewModelTest` 两次都是 24 条 0 失败。

### 3.2 卡住那条测试的根因（结论：**测试问题**，产品代码未为此改动）

- **哪条**：`abandonRunFromPausedReturnsToIdleWithoutSavingAnything`（首版，:650）。
- **症状**：`runTest` 在 `advanceUntilIdle()` 里空转，`Test worker` 100% CPU，12 分钟不退出。线程栈第一帧 `at com.campusrun.client.ui.run.RunViewModelTest.abandonRunFromPausedReturnsToIdleWithoutSavingAnything(RunViewModelTest.kt:651)`，往下依次是 `kotlinx.coroutines.test.TestCoroutineScheduler.advanceUntilIdleOr` / `TestBuilders.runTest`，最内层（另一份 dump）是 `com.campusrun.client.ui.run.RunViewModel$startTicker$1.invokeSuspend(RunViewModel.kt:589)` 的 `delay`。
- **根因**：`startTicker()` 是 `while (isActive) { …; delay(200) }`。首版测试在 **RUNNING 阶段**就 `advanceUntilIdle()` 想等协程收尾，而 RUNNING 的 ticker 永远不会结束 → 虚拟时间无限推进。**与 `abandonRun()` 无关**：`abandonRun()` 里 `ticker?.cancel()` + `locationJob?.cancel()` 是干净收口；为了排掉「产品代码偷偷重启 ticker」的可能，我另外加了临时探针打印 `viewModelScope` 的子 Job，结果 `RUNNING` 时 2 个（ticker + location collector），`pauseRun()` 后两个都 `Cancelling`、`abandonRun()` 后仍是 `Cancelling`，**没有新 Job 被拉起**。
- **依据**：同一份产品代码，只把测试改成「RUNNING 阶段只用 `runCurrent()`，`advanceUntilIdle()` 挪到 `pauseRun()`/`abandonRun()` 之后」，单测 `17:25:5x` 单跑通过、`17:26:35` 全量通过。产品代码**没有**为迁就测试做任何改动（`abandonRun()` 末尾的 `locationProvider.start()` 从最早版本就在，只是不订阅）。
- **同一批里还修了测试自身的两处假设**（都在测试里）：① 两个点的间距原本是 `(30.0000,120.0000)→(30.0000,120.0100)` 约 **962 m**，超过 `TrackMath.MAX_HOP_METERS = 150`，第二个 sample 被判 `IMPLAUSIBLE`（`RunTrack.kt`「Jump: … do not count the hop」）只画不计，`distanceMeters` 停在 0.0 → 改成相距约 11 m 且落在 `TestGeo` 点位上的两个点；② `init` 之后没有 `pauseRun()` 收口。
- 没有 `@Ignore`：4 条新测试全部跑通并在结果 XML 里（`RunViewModelTest` tests=24）。

> 另：写测试期间另一个 worker 正在改 `ProfileRepository.kt` / `RemoteTeacherRepository.kt`，中途出现过 `compileDebugKotlin` 失败（不是本任务文件），等它编译通过后重跑即恢复；本轮最终结果里没有混入 `Profile*` 测试的数字（见下表）。

---

## 4. 已知未覆盖

- **UI 层没有 Compose 单测/仪器测试**：`client` 只有 `androidTest` 里的 `MainFlowTest`，本轮按约束不碰设备，故「按钮只在 `PAUSED` 出现」「对话框文案」靠代码审读（`RunScreen.kt:687-726`、`:334-354`）；真正的点击验证要等下一轮真机。
- **`abandonRun()` 之后不主动 `refreshZone()`**：跑区/点位沿用当前快照，和 `resetToIdle()` 一致；页面 resume 时 `LifecycleResumeEffect` 本来就会刷一次。
