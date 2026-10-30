package com.campusrun.client.ui.run

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.RunChainStage
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.ui.components.EmptyState
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.components.LoadingState
import com.campusrun.client.ui.components.SectionHeading
import com.campusrun.client.ui.components.StatusPill
import com.campusrun.client.util.BuildLabels
import com.campusrun.client.util.formatDistance
import com.campusrun.client.util.formatPaceValue
import com.campusrun.client.util.formatRecordTime
import com.campusrun.client.util.formatTimer
import kotlin.math.roundToInt

@Composable
fun RunScreen(
    viewModel: RunViewModel,
    displayName: String,
    onBindTeacher: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val teacher by viewModel.selectedTeacher.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showFinishDialog by remember { mutableStateOf(false) }
    var showAbandonDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.DENIED
            },
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { onMessage(it) }
    }

    // Permission may have been granted (or revoked) while the app was in the background, and the
    // system location toggle may have changed. Both are re-read on every resume.
    LifecycleResumeEffect(viewModel) {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.NOT_REQUESTED
            },
        )
        // A startable run needs a live fix, so the subscription runs on the idle screen too;
        // otherwise the gate card could never leave Acquiring. The system location toggle is
        // re-read on every resume by DefaultLocationProvider.start(), which is what brings the
        // "系统定位是关的" card back after the runner returns from settings.
        viewModel.ensureLocationUpdates()
        viewModel.refreshZone()
        onPauseOrDispose { }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("run_screen"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = 14.dp,
            bottom = 28.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = BuildLabels.APP_TITLE,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle(uiState, teacher, displayName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusPill(
                    text = statusLabel(uiState.status),
                    containerColor = statusColor(uiState.status).copy(alpha = 0.16f),
                    contentColor = statusColor(uiState.status),
                )
            }
        }

        // Not just IDLE: the start gate can be passed on a cached fix and lose the signal mid-run.
        // While running the same card is the compact "no GPS right now" hint.
        if (uiState.status != RunStatus.FINISHED) {
            item {
                LocationGate(
                    state = uiState,
                    compact = uiState.status != RunStatus.IDLE,
                    onRequestPermission = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onOpenSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )
            }
        }

        item {
            CampusMapCard(uiState = uiState, onRetry = viewModel::refreshZone)
        }

        item {
            MetricsCard(uiState = uiState)
        }

        if (uiState.usedMockFix || uiState.mockFix) {
            item {
                WarningBanner(
                    text = if (uiState.status == RunStatus.RUNNING) {
                        "检测到模拟位置：本次轨迹不计入有效成绩，记录仍只保存在本机。"
                    } else {
                        "当前定位来自模拟位置，成绩不会有效。"
                    },
                    modifier = Modifier.testTag("mock_warning"),
                )
            }
        }

        item {
            RunControls(
                uiState = uiState,
                teacher = teacher,
                onStart = viewModel::startRun,
                onPause = viewModel::pauseRun,
                onResume = viewModel::resumeRun,
                onFinish = { showFinishDialog = true },
                onAbandon = { showAbandonDialog = true },
                onReset = viewModel::resetToIdle,
                onBindTeacher = onBindTeacher,
            )
        }

        item {
            SectionHeading(
                title = "本机记录",
                trailing = {
                    if (uiState.savedRuns.isNotEmpty()) {
                        TextButton(onClick = { showClearDialog = true }) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("清空")
                        }
                    }
                },
            )
        }

        item {
            Text(
                text = "只保存在这台设备上，不上传服务器。",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (uiState.savedRuns.isEmpty()) {
            item {
                EmptyState(
                    title = "还没有跑步记录",
                    description = "在校园里跑一次，轨迹会留在这台设备上。",
                    icon = Icons.Rounded.DirectionsRun,
                )
            }
        } else {
            items(uiState.savedRuns, key = { it.id }) { run ->
                SavedRunCard(run)
            }
        }
    }

    if (showFinishDialog) {
        AlertDialog(
            onDismissRequest = { showFinishDialog = false },
            title = { Text("结束本次跑步？") },
            text = {
                Text(
                    "当前用时 ${formatTimer(uiState.elapsedMillis)}，" +
                        "已跑 ${formatDistance(uiState.distanceMeters.roundToInt())}，" +
                        "通过 ${uiState.checkpointsPassed}/${uiState.checkpointsTotal} 个点位。" +
                        (if (uiState.samples.isEmpty()) "本次没有定位，轨迹是空的。" else "") +
                        "结束后只保存到本机。" +
                        (if (uiState.status == RunStatus.PAUSED) "不想留就选「放弃本次」，记录不会保存。" else ""),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showFinishDialog = false
                        viewModel.finishRun()
                    },
                    modifier = Modifier.testTag("confirm_finish"),
                ) {
                    Text("结束并保存")
                }
            },
            dismissButton = {
                if (uiState.status == RunStatus.PAUSED) {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { showFinishDialog = false }) { Text("继续跑") }
                        // Quiet on purpose: the destructive exit must not read as the primary
                        // action next to "结束并保存".
                        TextButton(
                            onClick = {
                                showFinishDialog = false
                                showAbandonDialog = true
                            },
                            modifier = Modifier.testTag("discard_from_finish"),
                        ) {
                            Text(
                                text = "放弃本次",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                } else {
                    TextButton(onClick = { showFinishDialog = false }) { Text("继续跑") }
                }
            },
        )
    }

    if (showAbandonDialog) {
        AlertDialog(
            onDismissRequest = { showAbandonDialog = false },
            title = { Text("放弃本次跑步？") },
            text = { Text("放弃后本次记录不会保存。计时、距离和点位进度会清零。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAbandonDialog = false
                        viewModel.abandonRun()
                    },
                    modifier = Modifier.testTag("confirm_abandon"),
                ) {
                    Text("放弃", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAbandonDialog = false }) { Text("继续跑") }
            },
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空本机记录？") },
            text = { Text("会删除这台设备上保存的全部轨迹，无法撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearSavedRuns()
                    },
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CampusMapCard(uiState: RunUiState, onRetry: () -> Unit) {
    // Read once at the card level, not inside the Canvas: `CampusRoads.load` is process-cached, but
    // calling it per draw pass would still re-enter the synchronized block on every frame.
    val bundled = remembersBundled(LocalContext.current)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            when {
                uiState.zoneLoading -> LoadingState(label = "正在加载跑区点位")
                uiState.zoneError != null -> ZoneErrorRow(
                    message = uiState.zoneError,
                    stage = uiState.zoneStage,
                    onRetry = onRetry,
                )
                uiState.checkpointsTotal == 0 -> EmptyState(
                    title = "还没有点位",
                    description = "服务端没有返回这个跑区的点位，点「重试」再试一次。",
                    icon = Icons.Rounded.Flag,
                )
                uiState.policyMode != null -> ModeRow(
                    text = "本次跑法：${RunViewModel.modeLabel(uiState.policyMode)}" +
                        (uiState.zone.fence?.let { " · ${it.name}" }?.takeIf { it.isNotBlank() } ?: ""),
                )
                else -> Unit
            }
            CampusMap(
                zone = uiState.zone,
                samples = uiState.samples,
                current = (uiState.locationState as? LocationState.Active)?.fix?.gcj02,
                checkpointStates = uiState.checkpointStates,
                accuracyMeters = uiState.accuracyMeters,
                // The ordinals on the map are the server's array order; they only mean "visit them
                // in this order" when the server said `policy=1`.
                sequential = uiState.policyMode == RunMode.SEQUENCE,
                // OSM basemap in GCJ-02 (© OpenStreetMap contributors). The one built on device
                // for this account's fence wins; the bundled extract is the offline fallback, and
                // `CampusMap` drops it when it belongs to a different campus.
                roads = uiState.basemap ?: bundled,
                modifier = Modifier.padding(top = if (uiState.zoneLoading || uiState.zoneError != null) 8.dp else 0.dp),
            )
        }
    }
}

/**
 * The chain failed. The sentence is already the one to show (no `HTTP 404: Not Found` reaches
 * here — see `ApiErrorText`); the stage only adds what the runner can do about it.
 */
@Composable
private fun ZoneErrorRow(message: String?, stage: RunChainStage?, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .testTag("run_chain_error"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.WarningAmber,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = message.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            if (stage == RunChainStage.MODE_UNAVAILABLE) {
                Text(
                    text = "这个校区暂时只开校园跑（随机/顺序），定点跑没有开放。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("run_mode_unavailable_hint"),
                )
            }
        }
        if (stage != RunChainStage.MODE_UNAVAILABLE) {
            TextButton(onClick = onRetry, modifier = Modifier.testTag("run_chain_retry")) {
                Text("重试")
            }
        }
    }
}

