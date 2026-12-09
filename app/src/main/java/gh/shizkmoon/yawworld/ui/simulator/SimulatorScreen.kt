package gh.shizkmoon.yawworld.ui.simulator

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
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
 * The page is three things, top to bottom: the map with the fence and the simulated route (a tap
 * on it picks the start point — 生成 is gated on a pick, and the top bar's 「重选起点」 drops the
 * pin for another); the one parameter left to the runner (the mileage target); and two buttons.
 * No hero, no wizard, no step counter. The pace and cadence are the sim's physiological model's
 * business — sliders for them fought the model's whole point, and the start time belongs to the
 * submission chain, so all three are gone; what the model produces is displayed and judged instead.
 *
 * 生成 and 上传 are separate because the record is the thing being approved. 生成 draws it and
 * writes nothing; 上传 commits exactly that record, and only when it qualifies — pace or cadence
 * outside the rule's band turns the number red and greys the button out, so a record the server
 * would reject never leaves the phone on the runner's tap.
 *
 * 打卡点没有自己的刷新按钮（2026-12-09 用户口径：刷新打卡点退役，一组点贯穿整次 App 使用）：
 * the page inherits the run console's answer through the shared board and asks the server once
 * on entry; with a pin down but no points, the generate button itself reads 「请求打卡点」 and
 * spends that one extra request. Its failure speaks in a dialog.
 *
 * The buttons carry everything the page says: the generate button names the blocker (加载中…,
 * 无路网, 先选起点, …) and turns into 请求打卡点 when only the points are missing, the preview's
 * failing numbers turn red, and the upload button reads 上传中… / 不可上传 / 重新上传 / 上传成功 /
 * 上传. There is no status or error line anywhere — the exceptions are the failed send and the
 * failed 「请求打卡点」, each with a dialog carrying the reason (the server's own sentence for a
 * refusal) (2026-12-07 用户口径：底部 Outcome 整块退役，失败弹窗报错).
 *
 * The map is 300 dp rather than the run console's full-height card: this page's job is the plan,
 * and a plan wants its parameters visible without scrolling past a map.
 */
@Composable
fun SimulatorScreen(viewModel: SimulatorViewModel) {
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
            .testTag("simulator_screen"),
    ) {
        RecordTopBar(
            state = state,
            onClearStartPoint = viewModel::clearStartPoint,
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
            PreviewCard(state.preview)
            ControlsCard(
                state = state,
                onDistanceChange = viewModel::setDistanceKm,
                onPhysioChange = viewModel::setPhysio,
            )
        }
        // 生成与上传钉在页面底部，不随内容滚动：这页的两个主操作在任何滚动位置都伸手可及，
        // 而滚动区里它们会跟着滑条沉到看不见的地方。
        ActionButtons(
            state = state,
            onGenerate = viewModel::generate,
            onUpload = {
                if (state.canRetryUpload) viewModel.retryUpload() else viewModel.upload()
            },
            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        )
    }

    // 发送成功的系统冒泡：只在这页开着时收事件，一次发送一条，不随状态重放。
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        viewModel.uploadSuccess.collect {
            Toast.makeText(context, "上传成功", Toast.LENGTH_SHORT).show()
        }
    }

    // 失败弹窗（2026-12-07 用户口径）：拒绝时带上服务端原句；关掉它不动内存里的记录，
    // 「重新上传」还在冷却后等着。
    state.uploadDialog?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissUploadDialog,
            title = { Text("上传失败") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissUploadDialog) { Text("知道了") }
            },
            modifier = Modifier.testTag("simulator_upload_dialog"),
        )
    }

    // 「请求打卡点」的失败弹窗（2026-12-09 用户口径：取点失败弹窗报错）：拒绝或传输失败都
    // 在这里转述，11016 的时段拒绝也不豁免——按钮没有「非计分时段」态了，弹窗是它唯一的
    // 说话处。关掉它按钮仍是「请求打卡点」，再按一次是用户自己的决定。
    state.pointDialog?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPointDialog,
            title = { Text("请求打卡点失败") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissPointDialog) { Text("知道了") }
            },
            modifier = Modifier.testTag("simulator_point_dialog"),
        )
    }
}

