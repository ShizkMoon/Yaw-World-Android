package gh.shizkmoon.yawworld.data.diagnostics

import gh.shizkmoon.yawworld.data.api.SensitiveLog
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The full-log half of diagnostics: everything the app's own tags printed, kept in two rolling
 * files so a Live build can hand over more than 150 curated summaries.
 *
 * `DiagnosticsStore` answers "what did the app decide"; it cannot answer "why did the foreground
 * service die at 12:03" or "which checkpoint did the fix get dropped at", because nothing ever
 * recorded those. Those facts live in logcat, which a runner on a release APK cannot read — so the
 * app reads its own logcat and writes the whitelisted lines to `files/logs/full-1.log`.
 *
 * Four rules shape the implementation:
 *
 * - **The same scrub gate as the ring.** Every accepted line goes through
 *   [DiagnosticsStore.scrub], plus a coordinate mask here: a track debug line that formats a
 *   fix as `lat=30.5,lon=114.3` would otherwise put the runner's position into a file they forward
 *   to WeChat. One scrub implementation, one place to fix it.
 * - **A whitelist, not a denylist.** logcat is mostly framework chatter (`chatty`, `EGL_emulation`,
 *   map renderer frames); collecting it would fill 2 MB in minutes and bury the two lines that
 *   matter. Only tags this app owns are read.
 * - **Bounded.** 1 MB per file, two files, current renamed to previous on overflow, oldest dropped.
 *   A 30 000-line run still fits, and the export never grows without bound.
 * - **Never hurts the app.** No permission is requested (an app may read its own logcat via its own
 *   uid; `READ_LOGS` is signature-level and unobtainable), the collector thread is a daemon, and
 *   every I/O error is swallowed. The one failure that must be visible — logcat exiting and the
 *   restarts being exhausted — is written to [DiagnosticsStore] as `W LogCollector 退出：…`.
 */
object LogCollector {
    const val DIRECTORY_NAME = "logs"

    /** Current file; it is renamed to [PREVIOUS_FILE] when it fills. */
    const val CURRENT_FILE = "full-1.log"
    const val PREVIOUS_FILE = "full-2.log"

    /** Per-file cap. Two files ≈ 2 MB, which a whole run's worth of app lines does not reach. */
    const val MAX_FILE_BYTES = 1024 * 1024

    /** How many full-log lines the export and the clipboard carry. */
    const val EXPORT_TAIL_LINES = 500

    /** One logcat line, cut so a stack trace or JSON echo cannot blow up a line. */
    const val MAX_LINE_CHARS = 600

    /** Restart policy when logcat exits (killed by the system, log daemon restart, denial). */
    const val MAX_RESTARTS = 3
    const val RESTART_DELAY_MILLIS = 5_000L

    /**
     * How long a live logcat may stay silent before the app stops waiting for it and says so.
     *
     * On `emulator-5560` `logcat -T …` never exits and never prints: the loop would otherwise wait
     * forever with `full-1.log` missing and nothing explaining why.
     */
    const val SILENCE_WINDOW_MILLIS = 10_000L

    const val EXIT_TAG = "LogCollector"

    /** Why the collector stopped waiting for a reader that never spoke. */
    const val SILENCE_MESSAGE = "logcat 静默 ${SILENCE_WINDOW_MILLIS / 1000}s：本机不可读，未收到任何行"

    /** The tag used for this collector's own status lines, which go through [println]. */
    const val IN_PROCESS_TAG = "InProcess"

    /** Two identical lines this close together are one line (self-written and echoed by logcat). */
    private const val SELF_WRITE_WINDOW_MILLIS = 10_000L
    private const val SELF_WRITE_KEEP = 64

    /** Characters of `level Tag: message` compared when matching an echo to its source. */
    private const val PROBE_CHARS = 120

    /** The message budget left after the timestamp, level and tag of a line. */
    private const val MAX_MESSAGE_CHARS = MAX_LINE_CHARS - 40

