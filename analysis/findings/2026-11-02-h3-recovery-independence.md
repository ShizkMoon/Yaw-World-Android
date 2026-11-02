# H3：网络快照失败时不要停掉整轮补传

结论：**无需改动**。`PendingUploadRecovery` 的一轮循环本来就让每一行独立——`upload == null`
的行根本进不了这一轮（`pendingIds` 的过滤条件就把它挡掉了），所以它既不会早退、也不会抛异常，
更不会带走排在它后面的行。这一版只加了回归测试把这条性质钉住。

路径缩写：

- `C/` = `client/app/src/main/java/com/campusrun/client/`
- `T/` = `client/app/src/test/java/com/campusrun/client/`

## 1. 现状

### 1.1 一条 `upload == null` 的行现在会怎样结束

**它不会被 `retry` 碰到。** 关键在过滤条件本身：

`C/data/run/upload/PendingUploadRecovery.kt:59-61`

```kotlin
internal fun pendingIds(runs: List<SavedRun>): List<String> = runs
    .filter { it.upload?.state == UploadState.PENDING && it.samples.isNotEmpty() }
    .map { it.id }
```

`SavedRun.upload` 是 `RunUploadSnapshot?`（`C/data/run/track/TrackStore.kt:116`），
`UploadState` 只有 `PENDING/UPLOADED/REFUSED` 三个值、没有 null 分支
（`C/data/run/track/TrackStore.kt:142-151`）。所以 `it.upload` 为 null 时
`it.upload?.state` 求值成 `null`，`null == UploadState.PENDING` 是 **false**，
该行在 `pendingIds` 就被滤掉，`runRound` 的 `ids` 里根本没有它。

`C/data/run/upload/PendingUploadRecovery.kt:66-72`

```kotlin
private suspend fun runRound() {
    val ids = pendingIds(runCatching { store() }.getOrDefault(emptyList()))
    ids.forEachIndexed { index, id ->
        if (index > 0) pause(paceMillis)
        queue.retry(id, force = false)
    }
}
```

于是任务书里假设的那条链路——「`pendingIds` 放它过去 → `retry` 拉起来 →
`RunUploadPacket.snapshotOf` 返回 null → 该行被直接跳过 → 同轮后面的行被带走」——
**第一步就不成立**，后面的推理没有机会发生。

### 1.2 退一步：就算真有一行进了 `ids` 而快照建不出来，会怎样？

答案是**静默返回，不抛异常**，而且同样不会影响后面的行。

- `RunUploadQueue.retry`（`C/data/run/upload/RunUploadQueue.kt:143-161`）是普通函数，不是
  `suspend`；它内部唯一的失败路径都是 `?: return`：
  - `store.readRun(runId) ?: return`（`:144`）
  - 解析 context 失败 `?: return`（`:155`、`:159`）
- `enqueue` 里 `snapshotOf` 返回 null 时是 `?: return`（`C/data/run/upload/RunUploadQueue.kt:113-114`），
  不是 `error()`/`require()`。
- `snapshotOf` 自身（`C/data/run/upload/RunUploadPacket.kt:72-80`）只有两个 null 出口：
  `run.samples.isEmpty()` 和「没有快照且建不出来」；有快照时第一行就是
  `run.upload?.let { return it }`（`:79`）。

所以「早退还是异常」的答案是：**早退（`return`），不是异常**。而 `runRound` 的
`forEachIndexed` 里 `queue.retry(...)` 只是一个普通语句，前一次调用 `return` 掉，
下一次循环照常执行——一轮里每行本来就各自独立。

### 1.3 唯一真的能让一轮中断的东西

`runRound` 里没有 `try/catch` 包住单行。若 `queue.retry` 抛异常，它会冒泡进
`scope.launch { runRound() }` 的协程（`PendingUploadRecovery.kt:49`），后面所有行都不会被尝试；
生产 scope 是 `SupervisorJob() + Dispatchers.IO`（`C/data/AppContainer.kt:211`），
`SupervisorJob` 只隔离子协程，不吞异常，这会变成未捕获异常。

