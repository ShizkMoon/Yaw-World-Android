package com.campusrun.client.ui.profile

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.ui.components.EmptyState
import com.campusrun.client.ui.components.ErrorState
import com.campusrun.client.ui.run.RunViewModel
import com.campusrun.client.util.UploadCopy
import com.campusrun.client.util.formatDistance
import com.campusrun.client.util.formatPaceValue
import com.campusrun.client.util.formatRecordTime
import com.campusrun.client.util.formatTimer

/**
 * 跑步记录, moved out of the run console. The cards are a local copy of the old presentation so the
 * run screen can keep changing without coupling this page to its layout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: RunViewModel,
    onMessage: (String) -> Unit,
    onBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showClearDialog by remember { mutableStateOf(false) }
    // The row's sentence is one line; this holds the full text the runner tapped to read.
    var expandedReason by remember { mutableStateOf<String?>(null) }
    // The run state already knows whether this build has a queue (`uploadSupported` is false in
    // demo), which is exactly the channel question the copy below needs to answer.
    val canUpload = uiState.uploadSupported

    LaunchedEffect(viewModel) {
        viewModel.events.collect { onMessage(it) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("跑步记录") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("history_back"),
                    ) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                // Same background as the root shell. M3's default top-bar container is `surface`
                // and this screen used to sit on it, so the bar read as a slightly different
                // page from 跑步/我的. A secondary page should look like the same surface with a
                // back arrow, not a second bar in another colour.
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("history_screen"),
                contentPadding = PaddingValues(
                    start = 18.dp,
                    end = 18.dp,
                    top = 10.dp,
                    bottom = 30.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    // P2-1: 清空 used to sit here in the primary position — the loudest thing on a
                    // page whose job is reading. The header now states what the list contains and
                    // where each record stands; the destructive action moved to the end of the
                    // list, in a quiet text button, below anything worth preserving.
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "${uiState.savedRuns.size} 次跑步",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = uploadBreakdown(uiState.savedRuns, canUpload),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("history_upload_summary"),
                        )
                    }
                }

                when {
                    uiState.recordsError != null -> item {
                        ErrorState(
                            message = uiState.recordsError.orEmpty(),
                            onRetry = viewModel::refreshSavedRuns,
                        )
                    }

                    uiState.savedRuns.isEmpty() -> item {
                        EmptyState(
                            title = "还没有跑步记录",
                            description = "在校园里跑一次，记录就会出现在这里。",
                            icon = Icons.Rounded.DirectionsRun,
                            modifier = Modifier.testTag("history_empty"),
                        )
                    }

                    else -> itemsIndexed(uiState.savedRuns, key = { _, run -> run.id }) { index, run ->
                        HistoryRunRow(
                            run = run,
                            canUpload = canUpload,
                            showDivider = index != uiState.savedRuns.lastIndex,
                            onRetryUpload = { viewModel.retryUpload(run.id) },
                            onShowReason = { reason -> expandedReason = reason },
                            modifier = Modifier.testTag("history_run_${run.id}"),
                        )
                    }
                }

                if (uiState.savedRuns.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { showClearDialog = true },
                                modifier = Modifier.testTag("clear_history"),
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text("清空本机记录")
                            }
                        }
                    }
                }
            }
        }
    }

    expandedReason?.let { reason ->
        AlertDialog(
            onDismissRequest = { expandedReason = null },
            title = { Text("上传失败原因") },
            text = { Text(reason, modifier = Modifier.testTag("history_reason_full")) },
            confirmButton = {
                TextButton(onClick = { expandedReason = null }) { Text("知道了") }
            },
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空本机记录？") },
            text = { Text("会删除这台设备上保存的全部轨迹，无法撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearSavedRuns()
                    },
                    modifier = Modifier.testTag("confirm_clear_history"),
                ) {
                    Text("清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * One record, as a list row rather than a card.
 *
 * The old version was a `Surface` with a fill, a 1 dp border and a 12 dp radius — everything about
 * it said "tap me" — but there is no detail route behind it: the card was dead. Rather than build
 * a route to justify the chrome, the chrome goes. Rows are separated by a hairline divider, the
 * icons and pills are gone (the pill repeated on every row what the header now summarises), and the
 * record's own upload state survives as the quiet trailing word on the facts line.
 */