    /**
     * Tags this app owns, matched by exact tag or `tag:` (logcat cuts tags at 23 chars and appends
     * `:`). `mapbox`/`maplibre`/`chatty` are deliberately absent: they are the noise, not the
     * evidence. `AndroidRuntime` is a crash, `ActivityManager` is the process/service kill.
     * `InProcess` is this file's own status line — it is written through [println] and would
     * otherwise be rejected by the same whitelist it is reporting on.
     */
    val TAGS: List<String> = listOf(
        "YawWorld",
        IN_PROCESS_TAG,
        "Launch",
        "Auth",
        "Permission",
        "Export",
        "Crash",
        // The collector's own verdicts (`退出：…`, `logcat 静默 …`): the reader of an export needs
        // them in the file they are the verdict on.
        EXIT_TAG,
        "WireLog",
        "UploadTrace",
        // The packet's own numbers (`UploadPacket`, `UploadPacket:fields`), so the full log names
        // what `save/record` rejected and not just that it was rejected.
        "UploadPacket",
        "RetryUpload",
        "RunSession",
        "TrackStore",
        "TokenSalt",
        // The server-issued run rules (`policy=… minDistance=… dayGoal=…`): the daily bounds are
        // school/account configuration, and one line in an export answers "what does this campus
        // require" without a body dump.
        "RunPolicy",
        // The account/mod domain chains (profile write, mod cache scheduling, road overlay):
        // their failures used to be invisible here — an export only carried the run page's
        // translation ("school network unavailable"), not which hop refused (2026-12-10 mod 排障).
        "AccountDomain",
        "SchoolMod",
        "SchoolModState",
        "SchoolRoads",
        // The captcha panel's own trace (attempt numbers, notch measurements, verdicts).
        "GeeTestWeb",
        "GeeTestAuto",
        "GeeTestPanel",
        "AndroidRuntime",
        "ActivityManager",
    )

    /** The same set as a logcat `-s` style grep string, kept for the docs and for `adb logcat`. */
    val GREP: String = TAGS.joinToString("|")

    /** ActivityManager is device-wide; only lines naming this app survive [filter]. */
    private const val ACTIVITY_MANAGER = "ActivityManager"

    /** Matches both `gh.shizkmoon.yawworld` and `gh.shizkmoon.yawworld.debug`. */
    private const val PACKAGE_HINT = "yawworld"

    /** `logcat`-shaped line: `MM-DD HH:MM:SS.mmm PID TID L TAG : message`. */
    private val LINE = Regex(
        """^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*:\s?(.*)$""",
    )

    /**
     * `lat=30.5`, `lon: 114.3`, `gcj02=114.31,30.52` — a coordinate by any of its names.
     *
     * The trailing `(?:\s*,\s*-?\d…)*` matters: a pair written as one value (`gcj02=114.31,30.52`)
     * leaves the second number readable if only the first is masked, and that number is the
     * latitude.
     */
    private val COORDINATES = Regex(
        """(?i)\b(lat|lon|lng|latitude|longitude|gcj02|wgs84|bd09)\s*[=:]\s*-?\d{1,3}(?:\.\d+)?(?:\s*,\s*-?\d{1,3}(?:\.\d+)?)*""",
    )

    private val lock = Any()

    private var directory: File? = null
    private var writer: FileOutputStream? = null
    private var writtenBytes = 0L

    @Volatile
    private var running = false

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var currentProcess: LogcatProcess? = null

    /** Lines this process wrote itself, with their clock, for the [SELF_WRITE_WINDOW_MILLIS] check. */
    private val selfWrites = ArrayDeque<Pair<String, Long>>()

    /**
     * What the collector has actually done this process, for the export header.
     *
     * Volatile rather than under [lock] because they are read by the export while a reader thread
     * updates them, and a stale-by-one count is not worth blocking the UI for.
     */
    @Volatile
    private var logcatLines = 0

    @Volatile
    private var selfLines = 0

    /**
     * `null` while logcat is silent, `true` once it printed a whitelisted line, `false` once it was
     * declared unreadable. `false` is the state the export must report instead of leaving a blank
     * section.
     */
    @Volatile
    private var logcatReadable: Boolean? = null

    /** [SILENCE_WINDOW_MILLIS], overridable so a test does not have to wait ten seconds. */
    @Volatile
    private var silenceWindowMillis = SILENCE_WINDOW_MILLIS

    /** Injected by tests; production uses `Runtime.exec`. */
    private var starter: LogcatStarter = RuntimeLogcatStarter
    private var sleeper: (Long) -> Unit = { millis -> runCatching { Thread.sleep(millis) } }
    private var clock: () -> Long = System::currentTimeMillis

    // ---- lifecycle --------------------------------------------------------

