package com.campusrun.client.ui.teacher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.model.entity.ClassResModel
import com.campusrun.client.ui.components.Avatar
import com.campusrun.client.ui.components.CampusPrimaryButton
import com.campusrun.client.ui.components.EmptyState
import com.campusrun.client.ui.components.ErrorState
import com.campusrun.client.ui.components.LoadingState
import com.campusrun.client.ui.components.SectionHeading
import com.campusrun.client.ui.theme.LocalCampusStyle
import com.campusrun.client.ui.theme.cardOutlineWidth
import com.campusrun.client.ui.theme.floatingPanelElevation
import com.campusrun.client.ui.theme.floatingSurface

/**
 * Second-level 我的老师 page: the existing teacher surface with a back affordance. The teacher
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
            title = { Text("我的老师") },
            navigationIcon = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("teacher_back"),
                ) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
            // Matches the root shell: one bar on the page background, so leaving this page for 我的
            // reads as the same surface changing its content.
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
    val style = LocalCampusStyle.current

    LaunchedEffect(viewModel) {
        viewModel.events.collect { onMessage(it) }
    }

    // The Scaffold zeroes its content insets, so the navigation bar sits on top of the last row of
    // the list unless this screen reserves it itself. Without it the 4th card's tag row was cut
    // to a 10 px sliver at the bottom edge.
    val navigationBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(modifier = Modifier.fillMaxSize().testTag("teacher_screen")) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 14.dp,
                bottom = navigationBarInset + if (uiState.pendingTeacher != null &&
                    uiState.pendingTeacher?.id != uiState.boundTeacher?.id
                ) {
                    // The confirm bar gains one chip row when a class has to be picked.
                    if (uiState.pendingClasses.size > 1) 158.dp else 118.dp
                } else {
                    28.dp
                },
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
                // The criterion is worth stating: "当前绑定" is the row the server flags
                // `myTeacher == true`, not the first row of the list. When every row is false the
                // account has no binding (a quit semester reads exactly like this).
                Text(
                    text = "以服务端标记「我的老师」的那一位为准；全部未标记时视为尚未绑定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("binding_criterion"),
                )
                Spacer(Modifier.height(8.dp))
                val bound = uiState.boundTeacher
                if (bound == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag("no_binding"),
                        shape = RoundedCornerShape(style.listItemCornerRadius),
                        color = MaterialTheme.colorScheme.floatingSurface,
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
                                        text = "$note。绑定后成绩才能记入课程。",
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
                        writesEnabled = uiState.writesEnabled,
                        onUnbind = { showUnbindDialog = true },
                    )
                }
                // The write contract is unverified, so the controls stay visible and disabled and
                // the page says why. Hiding them would leave a student hunting for a button.
                if (!uiState.writesEnabled) {
                    Spacer(Modifier.height(8.dp))
                    ReadOnlyNotice(reason = uiState.writesDisabledReason)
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
                    shape = MaterialTheme.shapes.small,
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

                // `animateItem()` moves cards that already exist instead of hard-cutting them
                // when the candidate list changes. An empty→populated list still appears in one
                // frame: there is no item from which to animate a position, which is the point —
                // a result is not a page change and must not play like one.
                else -> items(uiState.candidates, key = { it.id }) { teacher ->
                    TeacherCard(
                        teacher = teacher,
                        isPending = uiState.pendingTeacher?.id == teacher.id,
                        isBound = uiState.boundTeacher?.id == teacher.id,
                        onClick = { viewModel.selectPending(teacher) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }

        val pending = uiState.pendingTeacher
        if (pending != null && pending.id != uiState.boundTeacher?.id) {
            BindBar(
                pending = pending,
                classes = uiState.pendingClasses,
                selectedClassId = uiState.pendingClassId,
                isBinding = uiState.isBinding,
                writesEnabled = uiState.writesEnabled,
                writesDisabledReason = uiState.writesDisabledReason,
                onSelectClass = viewModel::selectClass,
                onBind = viewModel::bindSelected,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (showUnbindDialog) {
        AlertDialog(
            onDismissRequest = { showUnbindDialog = false },
            shape = RoundedCornerShape(style.dialogCornerRadius),
            title = { Text("解绑老师？") },
            text = { Text("解绑后本次成绩不会记入课程，跑步本身不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnbindDialog = false
                        viewModel.unbind()
                    },
                    modifier = Modifier.testTag("confirm_unbind"),
                ) { Text("解绑") }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * The visible reason the bind/unbind controls do nothing: the server's write contract has never
 * been verified, so the client keeps the binding read-only. Rendered next to disabled controls,
 * never instead of them.
 */
