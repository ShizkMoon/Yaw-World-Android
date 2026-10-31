package com.campusrun.client.data.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.campusrun.client.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * The user-triggered half of diagnostics: one text file, one share sheet, one clipboard.
 *
 * Everything here runs only when the runner taps something in 「关于」. Nothing is uploaded; the
 * file is written under `cacheDir` and handed to whichever app the runner picks, or to the
 * clipboard for a WeChat paste. That is the difference between "we can ask them for evidence" and
 * "the app quietly phones home".
 *
 * The file has three parts, each answering a different question:
 *
 * 1. the header — which build, on what device, when;
 * 2. the full log — what actually happened, line by line ([LogCollector]);
 * 3. the session state and the curated summary — what the app was doing and what it decided.
 *
 * The header is deliberately made of facts that help triage without identifying anyone: build
 * channel, versions, device model, Android release, timezone — no account, no uid, no location.
 */
object DiagnosticsExport {

    /**
     * Writes `diagnostics-<yyyyMMdd-HHmmss>.txt` into [cacheDir] and returns it.
     *
     * Reads the two log files, so call it off the main thread (the About page does). A failed write
     * is surfaced to the caller (an `IOException`), because "the export did nothing" is exactly the
     * kind of silent failure this whole task exists to remove.
     */
    fun write(
        cacheDir: File,
        snapshot: String,
        deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        androidRelease: String = Build.VERSION.RELEASE.orEmpty(),
        sdkInt: Int = Build.VERSION.SDK_INT,
        timezone: String = ZoneId.systemDefault().id,
        isDemo: Boolean = BuildConfig.SPORTS_WORLD_API_BASE_URL.isBlank(),
        recordCount: Int = 0,
        fullLog: String = "",
        fullLogStatus: String = "",
        sessionLine: String = "",
    ): File {
        // The ring already caps itself; the export must not hand someone 400 lines of noise when
        // what they need is the tail — the upload that failed is always among the last events.
        val recent = tail(snapshot, EXPORT_LOG_LINES)
        val full = tail(fullLog, EXPORT_FULL_LOG_LINES)
        val text = buildExportText(
            snapshot = recent,
            fullLog = full,
            fullLogStatus = fullLogStatus,
            sessionLine = sessionLine,
            version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            isDebug = BuildConfig.DEBUG,
            isDemo = isDemo,
            deviceModel = deviceModel,
            androidRelease = androidRelease,
            sdkInt = sdkInt,
            timezone = timezone,
            recordCount = recordCount,
            exportedAt = stamp(),
        )
        // Only this subdirectory is exposed by the FileProvider (see res/xml/file_paths.xml).
        val exports = File(cacheDir, EXPORT_DIRECTORY)
        if (!exports.isDirectory) exports.mkdirs()
        val file = File(exports, "diagnostics-${fileStamp()}.txt")
        file.writeText(text)
        return file
    }

    /** Kept in step with `res/xml/file_paths.xml`. */
    const val EXPORT_DIRECTORY = "exports"

    /** Full-log lines kept in the exported file; older ones stay in `files/logs/full-*.log`. */
    const val EXPORT_FULL_LOG_LINES = LogCollector.EXPORT_TAIL_LINES

    /** Newest curated entries kept in the exported file; the rest stays on the phone. */
    const val EXPORT_LOG_LINES = 150

