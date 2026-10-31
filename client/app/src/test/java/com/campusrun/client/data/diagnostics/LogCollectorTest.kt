package com.campusrun.client.data.diagnostics

import java.io.BufferedReader
import java.io.File
import java.io.StringReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The full-log collector, without a device.
 *
 * Three properties matter here: the whitelist (a framework tag must not fill the file), the scrub
 * (a phone number or a coordinate must never be written), and the rollover (the two files cannot
 * grow without bound). A fake [LogCollector.LogcatProcess] feeds lines the way logcat would.
 */
class LogCollectorTest {
    private lateinit var directory: File

    /** The store is the exit channel; a previous test's lines must not satisfy an assertion here. */
    private lateinit var storeDirectory: File

    @Before
    fun setUp() {
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        directory = createTempDir(prefix = "log-collector-test")
        storeDirectory = createTempDir(prefix = "log-collector-store")
        DiagnosticsStore.install(storeDirectory) { 1_792_000_000_000L }
    }

    @After
    fun tearDown() {
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        directory.deleteRecursively()
        storeDirectory.deleteRecursively()
    }

    private fun line(tag: String, message: String, level: String = "I"): String =
        "11-01 12:34:56.789 12345 12345 $level $tag: $message"

    // ---- filtering ---------------------------------------------------------

    @Test
    fun aWhitelistedTagIsKeptAndAFrameworkTagIsDropped() {
        assertTrue(LogCollector.filter(line("WireLog", "← 200 137ms")) != null)
        assertTrue(LogCollector.filter(line("RunSession", "pause 1200s")) != null)
        assertTrue(LogCollector.filter(line("CampusRun", "onCreate")) != null)

        assertNull(LogCollector.filter(line("chatty", "uid=10258 expire 4 lines")))
        assertNull(LogCollector.filter(line("EGL_emulation", "Opening libGLESv2")))
        assertNull(LogCollector.filter(line("maplibre", "frame 16.6ms")))
        assertNull(LogCollector.filter("not a logcat line at all"))
    }

    @Test
    fun aTagTruncatedByLogcatStillMatches() {
        // logcat cuts tags at 23 characters and marks the cut with a colon.
        assertTrue(LogCollector.isWanted("EndpointProbe:"))
        assertTrue(LogCollector.isWanted("ActivityManager"))
        assertFalse(LogCollector.isWanted("EndpointProbeX"))
    }

    @Test
    fun activityManagerLinesAreKeptOnlyWhenTheyNameThisApp() {
        assertTrue(
            LogCollector.filter(
                line("ActivityManager", "Process com.campusrun.client (pid 1234) has died", "W"),
            ) != null,
        )
        // Device-wide process churn is not evidence about the runner's run.
        assertNull(
            LogCollector.filter(line("ActivityManager", "Start proc 9991:com.other.app/u0a12")),
        )
    }

    @Test
    fun aPhoneNumberAndACoordinateNeverReachTheFilteredLine() {
        val raw = line(
            "RunTrack",
            "fix 13900000000 lat=30.5000,lon=114.3000 acc=5.0",
        )

        val filtered = LogCollector.filter(raw)!!

        assertFalse(filtered, filtered.contains("13900000000"))
        assertFalse(filtered, filtered.contains("30.5000"))
        assertFalse(filtered, filtered.contains("114.3000"))
        assertTrue(filtered, filtered.contains("acc=5.0"))
        assertTrue(filtered, filtered.contains("RunTrack"))
    }

    @Test
    fun scrubMasksEveryCoordinateSpellingAndKeepsTheRest() {
        val scrubbed = LogCollector.scrub(
            "gcj02=114.31,30.52 latitude: 30.5 longitude:114.3 uid=42",
        )

        listOf("114.31", "30.52", "30.5", "114.3").forEach {
            assertFalse(scrubbed, scrubbed.contains(it))
        }
        // A keyed identifier is short and shaped like a status code, so the store's 7-digit rule
        // cannot catch it; the exporter must not carry `uid=42` out either.
        assertFalse(scrubbed, scrubbed.contains("uid=42"))
    }

    // ---- storage / rollover ------------------------------------------------

    @Test
    fun linesLandInFullOneAndTailReadsThemBack() {
        LogCollector.installForTests(directory, starter = FakeStarter())
        LogCollector.accept(line("CampusRun", "first"))
        LogCollector.accept(line("RunSession", "second"))
        LogCollector.accept(line("chatty", "dropped"))

        val current = File(directory, LogCollector.CURRENT_FILE)
        assertTrue(current.isFile)
        assertEquals(2, current.readLines().count { it.isNotBlank() })
        val tail = LogCollector.tail()
        assertTrue(tail.contains("first"))
        assertTrue(tail.contains("second"))
        assertFalse(tail.contains("dropped"))
    }