    /**
     * Point the collector at `files/logs` and start reading. Idempotent: a second call only
     * re-points the directory. Called from `YawWorldApplication.onCreate` after
     * [DiagnosticsStore.install], wrapped so a failure cannot stop the app from starting.
     */
    fun start(
        directory: File,
        starter: LogcatStarter = RuntimeLogcatStarter,
        sleeper: (Long) -> Unit = { millis -> runCatching { Thread.sleep(millis) } },
        clock: () -> Long = System::currentTimeMillis,
    ) {
        synchronized(lock) {
            this.directory = directory
            this.starter = starter
            this.sleeper = sleeper
            this.clock = clock
            runCatching { if (!directory.isDirectory) directory.mkdirs() }
        }
        if (running) return
        running = true
        thread = Thread({ pump() }, "log-collector").apply {
            isDaemon = true
            start()
        }
    }

    /** Tests and process teardown: stop reading and destroy the child. */
    fun stop() {
        running = false
        currentProcess?.let { process -> runCatching { process.destroy() } }
        synchronized(lock) {
            runCatching { writer?.flush() }
            runCatching { writer?.close() }
            writer = null
        }
        thread?.let { runCatching { it.join(1_000) } }
        thread = null
    }

    fun isRunning(): Boolean = running

    /**
     * What the export needs to say about the full log, in one line.
     *
     * Without it a short file is indistinguishable from a broken feature, which is exactly the
     * 0.3.0 report ("（没有全量日志）" on a build that had just run a whole session).
     */
    fun status(): Status = Status(
        logcat = when (logcatReadable) {
            true -> Logcat.READ
            false -> Logcat.UNREADABLE
            null -> Logcat.UNKNOWN
        },
        logcatLines = logcatLines,
        selfLines = selfLines,
    )

    enum class Logcat { READ, UNREADABLE, UNKNOWN }

    data class Status(val logcat: Logcat, val logcatLines: Int, val selfLines: Int) {
        /** `logcat 可读（去重后 12 行）· 应用自写 45 行` — the shape a triager reads first. */
        fun describe(): String {
            val reader = when (logcat) {
                // "0 行" is not a failure: every line logcat returned was one this process wrote
                // itself, and the duplicate was dropped. The count is unique lines only.
                Logcat.READ -> "logcat 可读（去重后 $logcatLines 行）"
                Logcat.UNREADABLE -> "logcat 不可读，改用应用自写"
                // Never observed is not the same as unreadable: a process that exported before the
                // reader got its first line lands here.
                Logcat.UNKNOWN -> "logcat 尚未返回任何行"
            }
            return "$reader · 应用自写 $selfLines 行"
        }
    }

    // ---- reading ----------------------------------------------------------

