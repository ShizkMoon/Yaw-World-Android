package com.campusrun.client.ui.record

import com.campusrun.client.MainDispatcherRule
import com.campusrun.client.data.location.CachedRunZone
import com.campusrun.client.data.location.CheckpointRepository
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.RunZoneCache
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.location.SchoolNotPublishedException
import com.campusrun.client.data.location.SchoolRoads
import com.campusrun.client.data.location.SchoolRoadsRepository
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.RunPolicy
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.run.track.RunUploadStateStore
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.data.run.upload.RunReportInput
import com.campusrun.client.data.run.upload.RunUploadQueue
import com.campusrun.client.data.run.upload.RunUploader
import com.campusrun.client.data.run.upload.UploadResult
import com.campusrun.client.data.session.UserSession
import com.campusrun.client.data.teacher.SelectedTeacherStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.campusrun.client.data.location.TestGeo

/**
 * The record page's plan → record plumbing: what it reads the run area from, what it does with the
 * taps, and which of the two generators every outcome ends up going through.
 *
 * The generators' own shape is covered by `TrackFabricatorTest`; here the fabricated numbers are
 * only read as "a full-length record came back", and the core is fed canned `samples` answers
 * because the real core is a .so the JVM test cannot load — which is exactly the branch the page
 * has to survive.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordGenViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now = 1_760_000_000_000L
    private val eightKilometresAtSeven = 8_000 to 3_360L

    // ---- run area ---------------------------------------------------------

    @Test
    fun aStoredRunAreaIsPaintedWithoutAskingTheServer() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val points = FakePoints(Result.success(zoneData()))
            val cache = FakeZoneCache(listOf(CachedRunZone(savedAtMillis = now, zone = zoneData())))
            val viewModel = viewModel(points = points, cache = cache)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(0, points.loads)
            assertEquals(TestGeo.zone.name, state.zoneName)
            assertEquals(2, state.checkpoints.size)
            assertEquals(listOf(1, 2), state.checkpoints.map { it.order })
            assertTrue(state.fences.single().size >= 3)
            assertFalse(state.loading)
            assertTrue(state.canGenerate)
        }

    @Test
    fun anEmptyCacheAsksTheRepositoryOnceAndKeepsItsAnswer() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val points = FakePoints(Result.success(zoneData()))
            val viewModel = viewModel(points = points, cache = FakeZoneCache(emptyList()))
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
            assertNull(viewModel.uiState.value.loadError)
        }

    @Test
    fun aFailedLoadKeepsWhatTheCacheAlreadyShowed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // The repository is only asked when 重新加载 forces it, and then it fails.
            val points = FakePoints(Result.failure(IllegalStateException("校园区接口超时")))
            val cache = FakeZoneCache(listOf(CachedRunZone(savedAtMillis = now, zone = zoneData())))
            val viewModel = viewModel(points = points, cache = cache)
            advanceUntilIdle()

            viewModel.loadZone(force = true)
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertEquals("校园区接口超时", viewModel.uiState.value.loadError)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
        }

    @Test
    fun thePageAsksForTheRunAreaOnceHoweverOftenItIsComposed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val points = FakePoints(Result.success(zoneData()))
            val viewModel = viewModel(points = points, cache = FakeZoneCache(emptyList()))
            advanceUntilIdle()
            assertEquals(1, points.loads)

            // A second entry into 记录, a rotation, a recomposition: all of them call ensureZone.
            viewModel.ensureZone()
            viewModel.ensureZone()
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
        }

    @Test
    fun aFailedLoadIsNotRetriedByTheNextComposition() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // A failed load already spent its point request; re-asking on every entry would spend
            // the whole quota. Only 重新加载 does that.
            val points = FakePoints(Result.failure(IllegalStateException("校园区接口超时")))
            val viewModel = viewModel(points = points, cache = FakeZoneCache(emptyList()))
            advanceUntilIdle()

            viewModel.ensureZone()
            advanceUntilIdle()

            assertEquals(1, points.loads)
        }

    // ---- picking ----------------------------------------------------------

    @Test
    fun tapsAccumulateAndUndoRemovesOnlyTheLastOne() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            viewModel.addWaypoint(GeoPoint(30.0040, 120.0040))
            viewModel.addWaypoint(GeoPoint(30.0060, 120.0060))
            viewModel.addWaypoint(GeoPoint(30.0020, 120.0080))
            assertEquals(3, viewModel.uiState.value.waypoints.size)

            viewModel.undoWaypoint()
            assertEquals(2, viewModel.uiState.value.waypoints.size)
            assertEquals(30.0060, viewModel.uiState.value.waypoints.last().latitude, 1e-9)

            viewModel.clearWaypoints()
            assertTrue(viewModel.uiState.value.waypoints.isEmpty())
        }

    @Test
    fun aTapOutsideTheFenceIsRefusedAndOneInsideIsKept() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // 30.05 / 120.05 is a kilometre off the demo square's corner.
            viewModel.addWaypoint(GeoPoint(30.0500, 120.0500, CoordinateSystem.GCJ02))
            assertTrue(viewModel.uiState.value.waypoints.isEmpty())
            assertEquals(RecordGenViewModel.OUTSIDE_FENCE, viewModel.uiState.value.message)

            viewModel.addWaypoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertEquals(1, viewModel.uiState.value.waypoints.size)
            assertNull(viewModel.uiState.value.message)
        }

    // ---- generating (preview) ---------------------------------------------

    @Test
    fun generatingDrawsTheTrackAndWritesNothing() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeTrackStore()
            val viewModel = viewModel(store = store, generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(RecordGenPhase.PREVIEWED, state.phase)
            assertTrue(state.canUpload)
            // The one thing 生成 must not do: the store is untouched until 上传.
            assertTrue(store.runs.isEmpty())
            assertNull(state.runId)
            assertNull(state.uploadState)

            val preview = state.preview!!
            assertEquals(RecordGenViewModel.SOURCE_CORE, preview.source)
            assertEquals(3, preview.track.size)
            assertEquals(3_360L, preview.durationSeconds)
            // The previewed length is the fixes' own, not the form's 8 km: these three canned
            // fixes are ~294 m apart, and that is the number the saved row will carry.
            val recorded = parseTrackSamples(CORE_SAMPLES)
                .zipWithNext { a, b -> GeoMath.distanceMeters(a.point, b.point) }
                .sum()
            assertEquals(recorded.roundToInt(), preview.distanceMeters)
            assertNotEquals(eightKilometresAtSeven.first, preview.distanceMeters)
            assertEquals(30.0010, preview.track.first().latitude, 1e-9)
            assertEquals(30.0030, preview.track.last().latitude, 1e-9)
        }

    @Test
    fun aSecondGenerateReRollsTheRouteInsteadOfUploadingTheFirst() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeTrackStore()
            val viewModel = viewModel(
                store = store,
                generate = { throw UnsatisfiedLinkError("genRunTrack") },
            )
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            val first = viewModel.uiState.value.preview!!
            viewModel.generate()
            advanceUntilIdle()
            val second = viewModel.uiState.value.preview!!

            // Two taps on the same form are two different routes: the plan's clock moves back one
            // second per tap, and the fabricator seeds from it.
            assertNotEquals(first.track, second.track)
            assertEquals(first.durationSeconds, second.durationSeconds)
            // Still nothing written: re-rolling is free.
            assertTrue(store.runs.isEmpty())
        }

    @Test
    fun changingThePlanDropsThePreviewSoUploadCannotSendTheOldRoute() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeTrackStore()
            val viewModel = viewModel(store = store, generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canUpload)

            viewModel.setDistanceKm(5f)

            val state = viewModel.uiState.value
            assertEquals(RecordGenPhase.IDLE, state.phase)
            assertNull(state.preview)
            assertFalse(state.canUpload)
            viewModel.upload()
            advanceUntilIdle()
            assertTrue(store.runs.isEmpty())
        }

    @Test
    fun aPickedPointAlsoInvalidatesThePreview() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canUpload)

            viewModel.addWaypoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            assertEquals(RecordGenPhase.IDLE, viewModel.uiState.value.phase)
            assertNull(viewModel.uiState.value.preview)
        }

    @Test
    fun aCoreThatIsNotInTheApkFallsBackToTheFabricator() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(generate = { throw UnsatisfiedLinkError("genRunTrack") })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(RecordGenPhase.PREVIEWED, state.phase)
            val preview = state.preview!!
            // The preview names the fallback, because on this page that is what a person checking
            // a route needs to know before uploading it.
            assertEquals(RecordGenViewModel.SOURCE_KOTLIN, preview.source)
            // 5 s fixes over the whole run clock, the same count the Kotlin walk has always made.
            assertEquals(673, preview.track.size)
        }

    @Test
    fun aPlanTheCoreRefusesAlsoFallsBackToTheFabricator() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(
                generate = { """{"error":"polygon has fewer than 3 vertices"}""" },
            )
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()

            assertEquals(RecordGenPhase.PREVIEWED, viewModel.uiState.value.phase)
            assertEquals(673, viewModel.uiState.value.preview!!.track.size)
        }

    @Test
    fun aCoreAnswerThatCoversADifferentClockFallsBackToTheFabricator() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // Three fixes 10 s apart against a 56-minute plan. The saved row would carry a duration
            // the fixes never covered, so the answer is treated as a refused plan.
            val viewModel = viewModel(generate = { TEN_SECOND_CORE_ANSWER })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(RecordGenPhase.PREVIEWED, state.phase)
            val preview = state.preview!!
            assertEquals(RecordGenViewModel.SOURCE_KOTLIN, preview.source)
            assertEquals(673, preview.track.size)
        }

    @Test
    fun theFabricatedWalkCoversEveryCheckpointAndEveryPickedPoint() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(generate = { throw UnsatisfiedLinkError("genRunTrack") })
            advanceUntilIdle()

            val from = GeoPoint(30.0020, 120.0070, CoordinateSystem.GCJ02)
            val to = GeoPoint(30.0080, 120.0030, CoordinateSystem.GCJ02)
            viewModel.addWaypoint(from)
            viewModel.addWaypoint(to)
            viewModel.generate()
            advanceUntilIdle()

            // The saved row marks all four points visited, so all four must be on the drawn route.
            // The fence corners are 150 m inside these, which is what tells the two walks apart.
            val drawn = viewModel.uiState.value.preview!!.track
            val route = TestGeo.zone.checkpoints.map { it.gcj02 } + listOf(from, to)
            route.forEach { vertex ->
                val nearest = drawn.minOf { GeoMath.distanceMeters(it, vertex) }
                assertTrue("vertex=$vertex nearest=%.1f m".format(nearest), nearest <= 10.0)
            }
        }

    @Test
    fun aLengthNoRunnerCanChooseIsClampedIntoTheUploadGate() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            viewModel.setDistanceKm(0.01f)
            viewModel.setPaceSecondsPerKm(30)
            val state = viewModel.uiState.value

            assertEquals(RecordGenViewModel.MIN_DISTANCE_KM, state.distanceKm, 1e-6f)
            assertEquals(RecordGenViewModel.MIN_PACE_SECONDS, state.paceSecondsPerKm)
            // 0.5 km at 3'30"/km: 105 s and 500 m, above the queue's 30 s / 100 m gate.
            assertEquals(105L, state.durationSeconds)
            assertTrue(state.distanceMeters >= 100)
        }

    // ---- uploading the preview --------------------------------------------

    @Test
    fun uploadingSavesExactlyThePreviewedTrack() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeTrackStore()
            val viewModel = viewModel(store = store, generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            val preview = viewModel.uiState.value.preview!!
            viewModel.upload()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(RecordGenPhase.SAVED, state.phase)
            // The committed route is the one that was on the map, and it is no longer a preview:
            // there is nothing left for 上传 to send until the next 生成.
            assertNull(state.preview)
            assertFalse(state.canUpload)

            val run = store.runs.single()
            assertEquals("gen-${now - eightKilometresAtSeven.second * 1_000}", run.id)
            assertEquals("gen-${now - eightKilometresAtSeven.second * 1_000}", state.runId)
            assertEquals(preview.distanceMeters, run.distanceMeters)
            assertEquals(preview.track.size, run.samples.size)
            assertEquals(preview.track.map { it.latitude }, run.samples.map { it.point.latitude })
            // 真机的行类型里有 -1（被拒）、2（0.87% 那种零星行）与 3（出了围栏的整段），生成器也掺入。
            assertTrue(run.samples.all { it.rowType in setOf(-1, 0, 2, 3, 5, 6) })
            assertTrue(run.samples.first().point.isValid)
            assertEquals(3_360_000L, run.durationMillis)
            assertEquals(now - 3_360_000L, run.startedAtEpochMillis)
            assertEquals(now, run.stoppedAtEpochMillis)
            assertTrue(run.complete)
            assertEquals(5, run.samples.first().rowType)
            assertEquals(6, run.samples.last().rowType)
            // Every mandatory point was visited, in the server's order.
            assertEquals(2, run.fivePoints.size)
            assertEquals(2, run.checkpointsPassed)
            assertEquals(2, run.checkpointsTotal)
            assertEquals(listOf(0, 1), run.fivePoints.map { it.position })
            assertTrue(run.fivePoints.all { it.passed })
            assertEquals(listOf(11, 12), run.fivePoints.map { it.id })
            // Three fixes spread over the whole run clock, one row per 10-second window of it.
            assertEquals(336, run.stepsPerTenSec.size)
            assertEquals(336, run.speedPerTenSec.size)
            assertEquals(run.stepsPerTenSec.sumOf { it.stepsNum }, run.totalSteps)
        }

    @Test
    fun uploadBeforeGenerateDoesNothing() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeTrackStore()
            val viewModel = viewModel(store = store, generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.upload()
            advanceUntilIdle()

            assertTrue(store.runs.isEmpty())
            assertEquals(RecordGenPhase.IDLE, viewModel.uiState.value.phase)
        }

    @Test
    fun withoutASessionTheRecordIsSavedAndNothingIsQueued() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeStoreWithUploads()
            val uploader = GatedUploader()
            val queue = queue(uploader, store)
            val viewModel = viewModel(store = store, queue = queue, generate = { CORE_SAMPLES })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            advanceUntilIdle()

            assertEquals(RecordGenPhase.SAVED, viewModel.uiState.value.phase)
            assertEquals("没有登录会话，记录只落盘", viewModel.uiState.value.message)
            assertNull(viewModel.uiState.value.uploadState)
            assertNull(queue.taskOf(store.runs.single().id))
            assertEquals(0, uploader.calls)
        }

    @Test
    fun aQueuedRecordIsReportedFromTheQueueAndNotFromTheTap() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = FakeStoreWithUploads()
            val uploader = GatedUploader()
            val queue = queue(uploader, store)
            val viewModel = viewModel(
                store = store,
                queue = queue,
                session = session(),
                generate = { CORE_SAMPLES },
            )
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            advanceUntilIdle()

            val run = store.runs.single()
            assertEquals("已落盘并进入上传队列", viewModel.uiState.value.message)
            assertEquals(UploadState.PENDING, viewModel.uiState.value.uploadState)
            assertEquals(1, uploader.calls)
            // The snapshot is on disk before the request: that is the queue's own contract.
            assertEquals(UploadState.PENDING, store.readRun(run.id)?.upload?.state)
            assertEquals(3001, run.unid)

            uploader.gate.complete(UploadResult.Uploaded())
            advanceUntilIdle()

            assertEquals(UploadState.UPLOADED, viewModel.uiState.value.uploadState)
        }

    // ---- fixtures ---------------------------------------------------------

    private fun zoneData(): RunZoneData = RunZoneData(
        zone = TestGeo.zone,
        checkpoints = TestGeo.zone.checkpoints,
        isDemo = false,
        policy = RunPolicy(
            policy = RunMode.SEQUENCE.policyValue,
            mode = RunMode.SEQUENCE,
            minDistanceMeters = 2_000,
            minRunTimeSeconds = 600,
            timeIntervalSeconds = 10,
            areas = emptyList(),
        ),
    )

    private fun session() = UserSession(
        token = "t",
        uid = 42,
        account = "13800000000",
        displayName = "跑者",
        school = "江城大学",
        unid = "3001",
    )

    private fun viewModel(
        store: RunTrackStore = FakeTrackStore(),
        points: FakePoints = FakePoints(Result.success(zoneData())),
        cache: RunZoneCache? = null,
        queue: RunUploadQueue? = null,
        session: UserSession? = null,
        generate: (String) -> String = { error("the core must not be called") },
        school: String? = null,
        schoolRoads: FakeSchoolRoads? = null,
    ) = RecordGenViewModel(
        trackStore = store,
        checkpointRepository = points,
        selectedTeacherStore = SelectedTeacherStore(),
        zoneCache = cache,
        uploadQueue = queue,
        uploadSession = { session },
        uploadUnauthorized = { 0 },
        locationAnchor = { null },
        school = { school },
        schoolRoadsRepository = schoolRoads,
        nowMillis = { now },
        computeDispatcher = mainDispatcherRule.dispatcher,
        generateTrack = generate,
        // What `RecordGenScreen`'s LaunchedEffect does on the page's first composition.
    ).also {
        it.ensureZone()
        it.ensureSchoolRoads()
    }

    // ---- school road network ---------------------------------------------

    @Test
    fun theSchoolNetworkLoadsForTheSignedInSchool() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(Result.success(sampleSchoolRoads()))
            val viewModel = viewModel(school = "Demo University Main Campus", schoolRoads = roads)
            advanceUntilIdle()

            assertEquals(listOf("Demo University Main Campus"), roads.requests)
            val state = viewModel.uiState.value
            assertEquals("GDPU ZS", state.schoolRoads?.label)
            assertFalse(state.schoolRoadsLoading)
            assertNull(state.schoolRoadsError)
        }

    @Test
    fun aBlankSchoolIsHandedToTheRepositoryWhichExplainsTheGap() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // The page does not second-guess the source: a debug build's on-device document applies
            // even with no school, so the repository is the one that decides.
            val roads = FakeSchoolRoads(
                Result.failure(IllegalStateException("个人信息里没有学校，拿不到校内路网")),
            )
            val viewModel = viewModel(school = null, schoolRoads = roads)
            advanceUntilIdle()

            assertEquals(listOf(""), roads.requests)
            val state = viewModel.uiState.value
            assertNull(state.schoolRoads)
            assertFalse(state.schoolRoadsLoading)
            assertTrue(
                "the page must explain the gap: ${state.schoolRoadsError}",
                state.schoolRoadsError!!.contains("学校"),
            )
        }

    @Test
    fun anUnpublishedSchoolKeepsThePageWorkingAndSaysWhy() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(
                Result.failure(SchoolNotPublishedException("abc")),
            )
            val viewModel = viewModel(school = "不存在大学", schoolRoads = roads)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull(state.schoolRoads)
            assertFalse(state.schoolRoadsLoading)
            assertTrue(state.schoolRoadsError!!.contains("校内路网"))
            // The run area is unaffected: one failing source must not take the other with it.
            assertFalse(state.loading)
            assertTrue(state.canGenerate)
        }

    @Test
    fun theNetworkIsAskedForOnceUnlessForced() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(Result.success(sampleSchoolRoads()))
            val viewModel = viewModel(school = "Demo University Main Campus", schoolRoads = roads)
            advanceUntilIdle()
            assertEquals(1, roads.requests.size)

            // A recomposition calls `ensureSchoolRoads` again; the latch absorbs it.
            viewModel.ensureSchoolRoads()
            advanceUntilIdle()
            assertEquals(1, roads.requests.size)

            // 「重新加载路网」 is the only thing that asks again, and it asks with force.
            viewModel.loadSchoolRoads(force = true)
            advanceUntilIdle()
            assertEquals(2, roads.requests.size)
            assertEquals(listOf(false, true), roads.forces)
        }

    private fun sampleSchoolRoads(): SchoolRoads = SchoolRoads(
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
    )

    private class FakeSchoolRoads(private val result: Result<SchoolRoads>) : SchoolRoadsRepository {
        val requests = mutableListOf<String>()
        val forces = mutableListOf<Boolean>()

        override suspend fun load(school: String, force: Boolean): Result<SchoolRoads> {
            requests += school
            forces += force
            return result
        }
    }

    private fun queue(uploader: RunUploader, store: FakeStoreWithUploads): RunUploadQueue =
        RunUploadQueue(
            uploader = uploader,
            store = store,
            scope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher),
            contextFor = { null },
            clock = { now },
            uuid = { "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f" },
            backoffMillis = listOf(1L),
            pause = {},
        )

    private class FakePoints(private val data: Result<RunZoneData>) : CheckpointRepository {
        var loads = 0
            private set

        override val policy: RunPolicy? = null

        override suspend fun load(anchor: GeoPoint?): Result<RunZoneData> {
            loads++
            return data
        }
    }

    private class FakeZoneCache(private val entries: List<CachedRunZone>) : RunZoneCache {
        override suspend fun read(): List<CachedRunZone> = entries

        override suspend fun write(entry: CachedRunZone) = Unit

        override suspend fun clear() = Unit
    }

    private open class FakeTrackStore : RunTrackStore {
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
        }
    }

    private class FakeStoreWithUploads : FakeTrackStore(), RunUploadStateStore {
        override fun readRun(id: String): SavedRun? = runs.firstOrNull { it.id == id }

        override fun replace(run: SavedRun): SavedRun? {
            val index = runs.indexOfFirst { it.id == run.id }
            if (index >= 0) runs[index] = run else runs += run
            return run
        }
    }

    private class GatedUploader : RunUploader {
        val gate = CompletableDeferred<UploadResult>()
        var calls = 0
            private set

        override suspend fun upload(input: RunReportInput): UploadResult {
            calls++
            return gate.await()
        }
    }

    private companion object {
        /**
         * Three fixes as `NativeCore.genRunTrack` words them: start/valid/finish, already inside the
         * demo square, spanning the 56-minute clock the page plans (8 km at 7'00"/km). A core answer
         * whose span disagrees with that clock is rejected as a broken plan, so the canned answer
         * has to cover it.
         */
        const val CORE_SAMPLES = """
            {"samples":[
              {"lat":30.0010,"lng":120.0010,"alt":16.4,"acc":6.2,"speed":2.4,"sats":15,"type":5,"t":1759996640000},
              {"lat":30.0020,"lng":120.0020,"alt":16.1,"acc":7.8,"speed":2.3,"sats":11,"type":0,"t":1759998320000},
              {"lat":30.0030,"lng":120.0030,"alt":16.7,"acc":5.9,"speed":2.5,"sats":12,"type":6,"t":1760000000000}
            ]}
        """

        /** The same three fixes 5 s apart: a span the 56-minute plan cannot accept. */
        const val TEN_SECOND_CORE_ANSWER = """
            {"samples":[
              {"lat":30.0010,"lng":120.0010,"alt":16.4,"acc":6.2,"speed":2.4,"sats":15,"type":5,"t":1759996640000},
              {"lat":30.0020,"lng":120.0020,"alt":16.1,"acc":7.8,"speed":2.3,"sats":11,"type":0,"t":1759996645000},
              {"lat":30.0030,"lng":120.0030,"alt":16.7,"acc":5.9,"speed":2.5,"sats":12,"type":6,"t":1759996650000}
            ]}
        """
    }
}
