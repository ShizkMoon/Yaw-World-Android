package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.runarea.RunChainStage
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.track.UploadState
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
 * never a full-width band above it, so the map keeps its 48 dp. The two ways out of the sheet —
 * the app bar's MoreVert and this chevron — both open 跑步状态; until the two merge into an
 * anchored menu, the chevron is the one a runner finds without leaving the map.
 */
@Composable
internal fun RunStatusStrip(
    state: RunUiState,
    onOpenSheet: () -> Unit,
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
        onClick = onOpenSheet,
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
                StripAction.NONE -> Icon(
                    Icons.Rounded.KeyboardArrowRight,
                    contentDescription = "详细状态",
                    modifier = Modifier.size(20.dp),
                    tint = content.copy(alpha = 0.7f),
                )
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

/**
 * All the detail the old page kept in permanent cards: run mode, location, chain provenance,
 * upload state, accuracy and the mock-fix warning.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunStatusSheet(
    state: RunUiState,
    onDismiss: () -> Unit,
    onRetryZone: () -> Unit,
    onSwitchArea: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryUpload: () -> Unit,
    onCreate: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // `shape` is left at `BottomSheetDefaults.ExpandedShape`: 28 dp, which is this theme's
        // `shapes.extraLarge`, on the two corners that show and square against the page edge.
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("run_status_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 30.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "跑步状态",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("status_sheet_close"),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            Spacer(Modifier.height(6.dp))
            SheetRow(
                label = "定位",
                value = "${permissionLabel(state.permission)} · " +
                    "${locationLabel(state.locationState)} · ${accuracyLabel(state.accuracyMeters)}",
            )
            if (state.outsideRunArea) {
                SheetAction(
                    text = "使用当前位置",
                    onClick = onSwitchArea,
                    modifier = Modifier.testTag("status_sheet_switch_area"),
                )
            }
            SheetRow(
                label = "上传",
                value = uploadSheetValue(state),
            )
            if (state.zone.zone?.name != null) {
                SheetRow(label = "区域", value = state.zone.zone.name)
            }
            if (state.zoneError != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(
                    text = state.zoneError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("status_sheet_error"),
                )
                if (state.zoneStage == RunChainStage.MODE_UNAVAILABLE) {
                    Text(
                        text = "这个校区暂时只开校园跑（随机/顺序），定点跑没有开放。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SheetAction(
                        text = "重新加载跑步范围",
                        icon = Icons.Rounded.Refresh,
                        onClick = onRetryZone,
                        modifier = Modifier.testTag("status_sheet_chain_retry"),
                    )
                }
            }
            if (state.locationState is LocationState.Failed ||
                state.locationState == LocationState.ServiceDisabled ||
                !state.permission.granted
            ) {
                SheetAction(
                    text = if (
                        state.locationState ==
                        LocationState.ServiceDisabled
                    ) {
                        "打开系统定位设置"
                    } else {
                        "允许定位"
                    },
                    onClick = {
                        if (state.permission.granted &&
                            state.locationState ==
                            LocationState.ServiceDisabled
                        ) {
                            onOpenSettings()
                        } else {
                            onRequestPermission()
                        }
                    },
                    modifier = Modifier.testTag("status_sheet_location_action"),
                )
            }
            if (state.mockFix || state.usedMockFix) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = if (state.status == RunStatus.RUNNING) {
                            "检测到模拟位置：轨迹不计入有效成绩。"
                        } else {
                            "当前定位来自模拟位置，成绩不会有效。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            .testTag("sheet_mock_warning"),
                    )
                }
            }
            if (state.status == RunStatus.FINISHED &&
                state.uploadSupported &&
                (state.upload == UploadState.REFUSED ||
                    (state.upload == UploadState.PENDING && state.uploadExhausted))
            ) {
                SheetAction(
                    text = "重试上传",
                    icon = Icons.Rounded.Refresh,
                    onClick = onRetryUpload,
                    modifier = Modifier.testTag("sheet_upload_retry"),
                )
            }
            SheetAction(
                text = "知道了",
                onClick = onCreate,
                modifier = Modifier.testTag("status_sheet_done"),
            )
        }
    }
}

/**
 * One sheet action: M3's quiet `TextButton`, with an optional leading glyph.
 *
 * The sheet lists seven actions and they are all the same weight — none of them is the page's
 * primary, so none of them is a filled button.
 */
@Composable
private fun SheetAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    TextButton(onClick = onClick, modifier = modifier) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(text)
    }
}

@Composable
private fun SheetRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // A minimum, not a fixed column: at fontScale 2.0 a two-character Chinese label wraps
            // inside 76 dp instead of widening the row.
            modifier = Modifier.widthIn(min = 76.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun uploadSheetValue(state: RunUiState): String {
    if (state.status != RunStatus.FINISHED && state.upload == null) {
        return "等待本次跑步结束"
    }
    val upload = uploadPresentation(state)
    return buildString {
        append(upload.text)
        upload.message?.takeIf { it.isNotBlank() }?.let { append("：").append(it) }
    }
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
 * spec keeps out of the run screen; the status strip says what the runner does, and the exact
 * server policy stays in the sheet's 「跑法」 row.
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
 * over; nothing is being located) and never names the run mode (that is sheet material).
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

/** One line for the strip. Detail belongs in the sheet, never in a second permanent card. */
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
        // still classifies them (the sheet and the tests read it), but the console hides the strip
        // for these two tones — see `showStrip` in RunScreen.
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
