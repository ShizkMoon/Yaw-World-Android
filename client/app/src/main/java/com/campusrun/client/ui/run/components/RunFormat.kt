package com.campusrun.client.ui.run.components

import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.ui.run.RunUiState
import com.campusrun.client.util.UploadCopy
import com.campusrun.client.util.formatDistance
import com.campusrun.client.util.formatPaceValue
import java.util.Locale

/** The four values in the console's metric row, kept out of the composables so tests can pin them. */
data class RunMetricValues(
    val time: String,
    val distance: String,
    val pace: String,
    val points: String,
)

fun metricValues(state: RunUiState): RunMetricValues {
    // The finished panel is a summary; a run whose last accepted fix is a minute old should not
    // report a stale "current" pace there.
    val paceSeconds = if (state.status == com.campusrun.client.data.model.RunStatus.FINISHED) {
        state.averagePaceSecondsPerKm
    } else {
        state.currentPaceSecondsPerKm
    }
    return RunMetricValues(
        time = com.campusrun.client.util.formatTimer(state.elapsedMillis),
        distance = String.format(Locale.ROOT, "%.2f", state.distanceMeters / 1000.0),
        pace = if (paceSeconds <= 0.0 || paceSeconds.isNaN()) "—" else formatPaceValue(paceSeconds),
        points = "${state.checkpointsPassed}/${state.checkpointsTotal}",
    )
}

fun accuracyLabel(meters: Float?): String =
    if (meters == null || meters.isNaN()) "—" else String.format(Locale.ROOT, "±%.0f m", meters)

fun permissionLabel(permission: LocationPermission): String = when (permission) {
    LocationPermission.GRANTED -> "已允许精确定位"
    LocationPermission.GRANTED_COARSE -> "仅允许大致位置"
    LocationPermission.DENIED -> "已拒绝"
    LocationPermission.DENIED_PERMANENTLY -> "已永久拒绝，需在系统设置中允许"
    LocationPermission.NOT_REQUESTED -> "未请求"
}

fun locationLabel(state: LocationState): String = when (state) {
    is LocationState.Active -> "已定位"
    LocationState.Acquiring -> "正在获取信号"
    LocationState.ServiceDisabled -> "系统定位关闭"
    LocationState.PermissionMissing -> "没有定位权限"
    is LocationState.Failed -> "定位失败：${state.reason}"
    LocationState.Idle -> "未开始"
}

internal enum class StripTone { NORMAL, SUCCESS, WARNING, ERROR }

internal enum class StripAction { NONE, RETRY_ZONE, REQUEST_PERMISSION, OPEN_SETTINGS }

internal data class StatusStripModel(
    val text: String,
    val tone: StripTone,
    val action: StripAction,
    val loading: Boolean = false,
)

/**
 * The run mode in the runner's words. [RunViewModel.modeLabel] ("顺序跑"/"随机跑") is jargon the
 * spec keeps out of the run screen; the status strip says what the runner does, and the exact
 * server policy stays in the sheet's 「跑法」 row.
 */
internal fun plainModeLabel(mode: RunMode?): String? = when (mode) {
    RunMode.RANDOM -> "自由打卡"
    RunMode.SEQUENCE -> "顺序打卡"
    RunMode.DESTINATION -> "定点打卡"
    RunMode.UNKNOWN, null -> null
}

/**
 * The FINISHED strip's one sentence. A run that has ended is a summary, not a console: it must
 * never read 「等待定位」 (the run is over; nothing is being located) and never names the run mode
 * (that is sheet material). [uploaded] is the one fact left to say, in the same word the finished
 * panel and the history pill use.
 */
internal fun finishedSummary(uploaded: Boolean): String =
    "本次已完成 · " + if (uploaded) UploadCopy.WORD_UPLOADED else UploadCopy.WORD_NOT_UPLOADED

