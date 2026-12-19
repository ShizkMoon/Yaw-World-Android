package gh.shizkmoon.yawworld.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.ui.map.RunMapState
import gh.shizkmoon.yawworld.ui.map.RunMapView
import gh.shizkmoon.yawworld.util.formatPaceValue
import gh.shizkmoon.yawworld.util.formatTimer
import java.time.format.DateTimeFormatter

/**
 * 一条跑步记录的详情：轨迹地图 + 六格总览 + 每公里表 + 配速/步频/海拔三条曲线。
 *
 * 展示取舍（对照官方详情页）：步幅与功率两格不要（都是导出量，步频×配速已覆盖）、
 * 广告位与分享/勋章不要、多指标切换不要（固定三张图）。数据：摘要来自
 * `recordDetail`，曲线与轨迹来自 OBS 对象（`NativeProtocol.obsRunRead`，core 解码）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDetailScreen(
    viewModel: RunHistoryViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.detail.collectAsStateWithLifecycle()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.detail?.startedAt
                            ?.format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")) ?: "运动记录",
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("detail_back")) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        when {
            state.loading -> Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("detail_loading"),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            state.error != null -> Column(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.error.orEmpty(), textAlign = TextAlign.Center)
                androidx.compose.material3.TextButton(onClick = onBack) { Text("返回") }
            }

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("detail_screen"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 18.dp, end = 18.dp, top = 8.dp, bottom = 30.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item { TrackMap(state.track, state.trackNote, state.schoolRoads, state.fences) }
                item { OverviewGrid(state) }
                if (state.track?.laps.orEmpty().isNotEmpty()) {
                    item { LapTable(state.track?.laps.orEmpty()) }
                }
                if (state.track?.speeds.orEmpty().size > 1) {
                    item { LineChart(title = "配速（分/公里）", series = paceSeries(state.track)) }
                }
                if (state.track?.steps.orEmpty().size > 1) {
                    item { LineChart(title = "步频（步/分）", series = state.track!!.steps.map { it.value }) }
                }
                if (state.track?.rows.orEmpty().size > 1) {
                    item { LineChart(title = "海拔（米）", series = state.track!!.rows.map { it.altitude }) }
                }
            }
        }
    }
}

@Composable
private fun TrackMap(
    track: gh.shizkmoon.yawworld.data.run.history.RunTrack?,
    note: String?,
    schoolRoads: gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads?,
    fences: List<List<GeoPoint>>,
) {
    val points = track?.rows.orEmpty().mapNotNull { row ->
        if (row.latitude == 0.0 && row.longitude == 0.0) {
            null
        } else {
            GeoPoint(row.latitude, row.longitude, CoordinateSystem.GCJ02)
        }
    }
    if (points.isEmpty()) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Text(
                text = note ?: "这条记录没有存储轨迹",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(20.dp).testTag("detail_no_track"),
            )
        }
        return
    }
    // The renderer reads the same RunMapState the live run draws: the run over the campus style,
    // with the road network and the cached fence as reference layers. `fitToTrack` opens the
    // camera on the run's own extent — zooming and panning reach the rest of the campus.
    val mapState = RunMapState(
        track = points,
        schoolRoads = schoolRoads,
        fences = fences,
        fitToTrack = true,
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        RunMapView(
            state = mapState,
            modifier = Modifier.fillMaxWidth().height(260.dp).testTag("detail_map"),
        )
    }
}

@Composable
private fun OverviewGrid(state: RunHistoryViewModel.DetailState) {
    val detail = state.detail ?: return
    Column {
        // 与列表卡片同一判定（ViewModel 算好放进 state）；有效时不打印达标文字。
        if (state.invalid) {
            Text(
                text = "无效",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Metric("时长", formatTimer(detail.durationSeconds * 1000))
            Metric("平均配速", formatPaceValue(detail.averageSpeed))
            Metric("消耗", "${detail.calorieKcal} 千卡")
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Metric("平均步频", "${detail.avgStepFreq}")
            Metric("步数", "${detail.totalSteps}")
            Metric("爬升", "${detail.totalAscentMeters} 米")
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 每公里表：公里 / 用时 / 累计 / 配速 / 步频 五列（官方九列里学生真正读的五个），铺满整行宽。 */
@Composable
private fun LapTable(laps: List<gh.shizkmoon.yawworld.data.run.history.RunTrack.LapRow>) {
    Column {
        Text(
            text = "每公里数据",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        LapHeader(listOf("#", "公里", "分段用时", "累计", "配速"))
        laps.forEach { lap ->
            LapRowCells(
                listOf(
                    lap.index.toString(),
                    String.format(java.util.Locale.ROOT, "%.2f", lap.distance / 1000.0),
                    formatTimer(lap.durationSeconds * 1000),
                    formatTimer(lap.cumulativeSeconds * 1000),
                    formatPaceValue(lap.paceSecondsPerKm),
                ),
            )
        }
    }
}

@Composable
private fun LapHeader(cells: List<String>) {
    Row(modifier = Modifier.fillMaxWidth()) {
        cells.forEachIndexed { index, cell ->
            Text(
                text = cell,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(if (index == 0) 0.4f else 1f),
                textAlign = TextAlign.Center,
            )
        }
    }
    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun LapRowCells(cells: List<String>) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        cells.forEachIndexed { index, cell ->
            Text(
                text = cell,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(if (index == 0) 0.4f else 1f),
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 配速序列：每 10 秒窗口的 distance（米）→ 秒/公里；0 距离窗口（停顿）画为 0。 */
private fun paceSeries(track: gh.shizkmoon.yawworld.data.run.history.RunTrack?): List<Double> =
    track?.speeds.orEmpty().map { row ->
        if (row.value < 1.0) 0.0 else 10.0 / (row.value / 1000.0)
    }

/** 单序列折线。横轴均匀采样，纵轴自适应范围；不引图表库，Compose Canvas 一支笔就够。 */
@Composable
private fun LineChart(title: String, series: List<Double>) {
    val stroke = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Canvas(
            modifier = Modifier.fillMaxWidth().height(120.dp).testTag("detail_chart_$title"),
        ) {
            if (series.size < 2) return@Canvas
            val finite = series.filter { it.isFinite() }
            val min = finite.min()
            val max = finite.max()
            val span = (max - min).takeIf { it > 0.0 } ?: 1.0
            val stepX = size.width / (series.size - 1)
            // 顶部留 8%、底部留 4%，避免峰谷贴边。
            val chartHeight = size.height * 0.88f
            val path = Path()
            series.forEachIndexed { index, value ->
                val x = index * stepX
                val y = ((value - min) / span * (chartHeight * 0.96)).toFloat() + size.height * 0.08f
                if (index == 0) path.moveTo(x.toFloat(), size.height - y) else path.lineTo(x.toFloat(), size.height - y)
            }
            drawLine(grid, Offset(0f, size.height * 0.08f), Offset(size.width, size.height * 0.08f), 1f)
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1f)
            drawPath(
                path,
                color = stroke,
                style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
