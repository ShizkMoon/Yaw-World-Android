package gh.shizkmoon.yawworld.data.run.session

import android.hardware.SensorManager
import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.run.track.CheckpointRules
import gh.shizkmoon.yawworld.data.run.track.NativeCheckpointRules
import gh.shizkmoon.yawworld.data.run.track.ScriptedCheckpointRules
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.location.LocationFix
import gh.shizkmoon.yawworld.data.runarea.RunCheckpoint
import gh.shizkmoon.yawworld.data.run.sensor.AndroidRunSensorRecorder
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorSummary
import gh.shizkmoon.yawworld.data.run.track.RunTrackStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import gh.shizkmoon.yawworld.data.location.FakeLocationSource
import gh.shizkmoon.yawworld.data.location.FakePermissionGate

/**
 * The run session outside Android: pause/continue arithmetic, the notification's finish action,
 * process-death restore, and abandon's promise not to write.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunSessionControllerTest {
    @Before
    fun installCheckpointRules() {
        // No `.so` under a test JVM: the checkpoint rule is core's, so a test installs the double
        // that answers the same way. `cargo test` has the assertions about the rule itself.
        CheckpointRules.default = ScriptedCheckpointRules
    }

    @After
    fun restoreCheckpointRules() {
        CheckpointRules.default = NativeCheckpointRules
    }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var now = 0L
    private var wall = 1_700_000_000_000L

    @Test
    fun pausingFreezesTheClockAndThePausedSpanIsNotRunTime() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        assertEquals(RunSessionStatus.RUNNING, env.controller.state.value.status)

        now = 5_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()
        assertEquals(5_000L, env.controller.state.value.elapsedMillis)

        now = 5_100
        assertTrue(env.controller.pause())
        now = 40_000
        assertEquals("a paused run must not tick", 5_100L, env.controller.state.value.elapsedMillis)

        assertTrue(env.controller.resume())
        now = 50_000
        val finish = env.controller.finish()
        assertEquals(RunSessionStatus.FINISHED, finish.status)
        assertEquals("5.1 s before the pause + 10 s after it", 15_100L, finish.run?.durationMillis)
        assertEquals(1, env.trackStore.runs.size)
        env.scope.cancel()
    }

    /**
     * The first fix accepted after a resume carries the segment boundary, so the uploader never
     * prices the pause as running time. The official client draws the same line: the point that
     * resumes a run goes through the resume branch (`OooOOO.java:518-522`) and gets no pace.
     */
    @Test
    fun theFirstFixAfterAResumeStartsANewPaceSegment() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()

        now = 5_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()
        now = 10_000
        env.source.emit(fixAt(30.0000, 120.0102))
        runCurrent()

        now = 11_000
        assertTrue(env.controller.pause())
        // A five-minute break, then the run picks up again.
        now = 311_000
        assertTrue(env.controller.resume())
        env.source.emit(fixAt(30.0000, 120.0104))
        runCurrent()
        now = 320_000
        env.source.emit(fixAt(30.0000, 120.0106))
        runCurrent()

        val samples = env.controller.finish().run!!.samples
        assertEquals(4, samples.size)
        assertFalse("before the pause: no boundary", samples[0].startsNewSegment)
        assertFalse("still before the pause: no boundary", samples[1].startsNewSegment)
        assertTrue("first fix after the resume must start a segment", samples[2].startsNewSegment)
        assertFalse("the flag belongs to one point only", samples[3].startsNewSegment)
        // 恢复标志由「第一个被**接收**的点」消费（`PluginableLocationManager.java:170-180`），
        // 判据是行不是 `-1`，不是「这一跳计了距离」：恢复行自己 `appended = true` 但加 0 米。
        assertEquals(8, samples[2].rowType)
        // 行类型跟官方走：起跑/正常点是 0，恢复点是 8（`Oooo00O` :174 的未拉活分支）。
        assertEquals(
            listOf(
                TrackSample.TYPE_VALID,
                TrackSample.TYPE_VALID,
                8,
                TrackSample.TYPE_VALID,
            ),
            samples.map { it.rowType },
        )
        env.scope.cancel()
    }

    @Test
    fun theNotificationFinishActionEndsTheRunThroughTheSameFunctionAsTheButton() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 3_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        RunSessionCommands.execute(env.controller, RunSessionCommands.ACTION_FINISH)
        runCurrent()

        assertEquals(RunSessionStatus.FINISHED, env.controller.state.value.status)
        assertEquals(1, env.trackStore.runs.size)
        assertEquals(1, env.service.stops)
        assertNull("the in-progress slot must be cleared", env.stateStore.load())
        env.scope.cancel()
    }

    @Test
    fun theNotificationPauseAndResumeActionsPauseAndContinueTheRun() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 4_000

        RunSessionCommands.execute(env.controller, RunSessionCommands.ACTION_PAUSE)
        assertEquals(RunSessionStatus.PAUSED, env.controller.state.value.status)
        now = 60_000
        RunSessionCommands.execute(env.controller, RunSessionCommands.ACTION_RESUME)
        assertEquals(RunSessionStatus.RUNNING, env.controller.state.value.status)
        now = 61_000

        val finish = env.controller.finish()
        assertEquals(5_000L, finish.run?.durationMillis)
        env.scope.cancel()
    }

    @Test
    fun aRestoredRunningSessionKeepsItsTrackAndContinuesTheClock() = runTest {
        // First process: one fix, then the process dies at 30 s (last write was at 30 s).
        val stateStore = InMemoryRunSessionStore()
        val trackStore = FakeTrackStore()
        val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val firstSource = FakeLocationSource()
        val first = controller(
            stateStore = stateStore,
            source = firstSource,
            trackStore = trackStore,
            scope = firstScope,
        )
        first.start(launch())
        runCurrent()
        now = 10_000
        firstSource.emit(fixAt(30.0000, 120.0100))
        runCurrent()
        now = 30_000
        firstSource.emit(fixAt(30.0001, 120.0100))
        runCurrent()
        assertEquals(RunSessionStatus.RUNNING, stateStore.load()?.status)
        val persistedSamples = stateStore.load()!!.samples.size
        assertEquals(2, persistedSamples)
        firstScope.cancel()

        // Second process starts 30 s later with a fresh controller and the same slot.
        now = 60_000
        val secondScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val second = controller(
            stateStore = stateStore,
            source = FakeLocationSource(),
            trackStore = trackStore,
            scope = secondScope,
        )
        runCurrent()

        val restored = second.state.value
        assertEquals(RunSessionStatus.RUNNING, restored.status)
        assertEquals(2, restored.samples.size)
        assertEquals(30_000L, restored.elapsedMillis)
        assertTrue("distance survives the restore", restored.distanceMeters > 0.0)
        assertEquals(1, restored.checkpointsPassed)

        now = 70_000
        val finish = second.finish()
        assertEquals(40_000L, finish.run?.durationMillis)
        assertEquals(2, finish.run?.samples?.size)
        secondScope.cancel()
    }

    @Test
    fun aRestoredPausedSessionStaysPausedUntilResumed() = runTest {
        val stateStore = InMemoryRunSessionStore()
        val trackStore = FakeTrackStore()
        val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val first = controller(stateStore, FakeLocationSource(), trackStore, firstScope)
        first.start(launch())
        runCurrent()
        now = 8_000
        first.pause()
        firstScope.cancel()

        now = 90_000
        val secondScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val second = controller(stateStore, FakeLocationSource(), trackStore, secondScope)
        runCurrent()

        assertEquals(RunSessionStatus.PAUSED, second.state.value.status)
        assertEquals(8_000L, second.state.value.elapsedMillis)
        now = 95_000
        assertEquals("still paused: the clock does not move", 8_000L, second.state.value.elapsedMillis)
        secondScope.cancel()
    }

    /**
     * 恢复出来的 PAUSED 会话一次 `start` 都没有（[RunSessionController] 只为 RUNNING 的恢复起采集器），
     * 续跑必须补上，否则这一跑剩下的每一步都是 0。
     */
    @Test
    fun aRestoredPausedSessionStartsTheRecorderWhenTheRunnerResumes() = runTest {
        val stateStore = InMemoryRunSessionStore()
        val trackStore = FakeTrackStore()
        val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val first = controller(stateStore, FakeLocationSource(), trackStore, firstScope)
        first.start(launch())
        runCurrent()
        now = 8_000
        first.pause()
        firstScope.cancel()

        now = 90_000
        val secondScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val sensor = FakeStepRecorder()
        val second = controller(
            stateStore = stateStore,
            source = FakeLocationSource(),
            trackStore = trackStore,
            scope = secondScope,
            sensor = sensor,
        )
        runCurrent()
        assertEquals("PAUSED 的恢复不该起采集器", 0, sensor.starts)
        assertFalse(sensor.isActive)

        assertTrue(second.resume())
        assertEquals(1, sensor.starts)
        assertTrue("续跑之后采集器要在收", sensor.isActive)
        secondScope.cancel()
    }

    /**
     * 暂停不撤传感器，三路累计值照涨；续跑时不丢就是每拍 8 步全漏进跑步。
     */
    @Test
    fun stepsCollectedWhilePausedAreDiscardedWhenTheRunResumes() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 5_000
        assertTrue(env.controller.pause())
        now = 60_000
        assertTrue(env.controller.resume())

        assertEquals("续跑必须先丢一次暂停期间的增量", 1, env.sensor.discards)
        env.scope.cancel()
    }

    @Test
    fun abandonDiscardsTheSessionAndWritesNothing() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 5_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()
        now = 6_000
        env.controller.pause()

        assertTrue(env.controller.abandon())
        runCurrent()

        assertEquals(RunSessionStatus.IDLE, env.controller.state.value.status)
        assertEquals(0, env.trackStore.appendCalls)
        assertTrue(env.trackStore.runs.isEmpty())
        assertNull(env.stateStore.load())
        assertEquals(1, env.service.stops)
        env.scope.cancel()
    }

    @Test
    fun abandonIsRefusedWhileRunningSoAMisTapCannotDiscardALiveRun() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 1_000

        assertFalse(env.controller.abandon())
        assertEquals(RunSessionStatus.RUNNING, env.controller.state.value.status)
        assertEquals(0, env.trackStore.appendCalls)
        env.controller.pause()
        env.scope.cancel()
    }

    @Test
    fun discardDropsARunningSessionWithoutWritingARecord() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 5_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        assertTrue(env.controller.discard())
        runCurrent()

        assertEquals(RunSessionStatus.IDLE, env.controller.state.value.status)
        assertEquals(0, env.trackStore.appendCalls)
        assertTrue(env.trackStore.runs.isEmpty())
        assertNull(env.stateStore.load())
        assertEquals(1, env.service.stops)
        assertFalse("sensor collection stops with the dropped run", env.sensor.isActive)
        env.scope.cancel()
    }

    @Test
    fun discardIsANoOpWithoutALiveSession() = runTest {
        val env = environment(testScheduler)

        assertFalse(env.controller.discard())
        assertEquals(RunSessionStatus.IDLE, env.controller.state.value.status)
        assertEquals(0, env.service.stops)
        env.scope.cancel()
    }

    /**
     * `SavedRun.fivePoints[i].position` must be the 0-based index into that same list: the official
     * `RunSequencePImpl.passFivePoint(getPosition())` feeds it straight into `mFivePoints.get(i)`
     * (RunSequencePImpl.java:172, :206), and `mPointSize = getPosition() + 1` (:50) only works 0-based.
     */
    @Test
    fun savedFivePointsCarryZeroBasedPositionsInLaunchOrder() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch(checkpoints = threeCheckpoints()))
        runCurrent()
        now = 120_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(listOf(0, 1, 2), run.fivePoints.map { it.position })
        assertEquals(
            "positions must line up with launch.checkpoints by index",
            launch(checkpoints = threeCheckpoints()).checkpoints.map { it.id },
            run.fivePoints.map { it.id },
        )
        env.scope.cancel()
    }

    /**
     * 10 秒采样跟着**跑步计时器**走：撑过 10 个虚拟跑步秒后写出一行，步数/距离取累计快照的差。
     * 不足 10 秒的跑步不写（官方也返回空数组）。
     */
    @Test
    fun tenSecondRowsFollowTheRunningClockAndCarryTheWatchStepDelta() = runTest {
        val wall0 = wall
        val env = environment(testScheduler, sensor = FakeStepRecorder())
        env.controller.start(launch())
        runCurrent()
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        advanceTimeBy(9_000)
        runCurrent()
        assertTrue("不足 10 秒：还没有行", env.controller.state.value.stepsPerTenSec.isEmpty())

        env.sensor.steps = 12
        now = 10_000
        wall = wall0 + 10_000
        advanceTimeBy(1_000)
        runCurrent()

        val row = env.controller.state.value.stepsPerTenSec.single()
        assertEquals(12, row.stepsNum)
        assertEquals(wall0, row.beginTime)
        assertEquals(wall0 + 10_000, row.endTime)
        assertEquals(wall0, row.flag)
        assertEquals(1, env.controller.state.value.speedPerTenSec.size)

        now = 20_000
        wall = wall0 + 20_000
        env.sensor.steps = 27
        advanceTimeBy(10_000)
        runCurrent()

        val rows = env.controller.state.value.stepsPerTenSec
        assertEquals(2, rows.size)
        assertEquals("第二行是差值 27-12，不是累计 27", 15, rows[1].stepsNum)

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(2, run.stepsPerTenSec.size)
        assertEquals(2, run.speedPerTenSec.size)
        env.scope.cancel()
    }

    /**
     * `RunLaunch.timeInterval`（规则里的 `RunRuleModel.timeInterval`）必须进入采样器：
     * 30 秒一段时，前三个 10 秒行同号 0、0、0；10 秒一段时逐行 1、2、3。
     *
     * 断链的症状是「服务端下发 30 秒，上传行却按 10 秒换号」——这里一行断言就能抓到。
     */
    @Test
    fun theLaunchTimeIntervalDecidesTheRowsQueueNum() = runTest {
        val wall0 = wall
        val env = environment(testScheduler, sensor = FakeStepRecorder())
        env.controller.start(launch(timeInterval = 30))
        runCurrent()
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        repeat(3) { index ->
            now = (index + 1) * 10_000L
            wall = wall0 + now
            env.sensor.steps = (index + 1) * 10L
            advanceTimeBy(10_000)
            runCurrent()
        }

        val rows = env.controller.state.value.stepsPerTenSec
        assertEquals(3, rows.size)
        assertEquals(listOf(0, 0, 1), rows.map { it.queueNum })
        assertEquals(rows.map { it.queueNum }, env.controller.state.value.speedPerTenSec.map { it.queueNum })
        assertEquals(30, env.controller.state.value.launch.timeInterval)
        env.scope.cancel()
    }

    /** 暂停期间跑步计时不动，不写行；恢复后继续按跑步秒结算。 */
    @Test
    fun aPauseDoesNotAdvanceTheTenSecondTimeline() = runTest {
        val wall0 = wall
        val env = environment(testScheduler, sensor = FakeStepRecorder())
        env.controller.start(launch())
        runCurrent()
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        env.sensor.steps = 10
        now = 10_000
        wall = wall0 + 10_000
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, env.controller.state.value.stepsPerTenSec.size)

        now = 12_000
        env.controller.pause()
        runCurrent()
        // 暂停期间即使虚拟时间流逝、步数在涨，也不应该再有行。
        env.sensor.steps = 40
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, env.controller.state.value.stepsPerTenSec.size)

        now = 100_000
        wall = wall0 + 100_000
        env.controller.resume()
        runCurrent()
        now = 110_000
        wall = wall0 + 110_000
        advanceTimeBy(10_000)
        runCurrent()

        val rows = env.controller.state.value.stepsPerTenSec
        assertEquals(2, rows.size)
        assertEquals("恢复后第一行包含暂停期间涨的步数：40-10", 30, rows[1].stepsNum)
        assertEquals(
            "beginTime 停在暂停前最后一次写行的时刻，两行的墙钟差包含整段暂停",
            wall0 + 10_000,
            rows[1].beginTime,
        )
        assertEquals(wall0 + 110_000, rows[1].endTime)
        env.scope.cancel()
    }

    /** 进程重建后，磁盘里已写出的行要接上，而不是从空开始。 */
    @Test
    fun aRestoredSessionKeepsTheRowsAlreadyOnDisk() = runTest {
        val stateStore = InMemoryRunSessionStore(
            RunSessionState(
                status = RunSessionStatus.PAUSED,
                startedAtEpochMillis = wall,
                accumulatedMillis = 25_000,
                elapsedMillis = 25_000,
                launch = launch(),
                stepsPerTenSec = listOf(
                    StepsPerTenSec(
                        stepsNum = 21,
                        beginTime = wall,
                        endTime = wall + 10_000,
                        flag = wall,
                    ),
                ),
            ),
        )
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val controller = controller(stateStore, FakeLocationSource(), FakeTrackStore(), scope)
        runCurrent()

        val rows = controller.state.value.stepsPerTenSec
        assertEquals(1, rows.size)
        assertEquals(21, rows.single().stepsNum)
        scope.cancel()
    }

    @Test
    fun theSavedRunQuotesTheLaunchPolicyAndReachesTheUploadSink() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        // A run has to clear the official 30 s / 100 m bound to be queued: two fixes ~111 m apart
        // give the distance, and the wall clock gives the time. The second fix lands 60 s later
        // (`Oooo00O`: 60000 / (111 × 60) = 9.0 min/km) — at the 5 s cadence the pace branch would
        // book it as `type = 7` and the run would have no distance at all.
        now = 120_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()
        now = 180_000
        env.source.emit(fixAt(30.0010, 120.0100))
        runCurrent()

        val finish = env.controller.finish()
        val run = requireNotNull(finish.run)
        assertEquals(180_000L, run.durationMillis)
        assertEquals("东湖校区", run.zoneName)
        assertEquals("林知夏", run.coachName)
        assertEquals(2_000, run.unid)
        assertEquals(2, run.fivePoints.size)
        assertEquals(1, env.sink.enqueued.size)
        assertEquals(2_000, env.sink.enqueued.single().second.selDistance)
        env.scope.cancel()
    }

    /**
     * `RunEndPImpl.finishSport`（`RunEndPImpl.java:75-90`）：三条件成立时把终点
     * （`mFivePoints.get(0)`）写成 `isPass = true`，写库发生在打包之前。终点跑里这个点本来没被
     * tracker 判过（判定看的是「结束时离终点多远」，不是 25 m 内的过点事件），所以不补写的话
     * 上传的 `fivePointJson` 会是一组全 false 的点，和 `complete = true` 自相矛盾。
     *
     * 终点（东门）的收点半径故意设成 1 m：`isAroundEnd` 固定用 25 m
     * （`core/sport/OooOO0.java:13-14`），所以结束时站在离终点 ~5 m 处也能完赛，但 tracker 按
     * 1 m 判不会给这个点打勾——这个 passed 只可能来自收尾判定。
     */
    @Test
    fun aCompletedDestinationRunWritesTheFinishAsPassedBeforeThePacketIsBuilt() = runTest {
        val env = environment(testScheduler)
        val finishWithTightRadius = listOf(
            RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 1.0),
            RunCheckpoint(12, "南操场", GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), 25.0),
        )
        env.controller.start(
            launch(checkpoints = finishWithTightRadius, policy = 2, sequential = false, selDistance = 100),
        )
        runCurrent()
        now = 120_000
        env.source.emit(fixAt(30.0000, 120.0112))
        runCurrent()
        now = 180_000
        env.source.emit(fixAt(30.0000, 120.01005))
        runCurrent()

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(180_000L, run.durationMillis)
        assertTrue("站在终点 25 m 内结束且距离达标 → status 1", run.complete)
        assertEquals(0, run.unCompleteReason)
        assertEquals("终点（index 0）必须已通过", true, run.fivePoints[0].isPass)
        assertEquals("其余点不受影响", false, run.fivePoints[1].isPass)
        env.scope.cancel()
    }

    @Test
    fun aDestinationRunThatStoppedFarFromTheFinishKeepsEveryPointUnpassed() = runTest {
        val env = environment(testScheduler)
        // 最后一帧离终点（东门）约 160 m → status 4 → reason 2。两帧之间 111 m / 60 s 是正常配速，
        // 会累计里程（> 100 m，过 `finishRun` 的闸门），所以失败的只可能是「不在终点」这一支。
        env.controller.start(
            launch(checkpoints = defaultCheckpoints(), policy = 2, sequential = false, selDistance = 100),
        )
        runCurrent()
        now = 120_000
        env.source.emit(fixAt(30.0000, 120.0112))
        runCurrent()
        now = 180_000
        env.source.emit(fixAt(30.0010, 120.0112))
        runCurrent()

        val run = requireNotNull(env.controller.finish().run)
        assertFalse("离终点太远 → complete=false", run.complete)
        assertEquals(2, run.unCompleteReason)
        assertEquals("没完赛就不许补终点", false, run.fivePoints[0].isPass)
        env.scope.cancel()
    }

    /**
     * 终点跑只有收尾那一次打卡，跑动中经过的点一个都不算。
     *
     * 官方依据：`RunEndPImpl` 没有重写实时的 `passPointAndBackType`，基类实现是空的
     * （`BaseRunPImpl.java:1988-1990` `return 0`）；随机跑的逐个点置 `isPass`
     * （`RunRandomPImpl.java:338-360`）与顺序跑的 25 m 判定（`RunSequencePImpl.java:196-215`）
     * 都不适用于终点跑。唯一的写点是 `RunEndPImpl.finishSport`（`RunEndPImpl.java:75-90`），
     * 三条件成立时只写 `mFivePoints.get(0)`。
     *
     * 这条跑的路线先在「北侧点」（index 1）上站了一下（tracker 会把它判过），再回到终点
     * （index 0）5 m 内收尾。终点的收点半径设成 1 m，好让 index 0 的 `passed` 只可能来自收尾
     * 判定；index 1 必须落 false，才说明跑动中的过点被收尾判定整体覆盖。
     */
    @Test
    fun aDestinationRunKeepsOnlyTheFinishCheckinAtCloseout() = runTest {
        val env = environment(testScheduler)
        val finishTight = listOf(
            RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 1.0),
            RunCheckpoint(12, "北侧点", GeoPoint(30.0008, 120.0100, CoordinateSystem.GCJ02), 25.0),
        )
        env.controller.start(
            launch(checkpoints = finishTight, policy = 2, sequential = false, selDistance = 100),
        )
        runCurrent()
        now = 60_000
        // 起点就在「北侧点」上：随机跑/顺序跑会当场置 passed，终点跑不许。
        env.source.emit(fixAt(30.0008, 120.0100))
        runCurrent()
        now = 120_000
        // 往北 ~44 m，再回终点（~133 m，< MAX_HOP 150，配速 7.5 min/km 正常计距离）：
        // 总里程 ~178 m → 0.18 km ≥ 0.10，`selDistance` 才不是失败原因。
        env.source.emit(fixAt(30.0012, 120.0100))
        runCurrent()
        now = 180_000
        // 收尾时离终点约 5 m：`<= 25.0d`（core/sport/OooOO0.java:13-14）→ isAroundEnd。
        env.source.emit(fixAt(30.0000, 120.01005))
        runCurrent()

        val run = requireNotNull(env.controller.finish().run)
        assertTrue("终点 25 m 内收尾 + 里程/时长达标 → status 1", run.complete)
        assertEquals(0, run.unCompleteReason)
        assertEquals(
            "只有第 0 个点因收尾判定通过；跑动中站过的第 1 个点必须回落为 false",
            listOf(true, false),
            run.fivePoints.map { it.isPass },
        )
        assertEquals("落盘计数与五点集合同源", 1, run.checkpointsPassed)
        assertEquals(
            "发回屏幕的状态也带收尾判定后的点数",
            listOf(true, false),
            env.controller.state.value.checkpoints.map { it.passed },
        )
        env.scope.cancel()
    }

    /**
     * 终点跑收尾时不在终点 → 所有点 false，包括跑动中站过的那个。
     *
     * `RunEndPImpl.finishSport`（`RunEndPImpl.java:75-90`）只在三条件全部成立时才写
     * `mFivePoints.get(0).setIsPass(true)`；不在终点（`isAroundEnd()` 为 false，
     * `RunEndPImpl.java:219-235`）就一个点也不写，`getTipMsgAndSetStatus` 给 status 4 → reason 2
     * （`:184`、`:202-211`）。
     */
    @Test
    fun aDestinationRunFarFromTheFinishPassesNoPointEvenTheOneTheRunnerStoodOn() = runTest {
        val env = environment(testScheduler)
        val checkpoints = listOf(
            RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 25.0),
            RunCheckpoint(12, "北侧点", GeoPoint(30.0008, 120.0100, CoordinateSystem.GCJ02), 25.0),
        )
        env.controller.start(
            launch(checkpoints = checkpoints, policy = 2, sequential = false, selDistance = 100),
        )
        runCurrent()
        now = 60_000
        // 精确站在「北侧点」上：tracker 必然把它判过，但终点跑不认。
        env.source.emit(fixAt(30.0008, 120.0100))
        runCurrent()
        now = 120_000
        // 往东 ~62 m：每跳都小于 `TrackMath.MAX_HOP_METERS = 150`，里程才会照常累计。
        env.source.emit(fixAt(30.0008, 120.0106))
        runCurrent()
        now = 180_000
        // 收尾时在终点正东约 57 m：> 25 m → 不在终点（`core/sport/OooOO0.java:13-14`）。
        // 这一跳 ~89 m 计入里程，总里程 ~213 m（0.21 km ≥ 0.10），所以失败的只可能是「不在终点」。
        env.source.emit(fixAt(30.0000, 120.0106))
        runCurrent()

        val run = requireNotNull(env.controller.finish().run)
        assertFalse("不在终点 → complete=false", run.complete)
        assertEquals("status 4 映射成 reason 2", 2, run.unCompleteReason)
        assertEquals(
            "没在终点收尾，跑动中站过的点也不许留 true",
            listOf(false, false),
            run.fivePoints.map { it.isPass },
        )
        assertEquals(0, run.checkpointsPassed)
        env.scope.cancel()
    }

    /**
     * `policy == 1`（顺序跑）的实时过点不受终点跑改动影响：跑动中进入第一个未过点的 25 m 内，
     * tracker 立刻置 `passed`，落盘记录照抄这个集合（`RunSequencePImpl.java:196-215`）。
     * 这条测试就是「policy != 2 路径一行没改」的回归证据。
     */
    @Test
    fun aSequentialRunStillPassesCheckpointsWhileRunning() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch(checkpoints = defaultCheckpoints(), policy = 1, sequential = true))
        runCurrent()
        now = 60_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        assertEquals(
            "顺序跑跑动中就要置 passed（第一个未过点在 25 m 内）",
            listOf(true, false),
            env.controller.state.value.checkpoints.map { it.passed },
        )

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(
            "落盘记录照抄跑动中积累的 passed 集合",
            listOf(true, false),
            run.fivePoints.map { it.isPass },
        )
        assertEquals(1, run.checkpointsPassed)
        env.scope.cancel()
    }

    @Test
    fun aDestroyedServiceFreezesTheRunInsteadOfSilentlyLosingIt() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 7_000

        assertTrue(env.controller.onServiceDestroyed())
        assertEquals(RunSessionStatus.PAUSED, env.controller.state.value.status)
        assertEquals(7_000L, env.controller.state.value.elapsedMillis)
        assertEquals(RunSessionStatus.PAUSED, env.stateStore.load()?.status)
        env.scope.cancel()
    }

    /**
     * 起跑那一次服务没起来仍只是「发条事件、继续跑」：屏幕就在跑者面前，记录还能在前台走。
     * 恢复出来的会话不一样，见 `aRestoredRunPausesWhenItsServiceWillNotStart`。
     */
    @Test
    fun theFirstServiceStartFailureLeavesTheRunRunning() = runTest {
        val env = environment(testScheduler)
        env.service.failWith = IllegalStateException("后台启动被拒")
        val events = mutableListOf<RunSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.controller.events.collect(events::add)
        }
        runCurrent()

        assertTrue(env.controller.start(launch()))
        runCurrent()

        assertEquals(RunSessionStatus.RUNNING, env.controller.state.value.status)
        assertFalse(env.controller.state.value.serviceActive)
        assertEquals(listOf(RunSessionEvent.ServiceUnavailable("后台启动被拒")), events)
        env.scope.cancel()
    }

    /**
     * 恢复出来的会话没有服务就活不下去：后台定位不合法，钟再走就是一段没有轨迹的时间。所以这条
     * 入口失败时走 [RunSessionController.onServiceDestroyed] 的诚实暂停，而不是发一条「切到后台
     * 可能停止记录」然后接着计时。
     */
    @Test
    fun aRestoredRunPausesWhenItsServiceWillNotStart() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 6_000

        val events = mutableListOf<RunSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.controller.events.collect(events::add)
        }
        runCurrent()

        env.service.failWith = IllegalStateException("后台启动被拒")
        env.controller.ensureServiceForRestoredRun()
        runCurrent()

        assertEquals(RunSessionStatus.PAUSED, env.controller.state.value.status)
        assertEquals(6_000L, env.controller.state.value.elapsedMillis)
        assertEquals(RunSessionStatus.PAUSED, env.stateStore.load()?.status)
        assertEquals(listOf<RunSessionEvent>(RunSessionEvent.ServiceStopped), events)
        env.scope.cancel()
    }

    /** 屏幕广播要同时到两个消费者：引擎的 `rowState` 列，和决定采样率的传感器。 */
    @Test
    fun theScreenBroadcastReachesTheEngineAndTheSensors() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()

        env.controller.onScreenState(screenOff = true)
        runCurrent()
        env.controller.onScreenState(screenOff = false)
        runCurrent()

        assertEquals(listOf(true, false), env.sensor.screenStates)
        assertEquals("rowState 只进不退：2 之后不会再回到 1", 2, env.engine.rowState)
        env.scope.cancel()
    }

    /**
     * 进程被杀后 `START_STICKY` 把服务拉回来：控制器在构造函数里已经恢复并 start 了采集器，服务随后
     * 才注册广播、补一次当前屏幕状态。这次 seed 必须落到**正在跑**的采集器上，否则恢复的会话一直按
     * 亮屏的 `SENSOR_DELAY_NORMAL` 采样，息屏提速在最需要它的场景不生效。
     */
    @Test
    fun aRestoredRunningSessionSeedsTheScreenStateAndTheCounterRegistersFast() = runTest {
        val stateStore = InMemoryRunSessionStore()
        val trackStore = FakeTrackStore()
        val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        controller(stateStore, FakeLocationSource(), trackStore, firstScope).start(launch())
        runCurrent()
        firstScope.cancel()

        val delays = mutableListOf<Int>()
        val recorder = AndroidRunSensorRecorder(
            sensorManager = null,
            sdkInt = 33,
            permissionCheck = { true },
            nowMillis = { 0L },
            counterRegistrar = { delay ->
                delays += delay
                true
            },
        )
        now = 10_000
        val secondScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val second = controller(
            stateStore = stateStore,
            source = FakeLocationSource(),
            trackStore = trackStore,
            scope = secondScope,
            sensor = recorder,
        )
        runCurrent()
        assertTrue("恢复时控制器自己就把采集器起上了", recorder.isActive)
        assertEquals(listOf(SensorManager.SENSOR_DELAY_NORMAL), delays)

        // 服务 `onCreate` 里补的那一拍：屏幕正灭着。
        second.onScreenState(screenOff = true)
        runCurrent()
        assertEquals(
            listOf(SensorManager.SENSOR_DELAY_NORMAL, SensorManager.SENSOR_DELAY_FASTEST),
            delays,
        )
        secondScope.cancel()
    }

    /**
     * 反过来的顺序：服务先起来、还没有跑步会话，屏幕已经灭了，然后才起跑。采集器记住这个状态，
     * 第一次注册就是最快速率，不用等下一次广播（屏幕一直灭着，不会再有下一次）。
     */
    @Test
    fun aScreenThatWentOffBeforeTheRunStartedStillRegistersTheCounterFast() = runTest {
        val delays = mutableListOf<Int>()
        val recorder = AndroidRunSensorRecorder(
            sensorManager = null,
            sdkInt = 33,
            permissionCheck = { true },
            nowMillis = { 0L },
            counterRegistrar = { delay ->
                delays += delay
                true
            },
        )
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val controller = controller(
            stateStore = InMemoryRunSessionStore(),
            source = FakeLocationSource(),
            trackStore = FakeTrackStore(),
            scope = scope,
            sensor = recorder,
        )
        controller.onScreenState(screenOff = true)
        assertTrue("没在跑就不碰监听", delays.isEmpty())

        assertTrue(controller.start(launch()))
        runCurrent()
        assertEquals(listOf(SensorManager.SENSOR_DELAY_FASTEST), delays)
        scope.cancel()
    }

    /**
     * 息屏 + 30 秒没有新定位：前两拍不响，第 3 拍提示一次，之后不再重复；来一帧新 fix 后重新
     * 开始数，满三拍再提示一次（官方 `FreezeDetectionPlugin` 的每秒检查与三次重试）。
     */
    @Test
    fun aScreenOffRunWithNoFixIsCalledOutOnTheThirdTickAndAgainAfterANewFix() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 1_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        val events = mutableListOf<RunSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.controller.events.collect(events::add)
        }
        runCurrent()
        env.controller.onScreenState(screenOff = true)
        runCurrent()

        // 距上一帧定位已超 30 秒（1 s → 40 s）；每拍一秒，第 3 拍才发。
        now = 40_000
        repeat(3) {
            advanceTimeBy(1_000)
            runCurrent()
        }
        assertEquals(1, events.count { it is FixStalled })

        // 第 4、5 拍不再重复，免得每秒一条盖掉屏幕上真正要紧的句子。
        repeat(2) {
            advanceTimeBy(1_000)
            runCurrent()
        }
        assertEquals(1, events.count { it is FixStalled })

        // 新 fix 把计数清零；再等 30 秒并满三拍，才会再提示一次。
        now = 46_000
        env.source.emit(fixAt(30.0001, 120.0101))
        runCurrent()
        now = 80_000
        repeat(3) {
            advanceTimeBy(1_000)
            runCurrent()
        }
        assertEquals(2, events.count { it is FixStalled })
        env.scope.cancel()
    }

    /** 亮屏时不计：定位卡住但屏幕开着，跑者看得见，不需要另一条提示。 */
    @Test
    fun aLitScreenIsNeverCountedAsAFreeze() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 1_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        val events = mutableListOf<RunSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.controller.events.collect(events::add)
        }
        runCurrent()

        now = 40_000
        repeat(5) {
            advanceTimeBy(1_000)
            runCurrent()
        }
        assertEquals(0, events.count { it is FixStalled })
        env.scope.cancel()
    }

    /** The persisted slot must survive a real serialisation round trip, NaN accuracy included. */
    @Test
    fun theSessionCodecRoundTripsSamplesCheckpointsAndPolicy() {
        val state = RunSessionState(
            status = RunSessionStatus.PAUSED,
            startedAtEpochMillis = 1_700_000_000_000,
            accumulatedMillis = 12_345,
            elapsedMillis = 12_345,
            samples = listOf(
                gh.shizkmoon.yawworld.data.run.track.TrackSample(
                    point = GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
                    timestampMillis = 1_700_000_001_000,
                    accuracyMeters = Float.NaN,
                ),
            ),
            distanceMeters = 10.0,
            checkpoints = emptyList(),
            sequential = true,
            launch = launch(),
            usedMockFix = true,
            lastAccuracyMeters = 8f,
        )

        val decoded = RunSessionCodec.decode(RunSessionCodec.encode(state))
        assertNotNull(decoded)
        assertEquals(state.status, decoded?.status)
        assertEquals(state.accumulatedMillis, decoded?.accumulatedMillis)
        assertEquals(state.samples.size, decoded?.samples?.size)
        assertTrue(decoded?.samples?.single()?.accuracyMeters?.isNaN() == true)
        assertEquals(2, decoded?.launch?.checkpoints?.size)
        assertEquals(2_000, decoded?.launch?.selDistance)
        assertTrue(decoded?.usedMockFix == true)
    }

    /**
     * 拿不到 `gmttime` 时必须照常起跑：`startTime` 就是手机钟，与官方「没同步过退回
     * `System.currentTimeMillis()`」一致。绝不因为校时失败而拒绝起跑或上传。
     */
    @Test
    fun withoutAServerClockTheStartUsesThePhoneClock() = runTest {
        val env = environment(testScheduler, serverTimeSource = { null })
        val wall0 = wall

        assertTrue(env.controller.start(launch()))
        runCurrent()

        assertEquals(RunSessionStatus.RUNNING, env.controller.state.value.status)
        assertEquals(wall0, env.controller.state.value.startedAtEpochMillis)
        assertNull("没拿到 gmttime 就没有校准值", env.controller.state.value.calibratedStartMillis)

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(wall0, run.startedAtEpochMillis)
        assertEquals("未校准的行上传时退回原始开跑时刻", 0L, run.calibratedStartEpochMillis)
        env.scope.cancel()
    }

    /**
     * `stopTime` 必须是结束那一瞬的手机墙钟毫秒（官方 `OooOo.java:537`），不是 `endedAt` 的
     * 无毫秒往返，也不是 `startedAt + durationMillis`。
     */
    @Test
    fun theSavedRunStampsTheFinishInstantInMilliseconds() = runTest {
        val env = environment(testScheduler)
        val before = System.currentTimeMillis()
        env.controller.start(launch())
        runCurrent()
        now = 60_000
        val run = requireNotNull(env.controller.finish().run)
        val after = System.currentTimeMillis()

        assertTrue(
            "stopTime=$run.stoppedAtEpochMillis 不在 [$before, $after] 内",
            run.stoppedAtEpochMillis in before..after,
        )
        assertTrue("必须是结束那一瞬，不是跑步计时", run.stoppedAtEpochMillis > 0L)
        env.scope.cancel()
    }

    /**
     * `gmttime` 回来后按官方 `Oooo0o(long)` 改写开跑时刻（`createTime` → `startTime`），
     * **不动** `SportRecord.timestamp`（每行 `flag`），并立即落盘。
     */
    @Test
    fun aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp() = runTest {
        // `ServerDate` 的两个锚点任一为 0 就算未同步，所以单调钟要先离开 0（真机上本来就不为 0）。
        now = 1_000L
        val wall0 = wall
        val server = wall0 + 3_600_000L // 手机钟慢了一小时
        val env = environment(testScheduler, serverTimeSource = { server })

        env.controller.start(launch())
        runCurrent()

        assertEquals(server, env.controller.state.value.calibratedStartMillis)
        assertEquals("原始开跑时刻不随校准改变", wall0, env.controller.state.value.startedAtEpochMillis)
        assertEquals(
            "校准值必须落盘，进程重建才不丢",
            server,
            env.stateStore.load()?.calibratedStartMillis,
        )

        val run = requireNotNull(env.controller.finish().run)
        assertEquals(wall0, run.startedAtEpochMillis)
        assertEquals(server, run.calibratedStartEpochMillis)
        env.scope.cancel()
    }

    /** 收尾之后迟到的 `gmttime` 不能改已保存的记录。 */
    @Test
    fun aLateCorrectionCannotRewriteAFinishedRun() = runTest {
        val env = environment(testScheduler, serverTimeSource = { wall + 3_600_000L })

        env.controller.start(launch())
        // 不跑调度器：请求还挂着，用户已经按了结束。
        val run = requireNotNull(env.controller.finish().run)
        runCurrent()

        assertEquals(0L, run.calibratedStartEpochMillis)
        assertNull(env.controller.state.value.calibratedStartMillis)
        env.scope.cancel()
    }

    // ---- harness ----------------------------------------------------------

    private inner class Env(
        val controller: RunSessionController,
        val source: FakeLocationSource,
        val trackStore: FakeTrackStore,
        val stateStore: RunSessionStateStore,
        val service: RecordingServiceControl,
        val sink: RecordingSink,
        val sensor: FakeStepRecorder,
        val scope: CoroutineScope,
        /** 判定引擎的替身：断言时钟怎么传进去、行怎么并回会话。 */
        val engine: FakeCollectorEngine,
    )

    private fun environment(
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        sensor: FakeStepRecorder = FakeStepRecorder(),
        serverTimeSource: suspend () -> Long? = { null },
    ): Env {
        val scope = CoroutineScope(StandardTestDispatcher(scheduler))
        val source = FakeLocationSource()
        val trackStore = FakeTrackStore()
        val stateStore = InMemoryRunSessionStore()
        val service = RecordingServiceControl()
        val sink = RecordingSink()
        val engine = FakeCollectorEngine()
        val controller = controller(
            stateStore, source, trackStore, scope, service, sink, sensor, serverTimeSource, engine,
        )
        return Env(controller, source, trackStore, stateStore, service, sink, sensor, scope, engine)
    }

    private fun controller(
        stateStore: RunSessionStateStore,
        source: FakeLocationSource,
        trackStore: FakeTrackStore,
        scope: CoroutineScope,
        service: RecordingServiceControl = RecordingServiceControl(),
        sink: RecordingSink = RecordingSink(),
        sensor: RunSensorRecorder = FakeStepRecorder(),
        serverTimeSource: suspend () -> Long? = { null },
        engine: RunCollectorEngine = FakeCollectorEngine(),
    ): RunSessionController = RunSessionController(
        trackStore = trackStore,
        stateStore = stateStore,
        provider = DefaultLocationProvider(source, FakePermissionGate()),
        sensorRecorder = sensor,
        uploadSink = sink,
        clock = { now },
        nowDateTime = { localDateTimeOf(wall) },
        scope = scope,
        serviceControl = service,
        unidProvider = { 2_000 },
        // 测试里手机墙钟 = `wall`，单调钟 = `now`；ServerClock 用同一对注入，才能断言校准值。
        serverClock = ServerClock(wall = { wall }, elapsed = { now }),
        serverTimeSource = serverTimeSource,
        engine = engine,
    )

    private fun launch(
        checkpoints: List<RunCheckpoint> = defaultCheckpoints(),
        timeInterval: Int = 0,
        policy: Int = 1,
        sequential: Boolean = true,
        selDistance: Int = 2_000,
    ) = RunLaunch(
        zoneName = "东湖校区",
        teacherName = "林知夏",
        selDistance = selDistance,
        policy = policy,
        timeInterval = timeInterval,
        checkpoints = checkpoints,
        sequential = sequential,
    )

    private fun defaultCheckpoints() = listOf(
        RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 25.0),
        RunCheckpoint(12, "南操场", GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), 25.0),
    )

    private fun threeCheckpoints() = defaultCheckpoints() + RunCheckpoint(
        13,
        "北门",
        GeoPoint(30.0200, 120.0200, CoordinateSystem.GCJ02),
        25.0,
    )

    private fun fixAt(gcjLat: Double, gcjLng: Double): LocationFix {
        val gcj = GeoPoint(gcjLat, gcjLng, CoordinateSystem.GCJ02)
        val wgs = CoordinateTransforms.gcj02ToWgs84(gcj)
        return LocationFix(
            point = wgs,
            accuracyMeters = 8f,
            provider = "gps",
            timestampMillis = wall + now,
            isMock = false,
            satellites = 12,
        )
    }

    private fun localDateTimeOf(epochMillis: Long): LocalDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()

    private class RecordingServiceControl : RunSessionServiceControl {
        var starts = 0
            private set
        var stops = 0
            private set

        /** 非 null 时下一次 `ensureStarted` 直接抛，模拟系统拒绝后台启动。 */
        var failWith: Throwable? = null

        override fun ensureStarted() {
            failWith?.let { throw it }
            starts++
        }

        override fun stop() {
            stops++
        }
    }

    private class RecordingSink : RunUploadSink {
        val enqueued = mutableListOf<Pair<SavedRun, RunLaunch>>()

        override fun enqueue(run: SavedRun, launch: RunLaunch) {
            enqueued += run to launch
        }
    }

    /**
     * A step source whose total the test moves by hand; the controller reads it once per tick, and a
     * tick is one running second ([RunSessionController]'s `tickIntervalMillis`), not ten.
     */
    private class FakeStepRecorder : RunSensorRecorder {
        var steps = 0L

        /** 屏幕广播的转发记录：息屏时传感器那边要提速。 */
        val screenStates = mutableListOf<Boolean>()

        /** `start` 的次数：恢复出来的 PAUSED 会话续跑时要补一次。 */
        var starts = 0
            private set

        /** `discardPendingSteps` 的次数：续跑前必须把暂停期间攒的增量丢掉。 */
        var discards = 0
            private set

        override var isActive: Boolean = false
            private set

        override val currentSteps: Long get() = steps

        override fun start(atMillis: Long) {
            isActive = true
            starts++
        }

        override fun discardPendingSteps() {
            discards++
        }

        override fun onScreenState(screenOff: Boolean) {
            screenStates += screenOff
        }

        override fun stop(): RunSensorSummary {
            isActive = false
            return RunSensorSummary(steps = steps.toInt())
        }
    }

    private class FakeTrackStore(initial: List<SavedRun> = emptyList()) : RunTrackStore {
        private val signal = MutableStateFlow(0)
        override val changes: StateFlow<Int> = signal.asStateFlow()
        val runs = initial.toMutableList()

        var appendCalls = 0
            private set

        override fun read(): List<SavedRun> = runs.toList()

        override fun append(run: SavedRun): List<SavedRun> {
            appendCalls++
            runs += run
            signal.value += 1
            return runs.toList()
        }

        override fun clear() {
            runs.clear()
            signal.value += 1
        }
    }
}
