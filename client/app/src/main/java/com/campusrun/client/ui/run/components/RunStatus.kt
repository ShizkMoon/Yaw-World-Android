package com.campusrun.client.ui.run.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.location.RunChainStage
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.ui.run.RunUiState
import com.campusrun.client.ui.run.RunViewModel
import com.campusrun.client.ui.theme.CampusMotion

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
 * `floating` is the console's arrangement: the strip hangs over the top of the map as a pill-width
 * card instead of taking a full-width band above it. The two ways out of the sheet — the app bar's
 * MoreVert and this chevron — both open 跑步状态; until the two merge into an anchored menu, the
 * chevron is the one a runner finds without leaving the map.
 */
@Composable
internal fun RunStatusStrip(
    state: RunUiState,
    onOpenSheet: () -> Unit,
    onRetry: (StripAction) -> Unit,
    modifier: Modifier = Modifier,
    floating: Boolean = false,
) {
    val model = statusStripModel(state)
    if (!stripIsVisible(model, notice = null)) return
    // Floating over the map, a transparent SUCCESS/NORMAL strip would have no edge against the
    // basemap, and a 0.55-alpha container lets the roads read through its text. The floating card
    // is opaque with the same tonal roles; the in-flow strip keeps its old wash.
    val targetContainer = when (model.tone) {
        StripTone.ERROR ->
            if (floating) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        StripTone.WARNING ->
            if (floating) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        StripTone.SUCCESS -> if (floating) MaterialTheme.colorScheme.surface else Color.Transparent
        StripTone.NORMAL ->
            if (floating && model.loading) MaterialTheme.colorScheme.surface else Color.Transparent
    }
    val targetContent = when (model.tone) {
        StripTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        StripTone.WARNING -> MaterialTheme.colorScheme.onSecondaryContainer
        StripTone.SUCCESS, StripTone.NORMAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    // Colour only: `effects` is the critically-damped family, so the tint cannot flash through a
    // hue on its way to the target.
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = CampusMotion.effects(),
        label = "strip_container",
    )
    val content by animateColorAsState(
        targetValue = targetContent,
        animationSpec = CampusMotion.effects(),
        label = "strip_content",
    )
    val iconTint = when {
        model.tone == StripTone.SUCCESS -> MaterialTheme.colorScheme.primary
        else -> content
    }
    Surface(
        onClick = onOpenSheet,
        modifier = modifier
            .then(if (floating) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
            .height(48.dp)
            .testTag("run_status_strip"),
        shape = if (floating) RoundedCornerShape(50) else MaterialTheme.shapes.medium,
        color = container,
        shadowElevation = if (floating) 3.dp else 0.dp,
        tonalElevation = if (floating) 2.dp else 0.dp,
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
                    fadeIn(CampusMotion.effects()) togetherWith fadeOut(CampusMotion.fastEffects())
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
                            tint = iconTint,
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
                    modifier = Modifier.size(44.dp).testTag("run_status_retry"),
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
                ) {
                    Text("允许", color = content)
                }
                StripAction.OPEN_SETTINGS -> TextButton(
                    onClick = { onRetry(StripAction.OPEN_SETTINGS) },
                    modifier = Modifier.testTag("run_status_retry"),
                ) {
                    Text("设置", color = content)
                }
                // A confirmation, not an automatic swap: the points on the map stay put until the
                // runner says they really are at a different campus.
                StripAction.SWITCH_AREA -> TextButton(
                    onClick = { onRetry(StripAction.SWITCH_AREA) },
                    modifier = Modifier.testTag("run_status_switch_area"),
                ) {
                    Text("切换", color = content)
                }
            }
        }
    }
}

