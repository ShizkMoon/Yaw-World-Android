package com.campusrun.client.ui.run

import com.campusrun.client.data.run.session.FakeCollectorEngine
import com.campusrun.client.MainDispatcherRule
import com.campusrun.client.data.run.track.CheckpointRules
import com.campusrun.client.data.run.track.NativeCheckpointRules
import com.campusrun.client.data.run.track.ScriptedCheckpointRules
import com.campusrun.client.data.location.CheckpointRepository
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CoordinateTransforms
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.RunPolicy
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.run.track.RunUploadStateStore
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.data.run.upload.RunReportInput
import com.campusrun.client.data.run.upload.RunUploadQueue
import com.campusrun.client.data.run.upload.RunUploader
import com.campusrun.client.data.run.upload.UploadContext
import com.campusrun.client.data.run.upload.UploadResult
import com.campusrun.client.data.session.UserSession
import com.campusrun.client.data.teacher.SelectedTeacherStore
import com.campusrun.client.ui.run.components.uploadPresentation
import com.campusrun.client.util.UploadCopy
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.campusrun.client.data.location.TestGeo
import com.campusrun.client.data.location.FakeLocationSource
import com.campusrun.client.data.location.FakePermissionGate

/**
 * The FINISHED panel is driven by the app-scoped queue, not by a copy captured at save time.
 *
 * These tests finish a real run through the view model, then let the queue publish PENDING,
 * UPLOADED and REFUSED so the mirror and its copy can be pinned.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunViewModelUploadTest {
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

    private val start = LocalDateTime.of(2026, 10, 29, 7, 30)
    private val context = UploadContext(uid = 42, unid = 3001, selDistance = 2_000, policy = 1)
    private val teacher = Teacher(
        id = "t1",
        name = "林知夏",
        title = "副教授",
        department = "体育学院",
        campus = "东湖校区",
        rating = 4.9,
        sessionCount = 10,
        tags = emptyList(),
    )

    @Test
    fun pendingThenUploadedIsMirroredIntoTheFinishedState() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeUploadStore()
            val uploader = GatedUploader()
            val queue = queue(uploader, store)
            val harness = viewModel(store, queue)
            val viewModel = harness.viewModel
            advanceUntilIdle()

            val run = finishARun(harness, store)
            assertTrue(viewModel.uiState.value.uploadSupported)
            queue.enqueue(run, context)
            runCurrent()

            assertEquals(UploadState.PENDING, viewModel.uiState.value.upload)
            assertEquals(
                UploadCopy.STATUS_PENDING,
                uploadPresentation(viewModel.uiState.value).text,
            )

            uploader.gate.complete(UploadResult.Uploaded())
            advanceUntilIdle()

            assertEquals(UploadState.UPLOADED, viewModel.uiState.value.upload)
            assertEquals("已上传", uploadPresentation(viewModel.uiState.value).text)
            assertFalse(uploadPresentation(viewModel.uiState.value).isError)
        }

    @Test
    fun aRefusalCarriesTheServerSentenceAndCanBeRetriedByHand() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeUploadStore()
            val uploader = ImmediateUploader(
                UploadResult.Refused("当前时间段不允许跑步"),
            )
            val queue = queue(uploader, store)
            val harness = viewModel(store, queue)
            val viewModel = harness.viewModel
            advanceUntilIdle()

            val run = finishARun(harness, store)
            queue.enqueue(run, context)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(UploadState.REFUSED, state.upload)
            assertEquals("当前时间段不允许跑步", state.uploadMessage)
            val presentation = uploadPresentation(state)
            assertEquals(UploadCopy.STATUS_FAILED, presentation.text)
            assertTrue(presentation.isError)
            assertTrue(presentation.showRetry)
            assertEquals(state.uploadMessage, presentation.message)

            viewModel.retryUpload()
            advanceUntilIdle()

            assertEquals("a manual retry must send the same record again", 2, uploader.calls)
        }

    private suspend fun TestScope.finishARun(harness: Harness, store: FakeUploadStore): SavedRun {
        val viewModel = harness.viewModel
        viewModel.onPermissionResult(LocationPermission.GRANTED)
        viewModel.ensureLocationUpdates()
        viewModel.startRun()
        runCurrent()
        // Two fixes inside the demo zone; the run must have a track or the queue refuses it.
        harness.source.emit(fixAt(GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02), at = 5_000))
        runCurrent()
        // 0.001° of latitude is ~111 m, past the 100 m upload bound; 0.0001° would be 11 m.
        // The second fix is 60 s later: 111 m in 5 s would be an official `type = 7` jump
        // (`Oooo00O`, pace 0.37 min/km) and the run would have no distance to upload.
        harness.source.emit(fixAt(GeoPoint(30.0010, 120.0000, CoordinateSystem.GCJ02), at = 65_000))
        runCurrent()
        // The wall clock the view model injects is 0, so the run would otherwise be 0 s long and
        // fall under the official 30 s / 100 m upload bound (and be refused before any packet).
        nowMillis = 120_000
        viewModel.finishRun()
        advanceUntilIdle()
        assertEquals(RunStatus.FINISHED, viewModel.uiState.value.status)
        return store.runs.single()
    }

    /**
     * The debug entry is not a local-only shortcut: the fabricated record reaches the real queue
     * and comes out of the uploader as the packet input, so 结束并保存 on a phone that never moved
     * exercises sign, encrypt, OBS PUT and `save/record`.
     */
    @Test
    fun emptyTrackFinishReachesTheUploaderWithTheInjectedRecord() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeUploadStore()
            val uploader = ImmediateUploader(UploadResult.Uploaded())
            val queue = queue(uploader, store)
            val harness = viewModel(store, queue) {
                UserSession(
                    token = "token",
                    uid = 42,
                    account = "20230001",
                    displayName = "同学",
                    school = "江城大学",
                    unid = "3001",
                )
            }
            val viewModel = harness.viewModel
            advanceUntilIdle()

            viewModel.startRun()
            runCurrent()
            assertEquals(0, viewModel.uiState.value.samples.size)

            viewModel.debugInjectAndFinish()
            advanceUntilIdle()

            assertEquals(1, uploader.calls)
            val input = uploader.inputs.single()
            assertEquals(8_000.0, input.distanceMeters, 0.0)
            assertEquals(673, input.samples.size)
            assertEquals(42, input.uid)
            assertEquals(3001, input.unid)
            assertTrue(store.runs.single().id.startsWith("debug-"))
            assertEquals(UploadState.UPLOADED, viewModel.uiState.value.upload)
        }

    private fun queue(uploader: RunUploader, store: FakeUploadStore): RunUploadQueue =
        RunUploadQueue(
            uploader = uploader,
            store = store,
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + mainDispatcherRule.dispatcher,
            ),
            contextFor = { context },
            clock = { 1_792_000_000_000L },
            uuid = { "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f" },
            backoffMillis = listOf(1L),
            pause = {},
        )

    private class Harness(val viewModel: RunViewModel, val source: FakeLocationSource)

    private fun viewModel(
        store: FakeUploadStore,
        queue: RunUploadQueue,
        uploadSession: () -> UserSession? = { null },
    ): Harness {
        val source = FakeLocationSource()
        val viewModel = RunViewModel(
            engine = FakeCollectorEngine(),
            trackStore = store,
            checkpointRepository = DemoPoints,
            locationProvider = DefaultLocationProvider(
                source = source,
                permissions = FakePermissionGate(LocationPermission.GRANTED),
            ),
            selectedTeacherStore = SelectedTeacherStore().apply { select(teacher) },
            nowMillis = { nowMillis },
            nowDateTime = { start },
            uploadQueue = queue,
            uploadSession = uploadSession,
        )
        return Harness(viewModel, source)
    }

    private var nowMillis = 0L

    private fun fixAt(gcj: GeoPoint, at: Long): LocationFix {
        val wgs = CoordinateTransforms.gcj02ToWgs84(gcj)
        return LocationFix(
            point = wgs,
            accuracyMeters = 8f,
            provider = "gps",
            timestampMillis = at,
            isMock = false,
            satellites = 12,
        )
    }

    private class GatedUploader : RunUploader {
        val gate = CompletableDeferred<UploadResult>()

        override suspend fun upload(input: RunReportInput): UploadResult = gate.await()
    }

    private class ImmediateUploader(private val result: UploadResult) : RunUploader {
        var calls = 0
            private set

        /** Every input the queue handed over, in order; the packet fields are read from here. */
        val inputs = mutableListOf<RunReportInput>()

        override suspend fun upload(input: RunReportInput): UploadResult {
            calls++
            inputs += input
            return result
        }
    }

    private object DemoPoints : CheckpointRepository {
        override val policy: RunPolicy? = null

        override suspend fun load(anchor: GeoPoint?): Result<RunZoneData> =
            Result.success(
                RunZoneData(
                    zone = TestGeo.zone,
                    checkpoints = TestGeo.zone.checkpoints,
                    isDemo = true,
                    policy = RunPolicy(
                        policy = RunMode.SEQUENCE.policyValue,
                        mode = RunMode.SEQUENCE,
                        minDistanceMeters = 2_000,
                        areas = emptyList(),
                    ),
                ),
            )
    }

    private class FakeUploadStore : RunTrackStore, RunUploadStateStore {
        private val signal = MutableStateFlow(0)
        override val changes: StateFlow<Int> = signal.asStateFlow()
        val runs = mutableListOf<SavedRun>()

        override fun read(): List<SavedRun> = runs.toList()

        override fun append(run: SavedRun): List<SavedRun> {
            runs += run
            signal.value += 1
            return runs.toList()
        }

        override fun clear() {
            runs.clear()
            signal.value += 1
        }

        override fun readRun(id: String): SavedRun? = runs.firstOrNull { it.id == id }

        override fun replace(run: SavedRun): SavedRun? {
            val index = runs.indexOfFirst { it.id == run.id }
            if (index >= 0) runs[index] = run else runs += run
            return run
        }
    }
}
