package com.campusrun.client.ui.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.campusrun.client.ui.components.ErrorState
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.components.SectionHeading
import com.campusrun.client.ui.components.StatusPill
import com.campusrun.client.util.BuildLabels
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
    val snapshot = state.snapshot
    val profileUser = snapshot?.user ?: ProfileUser(
        displayName = user.displayName,
        school = user.school,
        studentNo = user.studentNo,
    )

    LazyColumn(
        modifier = Modifier.fillMaxWidth().testTag("profile_screen"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = 14.dp,
            bottom = 30.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(
                        name = profileUser.displayName,
                        size = 56.dp,
                        background = MaterialTheme.colorScheme.primary,
                        foreground = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(13.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profileUser.displayName,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // 姓名 + 脱敏 uid. The nickname is the title above, so the real name only
                        // repeats here when it differs from it (live acceptance §4: the page showed
                        // neither `name` nor the uid).
                        ProfileIdentity.identityLine(
                            realName = profileUser.realName,
                            displayName = profileUser.displayName,
                            uid = profileUser.uid,
                        )?.let { identity ->
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = identity,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("profile_identity"),
                            )
                        }
                        // Nothing to say until `user/info` answers: the session carries no real
                        // student number, and rendering an empty slot or the account (a phone
                        // number) as a 学号 is worse than rendering nothing.
                        ProfileIdentity.line(
                            enrollmentYear = profileUser.enrollmentYear,
                            studentNo = profileUser.studentNo,
                        )?.let { identity ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = identity,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    StatusPill(
                        text = if (isLive) "在线" else "演示",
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
            }
        }

        item {
            SectionHeading(
                title = "资料",
                trailing = {
                    if (isLive) {
                        TextButton(
                            onClick = profileViewModel::refresh,
                            modifier = Modifier.testTag("refresh_profile"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新")
                        }
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            when {
                // The whole load failed (not one endpoint): nothing at all to show.
                state.error != null && snapshot == null -> ErrorState(
                    message = state.error.orEmpty(),
                    onRetry = profileViewModel::refresh,
                )

                else -> ProfileDetailsCard(
                    user = profileUser,
                    userError = snapshot?.userError,
                    isLoading = state.isLoading && snapshot == null,
                )
            }
        }

        item {
            SectionHeading(title = "本学期")
            Spacer(Modifier.height(8.dp))
            SemesterCard(
                semester = snapshot?.semester,
                isLoading = state.isLoading,
                error = snapshot?.semesterError,
                onRetry = profileViewModel::refresh,
            )
        }

        item {
            SectionHeading(title = "绑定的老师")
            Spacer(Modifier.height(8.dp))
            TeacherCard(
                selectedTeacher = selectedTeacher,
                count = snapshot?.teacherCount,
                error = snapshot?.teacherError,
                onChooseTeacher = onChooseTeacher,
            )
        }

        item {
            OutlinedButton(
                onClick = { showSignOutDialog = true },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("sign_out"),
            ) {
                Icon(Icons.Rounded.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isLive) "退出登录" else "退出演示账号")
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = BuildLabels.footer(
                    versionName = BuildConfig.VERSION_NAME,
                    isDebug = BuildConfig.DEBUG,
                    isLive = isLive,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
}

/**
 * 学院 / 校区 / 年级 / 学号 / uid / 教师门数, each row rendered only when the server actually sent
 * a value. 学号 is dropped entirely when absent (the account is a phone number and must never be
 * shown as one); every other missing field is simply not a row, and a failed `user/info` says so
 * at the bottom instead of leaving a blank card.
 */
@Composable
private fun ProfileDetailsCard(
    user: ProfileUser,
    userError: String?,
    isLoading: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("profile_details"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
            if (isLoading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "正在读取资料",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                return@Column
            }

            val rows = listOfNotNull(
                user.department?.let { "学院" to it },
                user.campus?.let { "校区" to it },
                user.enrollmentYear?.let { "年级" to it },
                user.studentNo.takeIf(String::isNotBlank)?.let { "学号" to it },
                user.uid?.takeIf(String::isNotBlank)?.let { "uid" to ProfileIdentity.maskUid(it) },
            )

            if (rows.isEmpty()) {
                Text(
                    text = "资料暂未读取到",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                rows.forEachIndexed { index, (label, value) ->
                    DetailRow(label = label, value = value)
                    if (index != rows.lastIndex) Spacer(Modifier.height(9.dp))
                }
            }

            if (userError != null) {
                if (rows.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Hairline()
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    text = userError,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("user_error"),
                )
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TeacherCard(
    selectedTeacher: Teacher?,
    count: TeacherCount?,
    error: String?,
    onChooseTeacher: () -> Unit,
) {
    Card(
        onClick = onChooseTeacher,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.padding(13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.School,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedTeacher?.name ?: "还没有绑定老师",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        error != null -> error
                        count != null -> "共 ${count.total} 位可选老师 · 已绑定 ${count.bound} 位"
                        selectedTeacher != null -> selectedTeacher.department
                        else -> "未绑定：本次成绩不会记入课程"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (error != null) Modifier.testTag("teacher_error") else Modifier,
                )
            }
            Text(
                text = "管理",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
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
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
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
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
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
                        Spacer(Modifier.height(4.dp))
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
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "目标 ${formatGoal(goal)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    semester.progressPercent?.let { percent ->
                        Spacer(Modifier.height(9.dp))
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                        )
                    }
                    Spacer(Modifier.height(9.dp))
                    Hairline()
                    Spacer(Modifier.height(9.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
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
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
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
