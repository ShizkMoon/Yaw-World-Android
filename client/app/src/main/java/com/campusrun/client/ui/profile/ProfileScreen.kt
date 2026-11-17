package com.campusrun.client.ui.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.model.CampusUser
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.profile.ProfileUser
import com.campusrun.client.data.profile.ProfileViewModel
import com.campusrun.client.data.profile.SemesterSummary
import com.campusrun.client.data.profile.TeacherCount
import com.campusrun.client.ui.components.Avatar
import com.campusrun.client.ui.components.CampusPrimaryButton
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.theme.LocalCampusStyle
import com.campusrun.client.ui.theme.cardOutlineWidth
import com.campusrun.client.ui.theme.floatingSurface
import java.util.Locale

@Composable
fun ProfileScreen(
    user: CampusUser,
    isLive: Boolean,
    profileViewModel: ProfileViewModel,
    selectedTeacher: Teacher?,
    onChooseTeacher: () -> Unit,
    onSignOut: () -> Unit,
) {
    val state by profileViewModel.uiState.collectAsStateWithLifecycle()
    var showSignOutDialog by remember { mutableStateOf(false) }
    // One profile value for the whole page. The snapshot used to be read for the user and again
    // for the semester, so a refresh that landed between the two composed a card from one response
    // and a progress bar from another. `ProfileViewModel` pairs them; this reads the pair once.
    val snapshot = state.snapshot
    val style = LocalCampusStyle.current
    val profileUser = snapshot?.user ?: ProfileUser(
        displayName = user.displayName,
        school = user.school,
        studentNo = user.studentNo,
    )

    Column(modifier = Modifier.fillMaxSize()) {
    ProfileTopBar()
    LazyColumn(
        modifier = Modifier.fillMaxWidth().weight(1f).testTag("profile_screen"),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 6.dp,
            bottom = 30.dp,
        ),
        // The gap between two floating cards, from the skin: on a skin whose cards carry a heavy
        // shadow the two need more page colour between them than on one that barely lifts.
        verticalArrangement = Arrangement.spacedBy(style.cardGap),
    ) {
        item {
            IdentityPanel(
                user = profileUser,
                isLive = isLive,
                isLoading = state.isLoading && snapshot == null,
                loadError = state.error,
                userError = snapshot?.userError,
                onRefresh = profileViewModel::refresh,
            )
        }

        item {
            Column {
                Text(
                    text = "本学期",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                SemesterCard(
                    semester = snapshot?.semester,
                    isLoading = state.isLoading,
                    error = snapshot?.semesterError,
                    onRetry = profileViewModel::refresh,
                )
            }
        }

        item {
            ProfileActions(
                selectedTeacher = selectedTeacher,
                teacherCount = snapshot?.teacherCount,
                teacherError = snapshot?.teacherError,
                onChooseTeacher = onChooseTeacher,
                onSignOut = { showSignOutDialog = true },
                isLive = isLive,
            )
        }
    }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            shape = RoundedCornerShape(style.dialogCornerRadius),
            title = { Text(if (isLive) "退出登录？" else "退出演示账号？") },
            text = {
                Text(
                    if (isLive) {
                        "会清除本机保存的登录态和老师绑定；本机跑步记录会保留。"
                    } else {
                        "会清除演示登录态；本机跑步记录会保留。"
                    },
                )
            },
            confirmButton = {
                CampusPrimaryButton(
                    text = "退出",
                    onClick = {
                        showSignOutDialog = false
                        onSignOut()
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 我的's own app bar: the page title and nothing else.
 *
 * It replaces the shell-wide brand bar. There used to be an overflow menu holding 关于 and 退出登录;
 * 关于 is gone with the rest of the engineering surface, and 退出登录 already has its own row in the
 * list below, so the menu would have had exactly one item left.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileTopBar() {
    TopAppBar(
        title = { Text("我的", style = MaterialTheme.typography.titleLarge) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
private fun IdentityPanel(
    user: ProfileUser,
    isLive: Boolean,
    isLoading: Boolean,
    loadError: String?,
    userError: String?,
    onRefresh: () -> Unit,
) {
    val style = LocalCampusStyle.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(style.listItemCornerRadius),
        color = MaterialTheme.colorScheme.primaryContainer,
        // No border on this one: the container colour is the identity, and the shadow is what
        // lifts it off the page it now floats above.
        shadowElevation = style.cardShadow,
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    name = user.displayName,
                    size = 58.dp,
                    background = MaterialTheme.colorScheme.primary,
                    foreground = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = user.displayName,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ProfileIdentity.identityLine(
                        realName = user.realName,
                        displayName = user.displayName,
                        uid = user.uid,
                    )?.let { identity ->
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = identity,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("profile_identity"),
                        )
                    }
                    // School, department and enrolment year — the identity of the student.
                    // The 学号 used to ride here too, which printed it twice: once in this line
                    // and again as the `学号` row four lines below. It belongs to the row.
                    Text(
                        text = listOfNotNull(
                            user.school.takeIf(String::isNotBlank),
                            user.department?.takeIf(String::isNotBlank),
                            user.enrollmentYear?.takeIf(String::isNotBlank)?.let { "$it 级" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.14f),
            )
            Spacer(Modifier.height(12.dp))

            when {
                isLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "正在读取资料",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                    )
                }

                loadError != null -> Text(
                    text = loadError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("profile_load_error"),
                )

                else -> ProfileDetails(
                    user = user,
                    userError = userError,
                )
            }

            if (isLive) {
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_profile"),
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("刷新资料")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileDetails(
    user: ProfileUser,
    userError: String?,
) {
    // 学院 and 年级 are not rows: the identity line above the divider already prints them as
    // `江城大学 · 计算机学院 · 2024 级`. Only the fields that line does not carry become rows.
    val rows = listOfNotNull(
        user.campus?.takeIf(String::isNotBlank)?.let { "校区" to it },
        user.studentNo.takeIf(String::isNotBlank)?.let { "学号" to it },
        user.uid?.takeIf(String::isNotBlank)?.let { "uid" to ProfileIdentity.maskUid(it) },
    )

    if (rows.isEmpty()) {
        Text(
            text = "资料暂未读取到",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
        )
    } else {
        Column(
            modifier = Modifier.testTag("profile_details"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rows.forEach { (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.62f),
                        modifier = Modifier.width(52.dp),
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (userError != null) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = userError,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.testTag("user_error"),
        )
    }
}

@Composable
private fun ProfileActions(
    selectedTeacher: Teacher?,
    teacherCount: TeacherCount?,
    teacherError: String?,
    onChooseTeacher: () -> Unit,
    onSignOut: () -> Unit,
    isLive: Boolean,
) {
    val style = LocalCampusStyle.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(style.listItemCornerRadius),
        color = MaterialTheme.colorScheme.floatingSurface,
        border = BorderStroke(
            style.cardOutlineWidth,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = style.hairlineAlpha),
        ),
        shadowElevation = style.cardShadow,
    ) {
        Column {
            ProfileActionRow(
                icon = Icons.Rounded.School,
                title = "我的老师",
                subtitle = when {
                    teacherError != null -> teacherError
                    selectedTeacher != null -> selectedTeacher.department
                    teacherCount != null -> "共 ${teacherCount.total} 位可选老师"
                    else -> "绑定后成绩才能记入课程"
                },
                subtitleTestTag = if (teacherError != null) "teacher_error" else null,
                trailing = selectedTeacher?.name ?: "未绑定",
                onClick = onChooseTeacher,
                modifier = Modifier.testTag("profile_teacher_row"),
            )
            Hairline(Modifier.padding(horizontal = 16.dp))
            ProfileActionRow(
                icon = Icons.Rounded.Logout,
                title = if (isLive) "退出登录" else "退出演示账号",
                contentColor = MaterialTheme.colorScheme.error,
                onClick = onSignOut,
                modifier = Modifier.testTag("sign_out"),
            )
        }
    }
}

@Composable
private fun ProfileActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleTestTag: String? = null,
    trailing: String? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (contentColor == MaterialTheme.colorScheme.error) {
                contentColor
            } else {
                MaterialTheme.colorScheme.primary
            },
        )
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (subtitleTestTag == "teacher_error") {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = subtitleTestTag?.let { Modifier.testTag(it) } ?: Modifier,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelLarge,
                color = if (contentColor == MaterialTheme.colorScheme.error) {
                    contentColor
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun SemesterCard(
    semester: SemesterSummary?,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
) {
    val style = LocalCampusStyle.current
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("semester_card"),
        shape = RoundedCornerShape(style.listItemCornerRadius),
        color = MaterialTheme.colorScheme.floatingSurface,
        border = BorderStroke(
            style.cardOutlineWidth,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = style.hairlineAlpha),
        ),
        shadowElevation = style.cardShadow,
    ) {
        Column(modifier = Modifier.padding(horizontal = 17.dp, vertical = 15.dp)) {
            when {
                isLoading && semester == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "正在读取学期数据",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                semester == null -> {
                    Text(
                        text = error ?: "没有拿到学期数据",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("semester_error"),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = onRetry, modifier = Modifier.testTag("retry_semester")) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("重试")
                    }
                }

                else -> {
                    semester.semesterName?.let { name ->
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(5.dp))
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = String.format(Locale.ROOT, "%.1f", semester.distanceKm),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("semester_distance"),
                        )
                        Text(
                            text = " km",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        semester.goalKm?.let { goal ->
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "目标 ${formatGoal(goal)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    semester.progressPercent?.let { percent ->
                        Spacer(Modifier.height(11.dp))
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth().height(7.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Hairline()
                    Spacer(Modifier.height(11.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        CountMetric("跑步次数", semester.runCount?.toString() ?: "—")
                        CountMetric("有效次数", semester.validCount?.toString() ?: "—")
                        if (semester.runCount != null && semester.runCount > 0) {
                            CountMetric(
                                "平均",
                                String.format(
                                    Locale.ROOT,
                                    "%.2f km",
                                    semester.distanceKm / semester.runCount,
                                ),
                            )
                        }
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

@Composable
private fun CountMetric(label: String, value: String) {
    Column {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatGoal(km: Double): String =
    if (km >= 10) String.format(Locale.ROOT, "%.0f km", km)
    else String.format(Locale.ROOT, "%.1f km", km)
