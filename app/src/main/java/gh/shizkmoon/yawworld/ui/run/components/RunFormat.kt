package gh.shizkmoon.yawworld.ui.run.components

import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatPaceValue
import java.util.Locale

/**
 * The three values on the console — the big distance and the two quiet ones — kept out of the
 * composables so tests can pin them.
 *
 * 点位 is deliberately absent: the route already draws passed and pending checkpoints and the
 * finish dialog reports the count. A third number on the console was a progress tally nobody
 * could act on mid-run.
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
