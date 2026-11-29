package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.UploadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sends the records a previous process left `PENDING`.
 *
 * The queue's own backoff dies with the process: after the 2026-10-31 field run the row sat
 * `PENDING` on disk forever, because nothing ever looked at stored rows again until the runner
 * opened the run screen — which a finished-and-reset run no longer shows. This is the missing path.
 *
 * Contract:
 * - **One round per trigger.** A round walks the stored `PENDING` rows once, in order; failures do
 *   not re-queue, and the round ends. Cold start and network recovery each fire once.
 * - **Rate limited.** The first row goes immediately, every later one waits [paceMillis], so ten
 *   stranded records cannot become ten simultaneous `save/record` requests.
 * - **Never concurrent.** The queue itself deduplicates by run id, and this class also collapses
 *   overlapping triggers into the round already running.
 * - **Only retryable rows.** `UPLOADED` and `REFUSED` are terminal; a row with no track can never
 *   be sent (`RunUploadPacket.snapshotOf` would refuse it), and a row without a snapshot has no
 *   rule values to quote.
 */
class PendingUploadRecovery(
    private val store: () -> List<SavedRun>,
    private val queue: RunUploadQueue,
    private val scope: CoroutineScope,
    private val paceMillis: Long = DEFAULT_PACE_MILLIS,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Any()
    private var round: Job? = null

    /** Cold start: the app just opened and the runner may have crashed out of an upload. */
    fun onAppStarted() = startRound()

    /** `NetworkCallback.onAvailable`: the phone is back on a network, so try again. */
    fun onNetworkAvailable() = startRound()

    private fun startRound() {
        synchronized(lock) {
            if (round?.isActive == true) return
            // LAZY so the job is registered under the same lock before it can run.
            val job = scope.launch(start = CoroutineStart.LAZY) { runRound() }
            round = job
            job.invokeOnCompletion {
                synchronized(lock) { if (round === job) round = null }
            }
            job.start()
        }
    }

    /** The ids a round would attempt, in order; also what the JVM tests pin. */
    internal fun pendingIds(runs: List<SavedRun>): List<String> = runs
        .filter { it.upload?.state == UploadState.PENDING && it.samples.isNotEmpty() }
        .map { it.id }

    /** True while a round is walking the rows; a second trigger during one is dropped. */
    val isRunning: Boolean get() = synchronized(lock) { round?.isActive == true }

    private suspend fun runRound() {
        val ids = pendingIds(runCatching { store() }.getOrDefault(emptyList()))
        ids.forEachIndexed { index, id ->
            if (index > 0) pause(paceMillis)
            queue.retry(id, force = false)
        }
    }

    companion object {
        /** The brief's floor: at most one record every five seconds leaves the device. */
        const val DEFAULT_PACE_MILLIS = 5_000L
    }
}