/** One line for the strip. Detail belongs in the sheet, never in a second permanent card. */
internal fun statusStripModel(state: RunUiState): StatusStripModel {
    val mode = plainModeLabel(state.policyMode)
    return when {
        // FINISHED and PAUSED describe the run, not the chain and not the GPS. Checked before the
        // chain branches because a finished run that lost its zone would otherwise keep a retry
        // line on screen long after there is anything to retry for.
        state.status == RunStatus.FINISHED -> StatusStripModel(
            text = finishedSummary(uploaded = state.upload == UploadState.UPLOADED),
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        state.status == RunStatus.PAUSED -> StatusStripModel(
            text = "已暂停",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        state.zoneLoading -> StatusStripModel(
            text = "正在加载跑区…",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
            loading = true,
        )
        state.zoneError != null -> StatusStripModel(
            text = state.zoneError,
            tone = StripTone.ERROR,
            action = StripAction.RETRY_ZONE,
        )
        state.permission == LocationPermission.DENIED_PERMANENTLY -> StatusStripModel(
            text = "定位权限已被永久拒绝",
            tone = StripTone.WARNING,
            action = StripAction.OPEN_SETTINGS,
        )
        !state.permission.granted -> StatusStripModel(
            text = "需要定位权限",
            tone = StripTone.WARNING,
            action = StripAction.REQUEST_PERMISSION,
        )
        state.locationState == LocationState.ServiceDisabled -> StatusStripModel(
            text = "系统定位已关闭",
            tone = StripTone.WARNING,
            action = StripAction.OPEN_SETTINGS,
        )
        state.locationState is LocationState.Failed -> StatusStripModel(
            text = "定位失败",
            tone = StripTone.ERROR,
            action = StripAction.REQUEST_PERMISSION,
        )
        state.mockFix || state.usedMockFix -> StatusStripModel(
            text = "模拟位置：本次成绩无效",
            tone = StripTone.ERROR,
            action = StripAction.NONE,
        )
        state.locationState is LocationState.Acquiring -> StatusStripModel(
            text = "正在获取 GPS 信号",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
            loading = true,
        )
        state.locationState is LocationState.Active -> StatusStripModel(
            text = buildString {
                append(mode ?: "定位已就绪")
                val accuracy = accuracyLabel(state.accuracyMeters)
                // A fix with no reported accuracy is still good news; "· —" would read as missing.
                if (accuracy != "—") append(" · ").append(accuracy)
            },
            tone = StripTone.SUCCESS,
            action = StripAction.NONE,
        )
        // The campus is in the header, so this line never repeats it; it says the mode and what the
        // location is doing, which is the only thing the strip is for when nothing is wrong.
        // Only IDLE and RUNNING reach this branch (FINISHED/PAUSED returned above).
        mode != null -> StatusStripModel(
            text = "$mode · 等待定位",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        else -> StatusStripModel(
            text = "正在准备跑区",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
    }
}

/**
 * Which honest statement the FINISHED area is making. Kept as an enum so the icon and the tone
 * switch on the meaning rather than on comparing rendered strings.
 */
enum class UploadKind {
    /** Nothing was recorded, so nothing was (or ever will be) sent. */
    NO_TRACK,

    /** A queue exists and the record is on it. */
    PENDING,

    /** Demo build, or no queue: the record exists only on this device. */
    LOCAL_ONLY,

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
 * The old copy branched on [RunUiState.upload] alone, so a `null` upload — demo builds, and live
 * runs with no samples — was reported as "待上传（会自动重试）" even though nothing was queued and
 * nothing ever would be. Every branch here must be true of the build and of the run:
 *
 * 1. no track → nothing to send, in any build;
 * 2. no queue ([RunUiState.uploadSupported] false, demo) → saved locally only, no retry;
 * 3. live → the queue's state, with a retry only when retrying could change anything.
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
        else -> UploadPresentation(
            kind = UploadKind.PENDING,
            text = UploadCopy.STATUS_PENDING,
            message = null,
            isError = false,
            showRetry = false,
        )
    }
}

/**
 * Whether this run produced a trajectory at all.
 *
 * [RunUploadPacket.snapshotOf] returns null for an empty track, which makes `enqueue` a silent
 * no-op; the panel must not promise a retry for a run the queue will never accept. [samples] is
 * the live session's track while the run is on screen; [lastRun] is what was stored.
 */
internal fun RunUiState.hasUploadableTrack(): Boolean =
    (lastRun?.samples?.isNotEmpty() == true) || samples.isNotEmpty()

fun distanceText(meters: Int): String = formatDistance(meters)
