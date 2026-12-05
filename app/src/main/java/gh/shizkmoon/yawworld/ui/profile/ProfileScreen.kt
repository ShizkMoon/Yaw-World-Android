package gh.shizkmoon.yawworld.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import gh.shizkmoon.yawworld.data.auth.GeeTestSettings
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.model.CampusUser
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.profile.DailyBounds
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.ui.profile.ProfileViewModel
import gh.shizkmoon.yawworld.data.profile.SemesterSummary
import gh.shizkmoon.yawworld.data.profile.TeacherCount
import gh.shizkmoon.yawworld.ui.components.Avatar
import gh.shizkmoon.yawworld.ui.components.InlineLoading
import gh.shizkmoon.yawworld.ui.components.InlineRetry
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER
import java.util.Locale

/**
 * Alpha for every secondary line printed on `primaryContainer`. Composited over `#00513F` in the
 * dark scheme it lands at 5.10:1, and over `#B9F0D9` in the light scheme at 7.33:1. The 0.70 and
 * 0.62 alphas this replaced measured 4.45:1 and 3.85:1, both under the 4.5:1 floor for 12 sp text.
 */
private const val INK_SOFT = 0.78f

/**
 * Alpha of the divider inside the identity card: a line, not a second tone.
 *
 * It is a fraction of the card's own ink rather than a scheme colour, because `outlineVariant` on
 * `primaryContainer` is the same value as the shadow and the line disappears.
 */
private const val INK_DIVIDER = 0.14f

@Composable
fun ProfileScreen(
    user: CampusUser,
    profileViewModel: ProfileViewModel,
    geeTestSettings: GeeTestSettings,
    selectedTeacher: Teacher?,
    modState: SchoolModState,
    onChooseTeacher: () -> Unit,
    onOpenHistory: () -> Unit,
    onSignOut: () -> Unit,
) {
    val state by profileViewModel.uiState.collectAsStateWithLifecycle()
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showModDialog by remember { mutableStateOf(false) }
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
        ProfileTopBar(isRefreshing = state.isLoading, onRefresh = profileViewModel::refresh)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("profile_screen"),
            contentPadding = PaddingValues(
                start = PAGE_GUTTER,
                end = PAGE_GUTTER,
                // The first card sits the same distance below the bar as it does from the page's
                // sides, and the last one clears the bottom bar Scaffold has already reserved.
                top = PAGE_GUTTER,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                IdentityPanel(
                    user = profileUser,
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
                        dailyBounds = snapshot?.dailyBounds,
                        isLoading = state.isLoading,
                        error = snapshot?.semesterError,
                        onRetry = profileViewModel::refresh,
                        onClick = onOpenHistory,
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
                    geeTestSettings = geeTestSettings,
                    modState = modState,
                    school = user.school,
                    onOpenModDialog = { showModDialog = true },
                )
            }
        }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("退出登录？") },
            text = {
                Text("会清除本机保存的登录态和老师绑定；本机跑步记录会保留。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutDialog = false
                        onSignOut()
                    },
                ) {
                    Text("退出")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showModDialog) {
        SchoolModDialog(
            modState = modState,
            school = user.school,
            onDismiss = { showModDialog = false },
        )
    }
}

