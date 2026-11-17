package com.campusrun.client.ui.run.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.ui.theme.LocalCampusStyle
import com.campusrun.client.ui.theme.floatingSurface

/**
 * The one floating word on the map: 进行中 or 已暂停, and nothing else.
 *
 * The old pill sat in the header and also narrated 准备 and 已完成; those two are the AI-flavoured
 * ones, because at IDLE the button already says 开始跑步 and at FINISHED it says 开始下一次. What a
 * runner actually needs from a floating label is the state of a run that is otherwise silent: it is
 * running, or it is stopped. So the pill exists only in those two states, floats top-left over the
 * map (where FitoTrack keeps its recording indicator), and takes its colours from the theme —
 * primary while running, secondary while paused, surface behind.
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
        DotRole.SECONDARY -> MaterialTheme.colorScheme.secondary
    }
    AnimatedVisibility(
        visible = model != null,
        modifier = modifier.testTag("run_state_pill"),
        enter = fadeIn(CampusMotion.effects()) +
            scaleIn(CampusMotion.fastSpatial(), initialScale = 0.88f),
        exit = fadeOut(CampusMotion.fastEffects()) +
            scaleOut(CampusMotion.spatial(), targetScale = 0.88f),
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            // The pill is a card over the map like the strip and the panel: one floating token, so
            // the alpha now tints that container instead of the page surface.
            color = MaterialTheme.colorScheme.floatingSurface.copy(alpha = 0.88f),
            tonalElevation = 2.dp,
            // The skin's card shadow: the pill floats over a moving map, which is the one place on
            // the console where the shadow is doing real work rather than styling.
            shadowElevation = LocalCampusStyle.current.cardShadow,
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
 * The most recent non-null model. Not a side effect: the write is idempotent for a given model, and
 * it is what lets an exit animation finish with a label after the state has already moved on.
 */
@Composable
private fun rememberLastPill(model: RunPillModel?): RunPillModel {
    var last by remember { mutableStateOf(model ?: RunPillModel("进行中", DotRole.PRIMARY)) }
    if (model != null && model != last) last = model
    return last
}
