package gh.shizkmoon.yawworld.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.model.RunRecord
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatTimer
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 跑步记录列表（数据从服务端 records 分页取，学期分组与无效标记见 RunHistoryViewModel）。
 *
 * 展示口径：官方列表页的学期摘要行不用（`semesterCount` 恒 0，见
 * `.agents/knowledge/api-endpoint-contracts.md` §5.1），时间轴装饰点不要，徽章与三个数字留下；
 * 没有独立的「查看详情」按钮——整张卡片就是入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: RunHistoryViewModel,
    onBack: () -> Unit,
    onOpenRecord: (uuid: String?, rrid: Int) -> Unit,
    onBindTeacher: () -> Unit,
) {
    val state by viewModel.list.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    // 首次进入才拉取；从详情页返回时列表状态还在 ViewModel 里，重新请求没有意义。
    LaunchedEffect(Unit) { if (state.records.isEmpty()) viewModel.refresh() }

    // Scroll-past-the-end: when the last item becomes visible and the server says there is more,
    // ask for the next page. One trigger per arrival, guarded by `loadingMore` in the ViewModel.
    val shouldLoadMore by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 1 && listState.layoutInfo.totalItemsCount > 0
        }
    }
    LaunchedEffect(shouldLoadMore, state.hasMore) {
        if (shouldLoadMore && state.hasMore && !state.loading && !state.loadingMore) {
            viewModel.loadMore()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("跑步记录") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("history_back")) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 老师绑定决定这些成绩记到谁名下，入口就放在成绩列表的顶栏（样式同模拟页的
                    // 「重选起点」）。选课一学期一次，改绑属于低频操作，不占页内版面。
                    TextButton(
                        onClick = onBindTeacher,
                        modifier = Modifier.testTag("history_bind_teacher"),
                    ) { Text("老师绑定") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.loading -> Column(
                    modifier = Modifier.fillMaxSize().testTag("history_loading"),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { CircularProgressIndicator() }

                state.error != null && state.records.isEmpty() -> HistoryError(
                    message = state.error.orEmpty(),
                    onRetry = viewModel::refresh,
                )

                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("history_screen"),
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 一段日期分组的卡片序列，学期分组与按日回退共用。
                    fun LazyListScope.semesterItems(records: List<RunRecord>) {
                        itemsIndexed(records, key = { _, run -> run.id }) { _, run ->
                            HistoryCard(
                                run = run,
                                invalid = run.id in state.invalidIds,
                                creditedMeters = state.creditedMeters[run.id] ?: run.distanceMeters,
                                onClick = {
                                    onOpenRecord(
                                        run.id.takeUnless { it.startsWith("remote-") },
                                        // The server's detail endpoint needs the real rrid even
                                        // when the uuid is present; it rides on the record itself.
                                        run.rrid ?: 0,
                                    )
                                },
                                modifier = Modifier.testTag("history_run_${run.id}"),
                            )
                        }
                    }

                    // 有学期区间按学期分组（学期 header 大字，期内沿用日期 header）；学期清单
                    // 读不到时整页回退按日分组——分组是展示增强，不是数据门槛。
                    val semesters = state.semesters
                    if (semesters.isEmpty()) {
                        groupByDate(state.records).forEach { (date, records) ->
                            item(key = "header-$date") {
                                Text(
                                    text = date,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            semesterItems(records)
                        }
                    } else {
                        semesters.forEach { semester ->
                            val inSemester = state.records.filter { record ->
                                val millis = java.time.LocalDateTime.from(record.startedAt)
                                    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                                millis >= semester.startMillis && millis <= semester.endMillis
                            }
                            // 没有记录的学期整组不出现：服务端的学期清单一直发到入学前
                            // （array[20]），空学期列出来只是噪音。
                            if (inSemester.isEmpty()) return@forEach
                            val expanded = semester.sid in state.expandedSemesters
                            item(key = "semester-${semester.sid}") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.toggleSemester(semester.sid) }
                                        .padding(top = 12.dp)
                                        .testTag("history_semester_${semester.sid}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = semester.name.ifBlank { "学期 ${semester.sid}" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        text = "${inSemester.size} 条",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        imageVector = if (expanded) {
                                            Icons.Rounded.KeyboardArrowDown
                                        } else {
                                            Icons.Rounded.KeyboardArrowRight
                                        },
                                        contentDescription = if (expanded) "收起" else "展开",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (expanded) {
                                groupByDate(inSemester).forEach { (date, records) ->
                                    item(key = "header-${semester.sid}-$date") {
                                        Text(
                                            text = date,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    semesterItems(records)
                                }
                            }
                        }
                    }
                    if (state.loadingMore) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) { CircularProgressIndicator(modifier = Modifier.width(24.dp)) }
                        }
                    }
                    if (state.records.isEmpty()) {
                        item {
                            Text(
                                text = "还没有云端跑步记录",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryError(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).testTag("history_error"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        androidx.compose.material3.TextButton(onClick = onRetry) { Text("重试") }
    }
}

/** One server row, drawn as the official card minus its decorations: type tag, badge, three numbers. */
@Composable
private fun HistoryCard(
    run: RunRecord,
    invalid: Boolean,
    creditedMeters: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 「计分跑」标题不显示：那是与休闲跑相对的功能名，校园跑这里只有一种类型，
                // 没有区分价值。时间顶到行首；无效记录的标签紧跟其后。
                // 结束时间由开始时间 + 时长推出：服务端记录行只给这两样。
                val endedAt = run.startedAt.plusSeconds(run.durationMillis / 1000)
                Text(
                    text = "${run.startedAt.format(timeFormatter)}-${endedAt.format(timeFormatter)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (invalid) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(
                            text = "无效",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                // 计入在实跑与时长之间：规则上下限截断后的那部分里程（无效记录为 0），红色
                // 标出——卡片上唯一需要显眼的错。三项水平等分，窄屏也不换行。
                Metric(
                    label = "计入里程",
                    value = formatDistance(creditedMeters),
                    valueColor = if (creditedMeters == 0) MaterialTheme.colorScheme.error else null,
                    modifier = Modifier.weight(1f),
                )
                Metric(
                    label = "实跑里程",
                    value = formatDistance(run.distanceMeters),
                    modifier = Modifier.weight(1f),
                )
                Metric(
                    label = "跑步时长",
                    value = formatTimer(run.durationMillis),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, valueColor: Color? = null, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = valueColor ?: Color.Unspecified,
        )
    }
}

/** `yyyy.MM.dd` group headers, newest first — the records arrive newest first already. */
private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun groupByDate(records: List<RunRecord>): List<Pair<String, List<RunRecord>>> {
    val formatter = DateTimeFormatter.ofPattern("yyyy.MM.dd")
    return records
        .groupBy { LocalDate.from(it.startedAt).format(formatter) }
        .map { (date, rows) -> date to rows }
        .sortedByDescending { it.first }
}
