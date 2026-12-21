package gh.shizkmoon.yawworld.ui.progress

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.progress.ProgressCalendarDay
import gh.shizkmoon.yawworld.data.progress.ProgressStats
import gh.shizkmoon.yawworld.data.profile.SemesterSummary
import gh.shizkmoon.yawworld.data.profile.SemesterWindow
import gh.shizkmoon.yawworld.data.teacher.TeacherMapping
import gh.shizkmoon.yawworld.ui.components.InlineLoading
import gh.shizkmoon.yawworld.ui.components.InlineRetry
import gh.shizkmoon.yawworld.ui.profile.ProfileViewModel
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER
import gh.shizkmoon.yawworld.util.formatDistance
import gh.shizkmoon.yawworld.util.formatPaceValue
import java.util.Locale

private val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 进展页：原版首页的「本学期进展」，把「我的」页的学期卡移到这里，并补上原版首屏里有意义、
 * 且现有数据能直接得出的统计项——里程（累计/本周）、当前周跑步日历、本周/本月最佳记录。
 *
 * 统计口径全部在 core 的 `progressForm`（`api/forms.rs`）；本页只渲染 core 交回的清单。
 */
@Composable
fun ProgressScreen(
    profileViewModel: ProfileViewModel,
    progressViewModel: ProgressViewModel,
    selectedTeacher: Teacher?,
    onOpenHistory: () -> Unit,
) {
    val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
    val progressState by progressViewModel.uiState.collectAsStateWithLifecycle()
    val snapshot = profileState.snapshot
    val refreshAll: () -> Unit = {
        profileViewModel.refresh()
        progressViewModel.refresh()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ProgressTopBar(
            isRefreshing = profileState.isLoading || progressState.isLoading,
            onRefresh = refreshAll,
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("progress_screen"),
            contentPadding = PaddingValues(
                start = PAGE_GUTTER,
                end = PAGE_GUTTER,
                top = PAGE_GUTTER,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "本学期",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        snapshot?.semester?.sname?.let { name ->
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SemesterCard(
                        semester = snapshot?.semester,
                        semesterWindow = snapshot?.semesterWindow,
                        teacher = selectedTeacher,
                        isLoading = profileState.isLoading,
                        error = snapshot?.semesterError,
                        onRetry = profileViewModel::refresh,
                        onClick = onOpenHistory,
                    )
                }
            }

            item {
                ProgressStatsContent(
                    state = progressState,
                    onRetry = progressViewModel::refresh,
                    onOpenHistory = onOpenHistory,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProgressTopBar(isRefreshing: Boolean, onRefresh: () -> Unit) {
    TopAppBar(
        title = { Text("进展", style = MaterialTheme.typography.titleLarge) },
        actions = {
            IconButton(
                onClick = onRefresh,
                enabled = !isRefreshing,
                modifier = Modifier.testTag("refresh_progress"),
            ) {
                Icon(imageVector = Icons.Rounded.Refresh, contentDescription = "刷新进展")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    )
}

@Composable
private fun ProgressStatsContent(
    state: ProgressUiState,
    onRetry: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    when {
        state.stats == null && state.isLoading -> Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            InlineLoading(
                label = "正在统计跑步进展",
                modifier = Modifier.padding(16.dp),
            )
        }

        state.stats == null -> Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            InlineRetry(
                message = state.error ?: "没有拿到进展数据",
                onRetry = onRetry,
                messageTag = "progress_error",
                retryTag = "retry_progress",
                modifier = Modifier.padding(16.dp),
            )
        }

        else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MileageCard(state.stats)
            CalendarCard(state.stats.calendar, onOpenHistory)
            BestRecordsCard(state.stats)
            if (state.error != null) {
                Text(
                    text = state.error,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("progress_stale_error"),
                )
            }
        }
    }
}

@Composable
private fun MileageCard(stats: ProgressStats) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountMetric(
                label = "累计跑量",
                value = formatDistance(stats.totalDistanceMeters.toDouble()),
                valueTag = "progress_total_distance",
            )
            CountMetric(
                label = "本周跑量",
                value = formatDistance(stats.weekDistanceMeters.toDouble()),
                valueTag = "progress_week_distance",
            )
        }
    }
}

@Composable
private fun CalendarCard(days: List<ProgressCalendarDay>, onOpenHistory: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "跑步日历",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .testTag("progress_calendar_all")
                        .clickable(onClick = onOpenHistory)
                        .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "全部",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                days.forEachIndexed { index, day ->
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = WEEKDAY_LABELS.getOrElse(index) { "" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(5.dp))
                        val container = when {
                            day.isToday -> MaterialTheme.colorScheme.primary
                            day.ran -> MaterialTheme.colorScheme.secondaryContainer
                            else -> Color.Transparent
                        }
                        val content = when {
                            day.isToday -> MaterialTheme.colorScheme.onPrimary
                            day.ran -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(container)
                                .testTag("progress_calendar_day_$index"),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                day.isToday -> Text(
                                    text = "今",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = content,
                                )

                                day.ran -> Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已跑步",
                                    modifier = Modifier.size(18.dp),
                                    tint = content,
                                )

                                else -> Text(
                                    text = day.dayOfMonth.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = content,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BestRecordsCard(stats: ProgressStats) {
    var monthSelected by rememberSaveable { mutableStateOf(false) }
    val best = if (monthSelected) stats.monthBest else stats.weekBest
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "最佳记录",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                PeriodPill(
                    label = "本周",
                    selected = !monthSelected,
                    onClick = { monthSelected = false },
                    tag = "best_period_week",
                )
                Spacer(Modifier.width(6.dp))
                PeriodPill(
                    label = "本月",
                    selected = monthSelected,
                    onClick = { monthSelected = true },
                    tag = "best_period_month",
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                CountMetric(
                    label = "最长距离",
                    value = best.longestDistanceMeters?.let { formatDistance(it.toDouble()) } ?: "—",
                    valueTag = "best_longest_distance",
                )
                CountMetric(
                    label = "最长时间",
                    value = bestDurationLabel(best.longestDurationSeconds),
                    valueTag = "best_longest_duration",
                )
                CountMetric(
                    label = "最佳配速",
                    value = best.bestPaceSecondsPerKm?.let(::formatPaceValue) ?: "—",
                    valueTag = "best_pace",
                )
            }
        }
    }
}

@Composable
private fun PeriodPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

internal fun bestDurationLabel(seconds: Long?): String = when {
    seconds == null -> "—"
    seconds >= 60 -> "${seconds / 60} min"
    else -> "$seconds s"
}

@Composable
private fun SemesterCard(
    semester: SemesterSummary?,
    semesterWindow: SemesterWindow?,
    teacher: Teacher?,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("semester_card"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            when {
                isLoading && semester == null -> InlineLoading(label = "正在读取学期数据")

                semester == null -> InlineRetry(
                    message = error ?: "没有拿到学期数据",
                    onRetry = onRetry,
                    messageTag = "semester_error",
                    retryTag = "retry_semester",
                )

                else -> {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = String.format(Locale.ROOT, "%.1f", semester.distanceKm),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("semester_distance"),
                        )
                        // The semester goal is the distance's denominator: `37.9 / 100 km`. With
                        // no goal from the server the plain unit stands alone.
                        Text(
                            text = semester.goalKm
                                ?.takeIf { it > 0.0 }
                                ?.let { " / ${formatGoal(it)}" }
                                ?: " km",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    EnrolmentLine(teacher = teacher)
                    semester.progressPercent?.let { percent ->
                        Spacer(Modifier.height(9.dp))
                        ProgressBar(label = "目标", progress = percent / 100f)
                    }
                    semesterWindow?.let { window ->
                        Spacer(Modifier.height(7.dp))
                        ProgressBar(label = "期限", progress = window.fraction(java.time.LocalDate.now()))
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(11.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        CountMetric("跑步次数", semester.semesterCount?.toString() ?: "—")
                        CountMetric("有效次数", semester.semesterValidCount?.toString() ?: "—")
                        // 每有效一次的平均计入里程：分子是计入成绩里程，所以分母用有效次数。
                        // 没有有效次数时占住第三格，三格等宽的版面不塌。
                        val average = semester.semesterValidCount?.takeIf { it > 0 }
                            ?.let { String.format(Locale.ROOT, "%.2f km", semester.distanceKm / it) }
                            ?: "—"
                        CountMetric("平均", average)
                    }
                    if (error != null) {
                        Spacer(Modifier.height(9.dp))
                        Text(
                            text = error,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 本学期选课的一句话：`【老师】课程`，没绑定时说「未选课」。
 *
 * 选课与老师按学期一次，改绑入口在跑步记录页的顶栏；这里只是把当前归属低声说出来，不设点击。
 * 服务端没给课程名时只报老师名，不把「未提供课程」这种占位填进课程位置。
 */
internal fun enrolmentLine(teacher: Teacher?): String {
    teacher ?: return "未选课"
    val className = teacher.className.takeIf {
        it.isNotBlank() && it != TeacherMapping.UNKNOWN_CLASS_NAME
    }
    return if (className == null) "【${teacher.name}】" else "【${teacher.name}】$className"
}

@Composable
private fun EnrolmentLine(teacher: Teacher?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "选课",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = enrolmentLine(teacher),
            style = MaterialTheme.typography.bodyMedium,
            color = if (teacher == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("semester_enrolment"),
        )
    }
}

@Composable
private fun RowScope.CountMetric(
    label: String,
    value: String,
    valueTag: String? = null,
) {
    // 等宽格：一行各项各占一份，名与值都在格内居中。
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = valueTag?.let { Modifier.testTag(it) } ?: Modifier,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 两字标签 + 进度条：里程用「目标」，学期日期用「期限」。 */
@Composable
private fun ProgressBar(label: String, progress: Float) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
        )
        Spacer(Modifier.width(8.dp))
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.weight(1f).height(7.dp),
        )
    }
}

private fun formatGoal(km: Double): String =
    if (km >= 10) String.format(Locale.ROOT, "%.0f km", km)
    else String.format(Locale.ROOT, "%.1f km", km)
