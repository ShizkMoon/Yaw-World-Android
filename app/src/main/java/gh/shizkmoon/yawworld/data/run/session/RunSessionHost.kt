package gh.shizkmoon.yawworld.data.run.session

import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.session.SessionStore

/**
 * The part of a foreground service the controller drives: refresh the ongoing notification, and
 * get out of the way when the run ends.
 */
interface RunSessionHost {
    fun onSessionState(state: RunSessionState)

    fun onSessionFinished()
}

/**
 * Starts/stops the foreground service. Separated from the controller so JVM tests can record the
 * calls and so a build without a service (preview, tests) is a no-op.
 */
interface RunSessionServiceControl {
    fun ensureStarted()

    fun stop()

    companion object {
        val NONE: RunSessionServiceControl = object : RunSessionServiceControl {
            override fun ensureStarted() = Unit
            override fun stop() = Unit
        }
    }
}

/**
 * Where a finished run is handed for upload.
 *
 * The launch payload rides along because `save/record` needs the rule values in force at run time
 * (`selDistance`, `policy`), and `SavedRun` deliberately does not grow fields for them.
 */
fun interface RunUploadSink {
    fun enqueue(run: SavedRun, launch: RunLaunch)

    companion object {
        /** Tests, and a service restarted without its container: keep the run local. */
        val NONE: RunUploadSink = RunUploadSink { _, _ -> }
    }
}

/**
 * Bridges the controller to the app's retry queue, using the signed-in account for `uid`/`unid`.
 *
 * A missing session (signed out, or a service restored before login) leaves the run stored and
 * pending; `RunUploadQueue.retry(runId)` from the records list is still available for it.
 */
class QueueRunUploadSink(
    private val queue: gh.shizkmoon.yawworld.data.run.upload.RunUploadQueue,
    private val sessionStore: SessionStore,
    /**
     * `SportRecord.unauthorized`（`OooOo.java:448`），由容器按本机权限实况给出；默认 0 只
     * 给不读权限的测试用。
     */
    private val unauthorized: () -> Int = { 0 },
) : RunUploadSink {
    override fun enqueue(run: SavedRun, launch: RunLaunch) {
        val session = sessionStore.session.value ?: return
        // The row's own owner, not the signed-in session: an account switch between record and
        // upload must not send the previous account's run under the new one. -1 (rows written
        // before the field) keeps the old behaviour — the session's uid.
        val uid = run.ownerUid.takeIf { it >= 0 } ?: session.uid
        val unid = run.unid.takeIf { it >= 0 }
            ?: session.unid.toIntOrNull()
            ?: -1
        queue.enqueue(
            run = run,
            context = UploadContext(
                uid = uid,
                unid = unid,
                selDistance = launch.selDistance,
                policy = launch.policy.takeIf { it >= 0 } ?: 0,
                selMinRunTimeSeconds = launch.selMinRunTimeSeconds,
                // The segment length the rows' `queueNum` is computed from; persisted with the run
                // so an upload after a process restart still signs the same numbers.
                timeInterval = launch.timeInterval,
                // 分析分段规则随快照落盘，重试时才能用「跑步当时」的门限算出同一个
                // `useMobilityTools`。
                unqualifiedRate = launch.unqualifiedRate,
                stepBottom = launch.stepBottom,
                intervalStepModel = launch.intervalStepModel,
                speedStandard = launch.speedStandard,
                speedTop = launch.speedTop,
                stepTop = launch.stepTop,
                teacherName = run.coachName,
                unauthorized = unauthorized(),
                addressCity = launch.addressCity,
            ),
        )
    }
}
