package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.ui.run.RunUiState
import gh.shizkmoon.yawworld.ui.run.RunViewModel
import gh.shizkmoon.yawworld.ui.theme.YawMotion

/**
 * The height of the status strip that hangs over the top of the map.
 *
 * 48 dp for the action that sits on it, plus 2 dp of air above and below. The console places the
 * map's overlays from this number rather than from its own copy of it.
 */
internal val STATUS_STRIP_HEIGHT = 52.dp

/**
 * The problem line — and only when there is a problem.
 *
 * A healthy run shows nothing here: 时长/距离/配速 already say the run is live, and the strip's
 * "顺序打卡 · ±5 m" was a fourth reading of the same state that cost 48 dp of map. ERROR and
 * WARNING tones still get the line, its tint, and the action that fixes them (retry, allow,
 * settings, switch area); SUCCESS and NORMAL render zero height.
 *
 * A NORMAL tone is still reachable while `zoneLoading` is true (the model turns loading into a
 * NORMAL row); that row is the one exception, because a spinner is the only thing on screen
 * saying the zone is being re-fetched.
 *
 * The strip is the console's arrangement: it hangs over the top of the map as a pill-width card,
 * never a full-width band above it, so the map keeps its 48 dp. It is a status card rather than a
 * button: only its own action (retry, allow, settings, switch) is tappable.
 */
