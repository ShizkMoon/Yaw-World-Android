package gh.shizkmoon.yawworld.data.api

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The failure-only request digest on [WireLog].
 *
 * A rejected `save/record` is the one exchange worth explaining after the fact: the response line
 * says *that* it failed, and the digest says *what numbers the server saw* without turning the
 * export into a copy of the packet. These tests pin the allow-listed fields that must appear, the
 * identifiers that must not, and the one-line budget a success keeps.
 */
class WireLogFailureDigestTest {
    private lateinit var directory: File

    @Before
    fun setUp() {
        DiagnosticsStore.clearForTests()
        directory = java.nio.file.Files.createTempDirectory("wirelog-digest-test").toFile()
        DiagnosticsStore.install(directory) { 1_792_000_000_000L }
    }

    @After
    fun tearDown() {
        DiagnosticsStore.clearForTests()
        directory.deleteRecursively()
    }

    @Test
    fun aFailedJsonRequestAlsoRecordsTheAllowListedDigest() {
        val snapshot = record(body = UPLOAD_FAILURE, params = SAVE_PAYLOAD)

        assertTrue(snapshot, snapshot.contains("req=sportType=1"))
        assertTrue(snapshot, snapshot.contains("totalDis=289"))
        assertTrue(snapshot, snapshot.contains("error=-10000"))
        // The digest is an allow-list. Neither the uuid nor the account id may reach the store,
        // even though both were in the very packet the server rejected.
        assertFalse(snapshot, snapshot.contains(FAKE_UUID))
        assertFalse(snapshot, snapshot.contains("uid="))
        assertFalse(snapshot, snapshot.contains("987654"))
    }

    @Test
    fun aSuccessfulJsonRequestWritesOnlyTheResponseLine() {
        val snapshot = record(body = SUCCESS_ENVELOPE, params = SAVE_PAYLOAD)

        assertEquals(snapshot, 1L, snapshot.lines().count { it.isNotBlank() }.toLong())
        assertFalse(snapshot, snapshot.contains("req="))
    }

    @Test
    fun theFailureLineStaysWithinTheStoreLineCap() {
        // Long enough on both sides that an untrimmed failure line would blow past 300 chars: a
        // 200-character message plus a digest with every allow-listed field filled to its 40-char
        // per-value cap.
        val message = "错".repeat(200)
        val longBody = WHITELIST_KEYS.joinToString(",", "{", "}") {
            "\"$it\":\"${"x".repeat(40)}\""
        }
        val snapshot = record(
            body = """{"error":-10000,"message":"$message","data":null}""",
            params = longBody,
        )

        val lines = snapshot.lines().filter { it.isNotBlank() }
        assertEquals(snapshot, 2L, lines.size.toLong())
        val failureLine = lines.last()
        assertTrue(snapshot, failureLine.contains("req="))
        assertTrue(
            "failure line exceeds the store cap: ${failureLine.length}",
            failureLine.length <= DiagnosticsStore.MAX_LINE_CHARS,
        )
        // Whatever got clipped, it must not be the verdict at the end.
        assertTrue(snapshot, failureLine.contains("error=-10000"))
    }

    @Test
    fun requestDigestReportsUnparseableAndNoMatch() {
        assertEquals("unparseable", WireLog.requestDigest("not json"))
        assertEquals("none", WireLog.requestDigest("""{"foo":1}"""))
    }

    @Test
    fun requestDigestRendersSpeedInMinutesPerKilometre() {
        // The packet's `speed` is `round2(pace) * 1000`, and a real 6168 m / 2609 s run produces
        // 7050 — the same 7.05 min/km the read side returns. The digest shows that pace.
        assertEquals("speed=7.05", WireLog.requestDigest("""{"speed":7050}"""))
        assertEquals("speed=0.00", WireLog.requestDigest("""{"speed":0}"""))
    }

    @Test
    fun aFailedUploadKeepsTheSpeedFieldInsteadOfLettingTheDigitMaskEraseIt() {
        val snapshot = record(
            body = UPLOAD_FAILURE,
            params = """{"sportType":1,"totalDis":6168,"totalTime":2609,"speed":7050}""",
        )

        assertTrue(snapshot, snapshot.contains("speed=7.05"))
        assertFalse(snapshot, snapshot.contains("speed=***"))
        // The neighbouring fields are short and must keep their raw form.
        assertTrue(snapshot, snapshot.contains("totalDis=6168"))
        assertTrue(snapshot, snapshot.contains("totalTime=2609"))
        assertTrue(snapshot, snapshot.contains("error=-10000"))
    }

    private fun record(body: String, params: String, status: Int = 200): String {
        WireLog.record(
            endpoint = "saveRecord",
            queryNames = emptyList(),
            params = params,
            reply = ApiReply("saveRecord", status, body),
            elapsedMs = 12,
            debug = false,
        )
        return DiagnosticsStore.snapshot()
    }

    private companion object {
        private const val FAKE_UUID = "0f0f0f0f-1111-2222-3333-444455556666"

        private const val SUCCESS_ENVELOPE = """{"error":10000,"message":"成功","data":null}"""
        private const val UPLOAD_FAILURE =
            """{"error":-10000,"message":"成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传","data":null}"""

        private const val SAVE_PAYLOAD =
            """{"sportType":1,"totalDis":289,"totalTime":27,"uuid":"$FAKE_UUID","uid":987654}"""

        /** Mirrors the production allow-list; the order is what the digest preserves. */
        private val WHITELIST_KEYS = listOf(
            "sportType", "totalDis", "validDis", "totalTime", "validTime", "speed",
            "complete", "unCompleteReason", "selRunTime", "selDistance", "status", "errorCode",
            "calorie", "avgPower", "totalSteps", "avgStepFreq", "policy", "themeId", "goalId",
            "roomId", "selectedUnid", "useMobilityTools", "faceCheck", "totalAscent",
        )
    }
}
