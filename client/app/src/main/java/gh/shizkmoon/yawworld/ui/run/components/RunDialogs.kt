package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatTimer
import kotlin.math.roundToInt

/**
 * The two-stage finish dialog.
 *
 * It used to be three equal-weight text buttons, so the eye had no landing point and "放弃本次"
 * sat one thumb-width from "结束并保存". Now the primary is a full-width [Button] on its own row,
 * and the two ways out ("继续跑", "放弃本次") are [TextButton]s underneath it: same tags, same
 * two-stage rule (放弃 still leads to its own confirmation), different weight.
 */
@Composable
internal fun FinishRunDialog(
    state: RunUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onAbandon: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("结束本次跑步？") },
        text = {
            Text(
                buildString {
                    append("当前用时 ${formatTimer(state.elapsedMillis)}，")
                    append("已跑 ${formatDistance(state.distanceMeters.roundToInt())}，")
                    append("通过 ${state.checkpointsPassed}/${state.checkpointsTotal} 个点位。")
                    if (state.samples.isEmpty()) append("本次没有定位，轨迹是空的。")
                    if (state.status == RunStatus.PAUSED) {
                        append("不想留就选「放弃本次」，记录不会保存。")
                    }
                },
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("confirm_finish"),
            ) {
                Text("结束并保存")
            }
        },
        dismissButton = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("继续跑")
                    }
                    if (state.status == RunStatus.PAUSED) {
                        Spacer(Modifier.width(4.dp))
                        TextButton(
                            onClick = onAbandon,
                            modifier = Modifier.testTag("discard_from_finish"),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        ) {
                            Text("放弃本次")
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun AbandonRunDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("放弃本次跑步？") },
        text = { Text("放弃后本次记录不会保存。计时、距离和点位进度会清零。") },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("confirm_abandon"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("放弃")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("继续跑")
            }
        },
    )
}
