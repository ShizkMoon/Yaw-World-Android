package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.ui.theme.YawMotion

/**
 * One dominant number, two quiet ones.
 *
 * 距离 is what the runner glances at, so it is the only large value: `displayMedium` with tabular
 * figures, so the digits keep their width as the number changes and the km unit, a separate
 * `titleMedium` node at the value's baseline, does not shift left and right every second.
 * That value-first arrangement, with the unit as its own small node, is OpenTracks' `stats_unit`
 * row; ours keeps its own type scale.
 *
 * 时长 and 配速 sit under it in one row of two, label over value, no dividers and no equal thirds:
 * the old four-cell grid gave 距离 the same 24 sp as 点位 and split everything with hairlines, which
 * is a dashboard, not a run. 点位 is no longer a metric here: the route draws passed and pending
 * checkpoints and the finish dialog reports the count; the tally was only ever a number nobody
 * could act on mid-run.
 *
 * 时长 ticks once a second and swaps its string with no animation: a crossfade per second is noise,
 * and none of FitoTrack / OpenTracks / RunnerUp animates its numbers. 配速 changes rarely and keeps
 * one settle on arrival, per the motion brief.
 */
@Composable
internal fun RunMetrics(
    state: RunUiState,
    modifier: Modifier = Modifier,
) {
    val values = metricValues(state)
    // A finished run reports the pace of the whole run, not the last kilometre.
    val paceLabel = if (state.status == RunStatus.FINISHED) "平均配速" else "配速"
    Column(
        modifier = modifier.fillMaxWidth().testTag("metrics_row"),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = values.distance,
                style = MaterialTheme.typography.displayMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    // Tabular figures: every digit occupies the same advance, so a distance that
                    // ticks upward does not make the fixed-width km unit jump.
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
                modifier = Modifier.testTag("metric_distance"),
            )
            Text(
                text = "km",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 6.dp, bottom = BASELINE_OFFSET)
                    .testTag("metric_distance_unit"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            SmallMetric("时长", values.time, "metric_time", Modifier.weight(1f))
            SettledSmallMetric(paceLabel, values.pace, "metric_pace", Modifier.weight(1f))
        }
    }
}

/**
 * The pace cell, the only value allowed to animate: one settle on arrival, a spring, never a
 * keyframe.
 *
 * `fastSpatial` starts at [SETTLE_FROM] and springs back to 1.0. The first value never fires
 * (「—」 on a cold start should not announce itself); only a change of the rendered text does. The
 * scale runs on `graphicsLayer`, so no cell's measured size changes.
 */
@Composable
private fun SettledSmallMetric(
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val pulse = remember { Animatable(1f) }
    var seen by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (value != seen) {
            seen = value
            pulse.snapTo(SETTLE_FROM)
            pulse.animateTo(1f, YawMotion.fastSpatial())
        }
    }
    MetricFrame(label = label, tag = tag, modifier = modifier) {
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                fadeIn(YawMotion.effects()) togetherWith fadeOut(YawMotion.fastEffects())
            },
            contentAlignment = Alignment.CenterStart,
            label = "metric_$tag",
        ) { text ->
            SmallValue(
                text = text,
                modifier = Modifier.graphicsLayer {
                    scaleX = pulse.value
                    scaleY = pulse.value
                    transformOrigin = TransformOrigin(0f, 1f)
                },
            )
        }
    }
}

@Composable
private fun SmallMetric(
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    MetricFrame(label = label, tag = tag, modifier = modifier) {
        SmallValue(value)
    }
}

/** Label over value, left-aligned: two of these read as one line of data, not two cards. */
@Composable
private fun MetricFrame(
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    value: @Composable () -> Unit,
) {
    Column(modifier = modifier.testTag(tag)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        value()
    }
}

@Composable
private fun SmallValue(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Start,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier,
    )
}

/**
 * How far the km unit sits above the big number's baseline.
 *
 * The row aligns on `Bottom`, but `displayMedium`'s line box carries descender space the digits do
 * not use, so a unit placed flush with the row's bottom floats below the words it belongs to. 7 dp
 * of padding lifts it onto the baseline visually. 45 sp text has no baseline API in Compose without
 * a custom `Layout`; this is the same offset the old 38 sp row used, and it is checked against the
 * rendered screenshot (44–46) rather than against a formula.
 */
private val BASELINE_OFFSET = 8.dp

/** Where a settling value starts: slightly below rest, so the spring's rise is what reads. */
private const val SETTLE_FROM = 0.94f

/** The metric block's resting height (distance line + label/value row), for the layout budget. */
internal val METRICS_MIN_HEIGHT = 118.dp