    /**
     * The file's contents. Separate from [write] so the header — the part that must never grow an
     * account field — is unit-testable without an Android `Build`.
     */
    internal fun buildExportText(
        snapshot: String,
        version: String,
        isDebug: Boolean,
        isDemo: Boolean,
        deviceModel: String,
        androidRelease: String,
        sdkInt: Int,
        timezone: String,
        recordCount: Int,
        exportedAt: String,
        fullLog: String = "",
        fullLogStatus: String = "",
        sessionLine: String = "",
    ): String = buildString {
        appendLine("校园跑 · 诊断信息")
        appendLine("==================")
        appendLine("版本: $version")
        appendLine("构建: ${if (isDebug) "debug" else "release"}")
        appendLine("渠道: ${if (isDemo) "本地演示（未配置服务器）" else "Live"}")
        appendLine("设备: $deviceModel")
        appendLine("Android: $androidRelease (API $sdkInt)")
        appendLine("时区: $timezone")
        appendLine("本机记录: $recordCount 条")
        appendLine("导出时间: $exportedAt")
        appendLine()
        // The full log first: it is the evidence. The summary below is the app's own opinion.
        appendLine("全量日志（最近 $EXPORT_FULL_LOG_LINES 行，来自 logs/full-*.log，不含令牌/手机号/学号/坐标/响应体）")
        appendLine("------------------")
        if (fullLogStatus.isNotBlank()) appendLine("采集状态: $fullLogStatus")
        appendLine(fullLog.ifBlank { emptyFullLog(fullLogStatus) })
        appendLine()
        appendLine("会话状态")
        appendLine("------------------")
        appendLine(sessionLine.ifBlank { "状态=未知（本次导出没有读到跑步会话）" })
        appendLine()
        appendLine("最近事件摘要（最新 $EXPORT_LOG_LINES 条）")
        appendLine("------------------")
        appendLine(snapshot.ifBlank { emptySummary() })
    }

    /**
     * What a blank full-log section says.
     *
     * "（没有全量日志）" alone is a dead end: it cannot distinguish a broken collector from a process
     * that was restarted a second ago. The status line says which, and when logcat was refused it
     * names the reason instead of implying the app logged nothing.
     */
    internal fun emptyFullLog(status: String): String = when {
        status.isBlank() -> "（没有全量日志：本进程还没有写下任何一行）"
        status.contains("不可读") -> "（没有全量日志：本机 logcat 不可读，应用自写通道也没有留下内容 · $status）"
        else -> "（没有全量日志 · $status）"
    }

    /** The curated ring is empty only when the store was just installed, which is worth saying. */
    internal fun emptySummary(): String =
        "（没有日志：本进程还没有写入关键事件，通常是刚启动或刚被系统回收）"

    /** Copy for pasting into a chat window, no file and no chooser. */
    fun copyToClipboard(context: Context, snapshot: String): Boolean = runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
        manager.setPrimaryClip(
            ClipData.newPlainText("校园跑诊断信息", snapshot.ifBlank { "（没有日志）" }),
        )
        true
    }.getOrDefault(false)

    /**
     * What 「复制到剪贴板」 puts on the clipboard: the full-log tail plus the summary tail, with the
     * header, because a pasted chat message without the version and build cannot be triaged.
     */
    fun clipboardText(
        snapshot: String,
        fullLog: String,
        fullLogStatus: String = "",
        sessionLine: String = "",
        deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        androidRelease: String = Build.VERSION.RELEASE.orEmpty(),
        sdkInt: Int = Build.VERSION.SDK_INT,
        timezone: String = ZoneId.systemDefault().id,
        isDemo: Boolean = BuildConfig.SPORTS_WORLD_API_BASE_URL.isBlank(),
        recordCount: Int = 0,
    ): String = buildExportText(
        snapshot = tail(snapshot, EXPORT_LOG_LINES),
        fullLog = tail(fullLog, EXPORT_FULL_LOG_LINES),
        fullLogStatus = fullLogStatus,
        sessionLine = sessionLine,
        version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        isDebug = BuildConfig.DEBUG,
        isDemo = isDemo,
        deviceModel = deviceModel,
        androidRelease = androidRelease,
        sdkInt = sdkInt,
        timezone = timezone,
        recordCount = recordCount,
        exportedAt = stamp(),
    )

    /**
     * `ACTION_SEND` for the file, with a read grant scoped to the one [authority] path.
     *
     * `ClipData` is attached as well as the extra: from Android 16 a `content://` URI needs to be
     * in the clip data of the intent or the receiver has no permission to read it.
     */
    fun share(
        context: Context,
        file: File,
        authority: String,
        subject: String = "校园跑诊断信息",
    ): Intent {
        val uri = FileProvider.getUriForFile(context, authority, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** The newest [maxLines], without Kotlin's `"".lines()` returning a single blank line. */
    private fun tail(text: String, maxLines: Int): String {
        if (text.isBlank()) return ""
        return text.lines().filter { it.isNotEmpty() }.takeLast(maxLines).joinToString("\n")
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())

    private fun fileStamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
}
