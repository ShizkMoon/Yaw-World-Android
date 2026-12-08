package gh.shizkmoon.yawworld.ui.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.model.CampusUser
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.ui.profile.ProfileViewModel
import gh.shizkmoon.yawworld.data.profile.SemesterSummary
import gh.shizkmoon.yawworld.data.profile.SemesterWindow
import gh.shizkmoon.yawworld.data.teacher.TeacherMapping
import gh.shizkmoon.yawworld.ui.components.InlineLoading
import gh.shizkmoon.yawworld.ui.components.InlineRetry
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER
import gh.shizkmoon.yawworld.ui.theme.SELECTED_CONTAINER_ALPHA
import java.time.LocalDate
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
    selectedTeacher: Teacher?,
    modState: SchoolModState,
    onOpenHistory: () -> Unit,
    onSignOut: () -> Unit,
) {
    val state by profileViewModel.uiState.collectAsStateWithLifecycle()
    val mod by modState.state.collectAsStateWithLifecycle()
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showModDialog by remember { mutableStateOf(false) }
    // 页级刷新：资料快照（用户、学期、老师与每日上限）＋ 已选中学校模组的重新下载（写回
    // 缓存）。卡片内的重试仍只重读资料——那是那一块数据自己的重试，不是整页刷新按钮。
    val refreshAll: () -> Unit = {
        profileViewModel.refresh()
        modState.reDownload(user.school)
    }
    // One profile value for the whole page. The snapshot used to be read for the user and again
    // for the semester, so a refresh that landed between the two composed a card from one response
    // and a progress bar from another. `ProfileViewModel` pairs them; this reads the pair once.
    val snapshot = state.snapshot
    val profileUser = snapshot?.user ?: ProfileUser(
        displayName = user.displayName,
        campusName = user.school,
        username = user.studentNo,
    )

    Column(modifier = Modifier.fillMaxSize()) {
        ProfileTopBar(isRefreshing = state.isLoading || mod.loading, onRefresh = refreshAll)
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
                        isLoading = state.isLoading,
                        error = snapshot?.semesterError,
                        onRetry = profileViewModel::refresh,
                        onClick = onOpenHistory,
                    )
                }
            }

            item {
                ProfileActions(
                    onSignOut = { showSignOutDialog = true },
                    modState = modState,
                    mod = mod,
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
 * but a button inside the teal card read as a card-scoped one. It now also re-downloads the
 * selected school mod and rewrites the mod cache; the mod dialog only switches versions, so a
 * same-ref content refresh has this one entry. Up here it reads as what it is, and the card drops
 * a row it did not need. While a load is in flight (either half) it disables instead of hiding:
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = user.displayName,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ProfileIdentity.identityLine(
                        realName = user.name,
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
    onSignOut: () -> Unit,
    modState: SchoolModState,
    mod: SchoolModState.UiState,
    school: String,
    onOpenModDialog: () -> Unit,
) {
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
 * 学校模组的版本切换弹窗：标题是校名，纵向列出 manifest 的全部 ref（**上新下旧**），
 * 选中样式就是「当前加载」的标注，不另写一行文字；点一行选出待切换的版本，右下角「切换」
 * 经 [SchoolModState.load] 下载并自动读取，左下角「取消」关闭。同 ref 的重新下载不在这里
 * ——我的页顶栏的刷新按钮承担。
 *
 * 列表来自 core 的 `schoolModManifest`（检查清单），进入弹窗时现查一次。manifest 的 ref
 * 文档序是**老在前、新在后**（最后一个 ref 是默认版本，见 core 的 `manifest_refs`），界面
 * 要求上新下旧，所以读入时倒一次序，此后首项就是「最新」。
 *
 * 样式随老师页的「选课」弹窗（`ClassPickDialog`）：同一个圆角容器、同一套可选中行与底部
 * 按钮排布。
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
    var pendingRef by remember { mutableStateOf<String?>(null) }
    // 清单检查偶发被 CDN 的 TLS 连接提前关闭打断。检查失败时弹窗给一句中文与「重试」，原始
    // 错误全文只写日志——rustls 的报错带一段文档 URL，铺在弹窗里会占满整块面板。
    var checkAttempt by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(true) }
    LaunchedEffect(school, checkAttempt) {
        checking = true
        manifestError = null
        refs = null
        val answer = coreAnswer(
            NativeSession.schoolModManifest(coreRequest { addProperty("school", school) }),
        )
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
            refs = answer.getAsJsonArray("refs")?.mapNotNull { element ->
                element.takeIf { it.isJsonPrimitive }?.asString
            }.orEmpty().asReversed()
        } else {
            val detail = answer.textAt("failure").ifBlank { "清单检查失败" }
            DiagnosticsLog.w("SchoolModDialog", "manifest check failed: $detail")
            manifestError = if (detail.contains("peer closed connection", ignoreCase = true) ||
                detail.contains("unexpected EOF", ignoreCase = true)
            ) {
                "清单检查被连接中断，请重试"
            } else {
                "清单检查失败，请重试"
            }
        }
        checking = false
    }
    // 一次下载结束（成功或失败）把待切换选择交还给当前 ref：成功时高亮落在新版本上，
    // 失败时回到真正加载着的那个。
    LaunchedEffect(mod.loading) {
        if (!mod.loading) pendingRef = null
    }
    val selectedRef = pendingRef ?: mod.ref
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER)
                .testTag("school_mod_dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "选择 ${mod.school.ifBlank { school }} 的模组",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(12.dp))
                when {
                    checking -> Text(
                        text = "正在检查清单…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    manifestError != null -> Text(
                        text = manifestError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("school_mod_manifest_error"),
                    )

                    refs!!.isEmpty() -> Text(
                        text = "本校暂无可用模组",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(refs!!, key = { _, ref -> ref }) { index, ref ->
                            ModRefRow(
                                ref = ref,
                                newest = index == 0,
                                selected = ref == selectedRef,
                                enabled = !mod.loading,
                                onClick = { pendingRef = ref },
                            )
                        }
                    }
                }
                if (!mod.loading) {
                    mod.error?.let { error ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = if (manifestError != null && !checking) {
                            { checkAttempt += 1; Unit }
                        } else {
                            onDismiss
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (manifestError != null && !checking) "重试" else "取消")
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = { modState.load(school, atRef = selectedRef) },
                        enabled = !checking && refs != null && !mod.loading && selectedRef != mod.ref,
                        modifier = Modifier.testTag("school_mod_switch"),
                    ) {
                        Text(if (mod.loading) "切换中" else "切换")
                    }
                }
            }
        }
    }
}

/** One manifest ref as a selectable row, the same material as the class picker's rows. */
@Composable
private fun ModRefRow(
    ref: String,
    newest: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("school_mod_option_$ref"),
        shape = MaterialTheme.shapes.medium,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = SELECTED_CONTAINER_ALPHA)
        } else {
            MaterialTheme.colorScheme.surface
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = ref,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
    }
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
                        ProgressBar(label = "期限", progress = window.fraction(LocalDate.now()))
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
 * 本学期选课的一句话：`【老师】：课程`，没绑定时说「未选课」。
 *
 * 选课与老师按学期一次，改绑入口在跑步记录页的顶栏；这里只是把当前归属低声说出来，不设点击。
 * 服务端没给课程名时只报老师名，不把「未提供课程」这种占位填进课程位置。
 */
internal fun enrolmentLine(teacher: Teacher?): String {
    teacher ?: return "未选课"
    val className = teacher.className.takeIf {
        it.isNotBlank() && it != TeacherMapping.UNKNOWN_CLASS_NAME
    }
    return if (className == null) "【${teacher.name}】" else "【${teacher.name}】：$className"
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
private fun RowScope.CountMetric(label: String, value: String) {
    // 三格等宽：一行三项各占三分之一，名与值都在格内居中。
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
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
