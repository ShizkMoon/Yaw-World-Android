package gh.shizkmoon.yawworld.data.diagnostics

import gh.shizkmoon.yawworld.data.api.SensitiveLog
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A small, on-disk record of what the app did, so a release build can be diagnosed after the fact.
 *
 * The 2026-10-31 field incident produced no evidence at all: `WireLogInterceptor` was only attached
 * when `BuildConfig.DEBUG`, so the Live APK the runner had installed logged nothing, and the one
 * question ("why did the upload fail") could not be answered from the phone. This store is the
 * answer for the next time: a bounded ring of `timestamp level tag summary` lines, written to
 * `files/diagnostics/recent.log`, readable from 「我的 → 关于 → 导出诊断信息」.
 *
 * Rules, deliberately enforced here rather than at every call site:
 *
 * - **No secrets, no identifiers, no coordinates.** Every line goes through [scrub], which runs the
 *   same key redaction the debug log uses, folds newlines, and masks long digit runs (phone
 *   numbers, student numbers, uuids). Callers must still never hand over bodies — the interceptor
 *   only ever passes the summary line it prints.
 * - **A diagnostic failure never hurts the app.** Every write is wrapped: a full disk, a revoked
 *   directory, a closed stream — all swallowed.
 * - **Thread safe.** The upload happens on OkHttp threads, crashes on whatever thread dies, and the
 *   About page reads the snapshot from the UI. One `synchronized` covers all of it.
 *
 * The store keeps its entries in memory as well as on disk, so [snapshot] works before [install]
 * (tests) and the file is only the durable copy.
 */
object DiagnosticsStore {
    const val LEVEL_INFO = "I"
    const val LEVEL_WARN = "W"
    const val LEVEL_ERROR = "E"

    /** Hard caps for the ring. 400 lines of short summaries is comfortably under 256 KB. */
    const val MAX_ENTRIES = 400
    const val MAX_BYTES = 256 * 1024

    /** A single line that cannot be read at a glance is noise, not evidence. */
    const val MAX_LINE_CHARS = 300

    const val DIRECTORY_NAME = "diagnostics"
    const val FILE_NAME = "recent.log"

    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private var directory: File? = null
    private var clock: () -> Long = System::currentTimeMillis

    private val formatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

    /**
     * Point the store at `files/diagnostics` and load whatever a previous process left there.
     *
     * Idempotent: called from `YawWorldApplication.onCreate` and again from tests. A directory
     * that cannot be read leaves the store memory-only instead of throwing.
     */
    fun install(directory: File, clock: () -> Long = System::currentTimeMillis) {
        synchronized(lock) {
            this.directory = directory
            this.clock = clock
            entries.clear()
            runCatching {
                val file = File(directory, FILE_NAME)
                if (!file.isFile) return@runCatching
                file.readLines()
                    .filter { it.isNotBlank() }
                    .takeLast(MAX_ENTRIES)
                    .forEach { entries.addLast(it) }
            }
            trimLocked()
            writeLocked()
        }
    }

    /** `I WireLog ← 200 137ms len=145 error=10000 message=成功` — tag is the source, not a free field. */
    fun append(level: String, tag: String, summary: String, fromCollector: Boolean = false) {
        val safe = runCatching { scrub(summary) }.getOrNull() ?: return
        val line = runCatching {
            "${stamp()} $level $tag $safe".take(MAX_LINE_CHARS)
        }.getOrNull() ?: return
        synchronized(lock) {
            entries.addLast(line)
            trimLocked()
            writeLocked()
        }
        // The two halves of the export — "what the app decided" and "what happened line by line" —
        // are one decision at the call site, so a key event lands in both. [fromCollector] is set
        // when the line came from the full log in the first place; mirroring it back would loop.
        if (!fromCollector) {
            runCatching { LogCollector.mirrorFromStore(level, tag, safe) }
        }
    }

    /** True once [install] has run; a line written before that has nowhere durable to go. */
    fun isInstalled(): Boolean = synchronized(lock) { directory != null }

    fun append(summary: String) = append(LEVEL_INFO, WIRE_TAG, summary)

    /** Every retained line, oldest first, for the export file and the clipboard. */
    fun snapshot(): String = synchronized(lock) { entries.joinToString("\n") }

    fun size(): Int = synchronized(lock) { entries.size }

    /** Tests only: forget everything, including the file handle's contents on the next write. */
    fun clearForTests() {
        synchronized(lock) {
            entries.clear()
            directory?.let { runCatching { File(it, FILE_NAME).delete() } }
        }
    }

    private fun stamp(): String = formatter.format(Instant.ofEpochMilli(runCatching { clock() }.getOrDefault(0L)))

    /**
     * The one gate every line passes.
     *
     * Key redaction covers the envelope shapes the API returns; the digit rule covers phone
     * numbers, student numbers and uuids that arrive in free-text server sentences. Coordinates
     * cannot be scrubbed generically, so the contract is upstream: nothing in this package ever
     * formats a location.
     */
    internal fun scrub(text: String): String {
        val single = text.replace('\n', ' ').replace('\r', ' ').trim()
        val redacted = runCatching { SensitiveLog.redactJson(single) }.getOrDefault(single)
        // Query-bearing URLs go first, whole: `?uid=42` and `sign=…` are not digits or hex enough
        // for the later rules, and the summary line only needs to know *which* endpoint answered.
        val paths = URL_QUERY.replace(redacted) { match -> "${match.groupValues[1]}?***" }
        val keyed = KEY_VALUES.replace(paths) { match -> "${match.groupValues[1]}=***" }
        return UUID_LIKE.replace(LONG_DIGITS.replace(keyed, "***"), "***")
    }

    private fun trimLocked() {
        while (entries.size > MAX_ENTRIES) entries.removeFirst()
        while (entries.size > 1 && byteSizeLocked() > MAX_BYTES) entries.removeFirst()
    }

    private fun byteSizeLocked(): Long = entries.sumOf { it.length.toLong() + 1L }

    private fun writeLocked() {
        val target = directory ?: return
        runCatching {
            if (!target.isDirectory) target.mkdirs()
            val file = File(target, FILE_NAME)
            val temp = File(target, "$FILE_NAME.tmp")
            temp.writeText(entries.joinToString("\n"))
            if (!temp.renameTo(file)) {
                file.writeText(entries.joinToString("\n"))
                temp.delete()
            }
        }
    }

    /** 7+ digits in a row is an identifier, not a status code: HTTP codes and durations are shorter. */
    private val LONG_DIGITS = Regex("\\d{7,}")

    /** `uuid`/OBS keys: hex with dashes, so the digit rule alone would leave them readable. */
    private val UUID_LIKE =
        Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /**
     * `uid=42`, `unid=3001`, `token=…` — identifiers too short for [LONG_DIGITS].
     *
     * An account id is shaped exactly like a status code, so it is matched by name rather than by
     * shape. This gate is shared: masking it here is what keeps the full log and the summary
     * consistent, since the full log routes through this method too.
     */
    private val KEY_VALUES = Regex(
        """(?i)\b(uid|unid|userid|user_id|openid|token|sign|session)\s*[=:]\s*[^\s,;&）)]+""",
    )

    /** Everything after the `?` of a URL-shaped token: endpoint stays, parameters do not. */
    private val URL_QUERY = Regex("([A-Za-z][A-Za-z0-9+.-]*://[^\\s?]*)\\?[^\\s，）)]*")

    private const val WIRE_TAG = "WireLog"
}
