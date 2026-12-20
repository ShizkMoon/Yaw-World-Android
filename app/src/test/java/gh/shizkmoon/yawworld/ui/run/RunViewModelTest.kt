package gh.shizkmoon.yawworld.ui.run

import gh.shizkmoon.yawworld.data.run.session.FakeCollectorEngine
import gh.shizkmoon.yawworld.data.session.UserSession
import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.run.track.CheckpointRules
import gh.shizkmoon.yawworld.data.run.track.NativeCheckpointRules
import gh.shizkmoon.yawworld.data.run.track.ScriptedCheckpointRules
import gh.shizkmoon.yawworld.data.runarea.CampusZone
import gh.shizkmoon.yawworld.data.runarea.CheckpointRepository
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.location.LocationFix
import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.runarea.RunChainStage
import gh.shizkmoon.yawworld.data.runarea.RunChainUnavailable
import gh.shizkmoon.yawworld.data.runarea.RunCheckpoint
import gh.shizkmoon.yawworld.data.runarea.RunFence
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import gh.shizkmoon.yawworld.data.run.track.RunTrackStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.account.AccountDomain
import gh.shizkmoon.yawworld.data.account.AccountProfile
import gh.shizkmoon.yawworld.data.account.AccountStore
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.campus.CampusDocument
import gh.shizkmoon.yawworld.data.campus.CampusStore
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import gh.shizkmoon.yawworld.ui.run.components.StripAction
import gh.shizkmoon.yawworld.ui.run.components.statusStripModel
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import gh.shizkmoon.yawworld.data.location.TestGeo
import gh.shizkmoon.yawworld.data.location.FakeLocationSource
import gh.shizkmoon.yawworld.data.location.FakePermissionGate

@OptIn(ExperimentalCoroutinesApi::class)
class RunViewModelTest {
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

    private val fixedStart = LocalDateTime.of(2026, 10, 29, 7, 30)
    private val teacher = Teacher(
        id = "t1",
        name = "林知夏",
        title = "副教授",
        className = "篮球1班",
        tags = listOf("夜跑"),
    )

    @Test
    fun runTracksGpsDistanceCheckpointsAndSavesLocally() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val store = FakeTrackStore()
            DiagnosticsStore.clearForTests()
            val viewModel = newViewModel(now = { now }, source = source, store = store)
            advanceUntilIdle()

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
            runCurrent()

            viewModel.startRun()
            assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
            assertEquals(1, source.started)

            // Two fixes ~11 m apart inside the demo zone square, both well inside accuracy.
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            now = 10_000
            source.emit(fixAt(GeoPoint(30.0001, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            val running = viewModel.uiState.value
            assertTrue("distance should accumulate", running.distanceMeters in 9.0..13.0)
            assertEquals(2, running.samples.size)
            assertTrue(running.checkpointsTotal >= 2)

            // The zone's first checkpoint sits on (30.0000, 120.0100): walk onto it.
            now = 20_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertEquals(1, viewModel.uiState.value.checkpointsPassed)
            assertTrue(DiagnosticsStore.snapshot().contains("过点 1/"))
            assertTrue(events.none { it.startsWith("已通过打卡点") })

            now = 30_000
            viewModel.finishRun()
            advanceUntilIdle()

            val finished = viewModel.uiState.value
            assertEquals(RunStatus.FINISHED, finished.status)
            assertEquals(30_000, finished.elapsedMillis)
            assertEquals(1, store.runs.size)
            assertEquals("林知夏", store.runs.single().coachName)
            assertEquals(1, store.runs.single().checkpointsPassed)
            assertEquals(3, store.runs.single().samples.size)
            assertEquals(1, finished.savedRuns.size)
            assertTrue(events.none { it.contains("本机") })

            viewModel.resetToIdle()
            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(0L, viewModel.uiState.value.elapsedMillis)
            assertEquals(0.0, viewModel.uiState.value.distanceMeters, 0.0)
        }

    /**
     * 结束并保存 on a run that never got a fix takes the debug path: one complete record is
     * fabricated (8 km, 56 min, 5 s samples inside the fence, 336 ten-second rows, the checkpoint
     * set) and goes through the same `append` a real finish uses. [FakeTrackStore.appendCalls]
     * being exactly 1 is the load-bearing assertion: the live session's empty record must not be
     * written alongside it.
     */
    @Test
    fun emptyTrackFinishInjectsOneCompleteRecord() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            val store = FakeTrackStore()
            val viewModel = newViewModel(now = { 0L }, source = source, store = store)
            advanceUntilIdle()

            viewModel.startRun()
            assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
            assertEquals(0, viewModel.uiState.value.samples.size)

            viewModel.debugInjectAndFinish()
            advanceUntilIdle()

            assertEquals(1, store.appendCalls)
            val run = store.runs.single()
            assertEquals(8_000, run.distanceMeters)
            assertEquals(3_360_000L, run.durationMillis)
            assertEquals(673, run.samples.size)
            assertEquals(5_000L, run.samples[1].timestampMillis - run.samples[0].timestampMillis)
            assertEquals(TrackSample.TYPE_START, run.samples.first().rowType)
            assertEquals(TrackSample.TYPE_FINISH, run.samples.last().rowType)
            assertTrue(
                "every fabricated fix must sit inside the fence",
                run.samples.all { GeoMath.contains(it.point, TestGeo.zone.boundary) },
            )
            // The rows are what the upload signs: same window, same flag, one per 10 seconds.
            assertEquals(336, run.stepsPerTenSec.size)
            assertEquals(336, run.speedPerTenSec.size)
            assertEquals(run.stepsPerTenSec.sumOf { it.stepsNum }, run.totalSteps)
            assertTrue(
                run.stepsPerTenSec.zip(run.speedPerTenSec).all { (step, speed) ->
                    step.beginTime == speed.beginTime &&
                        step.endTime == speed.endTime &&
                        step.flag == run.startedAtEpochMillis &&
                        speed.flag == run.startedAtEpochMillis
                },
            )
            assertEquals(2, run.fivePoints.size)
            assertEquals(listOf(0, 1), run.fivePoints.map { it.position })
            assertEquals(0, run.checkpointsPassed)
            assertEquals(2, run.checkpointsTotal)
            assertTrue(run.complete)
            assertEquals(run.startedAtEpochMillis + 3_360_000L, run.stoppedAtEpochMillis)
            assertTrue(
                "the speed rows must add up to the record's distance",
                run.speedPerTenSec.sumOf { it.distance } in 7_600.0..8_400.0,
            )

            val finished = viewModel.uiState.value
            assertEquals(RunStatus.FINISHED, finished.status)
            assertEquals(run.id, finished.lastRun?.id)
            assertEquals(8_000.0, finished.distanceMeters, 0.0)
            assertEquals(673, finished.samples.size)
        }

    /** A run that did record fixes finishes normally; the injection is the empty-track branch only. */
    @Test
    fun debugInjectionStepsAsideWhenATrackExists() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val store = FakeTrackStore()
            val viewModel = newViewModel(now = { now }, source = source, store = store)
            advanceUntilIdle()

            viewModel.startRun()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            viewModel.debugInjectAndFinish()
            advanceUntilIdle()

            assertEquals(1, store.appendCalls)
            assertEquals(1, store.runs.single().samples.size)
            assertNotEquals(8_000, store.runs.single().distanceMeters)
            assertEquals(RunStatus.FINISHED, viewModel.uiState.value.status)
        }

