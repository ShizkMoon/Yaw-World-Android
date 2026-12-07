package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.RunUploadStateStore
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue's contract: one uuid per run, retries only on transport failure, a capped schedule,
 * and a row left readable for the UI after the schedule is spent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunUploadQueueTest {
    private val start = 1_792_000_000_000L
    private val context = UploadContext(uid = 42, unid = 3001, selDistance = 1_500, policy = 1)
    private val uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"

    private fun run(
        id: String = "run-1",
        samples: List<TrackSample> = defaultSamples(),
    ) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
        durationMillis = 930_000,
        distanceMeters = 1_600,
        checkpointsPassed = 1,
        checkpointsTotal = 2,
        coachName = "王红娟",
        zoneName = "江城大学",
        samples = samples,
        totalSteps = 1_700,
        unid = 3001,
        runAreaId = 88,
    )

    private fun defaultSamples() = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
        TrackSample(GeoPoint(30.501, 114.402, CoordinateSystem.GCJ02), start + 930_000L, 5f),
    )

    private fun queue(
        uploader: RunUploader,
        store: RunUploadStateStore,
        delays: MutableList<Long> = mutableListOf(),
        contextFor: (SavedRun) -> UploadContext? = { context },
        uuidProvider: () -> String = { uuid },
        addressFor: suspend (SavedRun) -> String = { "" },
        scope: kotlinx.coroutines.CoroutineScope,
    ) = RunUploadQueue(
        uploader = uploader,
        store = store,
        scope = scope,
        contextFor = contextFor,
        addressFor = addressFor,
        clock = { start + 930_000L },
        uuid = uuidProvider,
        pause = { delays += it },
    )

    @Test
    fun aRunWithNoTrackIsNeverQueuedAndNothingIsInvented() = runTest {
        val uploader = FakeUploader()
        val store = FakeStore()
        val queue = queue(uploader, store, scope = this)

        queue.enqueue(run(samples = emptyList()), context)
        advanceUntilIdle()

        assertEquals(0, uploader.reports.size)
        assertTrue(store.runs.isEmpty())
        assertNull(queue.taskOf("run-1"))
    }

    /**
     * `SportRecord.unauthorized` 是 `UploadContext` 上的设备事实（`OooOo.java:448`），队列构包
     * 时必须把它带进 [RunReport]；漏传就退回 0，正文与签名会一起撒谎。
     */
    @Test
    fun thePermissionVerdictReachesTheBuiltPacket() = runTest {
        val uploader = FakeUploader()
        val queue = queue(uploader, FakeStore(), scope = this)

        queue.enqueue(run(), context.copy(unauthorized = 1))
        advanceUntilIdle()

        assertEquals(1, uploader.reports.single().reportInput?.get("unauthorized")?.asInt)
    }

    /**
     * `SportRecord.address` 是逆地理现算的（官方在定位回调里算一次），队列构包时必须带上它，
     * 且一次入队只算一次：重试链里重复算等于把退避时间花在同一个不可能变的字符串上。
     */
    @Test
    fun theReverseGeocodedAddressReachesThePacketOncePerRunNotPerAttempt() = runTest {
        val uploader = FakeUploader(
            results = mutableListOf(UploadResult.Failed("offline"), UploadResult.Uploaded()),
        )
        var calls = 0
        val queue = queue(
            uploader,
            FakeStore(),
            addressFor = {
                calls++
                "广东省深圳市南山区"
            },
            scope = this,
        )

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals(2, uploader.reports.size)
        assertTrue(uploader.reports.all { it.reportInput?.get("address")?.asString == "广东省深圳市南山区" })
        assertEquals("两次尝试只逆地理一次", 1, calls)
    }

    @Test
    fun aFailingReverseGeocodeUploadsTheOfficialEmptyAddressInstead() = runTest {
        val uploader = FakeUploader()
        val queue = queue(
            uploader,
            FakeStore(),
            addressFor = { throw java.io.IOException("no route to host") },
            scope = this,
        )

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals("", uploader.reports.single().reportInput?.get("address")?.asString)
        assertEquals(UploadState.UPLOADED, queue.taskOf("run-1")?.state)
    }

    @Test
    fun theSnapshotIsOnDiskBeforeTheFirstRequestAndTheUuidIsReused() = runTest {
        val uploader = FakeUploader(
            results = mutableListOf(UploadResult.Failed("offline"), UploadResult.Uploaded()),
        )
        val store = FakeStore()
        var minted = 0
        val queue = queue(
            uploader,
            store,
            uuidProvider = { "uuid-${++minted}" },
            scope = this,
        )

        queue.enqueue(run(), context)
        // Enqueue persists the key before the coroutine is allowed to make a request.
        assertNotNull(store.readRun("run-1")?.upload)
        advanceUntilIdle()

        assertEquals(2, uploader.reports.size)
        assertEquals(1, minted)
        val uuidOf = { report: RunReport -> report.reportInput?.get("uuid")?.asString }
        assertEquals("uuid-1", uuidOf(uploader.reports.first()))
        assertTrue(uploader.reports.all { uuidOf(it) == "uuid-1" })
        assertEquals(uuidOf(uploader.reports[0]), uuidOf(uploader.reports[1]))
        assertEquals("uuid-1", store.readRun("run-1")?.upload?.uuid)
        assertEquals(UploadState.UPLOADED, queue.taskOf("run-1")?.state)
    }

    @Test
    fun aRefusedRunIsNeverRetried() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Refused("当前时间段不允许跑步")))
        val store = FakeStore()
        val delays = mutableListOf<Long>()
        val queue = queue(uploader, store, delays = delays, scope = this)

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals(1, uploader.reports.size)
        assertTrue(delays.isEmpty())
        assertEquals(UploadState.REFUSED, store.readRun("run-1")?.upload?.state)
        assertEquals("当前时间段不允许跑步", queue.taskOf("run-1")?.message)
    }

    /**
     * The 2026-11-01 field run: `save/record` answered `-10000 成绩上传失败，服务器开小差，成绩已保存
     * 至本地，请稍后继续上传`, i.e. "try again later", and the queue parked it as `REFUSED` after one
     * attempt. The sentence is the contract: it goes on the backoff schedule.
     */
    @Test
    fun aRefusalThatAsksToRetryLaterFollowsTheBackoffSchedule() = runTest {
        val uploader = FakeUploader(
            mutableListOf(UploadResult.Refused(SERVER_BUSY, subject = "save/record error=-10000", retryable = true)),
        )
        val store = FakeStore()
        val delays = mutableListOf<Long>()
        val queue = queue(uploader, store, delays = delays, scope = this)

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals(RunUploadQueue.DEFAULT_BACKOFF_MILLIS, delays)
        assertEquals(6, uploader.reports.size)
        val row = store.readRun("run-1")!!
        // Still PENDING, so a process that dies mid-backoff re-sends on the next launch.
        assertEquals(UploadState.PENDING, row.upload?.state)
        assertEquals(SERVER_BUSY, row.upload?.message)
        val task = queue.taskOf("run-1")!!
        assertTrue(task.exhausted)
        assertNull(task.nextAttemptAtMillis)
    }

    @Test
    fun aServerRefusalThatLandsStopsTheBackoff() = runTest {
        val uploader = FakeUploader(
            mutableListOf(
                UploadResult.Refused(SERVER_BUSY, subject = "save/record error=-10000", retryable = true),
                UploadResult.Uploaded(),
            ),
        )
        val store = FakeStore()
        val queue = queue(uploader, store, scope = this)

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals(2, uploader.reports.size)
        assertEquals(UploadState.UPLOADED, store.readRun("run-1")?.upload?.state)
    }

    @Test
    fun anUploadedRunIsTerminalAndASecondEnqueueDoesNothing() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore()
        val queue = queue(uploader, store, scope = this)
        val run = run()

        queue.enqueue(run, context)
        advanceUntilIdle()
        queue.enqueue(run, context)
        advanceUntilIdle()

        assertEquals(1, uploader.reports.size)
    }

    @Test
    fun twoEnqueuesOfTheSameRunShareOneJob() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore()
        val queue = queue(uploader, store, scope = this)
        val run = run()

        queue.enqueue(run, context)
        queue.enqueue(run, context)
        advanceUntilIdle()

        assertEquals(1, uploader.reports.size)
        assertEquals(1, store.runs.size)
    }

    @Test
    fun transportFailuresFollowTheCappedScheduleThenStopPending() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Failed("网络中断")))
        val store = FakeStore()
        val delays = mutableListOf<Long>()
        val queue = queue(uploader, store, delays = delays, scope = this)

        queue.enqueue(run(), context)
        advanceUntilIdle()

        assertEquals(RunUploadQueue.DEFAULT_BACKOFF_MILLIS, delays)
        // One immediate attempt plus one after each of the five waits.
        assertEquals(6, uploader.reports.size)
        val row = store.readRun("run-1")!!
        assertEquals(UploadState.PENDING, row.upload?.state)
        assertEquals("网络中断", row.upload?.message)
        val task = queue.taskOf("run-1")!!
        assertEquals(6, task.attempt)
        assertTrue(task.exhausted)
        assertNull(task.nextAttemptAtMillis)
    }

    @Test
    fun aPendingRowCanBeRetriedAfterTheScheduleIsSpent() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Failed("网络中断")))
        val store = FakeStore()
        val first = queue(uploader, store, scope = this)

        first.enqueue(run(), context)
        advanceUntilIdle()
        assertEquals(6, uploader.reports.size)

        // A fresh queue stands in for the process that owns the row after a restart.
        val second = queue(uploader, store, scope = this)
        second.retry("run-1")
        advanceUntilIdle()

        assertEquals(12, uploader.reports.size)
        assertEquals(uuid, uploader.reports.last().reportInput?.get("uuid")?.asString)
        assertEquals(uuid, store.readRun("run-1")?.upload?.uuid)
    }

    @Test
    fun retryIgnoresATerminalRow() = runTest {
        val uploader = FakeUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore()
        val queue = queue(uploader, store, scope = this)
        queue.enqueue(run(), context)
        advanceUntilIdle()

        queue.retry("run-1")
        advanceUntilIdle()

        assertEquals(1, uploader.reports.size)
    }

    @Test
    fun retryWithAContextMintedForThisTapStartsARowThatNoSessionCanRebuild() = runTest {
        // What the 跑步记录 row does: the stored row is PENDING but its own snapshot's rule values
        // are all a restart would need, so the button passes the context explicitly instead of
        // relying on `contextFor` (which returns null for a row without a snapshot).
        val pending = run().copy(
            upload = RunUploadSnapshot(
                uuid = uuid,
                state = UploadState.PENDING,
                startedAtEpochMillis = start,
                stoppedAtEpochMillis = start + 930_000L,
                selDistance = 1_500,
                policy = 1,
                teacherName = "王红娟",
            ),
        )
        val uploader = FakeUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore(listOf(pending))
        val queue = queue(uploader, store, contextFor = { null }, scope = this)

        queue.retry("run-1", force = true, context = context)
        advanceUntilIdle()

        assertEquals(1, uploader.reports.size)
        assertEquals(uuid, uploader.reports.single().reportInput?.get("uuid")?.asString)
        assertEquals(UploadState.UPLOADED, store.readRun("run-1")?.upload?.state)
    }

    /**
     * The 2026-11-01 field run (289 m / 27 s / 0 of 5 checkpoints) is a run the official client
     * abandons locally: `OutdoorRunViewModel.finishRun` gives up on `mTotalTime <= 30 || mTotalDis
     * < 100.0` before it builds anything. Our queue must not invent a snapshot for one, and must
     * not send one an older build already enqueued.
     */
    @Test
    fun aRunBelowTheOfficialBoundIsNeverSent() = runTest {
        val short = run().copy(durationMillis = 27_000, distanceMeters = 289)

        // Never attempted: no snapshot is minted and nothing reaches the uploader.
        val firstUploader = FakeUploader()
        val firstStore = FakeStore()
        queue(firstUploader, firstStore, scope = this).enqueue(short, context)
        advanceUntilIdle()

        assertEquals(0, firstUploader.reports.size)
        assertTrue(firstStore.runs.isEmpty())

        // Already enqueued by an older build: a hand retry still sends nothing, and the row ends
        // REFUSED so the list stops offering the button.
        val queued = short.copy(
            upload = RunUploadSnapshot(
                uuid = uuid,
                state = UploadState.PENDING,
                startedAtEpochMillis = start,
                stoppedAtEpochMillis = start + 27_000L,
                selDistance = 1_500,
                policy = 1,
            ),
        )
        val secondUploader = FakeUploader()
        val secondStore = FakeStore(listOf(queued))
        val second = queue(secondUploader, secondStore, scope = this)
        second.retry("run-1", force = true, context = context)
        advanceUntilIdle()

        assertEquals(0, secondUploader.reports.size)
        assertEquals(UploadState.REFUSED, secondStore.readRun("run-1")?.upload?.state)
        assertNull(secondStore.readRun("run-1")?.upload?.message)
    }

    private class FakeUploader(
        private val results: MutableList<UploadResult> = mutableListOf(UploadResult.Uploaded()),
    ) : RunUploader {
        val reports = mutableListOf<RunReport>()

        override suspend fun upload(report: RunReport): UploadResult {
            reports += report
            return if (results.size > 1) results.removeAt(0) else results.first()
        }
    }

    private companion object {
        const val SERVER_BUSY = "成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传"
    }

    private class FakeStore(initial: List<SavedRun> = emptyList()) : RunUploadStateStore {
        val runs = initial.toMutableList()

        override fun readRun(id: String): SavedRun? = runs.firstOrNull { it.id == id }

        override fun replace(run: SavedRun): SavedRun {
            val index = runs.indexOfFirst { it.id == run.id }
            if (index >= 0) runs[index] = run else runs += run
            return run
        }
    }

}
