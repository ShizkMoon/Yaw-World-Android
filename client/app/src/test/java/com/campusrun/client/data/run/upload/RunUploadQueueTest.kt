package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.RunUploadStateStore
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.UploadState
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
        scope: kotlinx.coroutines.CoroutineScope,
    ) = RunUploadQueue(
        uploader = uploader,
        store = store,
        scope = scope,
        contextFor = contextFor,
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

        assertEquals(0, uploader.inputs.size)
        assertTrue(store.runs.isEmpty())
        assertNull(queue.taskOf("run-1"))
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

        assertEquals(2, uploader.inputs.size)
        assertEquals(1, minted)
        assertEquals("uuid-1", uploader.inputs.first().uuid)
        assertTrue(uploader.inputs.all { it.uuid == "uuid-1" })
        assertEquals(uploader.inputs[0].uuid, uploader.inputs[1].uuid)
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

        assertEquals(1, uploader.inputs.size)
        assertTrue(delays.isEmpty())
        assertEquals(UploadState.REFUSED, store.readRun("run-1")?.upload?.state)
        assertEquals("当前时间段不允许跑步", queue.taskOf("run-1")?.message)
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

        assertEquals(1, uploader.inputs.size)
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

        assertEquals(1, uploader.inputs.size)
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
        assertEquals(6, uploader.inputs.size)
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
        assertEquals(6, uploader.inputs.size)

        // A fresh queue stands in for the process that owns the row after a restart.
        val second = queue(uploader, store, scope = this)
        second.retry("run-1")
        advanceUntilIdle()

        assertEquals(12, uploader.inputs.size)
        assertEquals(uuid, uploader.inputs.last().uuid)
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

        assertEquals(1, uploader.inputs.size)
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

        assertEquals(1, uploader.inputs.size)
        assertEquals(uuid, uploader.inputs.single().uuid)
        assertEquals(UploadState.UPLOADED, store.readRun("run-1")?.upload?.state)
    }

    private class FakeUploader(
        private val results: MutableList<UploadResult> = mutableListOf(UploadResult.Uploaded()),
    ) : RunUploader {
        val inputs = mutableListOf<RunReportInput>()

        override suspend fun upload(input: RunReportInput): UploadResult {
            inputs += input
            return if (results.size > 1) results.removeAt(0) else results.first()
        }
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