/** Whether a build or an upload owns the plan, so the page can grey out what would move it. */
private val SimulatorUiState.isBusy: Boolean
    get() = phase == SimulatorPhase.GENERATING || phase == SimulatorPhase.SENDING

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordTopBar(
    state: SimulatorUiState,
    onClearStartPoint: () -> Unit,
) {
    TopAppBar(
        title = { Text("模拟", style = MaterialTheme.typography.titleLarge) },
        actions = {
            // One action left: 重选起点 drops the picked pin so the map can take another
            // (2026-12-06 用户口径：选点的整栏撤掉，起点去留收进顶栏). The 「刷新打卡点」
            // button retired here with it (2026-12-09 用户口径) — the generate button's
            // 「请求打卡点」 is the only way a second point request happens now. With no pin
            // there is nothing to re-pick from.
            TextButton(
                onClick = onClearStartPoint,
                enabled = state.startPoint != null && !state.isBusy,
                modifier = Modifier.testTag("simulator_clear_start"),
            ) { Text("重选起点") }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
private fun MapCard(
    state: SimulatorUiState,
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
        RunMapView(
            state = mapState,
            modifier = Modifier.fillMaxSize(),
            onMapTap = onMapTap,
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
 * 常驻平铺，各带模型边界）。全部在默认值时生成请求不带 `params`，模型用自己的默认表；任一
 * 移动后生成即按滑条值跑。
 */
@Composable
private fun ControlsCard(
    state: SimulatorUiState,
    onDistanceChange: (Float) -> Unit,
    onPhysioChange: (String, Float) -> Unit,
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
                    modifier = Modifier.testTag("simulator_distance"),
                )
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
        }
    }
}

/**
 * The two taps: 生成 builds and draws, 上传 sends what is drawn.
 *
 * Side by side and equal width, because 生成 is repeatable and 上传 is final (the page KDoc has
 * the full reason). The upload button is the tonal one while it has something to send; an
 * unqualified record keeps it grey, a failed send turns it into a cooldown-delayed 重新上传, and
 * a landed one stays grey as 上传成功 until the next 生成.
 *
 * 生成 doubles as the checkpoint ask (2026-12-09 用户口径：刷新打卡点退役)：with a pin down and
 * no points in hand the button reads 「请求打卡点」 — the page's one extra point request — and a
 * success turns it straight into 生成 with the points on the map.
 */
@Composable
private fun ActionButtons(
    state: SimulatorUiState,
    onGenerate: () -> Unit,
    onUpload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP),
    ) {
        Button(
            onClick = onGenerate,
            enabled = state.canGenerate || state.canRequestPoints,
            modifier = Modifier
                .weight(1f)
                .height(BUTTON_HEIGHT)
                .testTag("simulator_generate"),
        ) {
            Text(
                text = when {
                    state.phase == SimulatorPhase.GENERATING -> "生成中…"
                    // 跑区还在问服务端时打卡点自然是空的，不能拿「无打卡点」抢先报错。
                    state.loading -> "加载中…"
                    // 上一次取点失败的具体原因（文档不可用的原句）：没有点位时选了起点也
                    // 生成不了，先报真正的失败，免得「请求打卡点」看起来毫无反应。
                    state.zoneError != null && state.checkpoints.isEmpty() -> state.zoneError
                    // 无路网是整校级事实：模拟走校内路网，没有路网就没法规划，与选点无关，
                    // 所以排在「先选起点」前面，免得用户白选一次起点才看到真正的原因。
                    state.noRoads -> "无路网"
                    state.startPoint == null -> "先选起点"
                    state.rulesResolved && !state.rulesReady -> "规则未就绪"
                    // 有起点无打卡点：这一按是一次性的「请求打卡点」，成功即变「生成」。
                    state.canRequestPoints -> "请求打卡点"
                    state.preview != null -> "重新生成"
                    else -> "生成"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
        FilledTonalButton(
            onClick = onUpload,
            // 发送失败后这一键变成重试：内存里的同一份记录，同一个 uuid，先冷却 5 秒。
            enabled = state.canRetryUpload || state.canUpload,
            modifier = Modifier
                .weight(1f)
                .height(BUTTON_HEIGHT)
                .testTag("simulator_upload_button"),
        ) {
            Text(
                text = when {
                    state.phase == SimulatorPhase.SENDING -> "上传中…"
                    state.canRetryUpload -> "重新上传"
                    // 发成功后这条记录已了结：置灰不再可点，等下一次生成走回正常判断
                    // （2026-12-07 用户口径：避免相同的记录被重发，内存也一并释放）。
                    state.uploadState == UploadState.UPLOADED -> "上传成功"
                    // 计入为 0 涵盖全部不合规（配速、步频、时段、学期窗）：服务端对这样的记录
                    // 不给里程。按钮只说「不可上传」，具体原因在预览卡的红字上。
                    state.preview != null && state.preview.creditedMeters == 0 -> "不可上传"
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
 * lower bound and daily cap (a failing pace, cadence, start time or season reads red 0 — the
 * server gives such a record no mileage); 始时 is the wall-clock start the submission chain
 * back-dated the run to, red when the start sits outside the rule's `validTime` windows or the
 * `validDate` season. A cell whose fact disqualifies the record turns red on its own — the same
 * facts the upload button greys out on, shown where the runner is looking. 数值与红态全部由
 * yws 的 `simPreview` 报出，这里只读和渲染。
 */
@Composable
private fun PreviewCard(preview: RecordPreview?) {
    val ink = MaterialTheme.colorScheme.onSurface
    val errorInk = MaterialTheme.colorScheme.error
    val paceColor = when {
        preview?.paceTooSlow == true || preview?.paceTooFast == true -> errorInk
        else -> ink
    }
    val cadenceColor = when {
        preview?.cadenceTooLow == true || preview?.cadenceTooHigh == true -> errorInk
        else -> ink
    }
    // 计入随判定走：任一不合规就是红色的 0；判定不出（没有规则带）按如实截断显示。
    val creditedColor = when {
        preview != null && preview.creditedMeters == 0 &&
            (preview.paceTooSlow || preview.paceTooFast ||
                preview.cadenceTooLow || preview.cadenceTooHigh ||
                preview.outsideValidTime || preview.outsideValidDate) -> errorInk
        else -> ink
    }
    // 始时红不红只看时段与学期窗：开跑时刻落在这两个窗外，记录就不被认。
    val startColor = when {
        preview?.outsideValidTime == true || preview?.outsideValidDate == true -> errorInk
        else -> ink
    }
    val startText = preview?.startEpochMillis?.let { millis ->
        java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
    } ?: "0"
    Card(
        modifier = Modifier.fillMaxWidth().testTag("simulator_preview"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                .padding(top = 10.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewMetric(
                "计入",
                preview?.let { formatMeters(it.creditedMeters) } ?: "0",
                creditedColor,
                Modifier.weight(1f),
            )
            PreviewMetric(
                "用时",
                preview?.let { formatDuration(it.durationSeconds) } ?: "0",
                ink,
                Modifier.weight(1f),
            )
            PreviewMetric("始时", startText, startColor, Modifier.weight(1f))
        }
    }
}

/** One equal cell of the preview grid: value above, label below, both centred. */
@Composable
private fun PreviewMetric(label: String, value: String, valueColor: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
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

private val RECORD_CARD_GAP = 12.dp
private val MAP_HEIGHT = 300.dp
private val BUTTON_HEIGHT = 52.dp
private val BUTTON_GAP = 12.dp

/** The slider's discrete stops for [band]: half-kilometre marks between its edges. */
private fun distanceSteps(band: ClosedFloatingPointRange<Float>): Int =
    (((band.endInclusive - band.start) / 0.5f) - 1).toInt().coerceAtLeast(0)