/** One quiet line naming the run mode the server assigned. */
@Composable
private fun ModeRow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).testTag("run_mode_label"),
    )
}

@Composable
private fun MetricsCard(uiState: RunUiState) {
    val sequential = uiState.policyMode == RunMode.SEQUENCE
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                BigMetric(
                    value = formatTimer(uiState.elapsedMillis),
                    label = "已用时长",
                    modifier = Modifier.weight(1f),
                    testTag = "metric_time",
                )
                BigMetric(
                    value = String.format(java.util.Locale.ROOT, "%.2f", uiState.distanceMeters / 1000.0),
                    label = "距离 (km)",
                    modifier = Modifier.weight(1f),
                    testTag = "metric_distance",
                )
            }
            Spacer(Modifier.height(12.dp))
            Hairline()
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                SmallMetric(
                    value = formatPaceValue(uiState.currentPaceSecondsPerKm),
                    label = "当前配速",
                    modifier = Modifier.weight(1f),
                    testTag = "metric_pace",
                )
                SmallMetric(
                    value = "${uiState.checkpointsPassed}/${uiState.checkpointsTotal}",
                    label = "已通过点位",
                    modifier = Modifier.weight(1f),
                    testTag = "metric_points",
                )
                SmallMetric(
                    value = accuracyText(uiState.accuracyMeters),
                    label = "定位精度",
                    modifier = Modifier.weight(1f),
                    testTag = "metric_accuracy",
                )
            }
            val next = uiState.nextCheckpoint
            if (uiState.status == RunStatus.RUNNING && next != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Flag,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = buildString {
                            // The ordinal is only claimed as an order when the server said
                            // `policy=1`; a random run's points happen to be listed 1..N too, and
                            // calling that "第 N 个" would read as a required order.
                            if (sequential) append("下一个（第 ${next.order} 个）：") else append("下一个：")
                            append(next.name)
                            if (!next.distanceMeters.isNaN()) {
                                append(" · ")
                                append(if (next.distanceMeters >= 1000) {
                                    String.format(java.util.Locale.ROOT, "%.1f km", next.distanceMeters / 1000.0)
                                } else {
                                    "${next.distanceMeters.roundToInt()} m"
                                })
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("next_checkpoint"),
                    )
                }
                if (sequential) {
                    Text(
                        text = RunViewModel.SEQUENCE_HINT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier
                            .padding(start = 22.dp, top = 2.dp)
                            .testTag("sequence_hint"),
                    )
                }
            }
        }
    }
}

