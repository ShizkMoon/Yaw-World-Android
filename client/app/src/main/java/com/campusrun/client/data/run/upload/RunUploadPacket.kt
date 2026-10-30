package com.campusrun.client.data.run.upload

import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.UploadState
import java.util.UUID

/**
 * The account and rule facts an upload needs but a [SavedRun] does not carry on its own.
 *
 * [uid] is the signed-in user; [unid] the campus the run belongs to; [selDistance] and [policy]
 * are the rule values in force at run time (read from `runModePolicy` and the run snapshot, never
 * re-derived at upload time); [teacherName] is quoted in the record.
 */
data class UploadContext(
    val uid: Int,
    val unid: Int,
    val selDistance: Int,
    val policy: Int,
    val teacherName: String? = null,
)

/**
 * Glue between a stored [SavedRun] and the upload machinery.
 *
 * A run is sent at most once with a given `uuid`; the snapshot is minted before the first attempt
 * (so a crash mid-upload still leaves the key on disk) and every later attempt reuses it.
 */
object RunUploadPacket {
    /**
     * The snapshot to use for this run, or `null` when there is nothing to send (no track).
     *
     * [uuid] is only consulted when the run has no snapshot yet; [now] stamps the stop time for
     * a run whose samples are empty of wall-clock stamps (legacy runs).
     */
    fun snapshotOf(
        run: SavedRun,
        context: UploadContext,
        uuid: () -> String = { UUID.randomUUID().toString() },
        now: Long = System.currentTimeMillis(),
    ): RunUploadSnapshot? {
        if (run.samples.isEmpty()) return null
        run.upload?.let { return it }

        val startedAt = run.samples.first().timestampMillis.takeIf { it > 0 } ?: now
        val stoppedAt = run.samples.last().timestampMillis.takeIf { it > 0 } ?: now
        return RunUploadSnapshot(
            uuid = uuid(),
            state = UploadState.PENDING,
            startedAtEpochMillis = startedAt,
            stoppedAtEpochMillis = stoppedAt,
            selDistance = context.selDistance,
            policy = context.policy,
            teacherName = context.teacherName,
        )
    }

    /** Everything `RunReportBuilder.build` needs, read back out of the stored run. */
    fun inputOf(run: SavedRun, snapshot: RunUploadSnapshot, uid: Int = -1): RunReportInput =
        RunReportInput(
            uuid = snapshot.uuid,
            uid = uid,
            unid = run.unid,
            startMillis = snapshot.startedAtEpochMillis,
            stopMillis = snapshot.stoppedAtEpochMillis,
            samples = run.samples,
            distanceMeters = run.distanceMeters.toDouble(),
            totalSteps = run.totalSteps,
            fivePoints = run.fivePoints,
            geoFencesJson = run.geoFencesJson,
            runAreaId = run.runAreaId,
            freedomElectronicFence = run.freedomElectronicFence,
            selDistance = snapshot.selDistance,
            policy = snapshot.policy,
            weightKg = 0.0,
        )

    /**
     * The run with its upload state updated from [result].
     *
     * `Uploaded` and `Refused` are both terminal — one because the server has it, the other
     * because trying again would send the identical request. Only `Failed` stays retryable.
     */
    fun apply(run: SavedRun, result: UploadResult): SavedRun {
        val snapshot = run.upload ?: return run
        val next = when (result) {
            is UploadResult.Uploaded -> snapshot.copy(state = UploadState.UPLOADED, message = null)
            is UploadResult.Refused -> snapshot.copy(state = UploadState.REFUSED, message = result.message)
            is UploadResult.Failed -> snapshot.copy(state = UploadState.PENDING, message = result.reason)
        }
        return run.copy(upload = next)
    }
}