/**
 * 我的's own app bar: the page title and the page-level refresh.
 *
 * It replaces the shell-wide brand bar. There used to be an overflow menu holding 关于 and 退出登录;
 * 关于 is gone with the rest of the engineering surface, and 退出登录 already has its own row in the
 * list below, so the menu would have had exactly one item left.
 *
 * The refresh lives here rather than inside the identity card (its home until 2026-11-26): the
 * action has always refreshed the whole snapshot — user, semester, teacher read and daily bounds —
 * but a button inside the teal card read as a card-scoped one. Up here it reads as what it is, and
 * the card drops a row it did not need. While a load is in flight it disables instead of hiding:
 * the card already shows InlineLoading, and a spinning icon plus a vanishing button would both be
 * noise for one request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileTopBar(isRefreshing: Boolean, onRefresh: () -> Unit) {
    TopAppBar(
        title = { Text("我的", style = MaterialTheme.typography.titleLarge) },
        actions = {
            IconButton(
                onClick = onRefresh,
                enabled = !isRefreshing,
                modifier = Modifier.testTag("refresh_profile"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新资料",
                )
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
    isLoading: Boolean,
    loadError: String?,
    userError: String?,
    onRefresh: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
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
                        genderLabel = user.genderLabel,
                    )?.let { identity ->
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = identity,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = INK_SOFT),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("profile_identity"),
                        )
                    }
                    // The 2026-11-25 field layout moved 校区/学院/年级 into the expanded rows
                    // below the divider; the title area keeps only the nickname and the identity
                    // line, so nothing is printed twice.
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = INK_DIVIDER),
            )
            Spacer(Modifier.height(10.dp))

            when {
                isLoading -> InlineLoading(
                    label = "正在读取资料",
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )

                loadError != null -> InlineRetry(
                    message = loadError,
                    onRetry = onRefresh,
                    messageTag = "profile_load_error",
                    retryTag = "retry_profile",
                    messageColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    actionColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )

                else -> ProfileDetails(
                    user = user,
                    userError = userError,
                )
            }
        }
    }
}

@Composable
private fun ProfileDetails(
    user: ProfileUser,
    userError: String?,
) {
    // The 2026-11-25 field layout: every meaningful `user/info` field is an expanded row, in the
    // order a student reads them — account id, campus, college, year. The server sends no usable
    // 学号/专业 (the wire `username` is the account name, and no major field exists), so none is
    // invented here. The uid is the server's own value, unmasked. 身高体重 is not a row: the
    // values are student-entered and drift from any real measurement (2026-11-26), so the page
    // does not present them as facts; the weight still signs the packet's calorie figure where it
    // is data, not display.
    val rows = listOfNotNull(
        user.uid?.takeIf(String::isNotBlank)?.let { "uid" to it },
        user.campus?.takeIf(String::isNotBlank)?.let { "校区" to it },
        user.department?.takeIf(String::isNotBlank)?.let { "学院" to it },
        user.enrollmentYear?.takeIf(String::isNotBlank)?.let { "年级" to "$it 级" },
    )

    if (rows.isEmpty()) {
        Text(
            text = "资料暂未读取到",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = INK_SOFT),
        )
    } else {
        Column(
            modifier = Modifier.testTag("profile_details"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEach { (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = INK_SOFT),
                        // A minimum, not a fixed column: at fontScale 2.0 a two-character Chinese label
                        // wraps inside 52 dp instead of pushing the value off the card.
                        modifier = Modifier.widthIn(min = 52.dp),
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
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = INK_SOFT),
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
    geeTestSettings: GeeTestSettings,
    modState: SchoolModState,
    school: String,
    onOpenModDialog: () -> Unit,
) {
    val mod by modState.state.collectAsStateWithLifecycle()
    // 进入我的页时确保 mod 已加载（缓存优先）；已加载且无错就不再触发。
    LaunchedEffect(school) { modState.ensure(school) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            ProfileActionRow(
                icon = Icons.Rounded.Extension,
                title = "学校模组",
                subtitle = when {
                    mod.loading -> "正在加载模组"
                    mod.error != null -> mod.error
                    mod.ref.isNotBlank() -> "已匹配并加载： ${mod.ref}"
                    else -> "本校暂无可用模组"
                },
                subtitleTestTag = "school_mod_subtitle",
                trailing = if (mod.ref.isNotBlank()) mod.ref else "未加载",
                onClick = if (mod.ref.isNotBlank()) onOpenModDialog else null,
                modifier = Modifier.testTag("school_mod_row"),
            )
            if (geeTestSettings.automationAvailable) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                GeeTestAutomationRow(settings = geeTestSettings)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            ProfileActionRow(
                icon = Icons.Rounded.Logout,
                title = "退出登录",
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
    onClick: (() -> Unit)?,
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
            .clickable(enabled = onClick != null, onClick = { onClick?.invoke() })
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

/**
 * 学校模组的 ref 切换弹窗：标题是校名，纵向列出 manifest 的全部 ref（**上新下旧**），当前
 * 加载的 ref 标出，每项带一个切换按钮——点了经 [SchoolModState.load] 下载该 ref 并自动读取。
 * 列表来自 core 的 `schoolModManifest`（检查清单），进入弹窗时现查一次。
 */
