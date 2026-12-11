package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.RunUploadStateStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Records a dead process left `PENDING` must be sent on the next launch, not on the next time the
 * runner happens to open the run screen (which, after a reset to IDLE, never happens again).
 *
 * These pin the three properties the trigger has to keep: it sends what is retryable, it never
 * re-sends what is terminal, and two triggers cannot produce two requests for one run.
 */
@OptIn(ExperimentalCoroutinesApi::class)

/** 门内 `RunRuleSnapshot` 的最小快照：字段名与 `RunContext.rules` 一致。 */
private fun ruleSnapshotOf(selDistance: Int = 0, selRunTime: Int = 0): com.google.gson.JsonObject =
    com.google.gson.JsonObject().apply {
        addProperty("selDistance", selDistance)
        addProperty("policy", 1)
        addProperty("selMinRunTimeSeconds", selRunTime)
    }

class PendingUploadRecoveryTest {
    private val start = 1_792_000_000_000L
    private val context = UploadContext(uid = 42, unid = 3001, ruleSnapshot = ruleSnapshotOf(5_440))

    private fun run(
        id: String,
        state: UploadState?,
        samples: List<TrackSample> = samples(),
    ) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 31, 18, 50),
        endedAt = LocalDateTime.of(2026, 10, 31, 19, 25),
        durationMillis = 2_122_000,
        distanceMeters = 5_440,
        checkpointsPassed = 5,
        checkpointsTotal = 5,
        coachName = "王红娟",
        zoneName = "江城大学",
        samples = samples,
        upload = state?.let {
            RunUploadSnapshot(
                uuid = "uuid-$id",
                state = it,
                startedAtEpochMillis = start,
                stoppedAtEpochMillis = start + 2_122_000,
                selDistance = 5_000,
                policy = 1,
            )
        },
    )

    private fun samples() = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
        TrackSample(GeoPoint(30.501, 114.402, CoordinateSystem.GCJ02), start + 1_000, 5f),
    )

    @Test
    fun aPendingRowIsSentOnColdStartAndEndsUploaded() = runTest {
        val uploader = ScriptedUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore(listOf(run("a", UploadState.PENDING)))
        val queue = queue(uploader, store, this)
        val recovery = recovery(store, queue, this)

        recovery.onAppStarted()
        advanceUntilIdle()

        assertEquals(1, uploader.calls)
        assertEquals(UploadState.UPLOADED, store.readRun("a")?.upload?.state)
    }

    @Test
    fun uploadedAndRefusedRowsAreNeverResent() = runTest {
        val uploader = ScriptedUploader(mutableListOf(UploadResult.Uploaded()))
        val store = FakeStore(
            listOf(
                run("done", UploadState.UPLOADED),
                run("refused", UploadState.REFUSED),
                // A PENDING row without a track can never be sent; `snapshotOf` refuses it too.
                run("empty", UploadState.PENDING, samples = emptyList()),
            ),
        )
        val queue = queue(uploader, store, this)
        val recovery = recovery(store, queue, this)

        recovery.onAppStarted()
        advanceUntilIdle()

        assertEquals(0, uploader.calls)
        assertEquals(UploadState.UPLOADED, store.readRun("done")?.upload?.state)
        assertEquals(UploadState.REFUSED, store.readRun("refused")?.upload?.state)
    }

    @Test
    fun aSecondTriggerDuringARoundDoesNotSendTheSameRunTwice() = runTest {
        val gate = CompletableDeferred<UploadResult>()
        val uploader = GatedUploader(gate)
        val store = FakeStore(listOf(run("a", UploadState.PENDING)))
        val queue = queue(uploader, store, this)
        val recovery = recovery(store, queue, this)

        recovery.onAppStarted()
        runCurrent()

        // Network comes back while the first attempt is still in flight. The round itself has
        // already handed the run to the queue, so the guard that matters here is the queue's own
        // per-run dedupe: a second trigger must not produce a second request for the same run.
        recovery.onNetworkAvailable()
        runCurrent()
        gate.complete(UploadResult.Uploaded())
        advanceUntilIdle()

        assertEquals(1, uploader.calls)
        assertEquals(UploadState.UPLOADED, store.readRun("a")?.upload?.state)
    }

    @Test
    fun laterRowsWaitForThePaceAndTheRoundEndsAfterOnePass() = runTest {
        val uploader = ScriptedUploader(mutableListOf(UploadResult.Uploaded(), UploadResult.Uploaded()))
        val store = FakeStore(
            listOf(
                run("a", UploadState.PENDING),
                run("b", UploadState.PENDING),
            ),
        )
        val queue = queue(uploader, store, this)
        val waits = mutableListOf<Long>()
        val recovery = PendingUploadRecovery(
            store = { store.readAll() },
            queue = queue,
            scope = this,
            paceMillis = 5_000L,
            pause = { waits += it },
        )

        recovery.onAppStarted()
        advanceUntilIdle()

        assertEquals(listOf(5_000L), waits)
        assertEquals(2, uploader.calls)
        assertEquals(UploadState.UPLOADED, store.readRun("a")?.upload?.state)
        assertEquals(UploadState.UPLOADED, store.readRun("b")?.upload?.state)
    }

    @Test
    fun pendingIdsKeepsStoreOrderAndSkipsNonRetryableRows() = runTest {
        val recovery = PendingUploadRecovery(
            store = { emptyList() },
            queue = queue(ScriptedUploader(mutableListOf()), FakeStore(), this),
            scope = this,
        )

        val ids = recovery.pendingIds(
            listOf(
                run("oldest", UploadState.PENDING),
                run("done", UploadState.UPLOADED),
                run("empty", UploadState.PENDING, samples = emptyList()),
                run("newest", UploadState.PENDING),
            ),
        )

        assertEquals(listOf("oldest", "newest"), ids)
    }

    @Test
    fun aSnapshotlessRowInTheMiddleDoesNotStopTheRestOfTheRound() = runTest {
        // The brief's regression: three stored rows, the middle one has `upload == null`. Rows 1
        // and 3 must still be attempted.
        //
        // Note what the null row does *not* do. `pendingIds` (`PendingUploadRecovery.kt:59-61`)
        // tests `it.upload?.state == UploadState.PENDING`, which is false when `upload` is null, so
        // the row never enters the round in the first place — `retry` is never called for it and
        // nothing is thrown. The round's independence therefore holds structurally, and this test
        // pins it: one unsendable row costs only itself.
        val uploader = ScriptedUploader(mutableListOf(UploadResult.Uploaded(), UploadResult.Uploaded()))
        val store = FakeStore(
            listOf(
                run("first", UploadState.PENDING),
                // Never attempted (or a force-retry that left no snapshot): nothing to send.
                run("snapshotless", state = null),
                run("last", UploadState.PENDING),
            ),
        )
        val queue = queue(uploader, store, this)
        val recovery = recovery(store, queue, this)

        recovery.onAppStarted()
        advanceUntilIdle()

        assertEquals(2, uploader.calls)
        assertEquals(UploadState.UPLOADED, store.readRun("first")?.upload?.state)
        assertEquals(UploadState.UPLOADED, store.readRun("last")?.upload?.state)
        // Untouched: no snapshot was minted for it, and it was not turned into a failure.
        assertNull(store.readRun("snapshotless")?.upload)
    }

    @Test
    fun aSnapshotlessRowIsNeverListedEvenWithSamples() = runTest {
        // The narrow filter is deliberate and must not be widened: a row with no snapshot has no
        // rule values to quote, and minting them from today's session would upload values the run
        // did not run under (`AppContainer.kt:187-189` refuses the same row).
        val recovery = PendingUploadRecovery(
            store = { emptyList() },
            queue = queue(ScriptedUploader(mutableListOf()), FakeStore(), this),
            scope = this,
        )

        val ids = recovery.pendingIds(
            listOf(
                run("before", UploadState.PENDING),
                run("snapshotless", state = null),
                run("after", UploadState.PENDING),
            ),
        )

        assertEquals(listOf("before", "after"), ids)
    }

    private fun queue(
        uploader: RunUploader,
        store: RunUploadStateStore,
        scope: kotlinx.coroutines.CoroutineScope,
    ) = RunUploadQueue(
        uploader = uploader,
        store = store,
        scope = scope,
        contextFor = { context },
        clock = { start + 2_122_000 },
        pause = { },
    )

    private fun recovery(
        store: FakeStore,
        queue: RunUploadQueue,
        scope: kotlinx.coroutines.CoroutineScope,
    ) = PendingUploadRecovery(
        store = { store.readAll() },
        queue = queue,
        scope = scope,
        pause = { },
    )

    private class ScriptedUploader(
        private val results: MutableList<UploadResult>,
    ) : RunUploader {
        var calls = 0
        override suspend fun upload(report: RunReport): UploadResult {
            calls++
            return results.removeFirstOrNull() ?: UploadResult.Uploaded()
        }
    }

    private class GatedUploader(
        private val gate: CompletableDeferred<UploadResult>,
    ) : RunUploader {
        var calls = 0
        override suspend fun upload(report: RunReport): UploadResult {
            calls++
            return gate.await()
        }
    }

    private class FakeStore(initial: List<SavedRun> = emptyList()) : RunUploadStateStore {
        private val runs = initial.toMutableList()

        fun readAll(): List<SavedRun> = runs.toList()

        override fun readRun(id: String): SavedRun? = runs.firstOrNull { it.id == id }

        override fun replace(run: SavedRun): SavedRun {
            val index = runs.indexOfFirst { it.id == run.id }
            if (index >= 0) runs[index] = run else runs += run
            return run
        }
    }
}
