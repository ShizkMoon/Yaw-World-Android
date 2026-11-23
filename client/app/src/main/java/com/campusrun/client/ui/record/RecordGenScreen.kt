package com.campusrun.client.ui.record

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackFabricator
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.ui.map.RunMapState
import com.campusrun.client.ui.map.RunMapView
import com.campusrun.client.ui.theme.PAGE_GUTTER

/**
 * 记录: build a plausible run through points tapped on the campus map, look at it, upload it.
 *
 * The page is three things, top to bottom: the map with the fence, the pending points and the
 * previewed route; the four parameters; and two buttons. No hero, no wizard, no step counter. Every
 * control is a slider because each parameter is a range the runner already thinks in (km, pace, spm,
 * minutes ago), and a slider cannot be typed wrong.
 *
 * 生成 and 上传 are separate because the trajectory is the thing being approved. 生成 draws a route
 * and writes nothing; 上传 commits exactly that route. Tapping 生成 again re-rolls it, so a plan
 * that reads wrong costs one tap rather than one uploaded record. That split is also what makes this
 * page usable as a check bench for a router: the drawn line is the router's answer, before anything
 * leaves the phone.
 *
 * The map is 300 dp rather than the run console's full-height card: this page's job is the plan, and
 * a plan wants its parameters visible without scrolling past a map.
 */
@Composable
fun RecordGenScreen(viewModel: RecordGenViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The same bundled extract the run console draws, and the same process-wide parse.
    val roads = remember(context) { CampusRoads.load(context) }
    // The shell builds this ViewModel on cold start, so the run area is asked for here instead, on
    // the first composition of the page that shows it. `ensureZone` is latched: re-entering 记录,
    // or a rotation, costs nothing. The school network has its own latch for the same reason.
    LaunchedEffect(Unit) {
        viewModel.ensureZone()
        viewModel.ensureSchoolRoads()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("record_screen"),
    ) {
        RecordTopBar(
            busy = state.isBusy,
            onReload = { viewModel.loadZone(force = true) },
            onReloadRoads = { viewModel.loadSchoolRoads(force = true) },
            roadsLoading = state.schoolRoadsLoading,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PAGE_GUTTER)
                .padding(bottom = PAGE_GUTTER),
            verticalArrangement = Arrangement.spacedBy(RECORD_CARD_GAP),
        ) {
            MapCard(
                state = state,
                roads = roads,
                onMapTap = viewModel::addWaypoint,
            )
            ParameterCard(
                state = state,
                onDistanceChange = viewModel::setDistanceKm,
                onPaceChange = viewModel::setPaceSecondsPerKm,
                onStepFrequencyChange = viewModel::setStepFrequency,
                onOffsetChange = viewModel::setOffsetMinutes,
            )
            PointsCard(
                count = state.waypoints.size,
                busy = state.isBusy,
                canUndo = state.waypoints.isNotEmpty(),
                onUndo = viewModel::undoWaypoint,
                onClear = viewModel::clearWaypoints,
            )
            ActionButtons(
                state = state,
                onGenerate = viewModel::generate,
                onUpload = viewModel::upload,
            )
            PreviewLine(state.preview)
            Outcome(state)
        }
    }
}