@Composable
private fun ReadOnlyNotice(reason: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("writes_disabled_notice"),
        shape = RoundedCornerShape(LocalCampusStyle.current.listItemCornerRadius),
        color = MaterialTheme.colorScheme.floatingSurface,
    ) {
        Text(
            text = reason ?: "绑定/解绑暂未开放。",
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BoundTeacherCard(
    teacher: Teacher,
    isUnbinding: Boolean,
    writesEnabled: Boolean,
    onUnbind: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("bound_teacher"),
        shape = RoundedCornerShape(LocalCampusStyle.current.listItemCornerRadius),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
        shadowElevation = LocalCampusStyle.current.cardShadow,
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
            OutlinedButton(
                onClick = onUnbind,
                enabled = writesEnabled && !isUnbinding,
                modifier = Modifier.testTag("unbind_teacher"),
            ) {
                Text(
                    when {
                        !writesEnabled -> "未开放"
                        isUnbinding -> "解绑中"
                        else -> "解绑"
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeacherCard(
    teacher: Teacher,
    isPending: Boolean,
    isBound: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = LocalCampusStyle.current
    val container = if (isPending) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = when {
        isPending -> MaterialTheme.colorScheme.primary
        isBound -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = style.hairlineAlpha)
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().testTag("teacher_item_${teacher.id}"),
        shape = RoundedCornerShape(style.listItemCornerRadius),
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(style.cardOutlineWidth, borderColor),
        // The same resting shadow as the profile cards and the bound card: the candidate list is
        // a stack of cards on the page, not a table with hairlines between rows.
        elevation = CardDefaults.cardElevation(defaultElevation = style.cardShadow),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(name = teacher.name, size = 40.dp)
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = teacher.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = teacher.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                Text(
                    text = if (teacher.classes.size > 1) {
                        "${teacher.classes.size} 个班 · ${teacher.classes.joinToString("、") { it.className.orEmpty() }}"
                    } else {
                        teacher.department
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (teacher.tags.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        teacher.tags.take(3).forEach { tag ->
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Text(
                                    text = tag,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BindBar(
    pending: Teacher,
    classes: List<ClassResModel>,
    selectedClassId: Int?,
    isBinding: Boolean,
    writesEnabled: Boolean,
    writesDisabledReason: String?,
    onSelectClass: (Int) -> Unit,
    onBind: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            // The binding bar floats the way the console's panel does: 16 dp of page colour on
            // both sides and under it, and its own gesture inset, because the Scaffold zeroes the
            // content insets and nobody else inside this screen claims the navigation bar for it.
            // 16 dp is `PANEL_FLOAT_GAP` in `RunScreen.kt`; the number is repeated rather than
            // imported because that constant belongs to the console and this is a second page
            // agreeing with it, not reusing its geometry.
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(LocalCampusStyle.current.panelTopRadius),
        color = MaterialTheme.colorScheme.floatingSurface,
        shadowElevation = LocalCampusStyle.current.floatingPanelElevation,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "待绑定 · ${pending.name}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        !writesEnabled -> writesDisabledReason ?: "绑定暂未开放"
                        isBinding -> "正在提交"
                        classes.size > 1 && selectedClassId == null -> "先选一个班级"
                        else -> "绑定后用于下一次定点跑"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (!writesEnabled) Modifier.testTag("bind_disabled_reason") else Modifier,
                )
                // A teacher row names a person; the write names a class. When the server lists
                // more than one, the student has to choose — submitting the first would bind a
                // timetable slot by accident.
                if (classes.size > 1 && writesEnabled) {
                    Spacer(Modifier.height(6.dp))
                    // One row that scrolls sideways: a teacher with ten classes must not push the
                    // bar up over half the screen.
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(classes, key = { it.cid }) { cls ->
                            FilterChip(
                                selected = cls.cid == selectedClassId,
                                onClick = { onSelectClass(cls.cid) },
                                label = {
                                    Text(
                                        text = cls.className.orEmpty().ifBlank { "班级 ${cls.cid}" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.testTag("class_chip_${cls.cid}"),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            CampusPrimaryButton(
                text = when {
                    !writesEnabled -> "未开放"
                    isBinding -> "提交中"
                    else -> "绑定"
                },
                icon = Icons.Rounded.Check,
                onClick = onBind,
                enabled = writesEnabled && !isBinding && (classes.size <= 1 || selectedClassId != null),
                modifier = Modifier.testTag("confirm_teacher"),
            )
        }
    }
}
