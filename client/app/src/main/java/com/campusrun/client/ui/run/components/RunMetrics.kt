package com.campusrun.client.ui.run.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campusrun.client.ui.run.RunUiState

/**
 * Exactly four equal cells, 96dp tall: label above a tabular value. The map gets every other
 * spare pixel; this row never grows, so the controls cannot be pushed off a 360x740 screen.
 */
@Composable
internal fun RunMetrics(
    state: RunUiState,
    modifier: Modifier = Modifier,
) {
    val values = metricValues(state)
    Row(
        modifier = modifier.fillMaxWidth().height(96.dp).testTag("metrics_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MetricCell("时长", values.time, "metric_time", Modifier.weight(1f))
        MetricDivider()
        MetricCell("距离 km", values.distance, "metric_distance", Modifier.weight(1f))
        MetricDivider()
        MetricCell("配速", values.pace, "metric_pace", Modifier.weight(1f))
        MetricDivider()
        MetricCell("点位", values.points, "metric_points", Modifier.weight(1f))
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight().padding(vertical = 12.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.SemiBold,
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun MetricDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(36.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    )
}
