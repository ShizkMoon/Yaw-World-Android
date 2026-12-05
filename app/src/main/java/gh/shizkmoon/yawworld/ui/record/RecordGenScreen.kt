package gh.shizkmoon.yawworld.ui.record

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.ui.map.RunMapState
import gh.shizkmoon.yawworld.ui.map.RunMapView
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER

/**
 * 记录: simulate a plausible scoring run over the server's checkpoints, look at it, upload it.
 *
 * The page is three things, top to bottom: the map with the fence and the simulated route; the one
 * parameter left to the runner (the mileage target); and two buttons. No hero, no wizard, no step
 * counter. The pace and cadence are the sim's physiological model's business — sliders for them
 * fought the model's whole point, and the start time belongs to the submission chain, so all three
 * are gone; what the model produces is displayed and judged instead.
 *
 * 生成 and 上传 are separate because the record is the thing being approved. 生成 draws it and
 * writes nothing; 上传 commits exactly that record, and only when it qualifies — pace or cadence
 * outside the rule's band turns the number red and greys the button out, so a record the server
 * would reject never leaves the phone on the runner's tap.
 *
 * The map is 300 dp rather than the run console's full-height card: this page's job is the plan,
 * and a plan wants its parameters visible without scrolling past a map.
 */
@Composable
fun RecordGenScreen(viewModel: RecordGenViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The shell builds this ViewModel on cold start, so the run area is asked for here instead, on
    // the first composition of the page that shows it. `ensureZone` is latched: re-entering 记录,
    // or a rotation, costs nothing. The school network and the mod each have their own latch.
    LaunchedEffect(Unit) {
        viewModel.ensureZone()
        viewModel.ensureSchoolRoads()
        viewModel.ensureSchoolMod()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("record_screen"),
    ) {
        RecordTopBar(
            busy = state.isBusy,
            onReloadPoints = { viewModel.loadZone(force = true) },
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
                onMapTap = viewModel::addWaypoint,
            )
            ParameterCard(
                state = state,
                onDistanceChange = viewModel::setDistanceKm,
            )
            PhysioCard(
                params = state.physio,
                onChanged = viewModel::setPhysio,
                onReset = viewModel::resetPhysio,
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
            PreviewLine(state.preview, state.qualification)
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
    onReloadPoints: () -> Unit,
) {
    TopAppBar(
        title = { Text("记录", style = MaterialTheme.typography.titleLarge) },
        actions = {
            // One action, because there is one server quota left: the mod and the road overlay
            // read the session's own cached state (loaded by 我的 and refreshed there), and the
            // run area's points are the only thing that costs a point request to refresh.
            TextButton(onClick = onReloadPoints, enabled = !busy) { Text("刷新打卡点") }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
private fun MapCard(
    state: RecordGenUiState,
    onMapTap: (GeoPoint) -> Unit,
) {
    // The simulated route is drawn through the map's own `track` layer, which is the layer the run
    // console paints a recorded path with: a preview is exactly that — the path a record would
    // have — so it must read as a track, not as a second kind of line with its own colour. There
    // is no navigation line on this page: the drawn geometry *is* the simulated record.
    val previewTrack = state.preview?.track.orEmpty()
    val mapState = remember(
        state.checkpoints,
        state.fences,
        state.waypoints,
        state.schoolRoads,
        state.preview,
    ) {
        RunMapState(
            runner = null,
            accuracyMeters = 0f,
            checkpoints = state.checkpoints,
            nextCheckpoint = null,
            track = previewTrack,
            fences = state.fences,
            waypoints = state.waypoints,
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
                    state.phase == RecordGenPhase.GENERATING -> "正在模拟记录"
                    state.preview != null -> "模拟路线 ${state.preview.track.size} 点"
                    state.waypoints.isEmpty() -> "点一下地图标记参考点"
                    else -> "已选 ${state.waypoints.size} 个参考点"
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(MAP_OVERLAY_INSET),
            )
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
            Text(
                text = "配速与步频由拟真模型决定；生成后在此下方查看是否达标",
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

/**
 * 拟真生理参数，同 Windows 版的滑条面板：折起只占一行（当前有没有偏离默认值一目了然），
 * 展开是七个滑条，各带模型边界与默认值。全部在默认值时生成请求不带 `params`，模型用自己的
 * 默认表；任一移动后生成即按滑条值跑。
 */
@Composable
private fun PhysioCard(
    params: List<PhysioParam>,
    onChanged: (String, Float) -> Unit,
    onReset: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val modified = params.any { it.value != it.default }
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "拟真参数" + if (modified) "（已调整）" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起" else "展开")
                }
            }
            if (expanded) {
                params.forEach { param ->
                    Parameter(
                        label = param.label,
                        value = param.format(param.value),
                    ) {
                        Slider(
                            value = param.value,
                            onValueChange = { onChanged(param.key, it) },
                            valueRange = param.min..param.max,
                            steps = param.steps,
                        )
                    }
                }
                TextButton(onClick = onReset, modifier = Modifier.testTag("physio_reset")) {
                    Text("恢复默认")
                }
                Text(
                    text = "默认值即拟真模型的实测基线；随意加大跑速会让记录更假",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
                    text = if (count == 0) "路线由打卡点与校内路网决定" else "参考点 $count 个",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "参考点只用于对照地图，不改变模拟路线",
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
 * Side by side and equal width, because neither is a step of the other — 生成 is repeatable and
 * 上传 is final. The upload button is the tonal one while it has something to send, so the page's
 * "next thing to do" is visible without a third status line; before a build, or while the preview
 * fails the rule's band, it is disabled — an unqualified record does not leave the phone.
 */
@Composable
private fun ActionButtons(
    state: RecordGenUiState,
    onGenerate: () -> Unit,
    onUpload: () -> Unit,
) {
    val qualified = state.qualification == null || state.qualification!!.qualified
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
            enabled = state.canUpload && qualified,
            modifier = Modifier
                .weight(1f)
                .height(BUTTON_HEIGHT)
                .testTag("record_upload_button"),
        ) {
            Text(
                text = when {
                    state.phase == RecordGenPhase.SAVING -> "上传中…"
                    state.qualification?.outsideValidTime == true -> "不在有效时段，不可上传"
                    state.preview != null && !qualified -> "不达标，不可上传"
                    else -> "上传"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/**
 * What 生成 drew, in the runner's words — the line that makes the preview checkable at a glance,
 * with the two model-produced numbers beside it.
 *
 * It reports the simulated length rather than the form's figure (they differ by design: the sim
 * plans inside the rules' bounds and ends mid-walk-home), plus the estimated duration, the
 * effective pace and the mean moving cadence. A number outside the rule's band turns red — that
 * is the same fact the upload button greys out on, shown where the runner is looking.
 */
@Composable
private fun PreviewLine(preview: RecordPreview?, qualification: RecordQualification?) {
    if (preview == null) return
    val paceColor = when {
        qualification?.paceTooSlow == true || qualification?.paceTooFast == true ->
            MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val cadenceColor = when {
        qualification?.cadenceTooLow == true || qualification?.cadenceTooHigh == true ->
            MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val timeColor = when {
        qualification?.outsideValidTime == true -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val timeLine = qualification?.insideValidTime?.let { inside ->
        if (inside) "在有效时段内" else "不在有效时段内（服务端会退回 11016）"
    }
    Column(modifier = Modifier.testTag("record_preview")) {
        Text(
            text = "预览 ${formatMeters(preview.distanceMeters)} · " +
                "预计用时 ${formatDuration(preview.durationSeconds)} · " +
                "${preview.track.size} 点",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "配速 ${formatPace(preview.paceSecondsPerKm)}",
            style = MaterialTheme.typography.bodySmall,
            color = paceColor,
        )
        Text(
            text = "步频 ${preview.cadenceSpm} 步/分",
            style = MaterialTheme.typography.bodySmall,
            color = cadenceColor,
        )
        if (timeLine != null) {
            Text(
                text = timeLine,
                style = MaterialTheme.typography.bodySmall,
                color = timeColor,
            )
        }
    }
}

private fun formatMeters(meters: Int): String =
    if (meters >= 1_000) "%.2f km".format(meters / 1_000.0) else "$meters m"

private fun formatPace(secondsPerKm: Int): String =
    "%d'%02d\"/km".format(secondsPerKm / 60, secondsPerKm % 60)

private fun formatDuration(seconds: Long): String =
    "%d:%02d".format(seconds / 60, seconds % 60)

private fun formatDistance(km: Float): String = String.format("%.1f km", km)

/** The one place the page reports: a refused tap, a build that failed, or a record that landed. */
@Composable
private fun Outcome(state: RecordGenUiState) {
    if (state.isBusy) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    val error = when (state.phase) {
        RecordGenPhase.FAILED -> state.message
        else -> state.loadError ?: state.modError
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
 * Null when nothing was queued at all — no session, or a plan under the upload gate —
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

private val RECORD_CARD_GAP = 12.dp
private val MAP_HEIGHT = 300.dp
private val MAP_OVERLAY_INSET = 8.dp
private val BUTTON_HEIGHT = 52.dp
private val BUTTON_GAP = 12.dp

private const val DISTANCE_STEPS = 40
