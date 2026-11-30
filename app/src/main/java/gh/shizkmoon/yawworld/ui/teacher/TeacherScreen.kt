package gh.shizkmoon.yawworld.ui.teacher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val pendingTeacher = uiState.pendingTeacher
    val bindBarVisible = pendingTeacher != null && pendingTeacher.id != uiState.boundTeacher?.id
    // Measured, not computed. The bar's height depends on whether a class chip row is present and
    // on the font scale the student runs, so the list's bottom tie is read from the bar once it has
    // laid out; the 118/158 dp pair this replaced was two guesses that were wrong at fontScale 2.0.
    val density = LocalDensity.current
    var bindBarHeight by remember { mutableStateOf(0.dp) }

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
                // its own air under the last card; a floating bind bar is the one thing that can
                // sit over the list, and it is measured rather than guessed.
                bottom = if (bindBarVisible) {
                    bindBarHeight + BIND_BAR_GAP
                } else {
                    24.dp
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

        if (pendingTeacher != null && bindBarVisible) {
            BindBar(
                pending = pendingTeacher,
                classes = uiState.pendingClasses,
                selectedClassId = uiState.pendingClassId,
                isBinding = uiState.isBinding,
                writesEnabled = uiState.writesEnabled,
                writesDisabledReason = uiState.writesDisabledReason,
                onSelectClass = viewModel::selectClass,
                onBind = viewModel::bindSelected,
                // Sits outside `BindBar`'s own padding, so the reported height is everything the
                // bar covers at the bottom of the page, capsule clearance included.
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { bindBarHeight = with(density) { it.height.toDp() } },
            )
        }
    }

    if (showUnbindDialog) {
        AlertDialog(
            onDismissRequest = { showUnbindDialog = false },
            title = { Text("解绑老师？") },
            text = { Text("解绑后本次成绩不会记入课程，跑步本身不受影响。") },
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

/**
 * The visible reason the bind/unbind controls do nothing: the server's write contract has never
 * been verified, so the client keeps the binding read-only. Rendered next to disabled controls,
 * never instead of them.
 */
@Composable
private fun ReadOnlyNotice(reason: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("writes_disabled_notice"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                enabled = writesEnabled && !isUnbinding,
                modifier = Modifier.testTag("unbind_teacher"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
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

/**
 * How much of the primary container a pending candidate carries.
 *
 * A quarter: enough to see which row is armed, light enough that the name and the department keep
 * their contrast. The bound card is solid `primaryContainer` and the identity panel on 我的 is 1.0,
 * so "chosen" is one fill and "about to be chosen" is a tint of it.
 */
private const val PENDING_CONTAINER_ALPHA = 0.24f

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeacherCard(
    teacher: Teacher,
    isPending: Boolean,
    isBound: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // Every candidate is one card; selection is carried by the tint and the outline below rather
    // than by a different container, so a row does not change material when it is tapped. The tint
    // is a quarter-strength primaryContainer, light enough that the name still reads at full
    // contrast against the page.
    val container = if (isPending) {
        colors.primaryContainer.copy(alpha = PENDING_CONTAINER_ALPHA)
    } else {
        colors.surfaceContainerHigh
    }
    // Selection and binding are edges: a card that is armed or already bound draws 1 dp of primary,
    // and every other candidate takes Card's own empty border.
    val border: BorderStroke? = when {
        isPending -> BorderStroke(1.dp, colors.primary)
        isBound -> BorderStroke(1.dp, colors.primary.copy(alpha = 0.5f))
        else -> null
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().testTag("teacher_item_${teacher.id}"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container),
        border = border,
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
                            // 12 sp is the smallest the type scale goes for readable body copy; the
                            // chip is a label, so it takes `labelMedium` like every other label and
                            // the shared floating container instead of a fourth surface token.
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                Text(
                                    text = tag,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelMedium,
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
    ElevatedCard(
        modifier = modifier
            // The binding bar floats over the list: the page gutter on both sides, and 16 dp of air
            // above the bottom bar Scaffold has already reserved.
            .padding(
                start = PAGE_GUTTER,
                end = PAGE_GUTTER,
                bottom = 16.dp,
            )
            .fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            // 16 / 12, the console panel's inner padding: the two are the same kind of floating
            // panel and read as one family.
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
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
                                // M3's own chip geometry: one control shape for everything the
                                // bar holds, taken from the theme rather than spelled per chip.
                                modifier = Modifier.testTag("class_chip_${cls.cid}"),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = onBind,
                enabled = writesEnabled && !isBinding && (classes.size <= 1 || selectedClassId != null),
                modifier = Modifier.testTag("confirm_teacher"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        !writesEnabled -> "未开放"
                        isBinding -> "提交中"
                        else -> "绑定"
                    },
                )
            }
        }
    }
}


/**
 * The air between the list's last card and the bind bar over it.
 *
 * The bar is 12 dp of panel padding away from the page edge, and the list has to stop short of the
 * bar by the same amount, so the last card is not flush against a floating panel.
 */
private val BIND_BAR_GAP = 12.dp
