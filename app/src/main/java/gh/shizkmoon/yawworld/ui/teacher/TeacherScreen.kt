package gh.shizkmoon.yawworld.ui.teacher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.entity.ClassResModel
import gh.shizkmoon.yawworld.ui.components.Avatar
import gh.shizkmoon.yawworld.ui.components.EmptyState
import gh.shizkmoon.yawworld.ui.components.ErrorState
import gh.shizkmoon.yawworld.ui.components.LoadingState
import gh.shizkmoon.yawworld.ui.components.SectionHeading
import gh.shizkmoon.yawworld.ui.theme.PAGE_GUTTER

/**
 * Second-level 老师绑定 page: the existing teacher surface with a back affordance. The teacher
 * logic below is unchanged; this wrapper only supplies the embedding chrome.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeacherScreen(
    viewModel: TeacherViewModel,
    onMessage: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("老师绑定") },
            navigationIcon = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("teacher_back"),
                ) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
            // Matches the root shell: one bar on the page background, so leaving this page back to
            // the one that opened it (跑步记录 or 我的) reads as the same surface changing content.
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )
        Box(modifier = Modifier.weight(1f)) {
            TeacherScreen(
                viewModel = viewModel,
                onMessage = onMessage,
            )
        }
    }
}

@Composable
fun TeacherScreen(
    viewModel: TeacherViewModel,
    onMessage: (String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showUnbindDialog by remember { mutableStateOf(false) }
    val pendingTeacher = uiState.pendingTeacher
    // The class dialog replaces the old bottom bind bar: picking happens centered, the confirm
    // button lives in the dialog, and the list needs no measured clearance under a floating panel.
    val showClassDialog = pendingTeacher != null && pendingTeacher.id != uiState.boundTeacher?.id

    LaunchedEffect(viewModel) {
        viewModel.events.collect { onMessage(it) }
    }
    // 每次进入页面都重读服务端：ViewModel 随 Activity 存活，返回再进不会重建，没有这一笔
    // 进页就只会看到上次的列表（绑定在别处变动后这里永远不知道）。
    LaunchedEffect(viewModel) {
        viewModel.reload()
    }

    Box(modifier = Modifier.fillMaxSize().testTag("teacher_screen")) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                // Page gutter, shared with 跑步 and 我的: 18 dp here made the cards jump 2 dp
                // sideways on the way in from 我的.
                start = PAGE_GUTTER,
                end = PAGE_GUTTER,
                top = 16.dp,
                // Scaffold has already reserved the navigation bar's height, so the list only needs
                // its own air under the last card.
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(text = "老师绑定", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "绑定老师决定成绩记到哪位老师名下，不影响能否跑步。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item {
                SectionHeading(title = "当前绑定")
                Spacer(Modifier.height(8.dp))
                val bound = uiState.boundTeacher
                if (bound == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag("no_binding"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.PersonSearch,
                                contentDescription = null,
                                modifier = Modifier.size(19.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "尚未绑定老师",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val note = uiState.binding.sentence()
                                if (note != null) {
                                    Text(
                                        text = note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("quit_class_note"),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    BoundTeacherCard(
                        teacher = bound,
                        isUnbinding = uiState.isUnbinding,
                        onUnbind = { showUnbindDialog = true },
                    )
                }
            }

            item {
                SectionHeading(title = "选择老师")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = uiState.query,
                    onValueChange = viewModel::onQueryChange,
                    modifier = Modifier.fillMaxWidth().testTag("teacher_search"),
                    placeholder = { Text("搜索姓名或院系") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.query.isNotEmpty()) {
                            IconButton(
                                onClick = { viewModel.onQueryChange("") },
                                modifier = Modifier.testTag("clear_search"),
                            ) {
                                Icon(Icons.Rounded.Clear, contentDescription = "清空搜索")
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            }

            when {
                uiState.isLoading -> item { LoadingState(label = "正在读取老师列表") }

                uiState.error != null -> item {
                    ErrorState(message = uiState.error.orEmpty(), onRetry = viewModel::reload)
                }

                uiState.candidates.isEmpty() -> item {
                    EmptyState(
                        title = "没有找到匹配的老师",
                        description = "换个姓名或院系试试。",
                        icon = Icons.Rounded.PersonSearch,
                    )
                }

                // Two columns, filled left→right then top→down, so the eye scans name pairs the
                // way the list loads. `animateItem()` moves cards that already exist instead of
                // hard-cutting them when the candidate list changes.
                else -> {
                    val rows = uiState.candidates.chunked(2)
                    items(rows, key = { it[0].id }) { row ->
                        Row(modifier = Modifier.animateItem()) {
                            TeacherCard(
                                teacher = row[0],
                                isBound = uiState.boundTeacher?.id == row[0].id,
                                onClick = { viewModel.selectPending(row[0]) },
                                modifier = Modifier.weight(1f),
                            )
                            if (row.size > 1) {
                                Spacer(Modifier.width(10.dp))
                                TeacherCard(
                                    teacher = row[1],
                                    isBound = uiState.boundTeacher?.id == row[1].id,
                                    onClick = { viewModel.selectPending(row[1]) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (pendingTeacher != null && showClassDialog) {
            ClassPickDialog(
                teacher = pendingTeacher,
                classes = uiState.pendingClasses,
                selectedClassId = uiState.pendingClassId,
                isBinding = uiState.isBinding,
                onSelectClass = viewModel::selectClass,
                onConfirm = viewModel::bindSelected,
                onDismiss = { viewModel.dismissPending() },
            )
        }
    }

    if (showUnbindDialog) {
        AlertDialog(
            onDismissRequest = { showUnbindDialog = false },
            title = { Text("解绑老师？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnbindDialog = false
                        viewModel.unbind()
                    },
                    modifier = Modifier.testTag("confirm_unbind"),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("解绑")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun BoundTeacherCard(
    teacher: Teacher,
    isUnbinding: Boolean,
    onUnbind: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("bound_teacher"),
        shape = MaterialTheme.shapes.large,
        // Solid primaryContainer, the same fill the identity panel on 我的 uses: "already bound" is
        // one material, and the pending candidate is a tint of it.
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(
                name = teacher.name,
                size = 44.dp,
                background = MaterialTheme.colorScheme.primary,
                foreground = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = teacher.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${teacher.title} · ${teacher.department}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Destructive action, so it is error-red text in the same family as the other
            // destructive control (放弃本次 in the finish dialog).
            TextButton(
                onClick = onUnbind,
                enabled = !isUnbinding,
                modifier = Modifier.testTag("unbind_teacher"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Text(
                    when {
                        isUnbinding -> "解绑中"
                        else -> "解绑"
                    },
                )
            }
        }
    }
}

/**
 * The class-picking dialog: one teacher row names a person, the write names a class.
 *
 * Centered (Compose `Dialog` default), classes listed vertically — a teacher with ten classes is a
 * scroll, not a squeezed row. Selection reuses the pending tint + outline family from the old list
 * row; the confirm button is the bind bar's own button style.
 */
