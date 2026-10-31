package com.campusrun.client.ui.run.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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

/**
 * One compact line under the header. It is the only permanent place for location and chain
 * status; tapping it opens the detail sheet.
 */
@Composable
internal fun RunStatusStrip(
    state: RunUiState,
    onOpenSheet: () -> Unit,
    onRetry: (StripAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = statusStripModel(state)
    // P2-7: a healthy strip is a line of text, not a button. No border, no fill — the only thing
    // that paints is a problem tone, so colour on this row always means "something is wrong".
    // The chevron stays: it is the only cue that the row opens the detail sheet.
    val healthy = model.tone == StripTone.NORMAL || model.tone == StripTone.SUCCESS
    val container = when (model.tone) {
        StripTone.ERROR -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        StripTone.WARNING -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        StripTone.SUCCESS, StripTone.NORMAL -> Color.Transparent
    }
    val content = when (model.tone) {
        StripTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        StripTone.WARNING -> MaterialTheme.colorScheme.onSecondaryContainer
        StripTone.SUCCESS, StripTone.NORMAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val iconTint = when {
        model.tone == StripTone.SUCCESS -> MaterialTheme.colorScheme.primary
        else -> content
    }
    Surface(
        onClick = onOpenSheet,
        modifier = modifier.fillMaxWidth().height(48.dp).testTag("run_status_strip"),
        shape = MaterialTheme.shapes.medium,
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(
                start = if (healthy) 0.dp else 12.dp,
                end = 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (model.loading) {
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
    return "跑法 ${mark(policyOk, policyFailed)} → 围栏 ${mark(fenceOk, fenceFailed)} → " +
        "点位 ${mark(pointsOk, pointsFailed)}"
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