private fun stripIcon(tone: StripTone): ImageVector = when (tone) {
    StripTone.ERROR -> Icons.Rounded.WarningAmber
    StripTone.WARNING -> Icons.Rounded.LocationOff
    StripTone.SUCCESS -> Icons.Rounded.MyLocation
    StripTone.NORMAL -> Icons.Rounded.Route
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
    onReloadBasemap: () -> Unit,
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
                label = "跑法",
                value = policyValue(state),
            )
            SheetRow(
                label = "定位",
                value = "${permissionLabel(state.permission)} · " +
                    "${locationLabel(state.locationState)} · ${accuracyLabel(state.accuracyMeters)}",
            )
            SheetRow(
                label = "跑区来源",
                value = chainValue(state),
            )
            SheetRow(
                label = "底图",
                value = basemapValue(state),
            )
            // Not gated on a failure: a campus that was built while Overpass was rate-limiting (or
            // while it had no buildings imported) stays thin until someone asks again, and the old
            // build had no way to ask at all short of clearing app data.
            TextButton(
                onClick = onReloadBasemap,
                modifier = Modifier.testTag("status_sheet_basemap_retry"),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("重新下载底图")
            }
            if (state.outsideRunArea) {
                TextButton(
                    onClick = onSwitchArea,
                    modifier = Modifier.testTag("status_sheet_switch_area"),
                ) {
                    Text("切换到当前跑区")
                }
            }
            SheetRow(
                label = "上传",
                value = uploadSheetValue(state),
            )
            if (state.zone.zone?.name != null) {
                SheetRow(label = "跑区", value = state.zone.zone.name)
            }
            if (state.zoneError != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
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
                    TextButton(
                        onClick = onRetryZone,
                        modifier = Modifier.testTag("status_sheet_chain_retry"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("重新加载跑区")
                    }
                }
            }
            if (state.locationState is com.campusrun.client.data.location.LocationState.Failed ||
                state.locationState == com.campusrun.client.data.location.LocationState.ServiceDisabled ||
                !state.permission.granted
            ) {
                TextButton(
                    onClick = {
                        if (state.permission.granted &&
                            state.locationState ==
                            com.campusrun.client.data.location.LocationState.ServiceDisabled
                        ) {
                            onOpenSettings()
                        } else {
                            onRequestPermission()
                        }
                    },
                    modifier = Modifier.testTag("status_sheet_location_action"),
                ) {
                    Text(
                        if (state.locationState ==
                            com.campusrun.client.data.location.LocationState.ServiceDisabled
                        ) {
                            "打开系统定位设置"
                        } else {
                            "允许定位"
                        },
                    )
                }
            }
            if (state.mockFix || state.usedMockFix) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = if (state.status == com.campusrun.client.data.model.RunStatus.RUNNING) {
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
            if (state.status == com.campusrun.client.data.model.RunStatus.FINISHED &&
                state.uploadSupported &&
                (state.upload == UploadState.REFUSED ||
                    (state.upload == UploadState.PENDING && state.uploadExhausted))
            ) {
                TextButton(
                    onClick = onRetryUpload,
                    modifier = Modifier.testTag("sheet_upload_retry"),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("重试上传")
                }
            }
            TextButton(onClick = onCreate, modifier = Modifier.testTag("status_sheet_done")) {
                Text("知道了")
            }
        }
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
            modifier = Modifier.width(76.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun policyValue(state: RunUiState): String {
    val mode = RunViewModel.modeLabel(state.policyMode)
    val policy = state.zone.policy
    val min = policy.minDistanceMeters
    return buildString {
        append(mode)
        if (state.policyMode != null) append(" · policy=${policy.policy}")
        if (min > 0) append(" · 最低 ${min} m")
    }
}

internal fun chainValue(state: RunUiState): String {
    fun mark(ok: Boolean, failed: Boolean) = when {
        ok -> "✓"
        failed -> "✕"
        state.zoneLoading -> "…"
        else -> "·"
    }
    val policyOk = state.policyMode != null
    val policyFailed = state.zoneStage == RunChainStage.POLICY ||
        state.zoneStage == RunChainStage.MODE_UNAVAILABLE
    val fenceOk = state.zone.fence != null || state.zone.zone != null
    val fenceFailed = state.zoneStage == RunChainStage.FENCE
    val pointsOk = state.checkpointsTotal > 0
    val pointsFailed = state.zoneStage == RunChainStage.POINTS
    // A cached answer is the normal state, but a runner who sees different points after tapping
    // 刷新 needs to know that the ones before came from disk rather than from a stale screen.
    val source = if (state.zoneFromCache) " · 本机缓存" else ""
    return "跑法 ${mark(policyOk, policyFailed)} → 围栏 ${mark(fenceOk, fenceFailed)} → " +
        "点位 ${mark(pointsOk, pointsFailed)}$source"
}

/** The 底图 row: what the map has under the run overlay, and why it is empty when it is. */
internal fun basemapValue(state: RunUiState): String {
    val stats = state.basemapStats
    return when {
        stats == null -> "还没开始下载"
        stats.loading -> "正在下载…"
        stats.error != null && stats.roads == 0 && stats.buildings == 0 -> "下载失败：${stats.error}"
        stats.error != null -> "${stats.roads} 条路 / ${stats.buildings} 个建筑 · 上次更新失败"
        stats.roads == 0 && stats.buildings == 0 -> "这个校区还没有可用底图"
        else -> "${stats.roads} 条路 / ${stats.buildings} 个建筑"
    }
}

private fun uploadSheetValue(state: RunUiState): String {
    if (state.status != com.campusrun.client.data.model.RunStatus.FINISHED && state.upload == null) {
        return "等待本次跑步结束"
    }
    val upload = uploadPresentation(state)
    return buildString {
        append(upload.text)
        upload.message?.takeIf { it.isNotBlank() }?.let { append("：").append(it) }
    }
}
