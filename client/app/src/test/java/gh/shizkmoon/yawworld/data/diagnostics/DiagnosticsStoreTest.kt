package gh.shizkmoon.yawworld.data.diagnostics

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The diagnostics ring: bounded, durable, and safe to hand to someone else.
 *
 * The point of the store is that a Live APK can be diagnosed after the fact, so the two properties
 * that must hold are "it survives a restart" and "it cannot leak the account or the track".
 */
class DiagnosticsStoreTest {
    private lateinit var directory: File

    @Before
    fun setUp() {
        DiagnosticsStore.clearForTests()
        directory = createTempDir(prefix = "diagnostics-test")
        DiagnosticsStore.install(directory) { 1_792_000_000_000L }
    }

    @After
    fun tearDown() {
        DiagnosticsStore.clearForTests()
        directory.deleteRecursively()
    }

    @Test
    fun aLineIsStampedAndWrittenToTheFileImmediately() {
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, "WireLog", "← 200 137ms len=145")

        val file = File(directory, DiagnosticsStore.FILE_NAME)
        assertTrue(file.isFile)
        val text = file.readText()
        assertTrue(text.contains("I WireLog ← 200 137ms len=145"))
        assertEquals(text, DiagnosticsStore.snapshot())
    }

    @Test
    fun aRestartReadsWhatThePreviousProcessWrote() {
        DiagnosticsStore.append("first line")
        DiagnosticsStore.append("second line")

        // A new process: the in-memory ring is gone, the file is not.
        DiagnosticsStore.install(directory) { 1_792_000_000_000L }

        val snapshot = DiagnosticsStore.snapshot()
        assertTrue(snapshot.contains("first line"))
        assertTrue(snapshot.contains("second line"))
        assertEquals(2, DiagnosticsStore.size())
    }

    @Test
    fun theRingIsCappedAtFourHundredEntriesAndKeepsTheNewest() {
        repeat(DiagnosticsStore.MAX_ENTRIES + 25) { index ->
            DiagnosticsStore.append("line-$index")
        }

        assertEquals(DiagnosticsStore.MAX_ENTRIES, DiagnosticsStore.size())
        val lines = DiagnosticsStore.snapshot().lines()
        assertFalse(lines.contains("line-0"))
        assertTrue(lines.any { it.endsWith("line-${DiagnosticsStore.MAX_ENTRIES + 24}") })
        assertTrue(File(directory, DiagnosticsStore.FILE_NAME).length() <= DiagnosticsStore.MAX_BYTES)
    }

    @Test
    fun tokensAndLongIdentifiersNeverReachTheFile() {
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_WARN,
            "Test",
            """{"token":"abc-session","telephone":"13900000000","uid":42} """ +
                "uuid=0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        )

        val line = DiagnosticsStore.snapshot()
        assertFalse(line.contains("abc-session"))
        assertFalse(line.contains("13900000000"))
        assertFalse(line.contains("0b7c1f7e"))
        // The key stays legible enough to know a token was there; only its value is gone.
        assertTrue(line.contains("\"token\":\"***\""))
    }

    /**
     * The packet summary prints `uid=`/`unid=` as free-running key-values, not as JSON, and the
     * export must still lose the account id while keeping the numbers the reader needs.
     */
    @Test
    fun anIdentifierInsideAnotherTokenIsStillMasked() {
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            "UploadPacket:fields",
            "keys=48 totalDis=1650 unid=3001 uid=123456 openid=oXYZ sign=abc",
        )

        val line = DiagnosticsStore.snapshot()
        assertFalse(line, line.contains("123456"))
        assertFalse(line, line.contains("3001"))
        assertFalse(line, line.contains("oXYZ"))
        // Everything the export is for is still legible.
        assertTrue(line.contains("keys=48"))
        assertTrue(line.contains("totalDis=1650"))
        assertTrue(line.contains("uid=***"))
    }

    @Test
    fun newlinesFoldIntoOneLineSoOneEntryIsOneEntry() {
        DiagnosticsStore.append("first\nsecond\r\nthird")

        val snapshot = DiagnosticsStore.snapshot()
        assertEquals(1, snapshot.lines().size)
        assertTrue(snapshot.contains("first second  third"))
    }

    @Test
    fun aBrokenDirectoryDoesNotStopTheApp() {
        // A file where the directory should be: every write fails, nothing throws.
        val blocked = File(directory, "blocked")
        blocked.writeText("not a directory")
        DiagnosticsStore.install(blocked)

        DiagnosticsStore.append("still recorded in memory")

        assertTrue(DiagnosticsStore.snapshot().contains("still recorded in memory"))
    }

    @Test
    fun scrubMasksIdentifiersButKeepsStatusCodes() {
        assertEquals(
            "← 200 error=10000 message=成功",
            DiagnosticsStore.scrub("← 200 error=10000 message=成功"),
        )
        assertEquals("手机号 ***", DiagnosticsStore.scrub("手机号 13900000000"))
        assertEquals("uuid ***", DiagnosticsStore.scrub("uuid 0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"))
        // The endpoint is what a reader needs; the query carries the account and the signature.
        assertEquals(
            "POST https://api.example.com/api/myTeacher?*** ← 200",
            DiagnosticsStore.scrub("POST https://api.example.com/api/myTeacher?uid=42&sign=AbC ← 200"),
        )
    }

    @Test
    fun everyLineStartsWithATimestamp() {
        DiagnosticsStore.append("stamped")

        // "MM-dd HH:mm:ss I WireLog …" — the shape is what the export reader scans for, and the
        // injected clock above is fixed, so the prefix is exactly known.
        assertTrue(
            DiagnosticsStore.snapshot(),
            DiagnosticsStore.snapshot().matches(Regex("""\d\d-\d\d \d\d:\d\d:\d\d I WireLog stamped""")),
        )
    }
}

private fun createTempDir(prefix: String): File =
    java.nio.file.Files.createTempDirectory(prefix).toFile()
