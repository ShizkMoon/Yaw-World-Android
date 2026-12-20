package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.ui.components.AppDialog
import gh.shizkmoon.yawworld.ui.components.AppDialogBody
import gh.shizkmoon.yawworld.ui.components.AppDialogTitle
import gh.shizkmoon.yawworld.ui.components.DialogButtonRow
import gh.shizkmoon.yawworld.ui.components.DialogButtons
import gh.shizkmoon.yawworld.ui.components.DialogPrimaryButton
import gh.shizkmoon.yawworld.ui.components.DialogSecondaryButton
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatTimer
import kotlin.math.roundToInt

/**
 * The two-stage finish dialog.
 *
 * The primary "结束并保存" owns the full bottom row. Above it, the two ways out sit side by side:
 * "放弃本次" (only while paused) on the left as the destructive capsule, "继续跑" on the right
 * as the neutral capsule. Same tags, same two-stage rule (放弃 still leads to its own
 * confirmation), different weight.
 */
@Composable
internal fun FinishRunDialog(
    state: RunUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onAbandon: () -> Unit,
) {
    AppDialog(onDismissRequest = onDismiss) {
        AppDialogTitle("结束本次跑步？")
        Spacer(Modifier.height(8.dp))
        AppDialogBody(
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
        Spacer(Modifier.height(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButtonRow {
                if (state.status == RunStatus.PAUSED) {
                    DialogPrimaryButton(
                        text = "放弃本次",
                        onClick = onAbandon,
                        destructive = true,
                        modifier = Modifier.weight(1f).testTag("discard_from_finish"),
                    )
                }
                DialogSecondaryButton(
                    text = "继续跑",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
            DialogPrimaryButton(
                text = "结束并保存",
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth().testTag("confirm_finish"),
            )
        }
    }
}

@Composable
internal fun AbandonRunDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppDialog(onDismissRequest = onDismiss) {
        AppDialogTitle("放弃本次跑步？")
        Spacer(Modifier.height(8.dp))
        AppDialogBody("放弃后本次记录不会保存。计时、距离和点位进度会清零。")
        Spacer(Modifier.height(20.dp))
        DialogButtons(
            negativeText = "继续跑",
            onNegative = onDismiss,
            positiveText = "放弃",
            onPositive = onConfirm,
            positiveDestructive = true,
            positiveModifier = Modifier.testTag("confirm_abandon"),
        )
    }
}
