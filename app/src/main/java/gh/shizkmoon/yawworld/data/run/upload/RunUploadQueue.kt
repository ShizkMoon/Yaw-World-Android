package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.run.track.RunUploadStateStore
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.UploadState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One attempt at sending a built packet.
 *
 * [RunUploadRepository] is the production implementation (wired through this lambda so the queue
 * can be tested without a gateway and so its only dependency is the upload contract).
 */
fun interface RunUploader {
    suspend fun upload(report: RunReport): UploadResult
}

/** What the queue is doing with one run, as the UI would show it. */
data class RunUploadTask(
    val runId: String,
    val uuid: String,
    val state: UploadState,
    /** 1-based attempt number this task describes. */
    val attempt: Int,
    val message: String? = null,
    /** Wall-clock time of the next automatic attempt, or null when none is scheduled. */
    val nextAttemptAtMillis: Long? = null,
    /** True when the backoff schedule ran out and the row was left `PENDING` for a manual retry. */
    val exhausted: Boolean = false,
)

/**
 * App-scoped retry queue for `save/record`.
 *
 * A finished run is enqueued once; the snapshot (and therefore the server's `uuid`) is written to
 * the store *before* the first request, and every retry reuses it.
 *
 * Retried: [UploadResult.Failed] (transport) and a [UploadResult.Refused] whose own sentence asks
 * for another attempt later (`retryable`, e.g. the server's `-10000 请稍后继续上传`). Terminal:
 * [UploadResult.Uploaded] and a refusal that will not change — resending that would repeat the
 * identical request.
 *
 * The queue owns no ViewModel and no Android context. [scope] is the app's lifetime scope;
 * [pause] is injectable so tests can run the whole backoff schedule without sleeping.
 */