@Composable
private fun HistoryRunRow(
    run: SavedRun,
    canUpload: Boolean,
    showDivider: Boolean,
    onRetryUpload: () -> Unit,
    onShowReason: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = run.zoneName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatRecordTime(run.startedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                HistoryMetric("里程", formatDistance(run.distanceMeters))
                HistoryMetric("用时", formatTimer(run.durationMillis))
                HistoryMetric("配速", formatPaceValue(run.paceSecondsPerKm))
            }
            Spacer(Modifier.height(8.dp))
            val state = run.upload?.state
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "点位 ${run.checkpointsPassed}/${run.checkpointsTotal} · ${run.coachName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // The incident's hard gap: a 5.44 km record showed 「上传失败」 on this row, the row
                // had no click target, and the run page's retry had already been reset away — so
                // in-app there was no way left to send it. The retry lives on the row itself now,
                // on the first screen, without opening the status sheet.
                if (runCanRetry(canUpload, run.samples.isNotEmpty(), state)) {
                    TextButton(
                        onClick = onRetryUpload,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .testTag("history_retry_${run.id}"),
                    ) {
                        Text("重试上传", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text(
                        text = UploadCopy.runPill(
                            isLive = canUpload,
                            hasSamples = run.samples.isNotEmpty(),
                            uploaded = state == UploadState.UPLOADED,
                            refused = state == UploadState.REFUSED,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state == UploadState.REFUSED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            // 上传失败 alone says nothing the runner can act on. The real reason — HTTP status and
            // the server's sentence — is one truncated line here and the full text on tap.
            runFailureReason(run)?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clickable { onShowReason(runFailureReason(run, full = true).orEmpty()) }
                        .testTag("history_reason_${run.id}"),
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
        }
    }
}

/**
 * 「已上传 n · 待重试 m · 无轨迹 k」, derived from each record's own upload snapshot.
 *
 * The old middle word was 待上传 and counted only PENDING, so a REFUSED row landed in 未上传 —
 * the header then read 「已上传 0 · 待上传 0 · 未上传 1」 about a row that *does* back a manual retry
 * (the queue re-sends it with the same uuid and the server dedupes with 10304). 未上传 was
 * simultaneously claiming "there is nothing to do" and "this one can be retried".
 *
 * The three words now name what can actually happen to a row:
 * - 已上传 — the server has it;
 * - 待重试 — PENDING or REFUSED with a track: a retry is meaningful and is offered on the row;
 * - 无轨迹 — there is nothing to send in any build, so no retry will ever exist.
 *
 * Demo builds have no queue at all, so the middle word would be a promise the build cannot keep;
 * they keep two words and count every unsent record as 未上传.
 */
internal fun uploadBreakdown(runs: List<SavedRun>, canUpload: Boolean): String {
    val uploaded = runs.count { it.upload?.state == UploadState.UPLOADED }
    if (!canUpload) {
        return "已上传 $uploaded · 未上传 ${runs.size - uploaded}"
    }
    val retryable = runs.count {
        it.samples.isNotEmpty() &&
            (it.upload?.state == UploadState.PENDING || it.upload?.state == UploadState.REFUSED)
    }
    val noTrack = runs.size - uploaded - retryable
    return "已上传 $uploaded · 待重试 $retryable · 无轨迹 $noTrack"
}

/** A live record with a track the queue can send again and the server does not already have. */
internal fun runCanRetry(canUpload: Boolean, hasSamples: Boolean, state: UploadState?): Boolean =
    canUpload && hasSamples &&
        (state == UploadState.PENDING || state == UploadState.REFUSED)

/**
 * The sentence behind 「上传失败」 for one row.
 *
 * [full] is for the tap-through dialog: the row truncates to one line, and the point of the tap is
 * to see the rest. Both forms are null when there is nothing to say (no upload has been attempted,
 * or an uploaded row still carries an old message).
 */
internal fun runFailureReason(run: SavedRun, full: Boolean = false): String? {
    val message = run.upload?.message?.takeIf { it.isNotBlank() } ?: return null
    if (run.upload?.state == UploadState.UPLOADED) return null
    return if (full) message else "失败原因：$message"
}

@Composable
private fun HistoryMetric(label: String, value: String) {
    Column {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
