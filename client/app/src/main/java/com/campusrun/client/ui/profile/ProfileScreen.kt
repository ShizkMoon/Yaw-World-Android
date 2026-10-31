package com.campusrun.client.ui.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.model.CampusUser
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.profile.ProfileUser
import com.campusrun.client.data.profile.ProfileViewModel
import com.campusrun.client.data.profile.SemesterSummary
import com.campusrun.client.data.profile.TeacherCount
import com.campusrun.client.ui.components.Avatar
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.components.StatusPill
import com.campusrun.client.util.BuildLabels
import com.campusrun.client.util.UploadCopy
import java.util.Locale

@Composable
fun ProfileScreen(
    user: CampusUser,
    isLive: Boolean,
    profileViewModel: ProfileViewModel,
    selectedTeacher: Teacher?,
    savedRunCount: Int,
    onChooseTeacher: () -> Unit,
    onOpenHistory: () -> Unit,
    onSignOut: () -> Unit,
) {
    val state by profileViewModel.uiState.collectAsStateWithLifecycle()
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    // One profile value for the whole page. The snapshot used to be read for the user and again
    // for the semester, so a refresh that landed between the two composed a card from one response
    // and a progress bar from another. `ProfileViewModel` pairs them; this reads the pair once.
    val snapshot = state.snapshot
    val profileUser = snapshot?.user ?: ProfileUser(
        displayName = user.displayName,
        school = user.school,
        studentNo = user.studentNo,
    )

    Column(modifier = Modifier.fillMaxSize()) {
    ProfileTopBar(
        onOpenAbout = { showAboutDialog = true },
        onSignOut = { showSignOutDialog = true },
        isLive = isLive,
    )
    LazyColumn(
        modifier = Modifier.fillMaxWidth().weight(1f).testTag("profile_screen"),
        contentPadding = PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = 6.dp,
            bottom = 30.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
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
                savedRunCount = savedRunCount,
                onChooseTeacher = onChooseTeacher,
                onOpenHistory = onOpenHistory,
                onOpenAbout = { showAboutDialog = true },
                onSignOut = { showSignOutDialog = true },
                isLive = isLive,
            )
        }
    }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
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
                Button(
                    onClick = {
                        showSignOutDialog = false
                        onSignOut()
                    },
                ) { Text("退出") }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) { Text("取消") }
            },
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("关于校园跑") },
            text = {
                Column {
                    // Version and build type live here, and only here: the app never puts its own
                    // name + version + build + channel on a page the user is working on.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "版本 " + BuildLabels.version(BuildConfig.VERSION_NAME) +
                                " · " + BuildLabels.buildType(BuildConfig.DEBUG),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        StatusPill(
                            text = if (isLive) BuildLabels.CHANNEL_LIVE else BuildLabels.CHANNEL_DEMO,
                            containerColor = if (isLive) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (isLive) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = UploadCopy.aboutFooter(isLive),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("about_upload_copy"),
                    )
                    Spacer(Modifier.height(10.dp))
                    // Evidence for the next field incident: the 2026-10-31 Live build logged
                    // nothing, so "why did the upload fail" could not be answered from the phone.
                    AboutDiagnosticsActions(
                        isLive = isLive,
                        recordCount = savedRunCount,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) { Text("知道了") }
            },
        )
    }
}

/**
 * 我的's own app bar: the page title and one overflow entry.
 *
 * It replaces the shell-wide brand bar. The menu is the existing about/sign-out pair — 关于 is on
 * the list below too, so the menu is a shortcut, not the only way in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileTopBar(
    onOpenAbout: () -> Unit,
    onSignOut: () -> Unit,
    isLive: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text("我的", style = MaterialTheme.typography.titleLarge) },
        actions = {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("profile_more"),
                ) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("关于") },
                        onClick = { menuOpen = false; onOpenAbout() },
                        modifier = Modifier.testTag("profile_menu_about"),
                    )
                    DropdownMenuItem(
                        text = { Text(if (isLive) "退出登录" else "退出演示账号") },
                        onClick = { menuOpen = false; onSignOut() },
                        modifier = Modifier.testTag("profile_menu_sign_out"),
                    )
                }
            }
        },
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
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
    savedRunCount: Int,
    onChooseTeacher: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAbout: () -> Unit,
    onSignOut: () -> Unit,
    isLive: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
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
                icon = Icons.Rounded.History,
                title = "跑步记录",
                subtitle = UploadCopy.historyRowSubtitle(isLive),
                trailing = if (savedRunCount == 0) "暂无" else "$savedRunCount 次",
                onClick = onOpenHistory,
                modifier = Modifier.testTag("profile_history_row"),
            )
            Hairline(Modifier.padding(horizontal = 16.dp))
            ProfileActionRow(
                icon = Icons.Rounded.Info,
                title = "关于",
                subtitle = "版本 " + BuildLabels.version(BuildConfig.VERSION_NAME),
                onClick = onOpenAbout,
                modifier = Modifier.testTag("profile_about_row"),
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
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("semester_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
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
