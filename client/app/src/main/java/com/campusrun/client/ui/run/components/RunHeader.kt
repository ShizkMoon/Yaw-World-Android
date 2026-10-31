package com.campusrun.client.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.ui.theme.CampusMotion

/**
 * The run console's own header: one line answering "who is credited, where am I".
 *
 * It used to spend two lines on this — a teacher line and a 「校园跑」 / zone fallback under it —
 * while the app bar above it already carried the product name. The review counted 校园跑 twice in
 * the first 190 dp. Now the product name lives only in the app bar, and this row carries the
 * coaching + campus line with the state pill trailing it.
 */
@Composable
internal fun RunHeader(
    status: RunStatus,
    teacherName: String,
    campusName: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().testTag("run_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = headerLine(teacherName, campusName),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag("run_header_line"),
        )
        Spacer(Modifier.width(12.dp))
        RunStatusPill(status)
    }
}

/**
 * The state pill, animated between states.
 *
 * The run screen had no transitions at all: the pill swapped colour and label in one frame. Here
 * the container colour glides on the expressive motion scheme's effects spec, and the label
 * cross-fades with a 1.0→0.94 squeeze — the label shrink is the "this replaced that" cue; it never
 * grows past its resting size, so nothing around the pill moves. The pill keeps its measured width
 * per label (it is not wrapped in animateContentSize): a width tween would drag the header line
 * shorter and longer under it, which is the reflow the spec forbids.
 */
@Composable
private fun RunStatusPill(status: RunStatus) {
    val container by animateColorAsState(
        targetValue = statusContainerColor(status),
        animationSpec = CampusMotion.effects(),
        label = "status_pill_container",
    )
    val content by animateColorAsState(
        targetValue = statusContentColor(status),
        animationSpec = CampusMotion.effects(),
        label = "status_pill_content",
    )
    Surface(
        shape = CircleShape,
        color = container,
        modifier = Modifier.testTag("run_status_pill"),
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
            AnimatedContent(
                targetState = statusLabel(status),
                transitionSpec = {
                    (fadeIn(animationSpec = tween(180)) +
                        scaleIn(
                            animationSpec = tween(180),
                            initialScale = 0.94f,
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin.Center,
                        ))
                        .togetherWith(
                            fadeOut(animationSpec = tween(120)) +
                                scaleOut(
                                    animationSpec = tween(120),
                                    targetScale = 0.94f,
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin.Center,
                                ),
                        )
                },
                label = "status_pill_label",
            ) { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = content,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 「<coach or 未绑定老师> · <campus>」, with empty parts folded rather than left as a dangling "·".
 *
 * In demo previews the teacher is unbound and the zone has not resolved yet, so the line can be
 * just 「未绑定老师」; it never falls back to the product name, which is what made the old header
 * repeat the app bar.
 */
internal fun headerLine(teacherName: String?, campusName: String?): String =
    listOfNotNull(
        teacherName?.takeIf { it.isNotBlank() },
        campusName?.takeIf { it.isNotBlank() },
    ).joinToString(" · ").ifBlank { "未绑定老师" }

/** 「陈屿 老师」 for a bound teacher, 「未绑定老师」 otherwise. */
internal fun teacherHeadline(teacherName: String?): String =
    teacherName?.takeIf { it.isNotBlank() }?.let { "$it 老师" } ?: "未绑定老师"

/**
 * The campus half of a zone name, or null while no zone has resolved.
 *
 * The server and the demo asset both name areas "江城大学 · 东湖校区". The university is already on
 * the 我的 identity card, and the header line is one row wide, so "江城大学 · 东湖校区" under the
 * teacher would spend most of that row on the constant part. A name without a separator is
 * returned untouched; an absent zone stays absent instead of being replaced by the product name.
 */
internal fun campusOf(zoneName: String?): String? {
    val name = zoneName?.takeIf { it.isNotBlank() } ?: return null
    return name.substringAfterLast(" · ").substringAfterLast("·").trim().ifBlank { name }
}

private fun statusLabel(status: RunStatus): String = when (status) {
    RunStatus.IDLE -> "准备"
    RunStatus.RUNNING -> "进行中"
    RunStatus.PAUSED -> "已暂停"
    RunStatus.FINISHED -> "已完成"
}

@Composable
private fun statusContainerColor(status: RunStatus) = when (status) {
    RunStatus.IDLE, RunStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer
    RunStatus.PAUSED -> MaterialTheme.colorScheme.secondaryContainer
    RunStatus.FINISHED -> MaterialTheme.colorScheme.tertiaryContainer
}

@Composable
private fun statusContentColor(status: RunStatus) = when (status) {
    RunStatus.IDLE, RunStatus.RUNNING -> MaterialTheme.colorScheme.onPrimaryContainer
    RunStatus.PAUSED -> MaterialTheme.colorScheme.onSecondaryContainer
    RunStatus.FINISHED -> MaterialTheme.colorScheme.onTertiaryContainer
}