@Composable
private fun SchoolModDialog(
    modState: SchoolModState,
    school: String,
    onDismiss: () -> Unit,
) {
    val mod by modState.state.collectAsStateWithLifecycle()
    var refs by remember { mutableStateOf<List<String>?>(null) }
    var manifestError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(school) {
        val answer = coreAnswer(
            NativeCore.schoolModManifest(coreRequest { addProperty("school", school) }),
        )
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
            refs = answer.getAsJsonArray("refs")?.mapNotNull { element ->
                element.takeIf { it.isJsonPrimitive }?.asString
            }.orEmpty()
        } else {
            manifestError = answer.textAt("failure").ifBlank { "清单检查失败" }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = mod.school.ifBlank { school },
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    mod.loading -> Text(
                        text = "正在下载并读取…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    refs == null && manifestError == null -> Text(
                        text = "正在检查清单…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    manifestError != null -> Text(
                        text = manifestError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )

                    refs!!.isEmpty() -> Text(
                        text = "本校暂无可用模组",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> Column {
                        refs!!.forEachIndexed { index, ref ->
                            val newest = index == 0
                            val current = ref == mod.ref
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = ref,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                                        )
                                        if (newest) {
                                            Spacer(Modifier.width(8.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                            ) {
                                                Text(
                                                    text = "最新",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (current) {
                                        Text(
                                            text = "当前加载",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                if (!current) {
                                    TextButton(
                                        onClick = { modState.load(school, atRef = ref) },
                                        modifier = Modifier.testTag("school_mod_switch_$ref"),
                                    ) {
                                        Text("切换")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/**
 * The slider-automation switch, one row of the actions card between 跑步记录 and 退出登录.
 * Debug builds only: a release build never offers automation, so the row would be a switch that
 * does nothing. The Beta badge quotes the history page's 达标 tag style.
 */
@Composable
private fun GeeTestAutomationRow(settings: GeeTestSettings) {
    val autoSolve by settings.autoSolve.collectAsStateWithLifecycle()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("geetest_automation_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "自动验证",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = "Beta",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "登录尝试极验求解，三次失败交人工",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = autoSolve,
            onCheckedChange = { settings.setAutoSolve(it) },
            modifier = Modifier.testTag("geetest_auto_switch"),
        )
    }
}

@Composable
private fun SemesterCard(semester: SemesterSummary?,
    dailyBounds: DailyBounds?,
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
                    // The per-day scored-run window the server issued for this account (school +
                    // gender configuration; measured male 1.5/8, female 1.0/5 on one campus).
                    dailyBounds?.let { bounds ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = bounds.line(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("semester_daily_bounds"),
                        )
                    }
                    semester.progressPercent?.let { percent ->
                        Spacer(Modifier.height(11.dp))
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth().height(7.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(11.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        CountMetric("跑步次数", semester.runCount?.toString() ?: "—")
                        CountMetric("有效次数", semester.validCount?.toString() ?: "—")
                        // 每有效一次的平均计入里程：分子是计入成绩里程，所以分母用有效次数。
                        semester.validCount?.takeIf { it > 0 }?.let { validCount ->
                            CountMetric(
                                "平均",
                                String.format(
                                    Locale.ROOT,
                                    "%.2f km",
                                    semester.distanceKm / validCount,
                                ),
                            )
                        }
                        // The whole card opens the run-history page; the corner icon marks the
                        // affordance instead of a chevron.
                        Spacer(Modifier.weight(1f))
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = "查看跑步记录",
                            modifier = Modifier.size(22.dp).testTag("semester_history_icon"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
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

/** `1.5 km 起计，每日计分上限 8 km` — the server-issued window, quoted verbatim. */
private fun DailyBounds.line(): String {
    val lower = if (minDistanceMeters % 1000 == 0) {
        "${minDistanceMeters / 1000} km"
    } else {
        String.format(Locale.ROOT, "%.1f km", minDistanceMeters / 1000.0)
    }
    val upper = if (dayGoalMeters % 1000.0 == 0.0) {
        "${(dayGoalMeters / 1000.0).toInt()} km"
    } else {
        String.format(Locale.ROOT, "%.1f km", dayGoalMeters / 1000.0)
    }
    return "$lower 起计，每日计分上限 $upper"
}
