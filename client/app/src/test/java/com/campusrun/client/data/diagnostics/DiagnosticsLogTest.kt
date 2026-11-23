package com.campusrun.client.data.diagnostics

import java.io.BufferedReader
import java.io.File
import java.io.StringReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The 0.3.0 release shipped an export whose full-log section was empty on a build that had just run
 * a whole session. Two independent causes, both pinned here:
 *
 * 1. **Reads are for debugging, writes are the record.** Reading logcat is not something an app can
 *    rely on (measured on `emulator-5560`: as the app's own uid, `logcat -d` exits 0 with empty
 *    stdout). [DiagnosticsLog] therefore writes every line through [LogCollector.println] in
 *    process, and a logcat echo of that same line must not double it.
 * 2. **An empty section must say why.** A reader who gets "（没有全量日志）" cannot tell a broken
 *    collector from a process that started two seconds ago, so the export carries the collector's
 *    own status line.
 */
class DiagnosticsLogTest {
    private lateinit var directory: File
    private lateinit var storeDirectory: File
    private val platformLines = ArrayList<String>()

    @Before
    fun setUp() {
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        directory = createTempDirectory(prefix = "diagnostics-log")
        storeDirectory = createTempDirectory(prefix = "diagnostics-log-store")
        DiagnosticsStore.install(storeDirectory) { 1_792_000_000_000L }
        LogCollector.installForTests(directory, starter = SilentStarter(), clock = { 1_792_000_000_000L })
        platformLines.clear()
        DiagnosticsLog.installPlatformWriter { level, tag, message ->
            platformLines += "$level $tag: $message"
        }
    }

    @After
    fun tearDown() {
        DiagnosticsLog.resetPlatformWriter()
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        directory.deleteRecursively()
        storeDirectory.deleteRecursively()
    }

    // ---- A. the app writes its own full log ---------------------------------

    @Test
    fun aLineReachesTheFullLogWithoutAnyLogcat() {
        DiagnosticsLog.i("RunSession", "start points=5")

        val file = File(directory, LogCollector.CURRENT_FILE)
        assertTrue("full-1.log must exist even when logcat is unreadable", file.isFile)
        assertTrue(file.readText().contains("I RunSession: start points=5"))
        assertEquals(LogCollector.Logcat.UNKNOWN, LogCollector.status().logcat)
        assertEquals(1, LogCollector.status().selfLines)
    }

    @Test
    fun everyLevelKeepsItsLetter() {
        DiagnosticsLog.i("CampusRun", "info")
        DiagnosticsLog.w("CampusRun", "warn")
        DiagnosticsLog.e("CampusRun", "error")

        val text = File(directory, LogCollector.CURRENT_FILE).readText()
        assertTrue(text.contains(" I CampusRun: info"))
        assertTrue(text.contains(" W CampusRun: warn"))
        assertTrue(text.contains(" E CampusRun: error"))
    }

    @Test
    fun aThrowableIsOneLineWithItsOwnSentenceNotAStack() {
        DiagnosticsLog.w("RetryUpload", "probe failed", IllegalStateException("connect timed out"))

        val text = File(directory, LogCollector.CURRENT_FILE).readText()
        assertTrue(text, text.contains("probe failed：connect timed out"))
        assertEquals("a stack trace would span several lines", 1, text.trim().lines().size)
    }

    @Test
    fun theFullLogGetsTheLineEvenWhenThePlatformSinkThrows() {
        // `android.util.Log` is a throwing stub in JVM tests. A caller must not see that, and the
        // file — the thing that survives to the export — must still be written.
        DiagnosticsLog.installPlatformWriter { _, _, _ -> throw RuntimeException("no android here") }

        DiagnosticsLog.i("WireLog", "← 200 137ms")

        assertTrue(File(directory, LogCollector.CURRENT_FILE).readText().contains("← 200 137ms"))
    }

    @Test
    fun aTagOutsideTheWhitelistIsStillNotWritten() {
        DiagnosticsLog.i("maplibre", "frame 16.6ms")

        assertFalse(File(directory, LogCollector.CURRENT_FILE).exists())
    }

    @Test
    fun aCoordinateInAMessageNeverReachesTheFile() {
        DiagnosticsLog.i("TrackStore", "fix lat=30.5123,lon=114.3011 accuracy=8m")

        val text = File(directory, LogCollector.CURRENT_FILE).readText()
        assertFalse(text, text.contains("30.5123"))
        assertFalse(text, text.contains("114.3011"))
        assertTrue(text, text.contains("accuracy=8m"))
    }

    @Test
    fun aLogcatEchoOfALineTheAppWroteIsNotRecordedTwice() {
        DiagnosticsLog.i("RunSession", "pause 34m")

        // Same event, echoed by the daemon a few milliseconds later under a different clock.
        LogCollector.accept("11-01 12:34:56.900 10258 10301 I RunSession: pause 34m")

        val lines = File(directory, LogCollector.CURRENT_FILE).readText().trim().lines()
        assertEquals(lines.toString(), 1, lines.size)
        assertEquals(LogCollector.Logcat.READ, LogCollector.status().logcat)
    }

    @Test
    fun anIdenticalLineOutsideTheEchoWindowIsKept() {
        var now = 1_792_000_000_000L
        LogCollector.installForTests(directory, starter = SilentStarter(), clock = { now })

        DiagnosticsLog.i("RunSession", "pause 34m")
        now += LogCollector.SILENCE_WINDOW_MILLIS + 1_000
        DiagnosticsLog.i("RunSession", "pause 34m")

        val lines = File(directory, LogCollector.CURRENT_FILE).readText().trim().lines()
        assertEquals(lines.toString(), 2, lines.size)
    }

