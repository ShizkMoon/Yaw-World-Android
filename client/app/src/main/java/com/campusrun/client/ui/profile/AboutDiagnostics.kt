package com.campusrun.client.ui.profile

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.diagnostics.DiagnosticsExport
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.diagnostics.LogCollector
import com.campusrun.client.data.diagnostics.SessionDiagnostics
import com.campusrun.client.data.run.session.RunSessions
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「关于」's two diagnostic actions, for a runner who cannot be asked to run `adb`.
 *
 * Export writes one text file to the app's cache and opens the system share sheet; copy puts the
 * same text on the clipboard for a WeChat paste. Both are **only** triggered by a tap here — the
 * app never sends diagnostics anywhere on its own, and the file never leaves the phone unless the
 * runner picks a target for it.
 *
 * The file now carries the full-log tail as well as the summary; reading two log files means the
 * work runs on [Dispatchers.IO] rather than on the frame that handled the tap.
 *
 * The action is offered on every build, not just Live: a debug APK's logcat is easy to grab, but a
 * Live APK held by someone else is exactly the case that produced no evidence on 2026-10-31.
 */
@Composable
internal fun AboutDiagnosticsActions(
    isLive: Boolean,
    recordCount: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(modifier = modifier) {
        TextButton(
            onClick = {
                scope.launch { exportAndShare(context, isLive, recordCount) }
            },
            modifier = Modifier.testTag("about_export_diagnostics"),
        ) {
            Text("导出诊断信息", style = MaterialTheme.typography.labelLarge)
        }
        TextButton(
            onClick = {
                scope.launch { copyDiagnostics(context, isLive, recordCount) }
            },
            modifier = Modifier.testTag("about_copy_diagnostics"),
        ) {
            Text("复制到剪贴板", style = MaterialTheme.typography.labelLarge)
        }
        Text(
            text = "导出后可直接发到微信，不会上传到任何服务器",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("about_diagnostics_note"),
        )
    }
}

private suspend fun exportAndShare(context: Context, isLive: Boolean, recordCount: Int) {
    val result = withContext(Dispatchers.IO) { buildExport(context, isLive, recordCount) }
    if (result.isFailure) {
        Toast.makeText(context, failureMessage(result.exceptionOrNull()), Toast.LENGTH_LONG).show()
        return
    }
    val exported = result.getOrThrow()
    runCatching {
        val intent = DiagnosticsExport.share(
            context = context,
            file = exported.file,
            authority = "${BuildConfig.APPLICATION_ID}.diagnostics",
        )
        context.startActivity(
            Intent.createChooser(intent, "分享诊断信息")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        Toast.makeText(
            context,
            "已导出 ${exported.lines} 行 · 文件在系统分享面板里",
            Toast.LENGTH_LONG,
        ).show()
    }.onFailure {
        Toast.makeText(
            context,
            "已导出 ${exported.lines} 行，但没有可用的分享应用；文件在 ${exported.file.name}，请改用「复制到剪贴板」",
            Toast.LENGTH_LONG,
        ).show()
    }
}

private suspend fun copyDiagnostics(context: Context, isLive: Boolean, recordCount: Int) {
    val result = withContext(Dispatchers.IO) { buildExport(context, isLive, recordCount) }
    if (result.isFailure) {
        Toast.makeText(context, failureMessage(result.exceptionOrNull()), Toast.LENGTH_LONG).show()
        return
    }
    val exported = result.getOrThrow()
    val copied = DiagnosticsExport.copyToClipboard(context, exported.text)
    Toast.makeText(
        context,
        if (copied) "已复制 ${exported.lines} 行，可直接粘贴" else "复制失败，请改用「导出诊断信息」",
        Toast.LENGTH_SHORT,
    ).show()
}

private class Exported(val file: File, val text: String) {
    val lines: Int get() = text.count { it == '\n' } + if (text.endsWith('\n')) 0 else 1
}

/**
 * Both the file write and the clipboard build go through here: the session line is read from the
 * live controller (null before the activity installed it, which the export renders as 未知).
 */
private fun buildExport(context: Context, isLive: Boolean, recordCount: Int): Result<Exported> = runCatching {
    val session = RunSessions.current()?.state?.value
    val sessionLine = session?.let { SessionDiagnostics.summarize(it, recordCount) }.orEmpty()
    val snapshot = DiagnosticsStore.snapshot()
    val fullLog = LogCollector.tail(DiagnosticsExport.EXPORT_FULL_LOG_LINES)
    // "logcat 不可读 · 应用自写 87 行" in the header: without it a section that is shorter than the
    // session was long reads as a bug instead of as the measured limit of the device.
    val fullLogStatus = LogCollector.status().describe()
    val file = DiagnosticsExport.write(
        cacheDir = context.cacheDir,
        snapshot = snapshot,
        isDemo = !isLive,
        recordCount = recordCount,
        fullLog = fullLog,
        fullLogStatus = fullLogStatus,
        sessionLine = sessionLine,
    )
    val text = DiagnosticsExport.clipboardText(
        snapshot = snapshot,
        fullLog = fullLog,
        fullLogStatus = fullLogStatus,
        sessionLine = sessionLine,
        isDemo = !isLive,
        recordCount = recordCount,
    )
    // The export is itself an event worth keeping: it is how a "I sent you the file" claim is
    // checked against what the file's own ring had when it was written.
    DiagnosticsStore.append(
        DiagnosticsStore.LEVEL_INFO,
        "Export",
        "导出诊断信息：摘要 ${snapshot.lines().size} 行 · 全量 $fullLogStatus",
    )
    Exported(file, text)
}

/** The exception's own message, because "写不进去" alone cannot tell a full disk from a bad path. */
private fun failureMessage(error: Throwable?): String = when (error) {
    is IOException -> "导出失败：${error.message ?: error::class.java.simpleName}"
    null -> "导出失败：未知原因"
    else -> "导出失败：${error::class.java.simpleName}${error.message?.let { " · $it" }.orEmpty()}"
}