    @Test
    fun theCurrentFileRollsOverAndTheOldestLineIsGone() {
        LogCollector.installForTests(directory, starter = FakeStarter())
        val padding = "x".repeat(200)
        // A unique first line, because "0-$padding" is also a substring of "4300-$padding" and a
        // matcher that accepts it can never fail.
        LogCollector.write("11-01 12:34:56.789 I RunSession: OLDEST-$padding")
        // Each line is ~235 bytes, so ~4460 fill 1 MB and the first rotation lands near then. Two
        // rotations are needed before the oldest line is actually gone — with one rotation it is
        // still the head of the previous file, which is the point of keeping two. The bound is on
        // the write *count*: the current file's length resets on rotation, so a length-based loop
        // never terminates.
        repeat(9_500) { index ->
            LogCollector.write("11-01 12:34:56.789 I RunSession: ${index}-$padding")
        }
        LogCollector.write("11-01 12:34:56.789 I RunSession: newest-$padding")

        val previous = File(directory, LogCollector.PREVIOUS_FILE)
        val current = File(directory, LogCollector.CURRENT_FILE)
        assertTrue("previous file exists", previous.isFile)
        // The current file restarted from empty after the rotation: it only holds what was
        // written since, so it is far below the cap while the previous one is at it.
        assertTrue("current restarted small", current.length() < LogCollector.MAX_FILE_BYTES / 2)
        assertTrue(previous.length() > LogCollector.MAX_FILE_BYTES / 2)
        assertTrue(current.readText().contains("newest-"))

        val total = previous.length() + current.length()
        assertTrue(
            "two files must stay near 2 MB, was $total",
            total <= LogCollector.MAX_FILE_BYTES * 2 + LogCollector.MAX_LINE_CHARS,
        )
        // The first line written is no longer anywhere.
        assertFalse(LogCollector.tail(Int.MAX_VALUE).contains("OLDEST-$padding"))
    }

    // ---- restart / exit ----------------------------------------------------

    @Test
    fun anExhaustedRestartBudgetWritesOneExplicitExitLine() {
        var attempts = 0
        LogCollector.installForTests(
            directory,
            starter = LogCollector.LogcatStarter {
                attempts++
                throw java.io.IOException("logcat: Permission denied")
            },
            sleeper = {},
            running = true,
        )

        LogCollector.pump()

        assertEquals(LogCollector.MAX_RESTARTS + 1, attempts)
        val summary = DiagnosticsStore.snapshot()
        assertTrue(summary, summary.contains("W LogCollector 退出：logcat: Permission denied"))
        assertFalse(LogCollector.isRunning())
    }

    @Test
    fun aLogcatExitIsRestartedInsteadOfAbandoned() {
        val restarts = ArrayList<Long>()
        var attempts = 0
        LogCollector.installForTests(
            directory,
            starter = LogCollector.LogcatStarter {
                attempts++
                // First process prints one line and exits; the fake then refuses to start again.
                if (attempts == 1) {
                    FakeProcess(listOf(line("WireLog", "← 200")))
                } else {
                    throw java.io.IOException("gone")
                }
            },
            sleeper = { millis -> restarts += millis },
            running = true,
        )

        LogCollector.pump()

        assertTrue(restarts.contains(LogCollector.RESTART_DELAY_MILLIS))
        assertTrue(File(directory, LogCollector.CURRENT_FILE).readText().contains("← 200"))
        assertTrue(DiagnosticsStore.snapshot().contains("重启 1/3：输出结束"))
    }

    @Test
    fun theCommandPinsThreadtimeAndStartsFromNow() {
        LogCollector.installForTests(directory, starter = FakeStarter(), clock = { 0L })

        val command = LogCollector.command().toList()

        assertEquals("logcat", command[0])
        assertEquals(listOf("-v", "threadtime", "-T"), command.subList(1, 4))
    }

    private class FakeStarter : LogCollector.LogcatStarter {
        override fun start(command: Array<String>) = FakeProcess(emptyList())
    }

    private class FakeProcess(lines: List<String>) : LogCollector.LogcatProcess {
        override val lines: BufferedReader = BufferedReader(StringReader(lines.joinToString("\n")))
        override fun destroy() = Unit
    }
}

private fun createTempDir(prefix: String): File =
    java.nio.file.Files.createTempDirectory(prefix).toFile()
