package gh.shizkmoon.yawworld.ui.run.components

import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatPaceValue
import java.util.Locale

/**
 * The three values on the console — the big distance and the two quiet ones — kept out of the
 * composables so tests can pin them.
 *
 * 点位 is deliberately absent: the route already draws passed and pending checkpoints, the finish
 * dialog reports the count, and the status sheet has the 「点位」 row. A third number on the
 * console was a progress tally nobody could act on mid-run.
 */
data class RunMetricValues(
    val time: String,
    val distance: String,
    val pace: String,
)

fun metricValues(state: RunUiState): RunMetricValues {
    // The finished panel is a summary; a run whose last accepted fix is a minute old should not
    // report a stale "current" pace there.
    val paceSeconds = if (state.status == gh.shizkmoon.yawworld.data.model.RunStatus.FINISHED) {
        state.averagePaceSecondsPerKm
    } else {
        state.currentPaceSecondsPerKm
    }
    return RunMetricValues(
        time = gh.shizkmoon.yawworld.util.formatTimer(state.elapsedMillis),
        distance = String.format(Locale.ROOT, "%.2f", state.distanceMeters / 1000.0),
        pace = if (paceSeconds <= 0.0 || paceSeconds.isNaN()) "—" else formatPaceValue(paceSeconds),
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

fun distanceText(meters: Int): String = formatDistance(meters)
