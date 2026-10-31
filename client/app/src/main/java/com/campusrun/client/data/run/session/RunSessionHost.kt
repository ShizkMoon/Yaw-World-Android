package com.campusrun.client.data.run.session

import com.campusrun.client.data.run.upload.UploadContext
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.session.SessionStore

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
        /** Demo builds, tests, and a service restarted without its container: keep the run local. */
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
    private val queue: com.campusrun.client.data.run.upload.RunUploadQueue,
    private val sessionStore: SessionStore,
) : RunUploadSink {
    override fun enqueue(run: SavedRun, launch: RunLaunch) {
        val session = sessionStore.session.value ?: return
        val unid = run.unid.takeIf { it >= 0 }
            ?: session.unid.toIntOrNull()
            ?: -1
        queue.enqueue(
            run = run,
            context = UploadContext(
                uid = session.uid,
                unid = unid,
                selDistance = launch.selDistance,
                policy = launch.policy.takeIf { it >= 0 } ?: 0,
                teacherName = run.coachName,
            ),
        )
    }
}
