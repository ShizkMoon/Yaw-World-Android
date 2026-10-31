package com.campusrun.client.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.ui.run.RunUiState
import com.campusrun.client.ui.run.RunViewModel

/**
 * The fixed bottom control block: one dominant action, then a quiet row that never competes with
 * it. RUNNING deliberately has no abandon action; pausing is the deliberate step that unlocks it.
 */
@Composable
internal fun RunControls(
    state: RunUiState,
    teacher: Teacher?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onAbandon: () -> Unit,
    onReset: () -> Unit,
    onBindTeacher: () -> Unit,
    onRetryUpload: () -> Unit,
    onOpenUploadSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        // FINISHED is the only state that grows a line here. It expands into the gap above 完成
        // instead of appearing between two frames, and it collapses the same way on 完成.
        AnimatedVisibility(
            visible = state.status == RunStatus.FINISHED,
            enter = expandVertically(
                animationSpec = CampusMotion.spatial<IntSize>(),
                expandFrom = Alignment.Top,
            ) + fadeIn(animationSpec = CampusMotion.effects<Float>()),
            exit = shrinkVertically(
                animationSpec = CampusMotion.fastSpatial<IntSize>(),
                shrinkTowards = Alignment.Top,
            ) + fadeOut(),
        ) {
            Column {
                RunUploadRow(state = state, onOpenSheet = onOpenUploadSheet)
                Spacer(Modifier.height(6.dp))
            }
        }

        PrimaryControl(
            state = state,
            onStart = onStart,
            onPause = onPause,
            onResume = onResume,
            onReset = onReset,
        )

        when (state.status) {
            RunStatus.IDLE -> {
                SecondaryRow {
                    val reason = RunViewModel.blockReason(state)
                    val note = RunViewModel.bindingNote(state, teacher)
                    Column(
                        // The block is one text column and one action: 去绑定 belongs to the note
                        // line, so it centres against the pair rather than against the top reason.
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(
                            space = 0.dp,
                            alignment = Alignment.CenterVertically,
                        ),
                    ) {
                        // P1-8: the reason the button is off comes first and never yields to the
                        // teacher note. The note used to be an either/or and swallowed the reason
                        // on the one screen where the runner is staring at a dead button.
                        reason?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("no_location_hint"),
                            )
                        }
                        note?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("teacher_note"),
                            )
                        }
                    }
                    if (note != null) {
                        TextButton(
                            onClick = onBindTeacher,
                            modifier = Modifier.testTag("bind_teacher_cta"),
                        ) { Text("去绑定") }
                    }
                }
            }

            RunStatus.RUNNING -> {
                SecondaryRow(horizontalArrangement = Arrangement.End) {
                    QuietTextButton("结束", "run_finish", onFinish)
                }
            }

            RunStatus.PAUSED -> {
                SecondaryRow(horizontalArrangement = Arrangement.End) {
                    QuietTextButton("结束", "run_finish", onFinish)
                    Spacer(Modifier.width(8.dp))
                    QuietTextButton("放弃本次", "run_abandon", onAbandon)
                }
            }

            RunStatus.FINISHED -> {
                // 18 dp above the nav bar on a 360×740 phone (measured: 完成 ends at 1872 px, the
                // nav bar starts at 1908 px). The review's floor is 16 dp — a thumb reaching for
                // 完成 must not graze the system bar.
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

/**
 * The one dominant control, swapped per state.
 *
 * The four states render the same 56 dp filled button; the label and icon travel together inside
 * one [AnimatedContent] so 暂停→继续 reads as one control changing rather than two buttons being
 * exchanged. The container is a fixed-height [Box], so the animation cannot move anything below it:
 * the size transform has nowhere to expand to. Fade duration is short (the pill uses the same
 * rhythm) — this is a state echo, not a showcase.
 */
@Composable
private fun PrimaryControl(
    state: RunUiState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onReset: () -> Unit,
) {
    // Cross-fade only: both buttons are full-width and full-height, so any horizontal slide would
    // read as the button jumping to the side as it grows. The specs are resolved here because
    // `transitionSpec` is not a composition scope.
    val fadeInSpec = CampusMotion.effects<Float>()
    val enter = fadeIn(animationSpec = fadeInSpec, initialAlpha = 0.2f)
    val exit = fadeOut(animationSpec = tween(120))
    Box(modifier = Modifier.fillMaxWidth().height(56.dp)) {
        AnimatedContent(
            targetState = state.status,
            transitionSpec = { enter togetherWith exit },
            label = "primary_control",
        ) { status ->
            when (status) {
                RunStatus.IDLE -> PrimaryButton(
                    label = "开始跑步",
                    tag = "run_start",
                    icon = Icons.Rounded.PlayArrow,
                    enabled = RunViewModel.canStart(state),
                    onClick = onStart,
                )
                RunStatus.RUNNING -> PrimaryButton(
                    label = "暂停",
                    tag = "run_pause",
                    icon = Icons.Rounded.Pause,
                    onClick = onPause,
                )
                RunStatus.PAUSED -> PrimaryButton(
                    label = "继续",
                    tag = "run_resume",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = onResume,
                )
                RunStatus.FINISHED -> PrimaryButton(
                    label = "完成",
                    tag = "run_reset",
                    icon = Icons.Rounded.Check,
                    onClick = onReset,
                )
            }
        }
    }
}

@Composable
private fun PrimaryButton(
    label: String,
    tag: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(56.dp).testTag(tag),
        shape = MaterialTheme.shapes.large,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(9.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SecondaryRow(
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

@Composable
private fun QuietTextButton(label: String, tag: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One line of upload status above 完成.
 *
 * FINISHED is the tightest state in the 360×740 budget, so this is deliberately a single Line —
 * the channel-aware label from [UploadCopy], and nothing under it. When the server refused the
 * record the whole row is the way to the status sheet, which carries the server's sentence; the
 * label already says 点击重试, so the row is also the retry affordance.
 */
@Composable
private fun RunUploadRow(
    state: RunUiState,
    onOpenSheet: () -> Unit,
) {
    val upload = uploadPresentation(state)
    val tint = if (upload.isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("upload_status")
            .then(
                if (upload.showRetry) {
                    Modifier.clickable { onOpenSheet() }.testTag("run_upload_retry")
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when (upload.kind) {
                UploadKind.FAILED -> Icons.Rounded.ErrorOutline
                UploadKind.UPLOADED -> Icons.Rounded.Check
                UploadKind.LOCAL_ONLY -> Icons.Rounded.Smartphone
                UploadKind.NO_TRACK -> Icons.Rounded.Route
                UploadKind.PENDING -> Icons.Rounded.CloudUpload
            },
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = tint,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = upload.text,
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