    /**
     * Run-gate fix (2026-10-30): teacher binding used to be a hard precondition of `startRun`
     * (it refused with "先在「老师」页绑定一位老师"), so an account whose `student/get/class` had
     * `quitClass=1` and 36 rows with `myTeacher == false` could never start at all. Binding now
     * decides crediting, not running: unbound starts normally and the UI carries a note.
     */
    @Test
    fun runStartsWithoutTeacherAndOnlyCarriesANote() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = FakeLocationSource()
        val viewModel = newViewModel(
            now = { 0L },
            source = source,
            selectedTeacher = null,
        )
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue("unbound must not block the start", RunViewModel.canStart(state))
        assertNull("unbound is not a block reason", RunViewModel.blockReason(state))

        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
        runCurrent()
        viewModel.startRun()
        runCurrent()

        assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
        assertEquals(0, events.count { it.contains("老师") })
        viewModel.pauseRun()
    }

    /**
     * `quitClass=1` is a note, not a gate: the question is parsed out of the class list (it sat
     * decoded-but-unread in `entity.TeaClassResModel`), reaches the UI state, and still lets the
     * runner start.
     */
    @Test
    fun quitClassIsANoteAndNeverABlockReason() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = FakeLocationSource()
        val viewModel = newViewModel(
            now = { 0L },
            source = source,
            selectedTeacher = null,
            bindingStatus = TeacherBindingStatus(quitClass = true, semesterName = "2026-2027-1"),
        )
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.teacherBinding.quitClass)
        assertTrue(RunViewModel.canStart(state))
        assertNull(RunViewModel.blockReason(state))

        viewModel.startRun()
        runCurrent()
        assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
        viewModel.pauseRun()
    }

    @Test
    fun mockFixesAreFlaggedAndNeverCounted() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        var now = 0L
        val source = FakeLocationSource()
        val store = FakeTrackStore()
        val viewModel = newViewModel(now = { now }, source = source, store = store)
        advanceUntilIdle()

        now = 4_000
        viewModel.startRun()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now, mock = true))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.mockFix)
        assertTrue(state.usedMockFix)
        assertEquals(0, state.samples.size)
        assertEquals(0.0, state.distanceMeters, 0.0)

        viewModel.finishRun()
        advanceUntilIdle()

        // A run of only mock fixes is still saved, but with an empty track and zero distance.
        assertEquals(1, store.runs.size)
        assertEquals(0, store.runs.single().distanceMeters)
        assertFalse(store.runs.single().samples.isNotEmpty())
    }

    /**
     * A failed run chain is not "the campus has no points": the tracker stays empty, the text is
     * the sentence the chain produced, and starting is refused instead of running an invented
     * route (the old repository answered every error with the bundled asset points).
     */
    @Test
    fun zoneFailureIsSurfacedAndBlocksTheStart() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = FakeLocationSource()
        val viewModel = newViewModel(
            now = { 0L },
            source = source,
            zoneFailure = "测试校园区失败",
        )
        advanceUntilIdle()

        assertEquals("测试校园区失败", viewModel.uiState.value.zoneError)
        assertEquals(0, viewModel.checkpoints.total)

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
        runCurrent()

        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
        runCurrent()
        viewModel.startRun()
        runCurrent()

        assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
        // Same sentence as the gate card: the toast must not claim the route is merely unreachable
        // when the chain already said why it is unavailable.
        assertEquals(listOf("测试校园区失败"), events)
    }

    /**
     * P2 (run-start e2e, 2026-10-30): `getGeoFenceForRun` answered 200 with one 37-vertex ring, the
     * point request then failed, and the view model replaced the whole zone with `EMPTY` — the map
     * drew nothing even though the fence had arrived. The fence now survives the point failure;
     * the start button still does not appear, because `canStart` needs real points.
     */
    @Test
    fun aPointFailureKeepsTheFenceSoTheMapCanDrawTheRunArea() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            // The captured ring: id 1421, 37 vertices, which the live server did deliver.
            val ring = (0 until 37).map { i ->
                GeoPoint(30.0000 + i * 0.0002, 120.0000 + i * 0.0001, CoordinateSystem.GCJ02)
            }
            val fenceOnly = RunZoneData(
                zone = CampusZone(id = 1421, name = "东区", boundary = ring, checkpoints = emptyList()),
                checkpoints = emptyList(),
                fence = RunFence(id = 1421, name = "东区", boundary = ring),
            )
            val viewModel = newViewModel(
                now = { 0L },
                source = source,
                zoneFailure = "服务端没有返回可用点位",
                zonePartial = fenceOnly,
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNotNull("the fence must survive a point failure", state.zone.fence)
            assertEquals(1421, state.zone.fence?.id)
            assertEquals(37, state.zone.zone?.boundary?.size)
            assertEquals(0, state.checkpointsTotal)
            // Fence or not, without server points there is nothing to run against.
            assertFalse(RunViewModel.canStart(state))
            assertEquals("围栏已拿到，服务端没有返回可用点位", state.zoneError)
        }

    @Test
    fun savedRunFailureIsReported() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = FakeLocationSource()
        val store = FakeTrackStore(failure = "测试存储损坏")
        val viewModel = newViewModel(now = { 0L }, source = source, store = store)
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
        runCurrent()

        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
        runCurrent()
        viewModel.startRun()
        viewModel.finishRun()
        advanceUntilIdle()

        assertEquals("测试存储损坏", viewModel.uiState.value.recordsError)
        assertTrue(events.contains("测试存储损坏"))
    }

    @Test
    fun startRunIsRefusedWithoutLocationPermissionAndSaysSo() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            val viewModel = viewModelWith(
                source = source,
                permission = LocationPermission.DENIED,
            )
            advanceUntilIdle()

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
            runCurrent()

            viewModel.startRun()
            runCurrent()

            // Refused before the provider is even touched: nothing to time, nothing to save.
            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(0, source.started)
            assertEquals(listOf("还没有定位权限，先允许定位再开始"), events)
        }

    @Test
    fun startRunIsRefusedWhileTheSystemLocationToggleIsOff() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource(enabled = false)
            val viewModel = viewModelWith(source = source, permission = LocationPermission.GRANTED)
            advanceUntilIdle()

            // What the screen does on resume: re-read the permission, then let the provider look at
            // the system toggle again. This is also the path that brings the gate card back.
            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            runCurrent()
            assertEquals(LocationState.ServiceDisabled, viewModel.uiState.value.locationState)

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
            runCurrent()

            viewModel.startRun()
            runCurrent()

            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(listOf("系统定位已关闭，先打开系统定位再开始"), events)
        }

    @Test
    fun startRunWhileStillAcquiringIsAllowedButWaitsForTheFirstFix() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val store = FakeTrackStore()
            val viewModel = newViewModel(now = { now }, source = source, store = store)
            advanceUntilIdle()

            // Permission granted, provider listening, no fix yet: this is the "outside the gate,
            // waiting for GPS" case the smoke run described. Starting is fine; the compact gate
            // card says waiting, and finishing keeps the empty track without a local-only notice.
            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            runCurrent()
            assertEquals(LocationState.Acquiring, viewModel.uiState.value.locationState)

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
            runCurrent()

            viewModel.startRun()
            runCurrent()
            assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)

            now = 20_000
            viewModel.finishRun()
            advanceUntilIdle()

            assertEquals(0, store.runs.single().samples.size)
            assertTrue(events.none { it.contains("本机") })
            assertEquals(null, viewModel.uiState.value.accuracyMeters)
        }

    @Test
    fun startRunProceedsOnceAFixHasArrived() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        var now = 0L
        val source = FakeLocationSource()
        val viewModel = newViewModel(now = { now }, source = source)
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
        runCurrent()

        viewModel.startRun()
        runCurrent()

        assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
        // The ticker never stops on its own; leave it running and runTest drains it forever.
        viewModel.pauseRun()
    }

    @Test
    fun grantingPermissionOnTheFlyStartsListeningWithoutAResume() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            val viewModel = newViewModel(now = { 0L }, source = source)
            advanceUntilIdle()
            assertEquals(0, source.started)

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            runCurrent()

            // Otherwise the gate card would keep saying "需要定位权限" until the next resume.
            assertEquals(1, source.started)
            assertEquals(LocationState.Acquiring, viewModel.uiState.value.locationState)
        }

    @Test
    fun resetToIdleDropsTheAccuracyOfTheRunThatJustEnded() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val viewModel = newViewModel(now = { now }, source = source)
            advanceUntilIdle()

            // The screen's resume path, then a run with a real fix in it.
            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertEquals(8f, viewModel.uiState.value.accuracyMeters)

            now = 30_000
            viewModel.finishRun()
            advanceUntilIdle()
            viewModel.resetToIdle()
            runCurrent()

            // The idle screen must not keep advertising the last fix: "+/-5 m" next to a disabled
            // location toggle is what made the smoke run think positioning was fine.
            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertNull(viewModel.uiState.value.accuracyMeters)
        }

    @Test
    fun losingLocationMidRunClearsAccuracyAndLogsOnce() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            DiagnosticsStore.clearForTests()
            val viewModel = newViewModel(now = { now }, source = source)
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertEquals(8f, viewModel.uiState.value.accuracyMeters)

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }
            runCurrent()

            source.enabled = false
            viewModel.ensureLocationUpdates()
            runCurrent()

            assertEquals(LocationState.ServiceDisabled, viewModel.uiState.value.locationState)
            assertNull(viewModel.uiState.value.accuracyMeters)
            assertTrue("location loss is logged, not announced", events.isEmpty())
            assertEquals(
                1,
                DiagnosticsStore.snapshot().lines().count { it.contains("跑步中定位中断：系统定位已关闭") },
            )

            viewModel.pauseRun()
        }

    /** The completion path must not announce a local-only record now that uploads are wired. */
    @Test
    fun finishingDoesNotAnnounceALocalOnlyRecord() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val viewModel = newViewModel(now = { 0L }, source = FakeLocationSource())
        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect(events::add)
        }

        viewModel.startRun()
        runCurrent()
        viewModel.finishRun()
        advanceUntilIdle()

        assertTrue(events.none { it.contains("本机") })
    }

    /**
     * N1 (smoke round 2): after `pm revoke` the provider sits on PermissionMissing; the system
     * dialog grants the permission, the callback fires, and the gate card used to keep saying
     * "需要定位权限" until the next resume. The callback alone has to clear the stale state.
     */
    @Test
    fun grantingLocationPermissionInTheDialogRefreshesTheGateCardImmediately() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            // After `pm revoke` the platform reports nothing granted: this is the cold start that
            // renders the gate card.
            val permissions = FakePermissionGate(LocationPermission.NOT_REQUESTED)
            val provider = DefaultLocationProvider(source = source, permissions = permissions)
            val viewModel = viewModelWithProvider(provider)
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.NOT_REQUESTED)
            viewModel.ensureLocationUpdates()
            runCurrent()
            assertEquals(LocationState.PermissionMissing, viewModel.uiState.value.locationState)
            assertEquals(
                StripAction.REQUEST_PERMISSION,
                statusStripModel(viewModel.uiState.value).action,
            )

            // The runner picks "While using the app": the system grants it, then the launcher
            // callback reports the grant. The provider has not been re-read since the revoke.
            permissions.permission = LocationPermission.GRANTED
            viewModel.onPermissionResult(LocationPermission.GRANTED)
            runCurrent()

            val state = viewModel.uiState.value
            assertEquals(LocationPermission.GRANTED, state.permission)
            assertEquals(1, source.started)
            // Acquiring is the honest state now: permission is there, the first fix is not.
            assertEquals(LocationState.Acquiring, state.locationState)
            assertEquals(
                "no permission action once the grant is real",
                StripAction.NONE,
                statusStripModel(state).action,
            )
        }

    /**
     * The other half of N1: the gate used to OR in `locationState == PermissionMissing`, so a stale
     * provider verdict alone kept the "允许定位" card up even with the permission granted.
     */
    @Test
    fun theGateDoesNotWaitForAStalePermissionMissingVerdictOnceGranted() {
        val granted = RunUiState(
            permission = LocationPermission.GRANTED,
            locationState = LocationState.PermissionMissing,
        )

        assertEquals(StripAction.NONE, statusStripModel(granted).action)
        // A run that lost the permission mid-way still gets the card, on the permission axis.
        assertEquals(
            StripAction.REQUEST_PERMISSION,
            statusStripModel(granted.copy(permission = LocationPermission.DENIED)).action,
        )
    }

    /**
     * `policy=2` is not an error dialog: the card says the campus has no fixed-destination run and
     * the start button stays off. The text is the chain's, so it never becomes "HTTP 404: …".
     */
    /**
     * The run console draws the account's school network, not OSM's own road lines.
     *
     * It is latched, so a tab switch or a zone refresh costs nothing.
     */
    @Test
    fun theRunMapUsesTheAccountSSchoolNetwork() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = RecordingSchoolRoadsRepository()
            val viewModel = newViewModel(
                now = { 0L },
                source = FakeLocationSource(),
                schoolRoads = repository,
                school = "Demo University Main Campus",
            )
            advanceUntilIdle()

            assertEquals(listOf("Demo University Main Campus"), repository.requests)
            assertEquals("GDPU ZS", viewModel.uiState.value.schoolRoads?.label)

            // A zone refresh re-runs the chain; the network is already loaded and stays loaded.
            viewModel.refreshZone()
            advanceUntilIdle()
            assertEquals("one fetch per process", 1, repository.requests.size)
            assertEquals("GDPU ZS", viewModel.uiState.value.schoolRoads?.label)
        }

    @Test
    fun anUnpublishedSchoolIsNotARunError() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = RecordingSchoolRoadsRepository(
                failure = IllegalStateException("这所学校还没有发布校内路网"),
            )
            val viewModel = newViewModel(
                now = { 0L },
                source = FakeLocationSource(),
                schoolRoads = repository,
                school = "不存在大学",
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull("a missing network is not a run error", state.zoneError)
            assertNull(state.schoolRoads)
        }

    /**
     * The school network source, recording every ask so the latch can be asserted.
     *
     * It answers with a document-shaped network (`label` + one road) rather than the real file:
     * the view model only decides *whether* to draw it, and the parser has its own tests.
     */
    private class RecordingSchoolRoadsRepository(
        private val failure: Exception? = null,
    ) : SchoolRoadsRepository {
        val requests = mutableListOf<String>()

        override suspend fun load(school: String, force: Boolean): Result<SchoolRoads> {
            requests += school
            failure?.let { return Result.failure(it) }
            return Result.success(
                SchoolRoads(
                    digest = "digest",
                    label = "GDPU ZS",
                    sourceUrl = "https://example.invalid/map.geojson",
                    roads = listOf(
                        SchoolRoads.Way(
                            name = "Campus Road - Central Avenue",
                            points = listOf(
                                GeoPoint(22.4781, 113.4153, CoordinateSystem.GCJ02),
                                GeoPoint(22.4782, 113.4160, CoordinateSystem.GCJ02),
                            ),
                        ),
                    ),
                    rings = emptyList(),
                    areas = emptyList(),
                    frame = null,
                ),
            )
        }
    }

    @Test
    fun aDestinationOnlyCampusShowsItsReasonInsteadOfStarting() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = newViewModel(
                now = { 0L },
                source = FakeLocationSource(),
                zoneFailure = "该校未开定点跑",
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals("该校未开定点跑", state.zoneError)
            assertFalse(RunViewModel.canStart(state))
            // The card shows the chain's sentence, not the generic "拿不到点位" hint: this campus
            // has no fixed-destination run at all, which is a different problem from a dead network.
            assertEquals("该校未开定点跑", RunViewModel.noStartMessage(state))
        }

    @Test
    fun aLoadedChainNamesTheServerRunModeAndEnablesTheStart() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            val viewModel = newViewModel(now = { 0L }, source = source)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(gh.shizkmoon.yawworld.data.run.RunMode.SEQUENCE, state.policyMode)
            assertEquals("顺序跑", RunViewModel.modeLabel(state.policyMode))
            assertNull(state.zoneError)

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
            runCurrent()

            assertTrue(RunViewModel.canStart(viewModel.uiState.value))
            viewModel.startRun()
            runCurrent()
            assertEquals(RunStatus.RUNNING, viewModel.uiState.value.status)
            viewModel.pauseRun()
        }

    /**
     * 只剩「大致位置」时不许起跑：GPS provider 注册不上、网络点全被判 -1，整场拿不到一帧可用轨迹，
     * 而计时照走，服务端必拒。这不是「等定位成功」：权限已经给了，要给的是精确那一档，入口只在
     * 系统设置里，所以文案要说清原因并指向那里。
     */
    @Test
    fun aCoarseOnlyGrantBlocksTheStartAndSaysWhereToFixIt() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val source = FakeLocationSource()
            val viewModel = newViewModel(now = { 0L }, source = source)
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED_COARSE)
            viewModel.ensureLocationUpdates()
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = 0L))
            runCurrent()

            val state = viewModel.uiState.value
            assertFalse("只有大致位置时起不来", RunViewModel.canStart(state))
            assertEquals(RunViewModel.COARSE_ONLY_MESSAGE, RunViewModel.noLocationMessage(state))

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.events.collect(events::add)
            }
            runCurrent()

            viewModel.startRun()
            runCurrent()

            assertEquals("不肯起跑", RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(listOf(RunViewModel.COARSE_ONLY_MESSAGE), events)
        }

    /**
     * P1 (run-start e2e round 3, 2026-10-30): a mis-tapped start had no exit that did not write a
     * record — `finishRun` always appends, and `resetToIdle` only accepts FINISHED. Abandoning a
     * paused run now returns the page to a clean IDLE without ever touching the store.
     */
    @Test
    fun abandonRunFromPausedReturnsToIdleWithoutSavingAnything() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val earlier = savedRun(id = "local-earlier")
            val store = FakeTrackStore(initial = listOf(earlier))
            val viewModel = newViewModel(now = { now }, source = source, store = store)
            advanceUntilIdle()
            // One pre-existing record: the whole claim is that a discard leaves it alone.
            assertEquals(1, viewModel.uiState.value.savedRuns.size)
            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            // Two fixes ~11 m apart, which is the spacing `TrackMath` accepts; they land on the
            // demo zone's own corner (30.0000, 120.0100) so the run also has a checkpoint passed.
            // Nothing here may `advanceUntilIdle()` while RUNNING: the 200 ms ticker never ends.
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            now = 10_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0101, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            val running = viewModel.uiState.value
            assertTrue("the run must have recorded something first", running.distanceMeters > 0.0)
            assertEquals(2, running.samples.size)
            assertEquals(1, running.checkpointsPassed)

            viewModel.pauseRun()
            now = 40_000
            viewModel.abandonRun()
            advanceUntilIdle()

            val idle = viewModel.uiState.value
            assertEquals(RunStatus.IDLE, idle.status)
            assertEquals(0L, idle.elapsedMillis)
            assertEquals(0.0, idle.distanceMeters, 0.0)
            assertEquals(0.0, idle.averagePaceSecondsPerKm, 0.0)
            assertEquals(0.0, idle.currentPaceSecondsPerKm, 0.0)
            assertEquals(0, idle.checkpointsPassed)
            assertTrue(idle.samples.isEmpty())
            // Abandoning un-passes every point, so the first one is next again and keeps the
            // ring: the map has to say which point a fresh start heads for before 开始 is tapped.
            assertEquals(11, idle.nextCheckpoint?.id)
            assertFalse(idle.nextCheckpoint!!.passed)
            assertNull(idle.accuracyMeters)
            assertNull(idle.lastRun)

            // The whole point: nothing was written, and the existing record is untouched.
            assertEquals(0, store.appendCalls)
            assertEquals(listOf("local-earlier"), store.runs.map { it.id })
            assertEquals(listOf("local-earlier"), idle.savedRuns.map { it.id })

            // The zone's points survive, un-passed, so a fresh run can still reach them.
            assertEquals(2, viewModel.checkpoints.total)
            assertEquals(0, viewModel.checkpoints.passedCount)
        }

    /**
     * RUNNING is not an abandon state on purpose: the button would sit next to "暂停" and a
     * mis-tap would silently drop a live run. The view model refuses it, not just the screen.
     */
    @Test
    fun abandonRunIsRefusedWhileRunningSoAMisTapCannotDiscardALiveRun() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val store = FakeTrackStore()
            val viewModel = newViewModel(now = { now }, source = source, store = store)
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 8_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            viewModel.abandonRun()
            runCurrent()

            val stillRunning = viewModel.uiState.value
            assertEquals(RunStatus.RUNNING, stillRunning.status)
            assertTrue("the run keeps its track", stillRunning.samples.isNotEmpty())
            assertEquals(0, store.appendCalls)

            // Pausing is the deliberate step that unlocks the discard.
            viewModel.pauseRun()
            viewModel.abandonRun()
            advanceUntilIdle()
            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(0, store.appendCalls)

            // And an IDLE screen is not something to abandon either.
            viewModel.abandonRun()
            runCurrent()
            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(0, store.appendCalls)
        }

    /** After a discard the page must be startable again, from zero. */
    @Test
    fun aRunStartedAfterAnAbandonBeginsFromZero() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        var now = 0L
        val source = FakeLocationSource()
        val store = FakeTrackStore()
        val viewModel = newViewModel(now = { now }, source = source, store = store)
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        viewModel.startRun()
        runCurrent()
        // One fix on the zone's own corner: a checkpoint is passed and the run has a track.
        now = 5_000
        source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
        runCurrent()
        assertEquals(1, viewModel.uiState.value.checkpointsPassed)

        viewModel.pauseRun()
        viewModel.abandonRun()
        advanceUntilIdle()
        assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)

        now = 60_000
        viewModel.startRun()
        runCurrent()

        val restarted = viewModel.uiState.value
        assertEquals(RunStatus.RUNNING, restarted.status)
        assertEquals(0L, restarted.elapsedMillis)
        assertEquals(0.0, restarted.distanceMeters, 0.0)
        assertEquals(0, restarted.checkpointsPassed)
        assertEquals(0, restarted.samples.size)
        assertEquals(2, restarted.checkpointsTotal)
        viewModel.pauseRun()
    }

    /**
     * `policy=1` reaches the tracker: standing on the second point first passes nothing, because
     * `RunSequencePImpl` only judges the first unpassed point.
     */
    @Test
    fun aSequentialPolicyMakesTheRunRefuseOutOfOrderCheckpoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val viewModel = newViewModel(
                now = { now },
                source = source,
                policyMode = gh.shizkmoon.yawworld.data.run.RunMode.SEQUENCE,
            )
            advanceUntilIdle()
            assertTrue("the tracker must know policy=1", viewModel.checkpoints.sequential)

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()

            // Point 2 first: 南操场, the second element of the zone's array.
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            val skipped = viewModel.uiState.value
            // Paused before asserting: a failed assert throws out of the test body with the run
            // ticker still armed, and runTest's teardown then spins on its 200 ms loop forever.
            viewModel.pauseRun()
            assertEquals(0, skipped.checkpointsPassed)
            assertEquals(11, skipped.nextCheckpoint?.id)
            assertEquals(1, skipped.nextCheckpoint?.order)

            // Pausing stopped the provider; resume before the next fix or emit() has no listener.
            viewModel.resumeRun()
            runCurrent()

            // Point 1 now passes; only then is point 2 reachable.
            now = 10_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            val advanced = viewModel.uiState.value
            viewModel.pauseRun()
            assertEquals(1, advanced.checkpointsPassed)
            assertEquals(12, advanced.nextCheckpoint?.id)
            assertEquals(2, advanced.nextCheckpoint?.order)
        }

    /** `policy=0`: the same second point passes without visiting the first. */
    @Test
    fun aRandomPolicyPassesAnyCheckpointInAnyOrder() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val viewModel = newViewModel(
                now = { now },
                source = source,
                policyMode = gh.shizkmoon.yawworld.data.run.RunMode.RANDOM,
            )
            advanceUntilIdle()
            assertFalse("policy=0 must not enforce order", viewModel.checkpoints.sequential)

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()

            now = 5_000
            source.emit(fixAt(GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            val state = viewModel.uiState.value
            viewModel.pauseRun()
            assertEquals(1, state.checkpointsPassed)
            // Point 2 is done; the only point left is 东门, whichever the server listed first.
            assertEquals(11, state.nextCheckpoint?.id)
            assertEquals(listOf(false, true), state.checkpointStates.map { it.passed })
        }

    /**
     * 必经点（`isFixed`）跟到屏上的 `checkpointStates`：地图拿区分它与普通点，官方 App 也这么画。
     */
    @Test
    fun theScreensCheckpointListKeepsTheServersFixedFlag() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = newViewModel(
                now = { 0L },
                source = FakeLocationSource(),
                pointSets = listOf(
                    listOf(
                        TestGeo.zone.checkpoints[0].copy(isFixed = true),
                        TestGeo.zone.checkpoints[1],
                    ),
                ),
            )
            advanceUntilIdle()

            assertEquals(
                listOf(true, false),
                viewModel.uiState.value.checkpointStates.map { it.isFixed },
            )
        }

    /**
     * A resume reloads the zone; a live run must not lose what the runner already reached.
     *
     * Round 4 showed the server answers an identical request with a different point set, so the
     * reload is now refused outright while a run is live (`refreshZone`'s status gate). This test
     * pins the user-visible promise; the by-id rebuild is no longer what carries it.
     */
    @Test
    fun refreshingTheZoneMidRunKeepsThePointsAlreadyPassed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val viewModel = newViewModel(now = { now }, source = source)
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertEquals(1, viewModel.uiState.value.checkpointsPassed)

            // Not advanceUntilIdle(): the run ticker re-arms itself every 200 ms, so virtual time
            // never drains while a run is live. The gate answers without launching anything.
            viewModel.refreshZone()
            runCurrent()

            val refreshed = viewModel.uiState.value
            viewModel.pauseRun()
            assertEquals(1, refreshed.checkpointsPassed)
            assertEquals(1, refreshed.checkpointStates.count { it.passed })
            assertEquals(12, refreshed.nextCheckpoint?.id)
        }

    /**
     * P1-2: three identical probe requests returned three different point sets, so a resume in
     * RUNNING must not even send one — no request leaves the device and the tracker is untouched.
     */
    @Test
    fun refreshingTheZoneWhileRunningDoesNotReloadPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val harness = newHarness(now = { now }, source = source)
            val viewModel = harness.viewModel
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            // Snapshot once the tracker has something to lose.
            val running = viewModel.uiState.value
            assertEquals(RunStatus.RUNNING, running.status)
            assertEquals(1, running.checkpointsPassed)
            assertEquals(2, running.checkpointsTotal)
            assertEquals(12, running.nextCheckpoint?.id)
            val loadsMidRun = harness.repository.loadCalls
            assertEquals(1, loadsMidRun)

            viewModel.refreshZone()
            runCurrent()

            val afterRefresh = viewModel.uiState.value
            viewModel.pauseRun()
            assertEquals(
                "a resume mid-run must not ask the server for points",
                loadsMidRun,
                harness.repository.loadCalls,
            )
            assertFalse("no loading spinner may appear for a call that never happens", afterRefresh.zoneLoading)
            assertEquals(running.checkpointsTotal, afterRefresh.checkpointsTotal)
            assertEquals(running.checkpointsPassed, afterRefresh.checkpointsPassed)
            assertEquals(running.checkpointStates, afterRefresh.checkpointStates)
            assertEquals(running.nextCheckpoint, afterRefresh.nextCheckpoint)
        }

    /** PAUSED is still a live run: the set is frozen until the runner finishes or abandons. */
    @Test
    fun refreshingTheZoneWhilePausedDoesNotReloadPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val harness = newHarness(now = { now }, source = source)
            val viewModel = harness.viewModel
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            viewModel.pauseRun()
            runCurrent()

            val paused = viewModel.uiState.value
            assertEquals(RunStatus.PAUSED, paused.status)
            assertEquals(1, paused.checkpointsPassed)
            assertEquals(12, paused.nextCheckpoint?.id)
            val loadsWhilePaused = harness.repository.loadCalls

            viewModel.refreshZone()
            runCurrent()

            val afterRefresh = viewModel.uiState.value
            assertEquals(
                "a resume while paused must not ask the server for points",
                loadsWhilePaused,
                harness.repository.loadCalls,
            )
            assertFalse(afterRefresh.zoneLoading)
            assertEquals(paused.checkpointsTotal, afterRefresh.checkpointsTotal)
            assertEquals(paused.checkpointStates, afterRefresh.checkpointStates)
            assertEquals(1, afterRefresh.checkpointsPassed)
            assertEquals(12, afterRefresh.nextCheckpoint?.id)
        }

    /**
     * The gate is RUNNING/PAUSED only. Before a run the points *are* the start precondition, so an
     * idle resume still reloads — otherwise the start button could never pick up a changed set.
     */
    @Test
    fun refreshingTheZoneWhileIdleStillReloadsPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val expanded = TestGeo.zone.checkpoints + RunCheckpoint(
                13,
                "图书馆",
                GeoPoint(30.0050, 120.0050, CoordinateSystem.GCJ02),
                40.0,
            )
            val harness = newHarness(
                now = { 0L },
                source = FakeLocationSource(),
                pointSets = listOf(TestGeo.zone.checkpoints, expanded),
            )
            val viewModel = harness.viewModel
            advanceUntilIdle()

            assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
            assertEquals(1, harness.repository.loadCalls)
            assertEquals(2, viewModel.uiState.value.checkpointsTotal)

            viewModel.refreshZone()
            advanceUntilIdle()

            val reloaded = viewModel.uiState.value
            assertEquals("an idle resume must still load the points", 2, harness.repository.loadCalls)
            assertEquals(3, reloaded.checkpointsTotal)
            assertEquals(3, reloaded.checkpointStates.size)
            assertTrue(reloaded.checkpointStates.any { it.id == 13 })
            assertFalse(reloaded.zoneLoading)
            assertNull(reloaded.zoneError)
        }

    // ---- A. the point cache ----------------------------------------------------------------
    //
    // The live chain allows three point requests per five minutes. These pin the rules the fix
    // relies on: a fresh cached answer is painted without asking, an expired one is replaced, a
    // sustained departure is what offers a swap, and nothing at all is requested mid-run.

    private fun newHarnessWithCampus(
        savedAt: Long,
        source: FakeLocationSource,
        now: () -> Long,
        wallClock: () -> Long,
        store: FakeTrackStore = FakeTrackStore(),
    ): Harness {
        val repository = FakeCheckpointRepository()
        val viewModel = RunViewModel(
            engine = FakeCollectorEngine(),
            teacherRepository = FakeBindingStatusRepository(TeacherBindingStatus.NONE),
            trackStore = store,
            checkpointRepository = repository,
            locationProvider = DefaultLocationProvider(
                source = source,
                permissions = FakePermissionGate(),
            ),
            accountDomain = AccountDomain(
                sessionRepository = FakeSessionRepository(),
                store = MemoryAccountStore(profile = null),
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            ),
            nowMillis = now,
            nowDateTime = { fixedStart },
            schoolName = { RUN_TEST_SCHOOL },
            campusRepository = FakeCampusRepository(savedAtMillis = savedAt).repository,
            wallClock = wallClock,
        )
        return Harness(viewModel, repository)
    }

    @Test
    fun aFreshCachedZonePaintsTheFenceAndStillRequestsPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 打卡点不缓存（2026-12-06 用户口径）：campus 文档命中也照样现取点位，存下的围栏先画。
            val harness = newHarnessWithCampus(
                savedAt = 0L,
                source = FakeLocationSource(lastKnown = TestGeo.insideZoneFix()),
                now = { 0L },
                wallClock = { 60_000L },
            )
            advanceUntilIdle()

            val state = harness.viewModel.uiState.value
            assertEquals("the points are fetched fresh despite the campus store", 1, harness.repository.loadCalls)
            assertEquals(2, state.checkpointsTotal)
        }

    @Test
    fun anExpiredCachedZoneIsShownFirstThenReplacedOnce() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val now = RunViewModel.CAMPUS_MAX_AGE_MILLIS + 1
            val harness = newHarnessWithCampus(
                savedAt = 0L,
                source = FakeLocationSource(lastKnown = TestGeo.insideZoneFix()),
                now = { 0L },
                wallClock = { now },
            )
            advanceUntilIdle()

            assertEquals(1, harness.repository.loadCalls)
            val state = harness.viewModel.uiState.value
            assertFalse("a fresh answer is not the stored document any more", state.zoneFromCache)
            assertEquals(2, state.checkpointsTotal)
        }

    @Test
    fun anAnchorInsideTheCachedFenceStillRequestsFreshPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // The fence is cached but the points never are: the request goes out even with the
            // anchor inside the stored ring and the entry younger than MAX_AGE.
            val hours = 6L * 60L * 60L * 1000L
            val harness = newHarnessWithCampus(
                savedAt = 0L,
                source = FakeLocationSource(lastKnown = TestGeo.insideZoneFix()),
                now = { 0L },
                wallClock = { hours },
            )
            advanceUntilIdle()

            assertEquals(1, harness.repository.loadCalls)
            assertFalse(harness.viewModel.uiState.value.zoneFromCache)
        }

    @Test
    fun anAnchorOutsideTheFenceIsOnlyOfferedASwapAfterThirtySeconds() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource(lastKnown = TestGeo.insideZoneFix())
            val harness = newHarnessWithCampus(
                savedAt = 0L,
                source = source,
                now = { 0L },
                wallClock = { now },
            )
            harness.viewModel.onPermissionResult(LocationPermission.GRANTED)
            harness.viewModel.ensureLocationUpdates()
            runCurrent()
            // The cache paints the fence but the point request still goes out (打卡点不缓存).
            assertEquals(1, harness.repository.loadCalls)

            // Far outside the ring, and old enough that the watcher is looking (the cached answer
            // is 3 h old, past FRESH_ANSWER_MILLIS).
            now = 3L * 60L * 60L * 1000L
            source.emit(fixAt(GeoPoint(31.0000, 121.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertFalse(
                "a single off-campus fix must not offer a swap",
                harness.viewModel.uiState.value.outsideRunArea,
            )
            assertEquals("a moving fix does not re-request on its own", 1, harness.repository.loadCalls)

            now += RunViewModel.OUTSIDE_GRACE_MILLIS / 2
            source.emit(fixAt(GeoPoint(31.0000, 121.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertFalse(
                "half the grace period is not enough",
                harness.viewModel.uiState.value.outsideRunArea,
            )

            now += RunViewModel.OUTSIDE_GRACE_MILLIS
            source.emit(fixAt(GeoPoint(31.0000, 121.0000, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertTrue(
                "30 s of sustained departure is what the confirmation is for",
                harness.viewModel.uiState.value.outsideRunArea,
            )
            assertEquals(StripAction.SWITCH_AREA, statusStripModel(harness.viewModel.uiState.value).action)
            assertEquals("the swap is offered, never taken by the fix alone", 1, harness.repository.loadCalls)

            harness.viewModel.switchRunArea()
            advanceUntilIdle()
            assertEquals(2, harness.repository.loadCalls)
            assertFalse(harness.viewModel.uiState.value.outsideRunArea)
        }

    @Test
    fun refreshZoneIsANoOpWhileARunIsLive() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            val harness = newHarness(now = { now }, source = source)
            advanceUntilIdle()
            assertEquals(1, harness.repository.loadCalls)

            harness.viewModel.onPermissionResult(LocationPermission.GRANTED)
            harness.viewModel.ensureLocationUpdates()
            harness.viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0050, 120.0050, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()

            // RUNNING: no request. Not advanceUntilIdle here — the session ticker never stops
            // while a run is live.
            harness.viewModel.refreshZone()
            runCurrent()
            assertEquals("a live run owns its points", 1, harness.repository.loadCalls)

            // PAUSED: still no request; the session owns the point set either way.
            harness.viewModel.pauseRun()
            harness.viewModel.refreshZone()
            advanceUntilIdle()
            assertEquals("a paused run owns its points too", 1, harness.repository.loadCalls)
        }

    @Test
    fun aThrottledRefreshKeepsThePointsAlreadyOnScreen() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val harness = newHarness(
                now = { 0L },
                source = FakeLocationSource(),
                wallClock = { now },
            )
            val viewModel = harness.viewModel
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.checkpointsTotal)

            harness.repository.failure = "您在前5分钟内获取点位已达到3次，在5分钟内无法再次获取点…"
            // Past the client-side cooldown so the request is actually made and refused.
            now = RunViewModel.COOLDOWN_MILLIS + 1
            viewModel.refreshZone()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(2, harness.repository.loadCalls)
            assertEquals("the old points survive a refused refresh", 2, state.checkpointsTotal)
            assertEquals(2, state.checkpointStates.size)
            assertEquals(RunViewModel.ThrottleText.MESSAGE, state.zoneError)
            assertEquals(
                "the strip offers the retry instead of an unstartable error",
                StripAction.RETRY_ZONE,
                statusStripModel(state).action,
            )
        }

    /**
     * P1-2 regression barrier: mid-run the server swaps in a set that no longer contains the point
     * the runner already reached. The gate keeps that set away from `rebuilt()`, so the passed flag
     * survives and the total does not change under the runner.
     *
     * `rebuilt()` itself still drops a point the server stops sending (its own contract, kept on
     * purpose this round); what this test pins is that the swap never reaches it during a run.
     */
    @Test
    fun aSecondPointSetThatDropsAPassedPointCannotUnPassItMidRun() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            var now = 0L
            val source = FakeLocationSource()
            // 东门 (id 11) is gone from the second answer; two points the runner never saw appear.
            val swapped = listOf(
                RunCheckpoint(12, "南操场", GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), 50.0),
                RunCheckpoint(21, "体育馆旁", GeoPoint(30.0200, 120.0000, CoordinateSystem.GCJ02), 30.0),
                RunCheckpoint(22, "教师公寓旁", GeoPoint(30.0200, 120.0100, CoordinateSystem.GCJ02), 30.0),
            )
            val harness = newHarness(
                now = { now },
                source = source,
                pointSets = listOf(TestGeo.zone.checkpoints, swapped),
            )
            val viewModel = harness.viewModel
            advanceUntilIdle()

            viewModel.onPermissionResult(LocationPermission.GRANTED)
            viewModel.ensureLocationUpdates()
            viewModel.startRun()
            runCurrent()
            now = 5_000
            source.emit(fixAt(GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), atMillis = now))
            runCurrent()
            assertEquals(1, viewModel.uiState.value.checkpointsPassed)

            // What RunScreen.kt:137 does on every resume.
            viewModel.refreshZone()
            runCurrent()

            val midRun = viewModel.uiState.value
            viewModel.pauseRun()
            assertEquals("the passed point must not be lost", 1, midRun.checkpointsPassed)
            assertEquals(1, midRun.checkpointStates.count { it.passed })
            assertEquals(2, midRun.checkpointsTotal)
            assertEquals(listOf(11, 12), midRun.checkpointStates.map { it.id })
            assertEquals(12, midRun.nextCheckpoint?.id)
            assertEquals(1, harness.repository.loadCalls)
        }

    /** Regression: the finish-and-save path is not affected by the new discard exit. */
    @Test
    fun finishingFromPausedStillSavesExactlyOneRun() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        var now = 0L
        val source = FakeLocationSource()
        val store = FakeTrackStore()
        val viewModel = newViewModel(now = { now }, source = source, store = store)
        advanceUntilIdle()

        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        viewModel.startRun()
        runCurrent()
        now = 5_000
        source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), atMillis = now))
        runCurrent()
        viewModel.pauseRun()

        now = 12_000
        viewModel.finishRun()
        advanceUntilIdle()

        val finished = viewModel.uiState.value
        assertEquals(RunStatus.FINISHED, finished.status)
        assertEquals(1, store.appendCalls)
        assertEquals(1, store.runs.size)
        assertEquals(1, finished.savedRuns.size)
        // Paused at 5 s: the timer froze there, and a pause is not part of the run.
        assertEquals(5_000L, finished.savedRuns.single().durationMillis)

        viewModel.resetToIdle()
        runCurrent()
        assertEquals(RunStatus.IDLE, viewModel.uiState.value.status)
        assertEquals(1, store.runs.size)
    }

    private fun savedRun(id: String): SavedRun = SavedRun(
        id = id,
        startedAt = fixedStart,
        endedAt = fixedStart.plusMinutes(20),
        durationMillis = 1_200_000L,
        distanceMeters = 2_500,
        checkpointsPassed = 2,
        checkpointsTotal = 2,
        coachName = "林知夏",
        zoneName = "江城大学 · 东湖校区",
        samples = emptyList(),
    )

    @Test
    fun theRunTitleFollowsTheSessionSchool() = runTest {
        val sessions = MutableStateFlow<UserSession?>(
            UserSession(token = "t", uid = 7, account = "a", displayName = "D", school = "Old Campus"),
        )
        val viewModel = newHarness(
            now = { 0L },
            source = FakeLocationSource(),
            school = "Old Campus",
            sessionFlow = sessions,
        ).viewModel
        assertEquals("Old Campus", viewModel.uiState.value.campusName)

        // The account domain follows the server's spelling after the ViewModel's init read; the
        // title must not stay frozen on the init-time snapshot.
        sessions.value = sessions.value!!.copy(school = "New Campus")
        advanceUntilIdle()
        assertEquals("the title follows the live session", "New Campus", viewModel.uiState.value.campusName)
    }

    private fun viewModelWithProvider(provider: DefaultLocationProvider): RunViewModel = RunViewModel(
        engine = FakeCollectorEngine(),
        trackStore = FakeTrackStore(),
        checkpointRepository = FakeCheckpointRepository(),
        locationProvider = provider,
        accountDomain = AccountDomain(
            sessionRepository = FakeSessionRepository(),
            store = MemoryAccountStore(profile = profileOf(teacher)),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        ),
        nowMillis = { 0L },
        nowDateTime = { fixedStart },
    )

    private fun viewModelWith(
        source: FakeLocationSource,
        permission: LocationPermission,
    ): RunViewModel = RunViewModel(
        engine = FakeCollectorEngine(),
        trackStore = FakeTrackStore(),
        checkpointRepository = FakeCheckpointRepository(),
        locationProvider = DefaultLocationProvider(
            source = source,
            permissions = FakePermissionGate(permission),
        ),
        accountDomain = AccountDomain(
            sessionRepository = FakeSessionRepository(),
            store = MemoryAccountStore(profile = profileOf(teacher)),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        ),
        nowMillis = { 0L },
        nowDateTime = { fixedStart },
    )

    /**
     * The view model plus the repository it was built on, so a test can count `load` calls. The
     * plain [newViewModel] below stays the common case.
     */
    private class Harness(val viewModel: RunViewModel, val repository: FakeCheckpointRepository)

    private fun newViewModel(
        now: () -> Long,
        source: FakeLocationSource,
        store: FakeTrackStore = FakeTrackStore(),
        selectedTeacher: Teacher? = teacher,
        zoneFailure: String? = null,
        zonePartial: RunZoneData? = null,
        bindingStatus: TeacherBindingStatus = TeacherBindingStatus.NONE,
        policyMode: gh.shizkmoon.yawworld.data.run.RunMode = gh.shizkmoon.yawworld.data.run.RunMode.SEQUENCE,
        pointSets: List<List<RunCheckpoint>> =
            listOf(TestGeo.zone.checkpoints),
        campusRepository: CampusRepository? = null,
        wallClock: () -> Long = { 0L },
        schoolRoads: SchoolRoadsRepository? = null,
        school: String? = null,
    ): RunViewModel = newHarness(
        now = now,
        source = source,
        store = store,
        selectedTeacher = selectedTeacher,
        zoneFailure = zoneFailure,
        zonePartial = zonePartial,
        bindingStatus = bindingStatus,
        policyMode = policyMode,
        pointSets = pointSets,
        campusRepository = campusRepository,
        wallClock = wallClock,
        schoolRoads = schoolRoads,
        school = school,
    ).viewModel

    private fun newHarness(
        now: () -> Long,
        source: FakeLocationSource,
        store: FakeTrackStore = FakeTrackStore(),
        selectedTeacher: Teacher? = teacher,
        zoneFailure: String? = null,
        zonePartial: RunZoneData? = null,
        bindingStatus: TeacherBindingStatus = TeacherBindingStatus.NONE,
        policyMode: gh.shizkmoon.yawworld.data.run.RunMode = gh.shizkmoon.yawworld.data.run.RunMode.SEQUENCE,
        pointSets: List<List<RunCheckpoint>> =
            listOf(TestGeo.zone.checkpoints),
        campusRepository: CampusRepository? = null,
        wallClock: () -> Long = { 0L },
        schoolRoads: SchoolRoadsRepository? = null,
        school: String? = null,
        sessionFlow: MutableStateFlow<UserSession?>? = null,
    ): Harness {
        val repository = FakeCheckpointRepository(
            failure = zoneFailure,
            partial = zonePartial,
            policyMode = policyMode,
            pointSets = pointSets,
        )
        val viewModel = RunViewModel(
            engine = FakeCollectorEngine(),
            teacherRepository = FakeBindingStatusRepository(bindingStatus),
            trackStore = store,
            checkpointRepository = repository,
            locationProvider = DefaultLocationProvider(
                source = source,
                permissions = FakePermissionGate(),
            ),
            accountDomain = AccountDomain(
                sessionRepository = FakeSessionRepository(),
                store = MemoryAccountStore(profile = profileOf(selectedTeacher)),
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            ).apply { start() },
            nowMillis = now,
            nowDateTime = { fixedStart },
            schoolRoadsRepository = schoolRoads,
            schoolName = { school },
            session = sessionFlow,
            campusRepository = campusRepository,
            wallClock = wallClock,
        )
        return Harness(viewModel, repository)
    }

    private fun fixAt(gcj: GeoPoint, atMillis: Long, mock: Boolean = false): LocationFix {
        val wgs = CoordinateTransforms.gcj02ToWgs84(gcj)
        return LocationFix(
            point = wgs,
            accuracyMeters = 8f,
            provider = "gps",
            timestampMillis = atMillis,
            isMock = mock,
            satellites = 12,
        )
    }

    private class FakeCheckpointRepository(
        /** Mutable so a test can make the *second* call fail the way the rate limit does. */
        var failure: String? = null,
        private val partial: RunZoneData? = null,
        private val policyMode: gh.shizkmoon.yawworld.data.run.RunMode =
            gh.shizkmoon.yawworld.data.run.RunMode.SEQUENCE,
        /**
         * What each successive `load` answers with, so a test can hand the client a *different*
         * point set on the second call — the server does exactly that for an identical request
         * (see memory: server-point-set-unstable). The last entry
         * repeats; the default is the demo zone's own two points.
         */
        pointSets: List<List<RunCheckpoint>> =
            listOf(TestGeo.zone.checkpoints),
    ) : CheckpointRepository {
        override val policy: gh.shizkmoon.yawworld.data.run.RunPolicy? = null

        /** How many times the run screen has asked the server for points. */
        var loadCalls: Int = 0
            private set

        private val sets = if (pointSets.isEmpty()) listOf(TestGeo.zone.checkpoints) else pointSets

        override suspend fun load(anchor: GeoPoint?): Result<RunZoneData> {
            val checkpoints = sets[minOf(loadCalls, sets.lastIndex)]
            loadCalls++
            return failure?.let { Result.failure(RunChainUnavailable(it, RunChainStage.POINTS, partial = partial)) }
                ?: Result.success(
                    RunZoneData(
                        zone = TestGeo.zone,
                        checkpoints = checkpoints,
                        policy = gh.shizkmoon.yawworld.data.run.RunPolicy(
                            policy = policyMode.policyValue,
                            mode = policyMode,
                            minDistance = 2_000,
                            areas = emptyList(),
                        ),
                    ),
                )
        }
    }

    /**
     * Only the semester flags matter to the run screen. The rest of the interface is unsupported on
     * purpose: the run page must never bind or search, and a test that reaches for it is a bug.
     */
    private class FakeBindingStatusRepository(
        private val status: TeacherBindingStatus,
    ) : TeacherRepository {
        override suspend fun currentBinding(): Result<Teacher?> =
            Result.success(null)

        override suspend fun bindingStatus(): Result<TeacherBindingStatus> =
            Result.success(status)

        override suspend fun search(query: String): Result<List<Teacher>> =
            error("run screen must not search teachers")

        override suspend fun bind(teacher: Teacher): Result<Unit> =
            error("run screen must not write a binding")

        override suspend fun unbind(): Result<Unit> =
            error("run screen must not write a binding")
    }

    private class FakeTrackStore(
        var failure: String? = null,
        initial: List<SavedRun> = emptyList(),
    ) : RunTrackStore {
        private val signal = MutableStateFlow(0)
        override val changes: StateFlow<Int> = signal.asStateFlow()
        val runs = initial.toMutableList()

        /** Appends since construction; [runs] alone cannot tell "saved once" from "saved twice". */
        var appendCalls = 0
            private set

        override fun read(): List<SavedRun> {
            failure?.let { throw IllegalStateException(it) }
            return runs.toList()
        }

        override fun append(run: SavedRun): List<SavedRun> {
            appendCalls++
            failure?.let { throw IllegalStateException(it) }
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

// ---- shared test fakes for the account / campus domains -----------------------------------

/** The school name the campus fixtures key on (a synthetic campus; no real school in the repo). */
internal const val RUN_TEST_SCHOOL = "Demo University Main Campus"

/** A session flow that stays signed-in with one fixed uid: the account domain watches it. */
internal class FakeSessionRepository : gh.shizkmoon.yawworld.data.session.SessionRepository {
    private val flow = kotlinx.coroutines.flow.MutableStateFlow<gh.shizkmoon.yawworld.data.session.UserSession?>(
        gh.shizkmoon.yawworld.data.session.UserSession(
            token = "t",
            uid = 777,
            account = "a",
            displayName = "跑者",
            school = RUN_TEST_SCHOOL,
            unid = "18401",
        ),
    )
    override val session = flow
    override fun save(session: gh.shizkmoon.yawworld.data.session.UserSession) {
        flow.value = session
    }
    override fun clear() {
        flow.value = null
    }
}

/** The [Teacher] fixture as the profile the account store hands back (the run tests only read sex/name). */
internal fun profileOf(teacher: Teacher?): AccountProfile? = teacher?.let {
    AccountProfile(
        uid = 777,
        displayName = it.name,
        sex = 1,
        enrolment = AccountProfile.Enrolment(
            mid = it.teacherMid ?: 0,
            cid = it.classId ?: 0,
            teacherName = it.name,
            className = it.className,
        ),
    )
}

/** In-memory [AccountStore]; the profile is handed in, writes are counted. */
internal class MemoryAccountStore(private val profile: AccountProfile?) : AccountStore {
    var writes = 0
        private set
    override suspend fun read(uid: Int): AccountProfile? = profile?.takeIf { it.uid == uid }
    override suspend fun write(profile: AccountProfile) {
        writes++
    }
}

/** In-memory [CampusStore]; one document handed in, writes counted. */
internal class MemoryCampusStore(private val document: CampusDocument?) : CampusStore {
    var writes = 0
        private set
    override suspend fun read(digest: String): CampusDocument? = document?.takeIf { it.digest == digest }
    override suspend fun write(document: CampusDocument) {
        writes++
    }
}

/** A [CampusRepository] stub: one stored fence/policy document, no sources at all. */
internal class FakeCampusRepository(
    private val savedAtMillis: Long,
) {
    val repository = CampusRepository(
        store = MemoryCampusStore(
            CampusDocument(
                school = RUN_TEST_SCHOOL,
                digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf(RUN_TEST_SCHOOL),
                savedAtMillis = savedAtMillis,
                policy = com.google.gson.JsonParser.parseString(
                    """{"paceBand":[2.0,9.0],"cadenceBand":[70,280],
                       "distanceBandBySex":[[2000,8000.0],[2000,8000.0]],
                       "minRunSeconds":360,"runMode":1,"allowOutsideFence":false}""",
                ).asJsonObject,
                fenceId = 1,
                fence = TestGeo.zone.boundary,
                fenceStamp = CampusDocument.Stamp(at = savedAtMillis, from = CampusDocument.FROM_SERVER),
                policyStamp = CampusDocument.Stamp(at = savedAtMillis, from = CampusDocument.FROM_SERVER),
            ),
        ),
        mods = object : gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository {
            override suspend fun load(school: String, force: Boolean, atRef: String?): Result<gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick> =
                Result.failure(IllegalStateException("no mods in the unit tests"))
        },
        runPolicyRepository = object : gh.shizkmoon.yawworld.data.run.RunPolicyRepository {
            override suspend fun fetch(selectUnid: Int): Result<gh.shizkmoon.yawworld.data.run.RunPolicy> =
                Result.failure(IllegalStateException("no policy in the unit tests"))
        },
        runFenceRepository = object : gh.shizkmoon.yawworld.data.runarea.RunFenceRepository {
            override suspend fun load(): Result<gh.shizkmoon.yawworld.data.runarea.RunFenceSet> =
                Result.failure(IllegalStateException("no fence in the unit tests"))
        },
    )
}