class RunUploadQueue(
    private val uploader: RunUploader,
    private val store: RunUploadStateStore,
    private val scope: CoroutineScope,
    /** Resolves the account facts for a stored run, used by [retry] after a restart. */
    private val contextFor: (SavedRun) -> UploadContext? = { null },
    /**
     * The profile weight the packet's `calorie`/`avgPower` are computed from. Read once per
     * enqueue, not per attempt: it is a profile fact, and a failed read must not cost a request
     * on every backoff step.
     */
    private val profileFor: suspend (UploadContext) -> RunnerProfile? = { null },
    /**
     * `SportRecord.address` 的来源：轨迹起点的逆地理，拿不到就空串。与 [profileFor] 同一时机
     * （每次入队一次，不每次重试都调）：官方在定位回调里算一次存进记录，而这里一次逆地理最坏
     * 要等满 4 秒超时，重试链里重复算等于把退避时间花在同一个字符串上。
     */
    private val addressFor: suspend (SavedRun) -> String = { "" },
    private val clock: () -> Long = System::currentTimeMillis,
    private val uuid: () -> String = { UUID.randomUUID().toString() },
    private val backoffMillis: List<Long> = DEFAULT_BACKOFF_MILLIS,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Any()
    private val jobs = mutableMapOf<String, Job>()
    private val contexts = mutableMapOf<String, UploadContext>()
    private val _tasks = MutableStateFlow<Map<String, RunUploadTask>>(emptyMap())

    /** Per-run progress for the run screen; absent until [enqueue] or [retry] is called. */
    val tasks: StateFlow<Map<String, RunUploadTask>> = _tasks.asStateFlow()

    fun taskOf(runId: String): RunUploadTask? = _tasks.value[runId]

    /**
     * Persist the run's upload key and start sending it.
     *
     * Deduplicated by run id: a second enqueue while the first is in flight is ignored. A run
     * with no samples is not queued at all — there is nothing to send and a packet built from it
     * would be invented data. A run already `UPLOADED` or `REFUSED` is likewise left alone.
     */
    fun enqueue(run: SavedRun, context: UploadContext) {
        var job: Job? = null
        synchronized(lock) {
            if (jobs[run.id]?.isActive == true) return
            // The stored row wins over the caller's copy: a stale `SavedRun` must not re-open a
            // record the server already accepted or refused.
            val current = store.readRun(run.id) ?: run
            if (current.upload?.state == UploadState.UPLOADED ||
                current.upload?.state == UploadState.REFUSED
            ) {
                return
            }
            // The official client never builds a packet for a run under 30 s or 100 m
            // (`OutdoorRunViewModel.finishRun`), so minting a first snapshot for one would send a
            // request it never sends. A run that was already attempted keeps its retry path: the
            // runner asked for it explicitly from the records list.
            if (current.upload == null &&
                !RunCompletion.isUploadable(current.durationMillis / 1000, current.distanceMeters.toDouble())
            ) {
                return
            }
            // 建包与铸快照都在门里（`SavedRunPackets` → `NativeCore.savedRunPacket`）：没有
            // 样本/门不可用在这里就退出；铸造出的快照此刻落盘，键先于网络落定。
            val packet = SavedRunPackets.build(current, context, RunUploadRepository.PRE_UPLOAD_RRID, uuid(), clock())
                ?: return
            val ready = current.copy(upload = packet.mintedSnapshot ?: current.upload)
            contexts[run.id] = context
            // The key must be on disk before the network sees it, or a crash loses the uuid.
            store.replace(ready)
            // Register the lazy job under the same lock so two racing enqueues cannot both start.
            val created = scope.launch(start = CoroutineStart.LAZY) {
                runAttempts(ready, context)
            }
            jobs[run.id] = created
            created.invokeOnCompletion {
                synchronized(lock) { if (jobs[run.id] === created) jobs.remove(run.id) }
            }
            job = created
        }
        job?.start()
    }

    /**
     * Retry a stored row by id.
     *
     * The context comes from [contextFor] (the app's session), so this survives a process
     * restart. Terminal rows are ignored, and a row with no snapshot is given one here.
     *
     * [context] is the explicit alternative for a caller that holds the values itself. The
     * 跑步记录 row uses it: `contextFor` refuses a row whose snapshot is null, and a button tap
     * has already decided the runner wants that record sent, so the caller passes the session's
     * rule values instead of depending on a lookup that can silently return null.
     */
    fun retry(runId: String, force: Boolean = false, context: UploadContext? = null) {
        val stored = store.readRun(runId) ?: return
        val snapshot = stored.upload
        if (snapshot != null && snapshot.state != UploadState.PENDING) {
            // An upload the server already accepted can never be improved by sending it again.
            // A refusal or an exhausted transport failure can: the runner explicitly asked for
            // another attempt from the run screen, so clear the terminal snapshot and enqueue it.
            if (!force || snapshot.state == UploadState.UPLOADED) return
            val reset = stored.copy(
                upload = snapshot.copy(state = UploadState.PENDING, message = null),
            )
            store.replace(reset)
            val resolved = synchronized(lock) { contexts[runId] } ?: context ?: contextFor(reset) ?: return
            enqueue(reset, resolved)
            return
        }
        val resolved = synchronized(lock) { contexts[runId] } ?: context ?: contextFor(stored) ?: return
        enqueue(stored, resolved)
    }

    private suspend fun runAttempts(initial: SavedRun, context: UploadContext) {
        var run = initial
        var attempt = 0
        // One profile read per enqueue. A failure is not fatal: the packet then carries the
        // dex's own fallback weight, which is what the official client sends when `user/info`
        // has no weight either.
        val profile = try {
            profileFor(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        // 逆地理失败不是错：官方逆地理没成功时记录里的 address 也是空串，成绩照样上传。
        val address = try {
            addressFor(run)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ""
        }
        while (true) {
            attempt++
            val snapshot = run.upload ?: return
            publish(taskOf(run, snapshot, attempt = attempt))

            // The official client abandons a run under 30 s / 100 m without building a packet
            // (`OutdoorRunViewModel.finishRun`). Refusing it here as well covers the rows an older
            // build already enqueued, including the 289 m / 27 s run the server answered -10000.
            if (!RunCompletion.isUploadable(run.durationMillis / 1000, run.distanceMeters.toDouble())) {
                note(attempt, UploadResult.NotSent)
                run = RunUploadPacket.apply(run, UploadResult.NotSent)
                store.replace(run)
                publish(taskOf(run, run.upload ?: snapshot, attempt = attempt))
                return
            }

            val result = try {
                val packet = SavedRunPackets.build(
                    run,
                    context,
                    RunUploadRepository.PRE_UPLOAD_RRID,
                    snapshot.uuid,
                    clock(),
                    weightKg = profile?.weightKg ?: 0.0,
                    male = profile?.male == true,
                    address = address,
                )
                if (packet == null) {
                    UploadResult.Failed("上传包体构建失败：core 不可用或输入被拒")
                } else {
                    uploader.upload(packet.report)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                UploadResult.Failed(error.message ?: error.javaClass.simpleName)
            }

            run = RunUploadPacket.apply(run, result)
            store.replace(run)
            val updated = run.upload ?: return
            note(attempt, result)

            // Transport failures and refusals the server itself asked to be retried share one
            // schedule: either way the packet is fine and the server is not ready for it.
            val retry = result is UploadResult.Failed ||
                (result is UploadResult.Refused && result.retryable)
            if (!retry) {
                publish(taskOf(run, updated, attempt = attempt))
                return
            }
            if (attempt > backoffMillis.size) {
                // Out of attempts: keep PENDING and the last message so the UI can retry.
                publish(taskOf(run, updated, attempt = attempt, exhausted = true))
                return
            }
            val waitMillis = backoffMillis[attempt - 1]
            publish(
                taskOf(
                    run = run,
                    snapshot = updated,
                    attempt = attempt,
                    nextAttemptAtMillis = clock() + waitMillis,
                ),
            )
            pause(waitMillis)
        }
    }

    private fun taskOf(
        run: SavedRun,
        snapshot: RunUploadSnapshot,
        attempt: Int,
        nextAttemptAtMillis: Long? = null,
        exhausted: Boolean = false,
    ) = RunUploadTask(
        runId = run.id,
        uuid = snapshot.uuid,
        state = snapshot.state,
        attempt = attempt,
        message = snapshot.message,
        nextAttemptAtMillis = nextAttemptAtMillis,
        exhausted = exhausted,
    )

    /**
     * One ring line per attempt, in the words the runner will see plus the server's own sentence.
     *
     * The 2026-10-31 incident produced "获取上传凭证失败" and nothing else; the difference between a
     * retry that eventually succeeded and one that never did lives only in this sequence.
     */
    private fun note(attempt: Int, result: UploadResult) {
        val line = when (result) {
            is UploadResult.Uploaded ->
                if (result.duplicate) "重复提交（服务端视为已上传）" else "上传成功"
            is UploadResult.Refused -> buildString {
                append("服务端拒绝")
                result.subject?.takeIf { it.isNotBlank() }?.let { append("（").append(it).append("）") }
                append("：").append(result.message)
                if (result.retryable) append(" · 将按退避重试")
            }
            is UploadResult.Failed -> "上传失败：${result.reason}"
            UploadResult.NotSent -> "未发送：低于官方 ${RunCompletion.MIN_UPLOAD_TIME_SECONDS}s/" +
                "${RunCompletion.MIN_UPLOAD_DISTANCE_METERS.toInt()}m 界值，官方客户端同样不上传"
        }
        // A retryable refusal is not an error: the server asked for another attempt and it is
        // scheduled, so it reads at the same level as a transport failure.
        val level = when (result) {
            is UploadResult.Uploaded -> DiagnosticsStore.LEVEL_INFO
            is UploadResult.Refused ->
                if (result.retryable) DiagnosticsStore.LEVEL_WARN else DiagnosticsStore.LEVEL_ERROR
            is UploadResult.Failed ->
                if (attempt > backoffMillis.size) DiagnosticsStore.LEVEL_ERROR else DiagnosticsStore.LEVEL_WARN
            UploadResult.NotSent -> DiagnosticsStore.LEVEL_WARN
        }
        DiagnosticsStore.append(level, NOTE_TAG, "第 $attempt 次 · $line")
        if (result is UploadResult.Refused && !result.retryable) {
            // Nothing schedules another attempt: say so, or the export reads as a lost upload.
            DiagnosticsStore.append(level, NOTE_TAG, "已终态，不再自动重试")
        }
    }

    private fun publish(task: RunUploadTask) {
        _tasks.update { it + (task.runId to task) }
    }

    companion object {
        /** Matches `RunViewModel.RETRY_TAG`, so one filter in the export shows every attempt. */
        const val NOTE_TAG = "RetryUpload"

        /**
         * Capped backoff for transport failures. With five waits there are six attempts: the
         * immediate one plus one after each delay.
         */
        val DEFAULT_BACKOFF_MILLIS: List<Long> =
            listOf(5_000L, 15_000L, 45_000L, 120_000L, 300_000L)
    }
}