**但这条路径现在没有任何可达的抛点**：`RunUploadQueue.retry`/`enqueue` 全程没有
`throw`/`error`/`require`/`check`；`store.readRun` 在 `TrackStore` 里是
`decodeRuns().runs.firstOrNull { ... }`（`C/data/run/track/TrackStore.kt:307`），
而 `decodeReport` 把 Gson 的失败 `runCatching` 成 `DecodedRuns(emptyList(), error)`
（`TrackStore.kt:368-378`），单行 `toModel()` 也是 `runCatching { ... }`（`:520`）。
也就是说坏数据走的是「少一行 + 报 error」这条路，不是抛。

给一个不可达的抛点加 `try/catch` 是凭空加一层防御，且会掩盖将来真正想看到的崩溃——
按任务书「不要为了交差乱改」，不加。

> 若协调方想要「即使将来 `retry` 变得会抛，也不拖累整轮」的保险，最小改法是在
> `runRound` 的循环体里把 `queue.retry(id, force = false)` 包成
> `runCatching { ... }.onFailure { DiagnosticsStore.append(...) }`（三行，不碰其它文件）。
> 本任务**没有**做这个改动，因为它对应的是一个当前不可达的抛点；需要的话另开一条。

### 1.4 所以 2026-11-01 20:00 那个现象与本文件无关

`diagnostics-20261101-200024.txt` 里「`obs/temporary/url` 成功 → 没有 OBS PUT →
`save/record` 被 `-10000` 拒绝」发生在 0.3.0 之前。现在 `runAttempts` 在没有快照时
直接 `NotSent` 且不发请求（`RunUploadQueue.kt:176-190`），`pendingIds` 又不放 null 快照进来，
两处都在 `PendingUploadRecovery` 之外或之前，本任务的两个文件无需为此改动。

## 2. 改动

**生产代码：无。** `PendingUploadRecovery.kt` 未修改，`pendingIds` 的过滤条件保持原样
（仍只 `PENDING && samples.isNotEmpty()`）。

**测试：** `T/data/run/upload/PendingUploadRecoveryTest.kt` 新增两条：

1. `aSnapshotlessRowInTheMiddleDoesNotStopTheRestOfTheRound` —— 任务书要求的回归：
   三条待传行，中间那条 `upload == null`，断言第一条和第三条都被真正尝试并变成 `UPLOADED`，
   而中间那条**没有被凭空造出快照**（`assertNull(...upload)`）。
2. `aSnapshotlessRowIsNeverListedEvenWithSamples` —— 钉住 `pendingIds` 不放宽：
   `[PENDING, null, PENDING]` 必须只列出首尾两个 id。

两条测试都注明依据的文件:行。

## 3. 回归测试与关键断言

`aSnapshotlessRowInTheMiddleDoesNotStopTheRestOfTheRound`：

```kotlin
assertEquals(2, uploader.calls)
assertEquals(UploadState.UPLOADED, store.readRun("first")?.upload?.state)
assertEquals(UploadState.UPLOADED, store.readRun("last")?.upload?.state)
assertNull(store.readRun("snapshotless")?.upload)
```

`aSnapshotlessRowIsNeverListedEvenWithSamples`：

```kotlin
assertEquals(listOf("before", "after"), ids)
```

## 4. 验证

```
cd client && ./gradlew :app:testDebugUnitTest --tests '*PendingUploadRecovery*' --console=plain
```

结果见 §5。

## 5. 验证记录

```
$ cd client && ./gradlew :app:testDebugUnitTest --tests '*PendingUploadRecovery*' --console=plain
BUILD SUCCESSFUL in 29s
```

`app/build/test-results/testDebugUnitTest/TEST-...PendingUploadRecoveryTest.xml`：
`tests="7" skipped="0" failures="0" errors="0"`，其中包含新增的
`aSnapshotlessRowIsNeverListedEvenWithSamples` 与
`aSnapshotlessRowInTheMiddleDoesNotStopTheRestOfTheRound`。

**关于这两条测试的性质，说清楚：** 它们**不是**「先红后绿」的回归测试——因为缺陷本身不存在，
它们在改动前的代码上也会通过。它们的作用是把「一条不可发送的行不拖累同轮其它行」这条性质
钉住，将来若有人放宽 `pendingIds` 或在 `runRound` 里加早退 `return`，它们会红。

> 构建期间 `RunSessionController.kt:588` 曾因另一位 worker 的在改代码而编译失败
> （`Unresolved reference 'destinationDistanceMeters'`），与本任务无关；等其落定后重跑通过。
