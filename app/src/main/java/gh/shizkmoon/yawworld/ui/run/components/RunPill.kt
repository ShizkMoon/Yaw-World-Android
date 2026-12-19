package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.ui.theme.YawMotion

/**
 * The one floating word on the map: 进行中 or 已暂停, and nothing else.
 *
 * The old pill sat in the header and also narrated 准备 and 已完成; those two are the AI-flavoured
 * ones, because at IDLE the button already says 开始跑步 and at FINISHED it says 开始下一次. What a
 * runner actually needs from a floating label is the state of a run that is otherwise silent: it is
 * running, or it is stopped. So the pill exists only in those two states, floats top-left over the
 * map (where FitoTrack keeps its recording indicator), and takes its colours from the theme —
 * primary while running, neutral gray while paused, surface behind.
 */
@Composable
internal fun RunStatePill(
    status: RunStatus,
    modifier: Modifier = Modifier,
) {
    val model = runPill(status)
    // `AnimatedVisibility` composes its content while exiting too, after `model` has already gone
    // null; the last label is what the exit fades away.
    val shown = rememberLastPill(model)
    val dot = when (shown.dotRole) {
        DotRole.PRIMARY -> MaterialTheme.colorScheme.primary
        // Paused reads as "no longer live": a desaturated gray dot, not a second brand hue.
        DotRole.SECONDARY -> MaterialTheme.colorScheme.outline
    }
    AnimatedVisibility(
        visible = model != null,
        modifier = modifier.testTag("run_state_pill"),
        enter = fadeIn(YawMotion.effects()) +
            scaleIn(YawMotion.fastSpatial(), initialScale = 0.88f),
        exit = fadeOut(YawMotion.fastEffects()) +
            scaleOut(YawMotion.spatial(), targetScale = 0.88f),
    ) {
        Surface(
            // M3's capsule, and M3's own container tone for a raised layer. The 3 dp shadow is the
            // one place on the console where elevation does real work: the pill sits over a moving
            // map, and its edge has to hold against whatever is drawn underneath.
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(8.dp).background(dot, CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = shown.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** What the pill says and which theme colour its dot takes. */
internal data class RunPillModel(
    val text: String,
    val dotRole: DotRole,
)

internal enum class DotRole { PRIMARY, SECONDARY }

/** The visibility rule, pure so a JVM test can pin it without a device. */
internal fun runPill(status: RunStatus): RunPillModel? = when (status) {
    RunStatus.RUNNING -> RunPillModel("进行中", DotRole.PRIMARY)
    RunStatus.PAUSED -> RunPillModel("已暂停", DotRole.SECONDARY)
    RunStatus.IDLE, RunStatus.FINISHED -> null
}

/**
 * The most recent non-null model, kept so an exit animation can finish with a label after the state
 * has already moved on.
 *
 * The write happens in a [SideEffect], after composition: assigning to state inside the composition
 * body queues a recomposition from the frame it is already composing. The one-frame lag is
 * invisible, because the only moment this value matters is the exit, and the exit is already
 * holding the previous label.
 */
@Composable
private fun rememberLastPill(model: RunPillModel?): RunPillModel {
    var last by remember { mutableStateOf(model ?: RunPillModel("进行中", DotRole.PRIMARY)) }
    SideEffect { if (model != null && model != last) last = model }
    return last
}