/** Whether a build or a save owns the plan, so the page can grey out what would move it. */
private val RecordGenUiState.isBusy: Boolean
    get() = phase == RecordGenPhase.GENERATING || phase == RecordGenPhase.SAVING

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordTopBar(
    busy: Boolean,
    onReload: () -> Unit,
    onReloadRoads: () -> Unit,
    roadsLoading: Boolean,
) {
    TopAppBar(
        title = { Text("记录", style = MaterialTheme.typography.titleLarge) },
        actions = {
            // Two sources, two actions: the run area comes from the server, the network from the
            // school's published document. One failing must not make the other look stale.
            TextButton(onClick = onReloadRoads, enabled = !roadsLoading) {
                Text(if (roadsLoading) "加载路网" else "重新加载路网")
            }
            TextButton(onClick = onReload, enabled = !busy) { Text("重新加载跑区") }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
private fun MapCard(
    state: RecordGenUiState,
    roads: CampusRoads,
    onMapTap: (GeoPoint) -> Unit,
) {
    // The previewed route is drawn through the map's own `track` layer, which is the layer the run
    // console paints a recorded path with: a preview is exactly that — the path a record would have
    // — so it must read as a track, not as a second kind of line with its own colour.
    val previewTrack = state.preview?.track.orEmpty()
    val mapState = remember(
        state.checkpoints,
        state.fences,
        state.waypoints,
        state.schoolRoads,
        state.preview,
        roads,
    ) {
        RunMapState(
            runner = null,
            accuracyMeters = 0f,
            checkpoints = state.checkpoints,
            nextCheckpoint = null,
            track = previewTrack,
            fences = state.fences,
            waypoints = state.waypoints,
            roads = roads,
            schoolRoads = state.schoolRoads,
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth().height(MAP_HEIGHT),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            RunMapView(
                state = mapState,
                modifier = Modifier.fillMaxSize(),
                onMapTap = onMapTap,
            )
            MapHint(
                text = when {
                    state.loadError != null -> "跑区没加载出来"
                    state.checkpoints.isEmpty() -> "正在找点位"
                    state.phase == RecordGenPhase.GENERATING -> "正在生成路线"
                    state.preview != null -> "预览路线 ${state.preview.track.size} 点"
                    state.waypoints.isEmpty() -> "点一下地图加路径点"
                    else -> "已选 ${state.waypoints.size} 个点"
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(MAP_OVERLAY_INSET),
            )
            // The network is context, not a precondition: it reports itself at the bottom of the
            // card, so the map keeps the whole frame for geometry and the runner still learns why
            // their school's roads are missing.
            val roadsNote = when {
                state.schoolRoads != null -> "校内路网 ${state.schoolRoads.label}"
                state.schoolRoadsLoading -> "正在加载校内路网"
                state.schoolRoadsError != null -> state.schoolRoadsError
                else -> null
            }
            if (roadsNote != null) {
                MapHint(
                    text = roadsNote,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(MAP_OVERLAY_INSET),
                )
            }
        }
    }
}

@Composable
private fun MapHint(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ParameterCard(
    state: RecordGenUiState,
    onDistanceChange: (Float) -> Unit,
    onPaceChange: (Int) -> Unit,
    onStepFrequencyChange: (Int) -> Unit,
    onOffsetChange: (Int) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Parameter(
                label = "距离",
                value = formatDistance(state.distanceKm),
            ) {
                Slider(
                    value = state.distanceKm,
                    onValueChange = onDistanceChange,
                    valueRange = RecordGenViewModel.MIN_DISTANCE_KM..RecordGenViewModel.MAX_DISTANCE_KM,
                    // 0.5 km stops: 41 positions, which is what a runner reads as "half k".
                    steps = DISTANCE_STEPS,
                    modifier = Modifier.testTag("record_distance"),
                )
            }
            Parameter(
                label = "配速",
                value = formatPace(state.paceSecondsPerKm),
            ) {
                Slider(
                    value = state.paceSecondsPerKm.toFloat(),
                    onValueChange = { onPaceChange(it.toInt()) },
                    valueRange = RecordGenViewModel.MIN_PACE_SECONDS.toFloat()..
                        RecordGenViewModel.MAX_PACE_SECONDS.toFloat(),
                    // 5 s stops: fine enough for a pace, coarse enough to land on one.
                    steps = PACE_STEPS,
                    modifier = Modifier.testTag("record_pace"),
                )
            }
            Parameter(
                label = "步频",
                value = if (state.stepFrequency == 0) {
                    "自动 ${TrackFabricator.MIN_AUTO_STEP_FREQUENCY}-${TrackFabricator.MAX_AUTO_STEP_FREQUENCY}"
                } else {
                    "${state.stepFrequency} 步/分"
                },
            ) {
                Slider(
                    value = state.stepFrequency.toFloat(),
                    onValueChange = { onStepFrequencyChange(it.toInt()) },
                    valueRange = 0f..RecordGenViewModel.MAX_STEP_FREQUENCY.toFloat(),
                    // 5 spm stops; position 0 is the auto setting.
                    steps = STEP_FREQUENCY_STEPS,
                    modifier = Modifier.testTag("record_step_frequency"),
                )
            }
            Parameter(
                label = "开始时间",
                value = if (state.offsetMinutes == 0) {
                    "刚刚结束"
                } else {
                    "${state.offsetMinutes} 分钟前结束"
                },
            ) {
                Slider(
                    value = state.offsetMinutes.toFloat(),
                    onValueChange = { onOffsetChange(it.toInt()) },
                    valueRange = 0f..RecordGenViewModel.MAX_OFFSET_MINUTES.toFloat(),
                    steps = OFFSET_STEPS,
                    modifier = Modifier.testTag("record_offset"),
                )
            }
            Text(
                text = "时长 ${formatDuration(state.durationSeconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Parameter(label: String, value: String, slider: @Composable () -> Unit) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = value, style = MaterialTheme.typography.titleSmall)
        }
        slider()
    }
}

@Composable
private fun PointsCard(
    count: Int,
    busy: Boolean,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onClear: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (count == 0) "不选点就走必经点一圈" else "路径点 $count 个",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "至少一个点才走你选的路",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onUndo,
                enabled = canUndo && !busy,
                modifier = Modifier.testTag("record_undo"),
            ) { Text("撤销一点") }
            TextButton(
                onClick = onClear,
                enabled = canUndo && !busy,
                modifier = Modifier.testTag("record_clear"),
            ) { Text("清空") }
        }
    }
}

/**
 * The two taps: 生成 builds and draws, 上传 commits what is drawn.
 *
 * Side by side and equal width, because neither is a step of the other — 生成 is repeatable and 上传
 * is final. The upload button is the tonal one while it has something to send, so the page's
 * "next thing to do" is visible without a third status line; before a build it is simply disabled.
 */
@Composable
private fun ActionButtons(
    state: RecordGenUiState,
    onGenerate: () -> Unit,
    onUpload: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP),
    ) {
        Button(
            onClick = onGenerate,
            enabled = state.canGenerate,
            modifier = Modifier
                .weight(1f)
                .height(BUTTON_HEIGHT)
                .testTag("record_generate"),
        ) {
            Text(
                text = when {
                    state.phase == RecordGenPhase.GENERATING -> "生成中…"
                    state.preview != null -> "重新生成"
                    else -> "生成"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
        FilledTonalButton(
            onClick = onUpload,
            enabled = state.canUpload,
            modifier = Modifier
                .weight(1f)
                .height(BUTTON_HEIGHT)
                .testTag("record_upload_button"),
        ) {
            Text(
                text = if (state.phase == RecordGenPhase.SAVING) "上传中…" else "上传",
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/**
 * What 生成 drew, in the runner's words — the line that makes the preview checkable at a glance.
 *
 * It reports the recorded length rather than the form's figure (they differ by up to 50 m on
 * purpose), and names the generator: on this page `kotlin` means the bundled core refused the plan
 * or does not have the symbol, which is the one thing a person checking a route needs to know
 * before uploading it.
 */
@Composable
private fun PreviewLine(preview: RecordPreview?) {
    if (preview == null) return
    Text(
        text = "预览 ${formatMeters(preview.distanceMeters)} · " +
            "${formatDuration(preview.durationSeconds)} · " +
            "${preview.track.size} 点 · ${sourceLabel(preview.source)}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("record_preview"),
    )
}

private fun sourceLabel(source: String): String = when (source) {
    RecordGenViewModel.SOURCE_CORE -> "核心生成"
    RecordGenViewModel.SOURCE_KOTLIN -> "Kotlin 兜底"
    else -> source
}

private fun formatMeters(meters: Int): String =
    if (meters >= 1_000) "%.2f km".format(meters / 1_000.0) else "$meters m"

/** The one place the page reports: a refused tap, a build that failed, or a record that landed. */
@Composable
private fun Outcome(state: RecordGenUiState) {
    if (state.isBusy) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    val error = when (state.phase) {
        RecordGenPhase.FAILED -> state.message
        else -> state.loadError
    }
    if (error != null) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("record_error"),
        )
    }
    // Everything the page has to say that is not a failure: the saved outcome, and the tap the
    // fence refused while the plan is still being edited.
    val notice = when (state.phase) {
        RecordGenPhase.FAILED -> null
        else -> state.message
    }
    if (notice != null) {
        Text(
            text = notice,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("record_notice"),
        )
    }
    if (state.phase == RecordGenPhase.SAVED) {
        uploadLine(state)?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("record_upload"),
            )
        }
    }
}

/**
 * The queue's row for the run just saved, in the runner's words.
 *
 * Null when nothing was queued at all — demo build, no session, or a plan under the upload gate —
 * because "0%" would blame the network for a record that never left the phone.
 */
private fun uploadLine(state: RecordGenUiState): String? {
    val task = state.uploadTask
    return when (state.uploadState) {
        UploadState.PENDING -> when {
            task == null -> "等待上传"
            task.exhausted -> "上传失败，自动重试已用完，可在跑步记录里重传"
            else -> "上传中（第 ${task.attempt} 次）"
        }
        UploadState.UPLOADED -> "已上传"
        UploadState.REFUSED -> task?.message?.let { "服务端退回：$it" } ?: "服务端退回"
        null -> null
    }
}

private fun formatDistance(km: Float): String = String.format("%.1f km", km)

private fun formatPace(secondsPerKm: Int): String =
    "%d'%02d\"/km".format(secondsPerKm / 60, secondsPerKm % 60)

private fun formatDuration(seconds: Long): String =
    "%d:%02d".format(seconds / 60, seconds % 60)

private val RECORD_CARD_GAP = 12.dp
private val MAP_HEIGHT = 300.dp
private val MAP_OVERLAY_INSET = 8.dp
private val BUTTON_HEIGHT = 52.dp
private val BUTTON_GAP = 12.dp

private const val DISTANCE_STEPS = 40
private const val PACE_STEPS = 77
private const val STEP_FREQUENCY_STEPS = 43
private const val OFFSET_STEPS = 23
