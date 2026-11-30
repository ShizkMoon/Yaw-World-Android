package gh.shizkmoon.yawworld.ui.run.components

import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.data.run.upload.RunCompletion
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.util.UploadCopy

/**
 * Which honest statement the FINISHED area is making. Kept as an enum so the icon and the tone
 * switch on the meaning rather than on comparing rendered strings.
 */
enum class UploadKind {
    /** Nothing was recorded, so nothing was (or ever will be) sent. */
    NO_TRACK,

    /** A queue exists and the record is on it. */
    PENDING,

    /** No upload channel: the record exists only on this device. */
    LOCAL_ONLY,

    /** Under the official 30 s / 100 m bound: the official client would not build a packet either. */
    TOO_SHORT,

    /** The server has it. */
    UPLOADED,

    /** The server refused it, or the automatic schedule ran out. */
    FAILED,
}

/**
 * What the FINISHED primary area says above 完成.
 *
 * [message] is the detail for the status sheet, not a second line under [text]: the finished panel
 * only has room for one line of upload status.
 */
data class UploadPresentation(
    val kind: UploadKind,
    val text: String,
    val message: String?,
    val isError: Boolean,
    val showRetry: Boolean,
)

/**
 * What the FINISHED panel says above 完成.
 *
 * The old copy branched on [RunUiState.upload] alone, so a `null` upload — no upload channel, and
 * live runs with no samples — was reported as "待上传（会自动重试）" even though nothing was queued and
 * nothing ever would be. Every branch here must be true of the build and of the run:
 *
 * 1. no track → nothing to send, in any build;
 * 2. no queue ([RunUiState.uploadSupported] false) → saved locally only, no retry;
 * 3. under the official 30 s / 100 m bound, never attempted → the official client sends nothing
 *    here either, so say 太短 rather than 待上传;
 * 4. live → the queue's state, with a retry only when retrying could change anything.
 *
 * The line is single-line and never longer than [UploadCopy.MAX_STATUS_CHARS]: FINISHED is the
 * tightest state in the 360×740 budget. The refusal sentence does not get a second line either —
 * it is already in the status sheet, and the failed label itself says 点击重试.
 */
fun uploadPresentation(state: RunUiState): UploadPresentation {
    if (!state.hasUploadableTrack()) {
        return UploadPresentation(
            kind = UploadKind.NO_TRACK,
            text = UploadCopy.STATUS_NO_TRACK,
            message = null,
            isError = false,
            showRetry = false,
        )
    }
    if (!state.uploadSupported) {
        return UploadPresentation(
            kind = UploadKind.LOCAL_ONLY,
            text = UploadCopy.STATUS_LOCAL_ONLY,
            message = null,
            isError = false,
            showRetry = false,
        )
    }
    // The queue refuses a run this short before it is ever enqueued, so the panel must not promise
    // a retry it will never schedule. Checked before the queue's own state, which stays null.
    if (state.upload == null && !state.runIsUploadable()) {
        return UploadPresentation(
            kind = UploadKind.TOO_SHORT,
            text = UploadCopy.STATUS_TOO_SHORT,
            message = null,
            isError = false,
            showRetry = false,
        )
    }
    return when (state.upload) {
        UploadState.UPLOADED -> UploadPresentation(
            kind = UploadKind.UPLOADED,
            text = UploadCopy.STATUS_UPLOADED,
            message = null,
            isError = false,
            showRetry = false,
        )
        UploadState.REFUSED -> UploadPresentation(
            kind = UploadKind.FAILED,
            text = UploadCopy.STATUS_FAILED,
            message = state.uploadMessage,
            isError = true,
            showRetry = true,
        )
        UploadState.PENDING if state.uploadExhausted -> UploadPresentation(
            kind = UploadKind.FAILED,
            text = UploadCopy.STATUS_FAILED,
            message = state.uploadMessage,
            isError = true,
            showRetry = true,
        )
        // Still retrying on the queue's own schedule. The last failure's sentence is kept on the
        // state (the queue publishes it), so the status sheet can say *what* went wrong between
        // attempts instead of only "待上传" — the 2026-10-31 run showed a pending row whose
        // reason nobody could see.
        else -> UploadPresentation(
            kind = UploadKind.PENDING,
            text = UploadCopy.STATUS_PENDING,
            message = state.uploadMessage?.takeIf { it.isNotBlank() },
            isError = false,
            showRetry = false,
        )
    }
}

/**
 * Whether this run produced a trajectory at all.
 *
 * [gh.shizkmoon.yawworld.data.run.upload.RunUploadPacket.snapshotOf] returns null for an empty
 * track, which makes `enqueue` a silent no-op; the panel must not promise a retry for a run the
 * queue will never accept. [samples] is the live session's track while the run is on screen;
 * [lastRun] is what was stored.
 */
internal fun RunUiState.hasUploadableTrack(): Boolean =
    (lastRun?.samples?.isNotEmpty() == true) || samples.isNotEmpty()

/**
 * Whether this run clears the official bound (`RunCompletion.isUploadable`), judged from the stored
 * record when there is one and from the live session otherwise.
 *
 * `lastRun` is written before the queue is consulted, so on a build with a queue it is always the
 * run the panel is describing; the session values are the fallback for the frame between 完成 and
 * the store write, and for states without a channel that never store.
 */
internal fun RunUiState.runIsUploadable(): Boolean {
    val stored = lastRun
    return if (stored != null) {
        RunCompletion.isUploadable(stored.durationMillis / 1000, stored.distanceMeters.toDouble())
    } else {
        RunCompletion.isUploadable(elapsedMillis / 1000, distanceMeters)
    }
}
