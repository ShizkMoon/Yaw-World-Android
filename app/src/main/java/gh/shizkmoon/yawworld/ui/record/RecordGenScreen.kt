package gh.shizkmoon.yawworld.ui.record

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.ui.map.RunMapState
import gh.shizkmoon.yawworld.ui.map.RunMapView
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER

/**
 * 模拟: simulate a plausible scoring run over the server's checkpoints, look at it, upload it.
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
    // the first composition of the page that shows it. `ensureZone` is latched: re-entering 模拟,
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
                onMapTap = viewModel::setStartPoint,
            )
            PreviewCard(state.preview, state.qualification)
            ControlsCard(
                state = state,
                onDistanceChange = viewModel::setDistanceKm,
                onPhysioChange = viewModel::setPhysio,
                onPhysioReset = viewModel::resetPhysio,
            )
            StartPointCard(
                hasPoint = state.startPoint != null,
                busy = state.isBusy,
                onClear = viewModel::clearStartPoint,
            )
            Outcome(state)
        }
        // 生成与上传钉在页面底部，不随内容滚动：这页的两个主操作在任何滚动位置都伸手可及，
        // 而滚动区里它们会跟着滑条沉到看不见的地方。
        ActionButtons(
            state = state,
            onGenerate = viewModel::generate,
            onUpload = viewModel::upload,
            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        )
        Outcome(state, modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp))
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
        title = { Text("模拟", style = MaterialTheme.typography.titleLarge) },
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
        state.startPoint,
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
            waypoints = listOfNotNull(state.startPoint),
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
                    state.startPoint == null -> "点一下地图设定起跑点"
                    else -> "起跑点已设定"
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
 * 模拟器的全部输入，一张操作卡：目标里程 + 拟真生理参数（同 Windows 版的滑条面板，七个滑条
 * 常驻平铺，各带模型边界与默认值；「已调整」标记与「恢复默认」只看生理参数）。全部在默认值
 * 时生成请求不带 `params`，模型用自己的默认表；任一移动后生成即按滑条值跑。
 */
@Composable
private fun ControlsCard(
    state: RecordGenUiState,
    onDistanceChange: (Float) -> Unit,
    onPhysioChange: (String, Float) -> Unit,
    onPhysioReset: () -> Unit,
) {
    val modified = state.physio.any { it.value != it.default }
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
                label = "目标里程",
                value = formatDistance(state.distanceKm),
            ) {
                Slider(
                    value = state.distanceKm,
                    onValueChange = onDistanceChange,
                    // The band is the mod's own rule band (minDistance..dayGoal) once it loads —
                    // the sim refuses targets outside it, so the slider never offers one.
                    valueRange = state.distanceBandKm,
                    // 0.5 km stops, which is what a runner reads as "half k".
                    steps = distanceSteps(state.distanceBandKm),
                    modifier = Modifier.testTag("record_distance"),
                )
            }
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
                TextButton(onClick = onPhysioReset, enabled = modified, modifier = Modifier.testTag("physio_reset")) {
                    Text("恢复默认")
                }
            }
            state.physio.forEach { param ->
                Parameter(
                    label = param.label,
                    value = param.format(param.value),
                ) {
                    Slider(
                        value = param.value,
                        onValueChange = { onPhysioChange(param.key, it) },
                        valueRange = param.min..param.max,
                        steps = param.steps,
                    )
                }
            }
            Text(
                text = "默认值即拟真模型的实测基线；随意加大跑速会让记录更假",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 起跑点一行：说清当前状态与清除动作。语义同 Windows 端的起点——它决定整条计划从哪开始、
 * 跑满里程后从哪返途；不设时回落第一个打卡点。
 */
@Composable
private fun StartPointCard(
    hasPoint: Boolean,
    busy: Boolean,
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
                    text = if (hasPoint) "起跑点已设定" else "起跑点未设定",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "点地图设定；跑满里程后从这里返途，不设则从第一个打卡点返途",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onClear,
                enabled = hasPoint && !busy,
                modifier = Modifier.testTag("record_clear_start"),
            ) { Text("清除") }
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
    modifier: Modifier = Modifier,
) {
    val qualified = state.qualification == null || state.qualification!!.qualified
    Row(
        modifier = modifier.fillMaxWidth(),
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
                    state.preview != null && state.qualification?.creditedMeters == 0 ->
                        "计入为 0，不可上传"
                    else -> "上传"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/**
 * The preview numbers, always on the page (zeros before the first 生成): 横三纵二 six cells.
 *
 * 实跑/配速/步频/用时 are the sim's own numbers; 计入 is the credited mileage after the rule's
 * lower bound and daily cap (a failing pace, cadence or start time reads red 0 — the server gives
 * such a record no mileage); 始时 is the wall-clock start the submission chain back-dated the run
 * to. A cell whose fact disqualifies the record turns red on its own — the same facts the upload
 * button greys out on, shown where the runner is looking.
 */
@Composable
private fun PreviewCard(preview: RecordPreview?, qualification: RecordQualification?) {
    val ink = MaterialTheme.colorScheme.onSurface
    val errorInk = MaterialTheme.colorScheme.error
    val paceColor = when {
        qualification?.paceTooSlow == true || qualification?.paceTooFast == true -> errorInk
        else -> ink
    }
    val cadenceColor = when {
        qualification?.cadenceTooLow == true || qualification?.cadenceTooHigh == true -> errorInk
        else -> ink
    }
    // 计入随三项判定走：任一不合规就是红色的 0；判定不出（没有规则带）按如实截断显示。
    val creditedColor = when {
        preview != null && qualification != null && qualification.creditedMeters == 0 &&
            (qualification.paceTooSlow || qualification.paceTooFast ||
                qualification.cadenceTooLow || qualification.cadenceTooHigh ||
                qualification.outsideValidTime) -> errorInk
        else -> ink
    }
    val startText = preview?.startEpochMillis?.let { millis ->
        java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
    } ?: "0"
    Card(
        modifier = Modifier.fillMaxWidth().testTag("record_preview"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
            PreviewMetric(
                "实跑",
                preview?.let { formatMeters(it.distanceMeters) } ?: "0",
                ink,
                Modifier.weight(1f),
            )
            PreviewMetric("配速", preview?.let { formatPace(it.paceSecondsPerKm) } ?: "0", paceColor, Modifier.weight(1f))
            PreviewMetric(
                "步频",
                preview?.let { "${it.cadenceSpm} 步/分" } ?: "0",
                cadenceColor,
                Modifier.weight(1f),
            )
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
            PreviewMetric(
                "计入",
                preview?.let { formatMeters(qualification!!.creditedMeters) } ?: "0",
                creditedColor,
                Modifier.weight(1f),
            )
            PreviewMetric(
                "用时",
                preview?.let { formatDuration(it.durationSeconds) } ?: "0",
                ink,
                Modifier.weight(1f),
            )
            PreviewMetric("始时", startText, ink, Modifier.weight(1f))
        }
    }
}

/** One equal cell of the preview grid: value above, label below, both centred. */
@Composable
private fun PreviewMetric(label: String, value: String, valueColor: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
private fun Outcome(state: RecordGenUiState, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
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

/** The slider's discrete stops for [band]: half-kilometre marks between its edges. */
private fun distanceSteps(band: ClosedFloatingPointRange<Float>): Int =
    (((band.endInclusive - band.start) / 0.5f) - 1).toInt().coerceAtLeast(0)
