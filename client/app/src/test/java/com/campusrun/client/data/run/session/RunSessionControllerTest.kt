package com.campusrun.client.data.run.session

import com.campusrun.client.MainDispatcherRule
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CoordinateTransforms
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.RunCheckpoint
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.ui.location.FakeLocationSource
import com.campusrun.client.ui.location.FakePermissionGate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The run session outside Android: pause/continue arithmetic, the notification's finish action,
 * process-death restore, and abandon's promise not to write.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunSessionControllerTest {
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
    fun theSavedRunQuotesTheLaunchPolicyAndReachesTheUploadSink() = runTest {
        val env = environment(testScheduler)
        env.controller.start(launch())
        runCurrent()
        now = 2_000
        env.source.emit(fixAt(30.0000, 120.0100))
        runCurrent()

        val finish = env.controller.finish()
        val run = requireNotNull(finish.run)
        assertEquals(2_000L, run.durationMillis)
        assertEquals("东湖校区", run.zoneName)
        assertEquals("林知夏", run.coachName)
        assertEquals(2_000, run.unid)
        assertEquals(2, run.fivePoints.size)
        assertEquals(1, env.sink.enqueued.size)
        assertEquals(2_000, env.sink.enqueued.single().second.selDistance)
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

    /** The persisted slot must survive a real serialisation round trip, NaN accuracy included. */
    @Test
    fun theSessionCodecRoundTripsSamplesCheckpointsAndPolicy() {
        val state = RunSessionState(
            status = RunSessionStatus.PAUSED,
            startedAtEpochMillis = 1_700_000_000_000,
            accumulatedMillis = 12_345,
            elapsedMillis = 12_345,
            samples = listOf(
                com.campusrun.client.data.run.track.TrackSample(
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

    // ---- harness ----------------------------------------------------------

    private inner class Env(
        val controller: RunSessionController,
        val source: FakeLocationSource,
        val trackStore: FakeTrackStore,
        val stateStore: RunSessionStateStore,
        val service: RecordingServiceControl,
        val sink: RecordingSink,
        val scope: CoroutineScope,
    )

    private fun environment(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler): Env {
        val scope = CoroutineScope(StandardTestDispatcher(scheduler))
        val source = FakeLocationSource()
        val trackStore = FakeTrackStore()
        val stateStore = InMemoryRunSessionStore()
        val service = RecordingServiceControl()
        val sink = RecordingSink()
        val controller = controller(stateStore, source, trackStore, scope, service, sink)
        return Env(controller, source, trackStore, stateStore, service, sink, scope)
    }

    private fun controller(
        stateStore: RunSessionStateStore,
        source: FakeLocationSource,
        trackStore: FakeTrackStore,
        scope: CoroutineScope,
        service: RecordingServiceControl = RecordingServiceControl(),
        sink: RecordingSink = RecordingSink(),
    ): RunSessionController = RunSessionController(
        trackStore = trackStore,
        stateStore = stateStore,
        provider = DefaultLocationProvider(source, FakePermissionGate()),
        uploadSink = sink,
        clock = { now },
        nowDateTime = { localDateTimeOf(wall) },
        scope = scope,
        serviceControl = service,
        unidProvider = { 2_000 },
    )

    private fun launch() = RunLaunch(
        zoneName = "东湖校区",
        teacherName = "林知夏",
        selDistance = 2_000,
        policy = 1,
        checkpoints = listOf(
            RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 25.0),
            RunCheckpoint(12, "南操场", GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), 25.0),
        ),
        sequential = true,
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

        override fun ensureStarted() {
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