@Composable
private fun ClassPickDialog(
    teacher: Teacher,
    classes: List<ClassResModel>,
    selectedClassId: Int?,
    isBinding: Boolean,
    onSelectClass: (Int) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER)
                .testTag("class_pick_dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "选择 ${teacher.name} 的班级",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(classes, key = { it.cid }) { cls ->
                        val selected = cls.cid == selectedClassId
                        Surface(
                            onClick = { onSelectClass(cls.cid) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("class_option_${cls.cid}"),
                            shape = MaterialTheme.shapes.medium,
                            border = if (selected) {
                                BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                null
                            },
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = PENDING_CONTAINER_ALPHA)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        ) {
                            Text(
                                text = cls.className.orEmpty().ifBlank { "班级 ${cls.cid}" },
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("取消")
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onConfirm,
                        enabled = !isBinding && selectedClassId != null,
                        modifier = Modifier.weight(1f).testTag("confirm_teacher"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                isBinding -> "提交中"
                                else -> "绑定"
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * How much of the primary container a chosen class row carries.
 *
 * A quarter: enough to see which row is armed, light enough that the name keeps its contrast.
 * The bound card is solid `primaryContainer`, so "chosen" is one fill and "about to be chosen" is
 * a tint of it.
 */
private const val PENDING_CONTAINER_ALPHA = 0.24f

@Composable
private fun TeacherCard(
    teacher: Teacher,
    isBound: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // Selection has moved into the class dialog; the only edge a candidate still draws is the
    // bound one, a half-strength primary that reads as "this is taken" without shouting.
    val border: BorderStroke? = if (isBound) {
        BorderStroke(1.dp, colors.primary.copy(alpha = 0.5f))
    } else {
        null
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().testTag("teacher_item_${teacher.id}"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(name = teacher.name, size = 34.dp)
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = teacher.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isBound) {
                        Spacer(Modifier.width(5.dp))
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = "当前绑定",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                // The full class list lives one tap away in the dialog; the card only says how
                // many so the grid stays two lines tall.
                Text(
                    text = when (val count = teacher.classes.size) {
                        0 -> "暂无班级"
                        1 -> teacher.classes.first().className.orEmpty().ifBlank { "1 个班" }
                        else -> "$count 个班"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