    /**
     * Read logcat until it exits, restarting at most [MAX_RESTARTS] times.
     *
     * Runs on the collector thread in production and directly in JVM tests; everything it touches
     * is either thread-safe or owned by this loop. Also records whether logcat ever delivered a
     * line ([logcatReadable]) and how many lines came from each sink, because "the file is short"
     * and "logcat is refused" are different findings and the export must be able to tell them
     * apart.
     */
    internal fun pump() {
        var restarts = 0
        while (running) {
            val started = runCatching { starter.start(command()) }
            val process = started.getOrNull()
            if (process == null) {
                logcatReadable = false
                val reason = started.exceptionOrNull()?.let { describe(it) } ?: "无法启动 logcat"
                restarts++
                if (restarts > MAX_RESTARTS) {
                    reportExit(reason)
                    return
                }
                sleeper(RESTART_DELAY_MILLIS)
                continue
            }
            currentProcess = process
            val watch = SilenceWatch(clock, silenceWindowMillis) {
                currentProcess?.let { child -> runCatching { child.destroy() } }
            }
            val reason = try {
                process.lines.forEachLine { line ->
                    accept(line)
                    watch.sawLine()
                }
                "输出结束"
            } catch (error: IOException) {
                logcatReadable = false
                describe(error)
            } catch (error: Throwable) {
                logcatReadable = false
                describe(error)
            } finally {
                runCatching { process.destroy() }
                currentProcess = null
            }
            if (watch.declaredSilent) {
                // An unreadable logcat does not fail, it goes quiet: `logcat -T …` exits 0 with
                // empty stdout on emulator-5560 and then simply sits there. Say so once, in the
                // ring and therefore in the file, and stop waiting for a reader that is not there.
                logcatReadable = false
                reportUnreadable(SILENCE_MESSAGE)
                return
            }
            // A line reporting the previous death is already too late for it; only the restarts
            // that still have budget left are announced, then a final `退出：<原因>`.
            if (!running) return
            restarts++
            if (restarts > MAX_RESTARTS) {
                reportExit(reason)
                return
            }
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                EXIT_TAG,
                "重启 $restarts/$MAX_RESTARTS：$reason",
            )
            sleeper(RESTART_DELAY_MILLIS)
        }
    }

    private fun describe(error: Throwable): String =
        error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName

    /** The one line the brief demands when restarts run out — never a silent death. */
    private fun reportExit(reason: String) {
        if (!running) return
        running = false
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, EXIT_TAG, "退出：$reason")
    }

    /**
     * The sentence a reader of the export needs when logcat never delivered a line.
     *
     * Written to the ring, which mirrors into the full-log file, so the section that would
     * otherwise be blank instead says "logcat was refused, here is what the app wrote itself".
     */
    private fun reportUnreadable(reason: String) {
        if (!running) return
        running = false
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_WARN,
            EXIT_TAG,
            "$reason；全量日志改由应用自身写入（本进程 $selfLines 行）",
        )
    }

    /**
     * Watches for a logcat that never speaks.
     *
     * `forEachLine` blocks for as long as the stream is open, so the check cannot live inside the
     * line loop: a logcat that prints nothing never reaches it. A daemon timer fires once instead,
     * and when it finds that no line arrived within [SILENCE_WINDOW_MILLIS] it kills the child —
     * the read returns, and the loop records the verdict. This is the measured shape of the
     * failure on `emulator-5560`: `logcat -T …` exits 0 with empty stdout and then simply sits
     * there.
     */
    private class SilenceWatch(
        private val clock: () -> Long,
        private val windowMillis: Long,
        private val kill: () -> Unit,
    ) {
        private val startedAt = clock()

        @Volatile
        private var lines = 0

        @Volatile
        var declaredSilent = false

        private val timer = Thread({
            runCatching { Thread.sleep(windowMillis) }
            if (lines == 0 && clock() - startedAt >= windowMillis) {
                declaredSilent = true
                // The entry point is responsible for recording the verdict; here only the child has
                // to go, or the reader blocks forever.
                kill()
            }
        }, "logcat-watch").apply { isDaemon = true }

        init {
            timer.start()
        }

        fun sawLine() {
            lines++
            if (!timer.isAlive) return
            // Any line proves the reader works; the timer then has nothing to decide.
            runCatching { timer.interrupt() }
        }
    }

    /**
     * The command line. `-T` starts at "now" so a fresh process does not copy the whole ring
     * buffer; `threadtime` keeps the tag/pid/level columns the parser needs.
     */
    internal fun command(): Array<String> = arrayOf(
        "logcat",
        "-v",
        "threadtime",
        "-T",
        threadtime(),
    )

    // ---- filtering --------------------------------------------------------

    /**
     * One raw logcat line in; at most one scrubbed full-log line out.
     *
     * Public (rather than private) because tests drive the parser directly. A line this process
     * wrote itself was already recorded by [println] and only shows up here again because logcat
     * echoed it — see [write].
     */
    fun accept(line: String): Boolean {
        val accepted = filter(line) ?: return false
        logcatReadable = true
        // Everything a caller passes through [println] reaches it twice once logcat is readable:
        // once from the app, once echoed back by the daemon milliseconds later. Keep the first.
        if (echoesSelfWrite(accepted)) return true
        write(accepted)
        logcatLines++
        return true
    }

    /**
     * True when logcat echoed a line this process already wrote through [println].
     *
     * Compares only the level/tag/message tail: the two timestamps share a format but come from
     * different clocks. Entries expire after [SELF_WRITE_WINDOW_MILLIS], so an identical line
     * written minutes apart is still two lines.
     */
    private fun echoesSelfWrite(logcatLine: String): Boolean {
        val body = logcatLine.substringAfter(' ').substringAfter(' ').take(PROBE_CHARS)
        val now = clock()
        synchronized(lock) {
            while (selfWrites.isNotEmpty() && now - selfWrites.first().second > SELF_WRITE_WINDOW_MILLIS) {
                selfWrites.removeFirst()
            }
            return selfWrites.any { (recorded, _) -> recorded == body }
        }
    }

    private fun rememberSelfWrite(body: String) {
        synchronized(lock) {
            selfWrites.addLast(body.take(PROBE_CHARS) to clock())
            while (selfWrites.size > SELF_WRITE_KEEP) selfWrites.removeFirst()
        }
    }

    /**
     * `null` when the line is not from one of [TAGS] or is not logcat-shaped; otherwise the line
     * with the one scrub gate applied.
     */
    internal fun filter(line: String): String? {
        val match = LINE.matchEntire(line.trim()) ?: return null
        val tag = match.groupValues[5].trim()
        if (!isWanted(tag)) return null
        val stamp = match.groupValues[1]
        val level = match.groupValues[4]
        val rawMessage = match.groupValues[6]
        // ActivityManager talks about every process on the device. Only the lines about this app
        // are evidence ("Process gh.shizkmoon.yawworld (pid …) has died"), the rest is noise.
        if (tag.startsWith(ACTIVITY_MANAGER) && !rawMessage.contains(PACKAGE_HINT, ignoreCase = true)) {
            return null
        }
        return compose(stamp, level, tag, scrub(rawMessage))
    }

    /**
     * `MM-DD HH:MM:SS.mmm L Tag: message`, message capped so the whole line fits [MAX_LINE_CHARS].
     *
     * Both channels go through this, which is what makes [echoesSelfWrite]'s exact comparison
     * valid: the file line and the logcat echo of the same event are byte-identical apart from the
     * timestamp.
     */
    private fun compose(stamp: String, level: String, tag: String, message: String): String =
        "$stamp $level $tag: ${message.take(MAX_MESSAGE_CHARS)}"

    /** Exact tag or `tag:` (logcat's 23-char truncation marker), against [TAGS]. */
    internal fun isWanted(rawTag: String): Boolean =
        TAGS.any { rawTag == it || rawTag.startsWith("$it:") }

    /**
     * The shared gate, plus coordinates.
     *
     * [DiagnosticsStore.scrub] is the only desensitisation in the app and this must not fork it;
     * the coordinate mask lives here because a track debug line formats a fix, not an identifier,
     * and the store's key redaction has no reason to know about `lat=`.
     */
    internal fun scrub(text: String): String {
        val masked = COORDINATES.replace(text) { match -> "${match.groupValues[1]}=***" }
        val scrubbed = runCatching { DiagnosticsStore.scrub(masked) }.getOrDefault(masked)
        return runCatching { SensitiveLog.redactJson(scrubbed) }.getOrDefault(scrubbed)
    }

    // ---- storage ----------------------------------------------------------

    /**
     * The app's own channel: a caller pushes one line and it lands in the rolling file through the
     * same whitelist and the same scrub as a logcat line.
     *
     * This is not a fallback — it is the primary source. [DiagnosticsLog] calls it for every line
     * the app prints, on every build, because reading logcat is not something an app can rely on
     * (measured: empty output on `emulator-5560`). A line that logcat also echoes is dropped by
     * [write]'s de-duplication instead of appearing twice.
     */
    fun println(level: String, tag: String, message: String) {
        if (!isWanted(tag)) return
        val text = compose(threadtime(), level, tag, scrub(message))
        // The same "level Tag: message" slice [accept] compares, recorded before the write so an
        // echo arriving on the collector thread can never slip between the two.
        rememberSelfWrite(text.substringAfter(' ').substringAfter(' '))
        write(text)
        selfLines++
        // Everything worth a full-log line is worth a ring line too, so one decision ("this
        // happened") fills both sections of the export. The reverse link is [DiagnosticsStore],
        // which sends its own appended lines here; `fromStore` is what stops that being a loop.
        if (!fromStore && DiagnosticsStore.isInstalled()) {
            DiagnosticsStore.append(level, tag, message, fromCollector = true)
        }
    }

    /** True while [println] is re-entering from [DiagnosticsStore.append]'s own mirror. */
    private var fromStore = false

    /**
     * Called by [DiagnosticsStore] for a line it just appended, so the ring and the file stay one
     * story. Filtered exactly like any other line, and it does not mirror back.
     */
    internal fun mirrorFromStore(level: String, tag: String, summary: String) {
        if (!isWanted(tag)) return
        fromStore = true
        try {
            val text = compose(threadtime(), level, tag, scrub(summary))
            rememberSelfWrite(text.substringAfter(' ').substringAfter(' '))
            write(text)
            selfLines++
        } finally {
            fromStore = false
        }
    }

    private fun threadtime(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(clock()))

    /**
     * Append one already-filtered line, rotating when the current file would exceed the cap.
     */
    internal fun write(line: String) {
        synchronized(lock) {
            val dir = directory ?: return
            runCatching {
                if (!dir.isDirectory) dir.mkdirs()
                val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
                var stream = writer
                if (stream == null) {
                    stream = openCurrent(dir)
                    writer = stream
                    writtenBytes = File(dir, CURRENT_FILE).length()
                }
                if (writtenBytes + bytes.size > MAX_FILE_BYTES && writtenBytes > 0) {
                    runCatching { stream.close() }
                    rotate(dir)
                    stream = openCurrent(dir)
                    writer = stream
                    writtenBytes = 0L
                }
                stream.write(bytes)
                stream.flush()
                writtenBytes += bytes.size
            }.onFailure {
                // A full disk or a revoked directory must not take the collector thread down;
                // dropping the handle makes the next line retry from a clean state.
                runCatching { writer?.close() }
                writer = null
                writtenBytes = 0L
            }
        }
    }

    private fun openCurrent(dir: File): FileOutputStream = FileOutputStream(File(dir, CURRENT_FILE), true)

    private fun rotate(dir: File) {
        val previous = File(dir, PREVIOUS_FILE)
        val current = File(dir, CURRENT_FILE)
        runCatching { previous.delete() }
        if (!current.renameTo(previous)) {
            // A rename that fails (rare, but possible on a full disk) still leaves the old content
            // where the next file would go; drop it rather than append past the cap forever.
            runCatching { current.delete() }
        }
    }

    /**
     * The newest [maxLines] full-log lines, oldest first, across both files.
     *
     * Reads at most ~2 MB and must be called off the main thread; the About page does that with
     * `withContext(Dispatchers.IO)`.
     */
    fun tail(maxLines: Int = EXPORT_TAIL_LINES): String = synchronized(lock) {
        val dir = directory ?: return ""
        runCatching { writer?.flush() }
        val lines = ArrayList<String>()
        listOf(PREVIOUS_FILE, CURRENT_FILE).forEach { name ->
            val file = File(dir, name)
            if (file.isFile) runCatching { lines += file.readLines() }
        }
        lines.takeLast(maxLines).joinToString("\n")
    }

    /**
     * Tests: point at a fresh directory and install fakes without starting the thread.
     *
     * Separate from [start] because a JVM test drives [pump] (or [accept]) on its own thread and a
     * background thread reading a fake process would race the assertions.
     */
    internal fun installForTests(
        directory: File,
        starter: LogcatStarter,
        sleeper: (Long) -> Unit = {},
        clock: () -> Long = System::currentTimeMillis,
        running: Boolean = false,
        silenceWindow: Long = SILENCE_WINDOW_MILLIS,
    ) {
        stop()
        silenceWindowMillis = silenceWindow
        logcatLines = 0
        selfLines = 0
        logcatReadable = null
        synchronized(lock) {
            selfWrites.clear()
            this.directory = directory
            this.starter = starter
            this.sleeper = sleeper
            this.clock = clock
        }
        // A test that drives [pump] itself passes `running = true`; the restart/exit paths only
        // run in that mode.
        this.running = running
    }

    /** Tests: forget the pointed directory, the file handle and every counter. */
    internal fun resetForTests() {
        stop()
        logcatLines = 0
        selfLines = 0
        logcatReadable = null
        synchronized(lock) {
            selfWrites.clear()
            directory = null
            starter = RuntimeLogcatStarter
            sleeper = { millis -> runCatching { Thread.sleep(millis) } }
            clock = System::currentTimeMillis
        }
        silenceWindowMillis = SILENCE_WINDOW_MILLIS
    }

    // ---- platform edge ----------------------------------------------------

    /**
     * The slice of `Process` the loop needs, so JVM tests can feed lines without a device. An app
     * may read its own logcat through its own uid; `READ_LOGS` is signature-level, which is why
     * this is the only mechanism (and why the fallback exists).
     */
    interface LogcatProcess {
        val lines: BufferedReader
        fun destroy()
    }

    fun interface LogcatStarter {
        fun start(command: Array<String>): LogcatProcess
    }

    private object RuntimeLogcatStarter : LogcatStarter {
        override fun start(command: Array<String>): LogcatProcess {
            // stderr is merged so a refusal ("logcat: can't open …") is the exit reason instead of
            // a blocked pipe; those lines fail the whitelist and are dropped.
            val process = ProcessBuilder(*command)
                .redirectErrorStream(true)
                .start()
            return object : LogcatProcess {
                override val lines: BufferedReader = process.inputStream.bufferedReader()
                override fun destroy() {
                    runCatching { process.destroy() }
                }
            }
        }
    }
}