@Composable
private fun BigMetric(value: String, label: String, modifier: Modifier, testTag: String) {
    Column(modifier = modifier.testTag(testTag)) {
        Text(
            text = value,
            style = MaterialTheme.typography.displayMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SmallMetric(value: String, label: String, modifier: Modifier, testTag: String) {
    Column(modifier = modifier.testTag(testTag)) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RunControls(
    uiState: RunUiState,
    teacher: Teacher?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onAbandon: () -> Unit,
    onReset: () -> Unit,
    onBindTeacher: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("run_panel"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            when (uiState.status) {
                RunStatus.IDLE -> {
                    // The teacher line is a note, never a gate: binding decides whether the result
                    // is credited to a course, not whether the runner may run. Until e2e round 2
                    // this branch replaced the whole button when nothing was bound, so a
                    // `quitClass=1` account could never start.
                    val teacherNote = RunViewModel.bindingNote(uiState, teacher)
                    if (teacherNote != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = teacherNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f).testTag("teacher_note"),
                            )
                            TextButton(
                                onClick = onBindTeacher,
                                modifier = Modifier.testTag("bind_teacher_cta"),
                            ) { Text("去绑定") }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Button(
                        onClick = onStart,
                        enabled = RunViewModel.canStart(uiState),
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("run_start"),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(21.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("开始跑步")
                    }
                    if (!RunViewModel.canStart(uiState)) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = RunViewModel.noStartMessage(uiState),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("no_location_hint"),
                        )
                    }
                }

                RunStatus.RUNNING -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onPause,
                        modifier = Modifier.weight(1f).height(52.dp).testTag("run_pause"),
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("暂停")
                    }
                    Button(
                        onClick = onFinish,
                        modifier = Modifier.weight(1f).height(52.dp).testTag("run_finish"),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("结束")
                    }
                }

                // A paused run is where "放弃本次" lives. RUNNING deliberately has no abandon
                // button: it would sit a thumb-width from "暂停", and a mis-tap would silently
                // throw away a real run. Pausing is the one extra step that makes the choice
                // deliberate, and it is also when the runner is standing still to decide.
                RunStatus.PAUSED -> Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onResume,
                            modifier = Modifier.weight(1f).height(52.dp).testTag("run_resume"),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("继续")
                        }
                        OutlinedButton(
                            onClick = onFinish,
                            modifier = Modifier.weight(1f).height(52.dp).testTag("run_finish"),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("结束")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        // Quiet text button, not an outlined one: "结束" keeps the visual weight,
                        // and this is the exit that saves nothing.
                        TextButton(
                            onClick = onAbandon,
                            modifier = Modifier.testTag("run_abandon"),
                        ) {
                            Text(
                                text = "放弃本次",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                RunStatus.FINISHED -> Column {
                    val run = uiState.lastRun
                    if (run != null) {
                        Text(
                            text = "本次 ${formatDistance(run.distanceMeters)} · ${formatTimer(run.durationMillis)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "点位 ${run.checkpointsPassed}/${run.checkpointsTotal} · 仅本机",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // A 0.00 km run without an explanation looks like a bug, not a missing fix.
                        val noFix = run.samples.isEmpty()
                        if (noFix || uiState.usedMockFix) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (noFix) "本次没有定位：0.00 km 是因为整段没有有效 GPS 轨迹。" else "本次只有模拟位置，轨迹未计入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("no_location_result"),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    Button(
                        onClick = onReset,
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("run_reset"),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("完成")
                    }
                }
            }
        }
    }
}

/** Which card [LocationGate] is showing. Extracted so the N1 regression is testable off-device. */
internal enum class LocationGateKind { PERMISSION, SERVICE_DISABLED, WAITING, ACQUIRING, FAILED, NONE }

@Composable
private fun LocationGate(
    state: RunUiState,
    compact: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    when (locationGateKind(state, compact)) {
        LocationGateKind.PERMISSION -> GateCard(
            icon = Icons.Rounded.MyLocation,
            title = "需要定位权限",
            body = "跑步时用本机 GPS 记录轨迹和打卡点，只在这台设备上保存。",
            actionLabel = "允许定位",
            onAction = onRequestPermission,
            testTag = "location_permission_button",
        )

        LocationGateKind.SERVICE_DISABLED -> GateCard(
            icon = Icons.Rounded.LocationOff,
            title = "系统定位是关的",
            body = if (compact) "这一段不会记录轨迹。打开定位后回到这里会继续记录。" else "打开系统定位后回到这里，会自动重新获取位置。",
            actionLabel = "打开系统设置",
            onAction = onOpenSettings,
            testTag = "location_settings_button",
        )

        // Compact form while running: only worth a row when there is genuinely no fix, so a
        // healthy run is not padded with a permanent "acquiring" card.
        LocationGateKind.WAITING -> GateCard(
            icon = Icons.Rounded.LocationOff,
            title = "正在等待 GPS 信号",
            body = "这一段暂时没有记录轨迹，有信号后会自动接着记。",
            actionLabel = null,
            onAction = null,
            testTag = "location_gate_compact",
            showSpinner = true,
        )

        LocationGateKind.ACQUIRING -> GateCard(
            icon = Icons.Rounded.MyLocation,
            title = "正在获取 GPS 信号",
            body = "走到室外会更快，点位和定位都就绪后「开始跑步」才会亮起。",
            actionLabel = null,
            onAction = null,
            testTag = "location_acquiring",
            showSpinner = true,
        )

        LocationGateKind.FAILED -> GateCard(
            icon = Icons.Rounded.WarningAmber,
            title = "定位失败",
            body = (state.locationState as LocationState.Failed).reason,
            actionLabel = "重试",
            onAction = onRequestPermission,
            testTag = "location_failed",
        )

        LocationGateKind.NONE -> Unit
    }
}

/**
 * N1 (smoke round 2): this used to also OR in `locationState == PermissionMissing`, but the
 * provider's state lags the permission broadcast — after the system dialog granted access the card
 * kept saying "需要定位权限" until the next resume. The view-model's `onPermissionResult` now resets
 * the stale provider state, so permission is the only authority for the permission card.
 */
internal fun locationGateKind(state: RunUiState, compact: Boolean = false): LocationGateKind = when {
    !state.permission.granted -> LocationGateKind.PERMISSION
    state.locationState == LocationState.ServiceDisabled -> LocationGateKind.SERVICE_DISABLED
    compact && state.locationState !is LocationState.Active -> LocationGateKind.WAITING
    !compact && state.locationState is LocationState.Acquiring -> LocationGateKind.ACQUIRING
    state.locationState is LocationState.Failed -> LocationGateKind.FAILED
    else -> LocationGateKind.NONE
}

@Composable
private fun GateCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    testTag: String,
    showSpinner: Boolean = false,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(testTag),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showSpinner) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun WarningBanner(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.WarningAmber,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun SavedRunCard(run: SavedRun) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Route,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = run.zoneName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatRecordTime(run.startedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                RunMetric("里程", formatDistance(run.distanceMeters))
                RunMetric("用时", formatTimer(run.durationMillis))
                RunMetric("配速", formatPaceValue(run.paceSecondsPerKm))
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "点位 ${run.checkpointsPassed}/${run.checkpointsTotal} · ${run.coachName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    text = "仅本机",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RunMetric(label: String, value: String) {
    Column {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun subtitle(uiState: RunUiState, teacher: Teacher?, displayName: String): String = when {
    uiState.status == RunStatus.RUNNING || uiState.status == RunStatus.PAUSED ->
        uiState.zone.zone?.name ?: "正在定位跑区"
    teacher == null -> "$displayName · 还没有绑定老师"
    uiState.policyMode != null -> "$displayName · ${teacher.name} 老师 · ${RunViewModel.modeLabel(uiState.policyMode)}"
    else -> "$displayName · ${teacher.name} 老师"
}

private fun statusLabel(status: RunStatus): String = when (status) {
    RunStatus.IDLE -> "准备"
    RunStatus.RUNNING -> "进行中"
    RunStatus.PAUSED -> "已暂停"
    RunStatus.FINISHED -> "已完成"
}

@Composable
private fun statusColor(status: RunStatus): Color = when (status) {
    RunStatus.IDLE -> MaterialTheme.colorScheme.primary
    RunStatus.RUNNING -> MaterialTheme.colorScheme.primary
    RunStatus.PAUSED -> MaterialTheme.colorScheme.secondary
    RunStatus.FINISHED -> MaterialTheme.colorScheme.tertiary
}

private fun accuracyText(meters: Float?): String =
    if (meters == null || meters.isNaN()) "—" else String.format(java.util.Locale.ROOT, "±%.0f m", meters)

/**
 * The basemap shipped in the APK, parsed once per process.
 *
 * Only used when the map has not (yet) built one for this account's fence, and only drawn if it
 * actually covers that fence — `CampusMap` checks. A missing asset is not fatal.
 */
@Composable
private fun remembersBundled(context: android.content.Context): CampusRoads =
    remember(context) { CampusRoads.load(context) }