@Composable
internal fun RunStatusStrip(
    state: RunUiState,
    onRetry: (StripAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = statusStripModel(state)
    if (!stripIsVisible(model, notice = null)) return
    // Over the basemap a transparent container would have no edge and a 0.55-alpha one lets the
    // roads read through its text, so the card is opaque on the token every floating layer shares.
    //
    // Two tones reach this line: a problem, which owns its container, and a zone being re-fetched,
    // which is the only NORMAL the visibility rule lets through. SUCCESS never gets here (a healthy
    // run shows nothing), so neither a transparent container nor a success branch exists below.
    val targetContainer = when (model.tone) {
        StripTone.ERROR -> MaterialTheme.colorScheme.errorContainer
        // A wash apart from ERROR's red: with no secondary family left, the primary container is
        // the scheme's only other tint.
        StripTone.WARNING -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    // A small card over the basemap: one 3 dp shadow, the same one the state pill carries, because
    // at this size a 1 dp edge is invisible against a satellite tile.
    val targetContent = when (model.tone) {
        StripTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        StripTone.WARNING -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    // Colour only: `effects` is the critically-damped family, so the tint cannot flash through a
    // hue on its way to the target.
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = YawMotion.effects(),
        label = "strip_container",
    )
    val content by animateColorAsState(
        targetValue = targetContent,
        animationSpec = YawMotion.effects(),
        label = "strip_content",
    )
    Surface(
        modifier = modifier
            .widthIn(max = 320.dp)
            // The retry button is a 48 dp touch target; the strip leaves 2 dp above and below it.
            .height(STATUS_STRIP_HEIGHT)
            .testTag("run_status_strip"),
        shape = MaterialTheme.shapes.large,
        color = container,
        // Shadow only. `tonalElevation` tints the container with M3's elevation overlay on top of
        // the animated colour, so the strip never came to rest on the token it animated to.
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The spinner and the tone icon crossfade instead of replacing each other in one
            // frame; the slot is a fixed 18 dp box so neither the row nor the text shifts.
            AnimatedContent(
                targetState = model.loading,
                transitionSpec = {
                    fadeIn(YawMotion.effects()) togetherWith fadeOut(YawMotion.fastEffects())
                },
                contentAlignment = Alignment.Center,
                label = "strip_leading",
            ) { loading ->
                Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            imageVector = stripIcon(model.tone),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = content,
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = model.text,
                style = MaterialTheme.typography.bodyMedium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (model.action) {
                StripAction.NONE -> Unit
                StripAction.RETRY_ZONE -> IconButton(
                    onClick = { onRetry(StripAction.RETRY_ZONE) },
                    modifier = Modifier.size(48.dp).testTag("run_status_retry"),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "重试",
                        modifier = Modifier.size(19.dp),
                        tint = content,
                    )
                }
                StripAction.REQUEST_PERMISSION -> TextButton(
                    onClick = { onRetry(StripAction.REQUEST_PERMISSION) },
                    modifier = Modifier.testTag("run_status_retry"),
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                ) {
                    Text("允许")
                }

                StripAction.OPEN_SETTINGS -> TextButton(
                    onClick = { onRetry(StripAction.OPEN_SETTINGS) },
                    modifier = Modifier.testTag("run_status_retry"),
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                ) {
                    Text("设置")
                }

                // A confirmation, not an automatic swap: the points on the map stay put until the
                // runner says they really are at a different campus.
                StripAction.SWITCH_AREA -> TextButton(
                    onClick = { onRetry(StripAction.SWITCH_AREA) },
                    modifier = Modifier.testTag("run_status_switch_area"),
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                ) {
                    Text("切换")
                }
            }
        }
    }
}

private fun stripIcon(tone: StripTone): ImageVector = when (tone) {
    StripTone.ERROR -> Icons.Rounded.WarningAmber
    StripTone.WARNING -> Icons.Rounded.LocationOff
    // NORMAL, the only other tone the strip draws: the zone is being re-fetched.
    else -> Icons.Rounded.Route
}

internal enum class StripTone { NORMAL, SUCCESS, WARNING, ERROR }

internal enum class StripAction {
    NONE,
    RETRY_ZONE,
    REQUEST_PERMISSION,
    OPEN_SETTINGS,

    /** The anchor has been off-campus long enough: ask before swapping the points under the runner. */
    SWITCH_AREA,
}

internal data class StatusStripModel(
    val text: String,
    val tone: StripTone,
    val action: StripAction,
    val loading: Boolean = false,
)

/**
 * The run mode in the runner's words. [RunViewModel.modeLabel] ("顺序跑"/"随机跑") is jargon the
 * spec keeps out of the run screen; the strip says what the runner does.
 */
internal fun plainModeLabel(mode: RunMode?): String? = when (mode) {
    RunMode.RANDOM -> "自由打卡"
    RunMode.SEQUENCE -> "顺序打卡"
    RunMode.DESTINATION -> "定点打卡"
    RunMode.UNKNOWN, null -> null
}

/**
 * The FINISHED strip's one sentence.
 *
 * A run that has ended is a summary, not a console: it must never read 「等待定位」 (the run is
 * over; nothing is being located) and never names the run mode.
 *
 * The strip says the state and stops. Upload belongs to the one line directly above the button
 * ([uploadPresentation]); saying 已上传/未上传 here as well put the same fact on two lines 40 dp
 * apart, and the strip's job is the run, not the network.
 */
internal fun finishedSummary(): String = "本次已完成"

/**
 * Whether the console gives the strip any height at all.
 *
 * The strip exists for problems. SUCCESS is a healthy fix and NORMAL is an idle sentence the button
 * and the numbers already say — both render 0 dp. The one NORMAL exception is `loading`, where the
 * spinner is the only thing on screen saying the zone is being re-fetched.
 *
 * The permission / system-location blockers are also 0 dp: [secondaryNotice] already puts that
 * sentence, with its action, under the primary button, and a second copy half a screen away costs
 * the map 54 dp. This is the rule `RunScreen` calls; the strip itself repeats the tone check so a
 * future caller cannot re-add the duplicate by accident.
 */
internal fun stripIsVisible(model: StatusStripModel, notice: SecondaryNotice?): Boolean {
    if (notice != null &&
        (notice.kind == SecondaryNotice.Kind.PERMISSION ||
            notice.kind == SecondaryNotice.Kind.SERVICE_OFF)
    ) {
        return false
    }
    return model.tone != StripTone.SUCCESS && (model.tone != StripTone.NORMAL || model.loading)
}

/** One line for the strip; it is the only status detail the console carries. */
internal fun statusStripModel(state: RunUiState): StatusStripModel {
    val mode = plainModeLabel(state.policyMode)
    return when {
        // FINISHED and PAUSED describe the run, not the chain and not the GPS. Checked before the
        // chain branches because a finished run that lost its zone would otherwise keep a retry
        // line on screen long after there is anything to retry for.
        state.status == RunStatus.FINISHED -> StatusStripModel(
            text = finishedSummary(),
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        state.status == RunStatus.PAUSED -> StatusStripModel(
            text = "已暂停",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        state.zoneLoading -> StatusStripModel(
            text = "正在加载跑步范围…",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
            loading = true,
        )
        // Points on screen and a failed refresh: the run is still startable, and the sentence is
        // about the refresh. It gets a warning tone and the retry button, not the error panel that
        // made a working campus look broken.
        state.zoneError != null && RunViewModel.hasUsablePoints(state) -> StatusStripModel(
            text = state.zoneError,
            tone = StripTone.WARNING,
            action = StripAction.RETRY_ZONE,
        )
        state.zoneError != null -> StatusStripModel(
            text = state.zoneError,
            tone = StripTone.ERROR,
            action = StripAction.RETRY_ZONE,
        )
        // Only offered when a run could actually start here; the points stay the ones on screen
        // until the runner taps, so a bad fix never silently renumbers them.
        state.outsideRunArea && RunViewModel.hasUsablePoints(state) -> StatusStripModel(
            text = "已离开原跑步范围",
            tone = StripTone.WARNING,
            action = StripAction.SWITCH_AREA,
        )
        // Permission and the system location switch are the button's business, not the strip's:
        // the one line under 开始跑步 already carries the fix, with the action next to it. The model
        // still classifies them for the tests, but the console hides the strip for these two
        // tones — see `showStrip` in RunScreen.
        state.permission == LocationPermission.DENIED_PERMANENTLY -> StatusStripModel(
            text = "定位权限已被永久拒绝",
            tone = StripTone.WARNING,
            action = StripAction.OPEN_SETTINGS,
        )
        !state.permission.granted -> StatusStripModel(
            text = "需要定位权限",
            tone = StripTone.WARNING,
            action = StripAction.REQUEST_PERMISSION,
        )
        state.locationState == LocationState.ServiceDisabled -> StatusStripModel(
            text = "系统定位已关闭",
            tone = StripTone.WARNING,
            action = StripAction.OPEN_SETTINGS,
        )
        state.locationState is LocationState.Failed -> StatusStripModel(
            text = "定位失败",
            tone = StripTone.ERROR,
            action = StripAction.REQUEST_PERMISSION,
        )

        state.mockFix || state.usedMockFix -> StatusStripModel(
            text = "模拟位置：本次成绩无效",
            tone = StripTone.ERROR,
            action = StripAction.NONE,
        )
        state.locationState is LocationState.Acquiring -> StatusStripModel(
            text = "正在获取 GPS 信号",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
            loading = true,
        )
        state.locationState is LocationState.Active -> StatusStripModel(
            text = buildString {
                append(mode ?: "定位已就绪")
                val accuracy = accuracyLabel(state.accuracyMeters)
                // A fix with no reported accuracy is still good news; "· —" would read as missing.
                if (accuracy != "—") append(" · ").append(accuracy)
            },
            tone = StripTone.SUCCESS,
            action = StripAction.NONE,
        )
        // The campus is in the header, so this line never repeats it; it says the mode and what the
        // location is doing, which is the only thing the strip is for when nothing is wrong.
        // Only IDLE and RUNNING reach this branch (FINISHED/PAUSED returned above).
        mode != null -> StatusStripModel(
            text = "$mode · 等待定位",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
        else -> StatusStripModel(
            text = "正在准备跑步范围",
            tone = StripTone.NORMAL,
            action = StripAction.NONE,
        )
    }
}