    // ---- D. the collector reports itself ------------------------------------

    @Test
    fun statusNamesTheReaderWhenLogcatNeverSpoke() {
        val status = LogCollector.status()

        assertEquals(LogCollector.Logcat.UNKNOWN, status.logcat)
        assertTrue(status.describe(), status.describe().contains("尚未返回任何行"))
    }

    @Test
    fun statusNamesBothCountersOnceLogcatIsRead() {
        LogCollector.accept("11-01 12:34:56.789 10258 10301 I WireLog: ← 200 137ms")
        DiagnosticsLog.i("CampusRun", "start")

        val status = LogCollector.status()
        assertEquals(LogCollector.Logcat.READ, status.logcat)
        assertEquals(1, status.logcatLines)
        assertEquals(1, status.selfLines)
        assertTrue(status.describe(), status.describe().contains("logcat 可读（去重后 1 行）"))
        assertTrue(status.describe(), status.describe().contains("应用自写 1 行"))
    }

    @Test
    fun aStartFailureIsAVerdictOnTheReaderNotASilence() {
        LogCollector.installForTests(
            directory,
            starter = LogCollector.LogcatStarter { throw java.io.IOException("logcat: exec denied") },
            sleeper = {},
            running = true,
        )
        LogCollector.pump()

        assertEquals(LogCollector.Logcat.UNREADABLE, LogCollector.status().logcat)
        assertTrue(LogCollector.status().describe().contains("不可读"))
    }

    // ---- B/D. a silent logcat is a verdict, recorded where it is read ------

    @Test
    fun aLogcatThatNeverPrintsIsDeclaredUnreadableAndSaysSoInTheFile() {
        // The measured failure on emulator-5560: the child starts, prints nothing and never exits.
        // Without the watchdog the reader blocks forever and the file simply never exists.
        LogCollector.installForTests(
            directory,
            starter = LogCollector.LogcatStarter { NeverEndingProcess() },
            sleeper = {},
            running = true,
            silenceWindow = 150L,
        )

        LogCollector.pump()

        assertEquals(LogCollector.Logcat.UNREADABLE, LogCollector.status().logcat)
        val summary = DiagnosticsStore.snapshot()
        assertTrue(summary, summary.contains("logcat 静默"))
        assertTrue(summary, summary.contains("全量日志改由应用自身写入"))
        // And the file the export reads carries the same sentence, not an empty section.
        val full = File(directory, LogCollector.CURRENT_FILE).readText()
        assertTrue(full, full.contains("logcat 静默"))
    }

    @Test
    fun aLogcatThatPrintsIsNeverDeclaredSilent() {
        LogCollector.installForTests(
            directory,
            starter = LogCollector.LogcatStarter {
                FakeProcess(listOf("11-01 12:34:56.789 10258 10301 I WireLog: ← 200"))
            },
            sleeper = {},
            running = true,
            silenceWindow = 5_000L,
        )

        LogCollector.pump()

        assertEquals(LogCollector.Logcat.READ, LogCollector.status().logcat)
        assertFalse(DiagnosticsStore.snapshot().contains("logcat 静默"))
    }

    // ---- B. one call site fills both sections of the export -----------------

    @Test
    fun aCuratedEventAlsoReachesTheFullLog() {
        // 0.3.0's export was empty in *both* sections on a normal run: the ring had nothing curated
        // and the file had nothing at all. A key event now goes to both, once each.
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, "RunSession", "pause 34m")

        val ring = DiagnosticsStore.snapshot()
        val full = File(directory, LogCollector.CURRENT_FILE).readText()
        assertTrue(ring, ring.contains("I RunSession pause 34m"))
        assertTrue(full, full.contains("I RunSession: pause 34m"))
        assertEquals("one line, not a ring/file ping-pong", 1, full.trim().lines().size)
    }

    @Test
    fun aFullLogLineAlsoReachesTheRing() {
        DiagnosticsLog.i("CampusRun", "start points=3")

        assertTrue(DiagnosticsStore.snapshot().contains("I CampusRun start points=3"))
    }

    @Test
    fun theMirrorStopsAtOneCopyOnEachSide() {
        // The two directions must not loop: store → file, file → store, and no further.
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, "WireLog", "← 200 137ms")

        assertEquals(1, DiagnosticsStore.size())
        val lines = File(directory, LogCollector.CURRENT_FILE).readText().trim().lines()
        assertEquals(lines.toString(), 1, lines.size)
    }

    /**
     * The shape of the failure: an open stream that never delivers a line and never ends.
     */
    private class NeverEndingProcess : LogCollector.LogcatProcess {
        @Volatile
        private var killed = false

        override val lines: BufferedReader = BufferedReader(object : java.io.Reader() {
            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                // Block like a live logcat would. The watchdog destroys the process, which is what
                // lets the reader out — the same way a real `destroy()` closes stdout.
                while (!killed) runCatching { Thread.sleep(5) }
                return -1
            }

            override fun close() = Unit
        })

        override fun destroy() {
            killed = true
        }
    }

    private class FakeProcess(private val linesToPrint: List<String>) : LogCollector.LogcatProcess {
        override val lines: BufferedReader = BufferedReader(StringReader(linesToPrint.joinToString("\n")))
        override fun destroy() = Unit
    }

    private class SilentStarter : LogCollector.LogcatStarter {
        override fun start(command: Array<String>) = SilentProcess()
    }

    private class SilentProcess : LogCollector.LogcatProcess {
        override val lines: BufferedReader = BufferedReader(StringReader(""))
        override fun destroy() = Unit
    }
}

private fun createTempDirectory(prefix: String): File =
    java.nio.file.Files.createTempDirectory(prefix).toFile()
