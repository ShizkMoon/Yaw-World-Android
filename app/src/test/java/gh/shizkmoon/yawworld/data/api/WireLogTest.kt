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
 * The release channel: a build with `BuildConfig.DEBUG == false` still records the *shape* of every
 * exchange, and never the payload.
 *
 * `debug = false` is the release code path: `WireLog.record` must not touch `android.util.Log`
 * there (a JVM unit test's `Log` is a stub).
 */
class WireLogTest {
    private lateinit var directory: File

    @Before
    fun setUp() {
        DiagnosticsStore.clearForTests()
        directory = java.nio.file.Files.createTempDirectory("wirelog-test").toFile()
        DiagnosticsStore.install(directory) { 1_792_000_000_000L }
    }

    @After
    fun tearDown() {
        DiagnosticsStore.clearForTests()
        directory.deleteRecursively()
    }

    @Test
    fun aReleaseBuildStillRecordsTheResponseSummary() {
        record(
            endpoint = "saveRecord",
            body = """{"error":10021,"message":"当前时间段不允许跑步","data":{"secret":"do-not-log"}}""",
            params = """{"sportType":1,"uuid":"0f0f0f0f-1111-2222-3333-444455556666"}""",
        )

        val snapshot = DiagnosticsStore.snapshot()
        assertTrue(snapshot, snapshot.contains("← 200"))
        // The endpoint is part of the summary, or a 404 on `obsTemporaryUrl` and one on
        // `serverTime` read identically in the exported file.
        assertTrue(snapshot, snapshot.contains("saveRecord"))
        assertTrue(snapshot, snapshot.contains("error=10021"))
        assertTrue(snapshot, snapshot.contains("message=当前时间段不允许跑步"))
        // The payload never leaves the response: neither the data value nor the body itself.
        assertFalse(snapshot, snapshot.contains("do-not-log"))
        assertFalse(snapshot, snapshot.contains("\"data\""))
        // A rejected call also gets the allow-listed digest, and nothing outside that list.
        assertTrue(snapshot, snapshot.contains("req=sportType=1"))
        assertFalse(snapshot, snapshot.contains("0f0f0f0f"))
    }

    @Test
    fun aGetWritesOnlyTheResponseLine() {
        // No body, so nothing to digest: the failure still costs one line, not two.
        record(endpoint = "zonelist", queryNames = listOf("unid"), body = """{"error":10700,"message":"无"}""")

        val snapshot = DiagnosticsStore.snapshot()
        assertEquals(snapshot, 1L, snapshot.lines().count { it.isNotBlank() }.toLong())
        assertTrue(snapshot, snapshot.contains("zonelist{unid}"))
        assertFalse(snapshot, snapshot.contains("req="))
    }

    @Test
    fun anErrorStatusIsRecordedWithItsCode() {
        record(endpoint = "gmttime", body = "bad gateway", status = 502)

        val snapshot = DiagnosticsStore.snapshot()
        assertTrue(snapshot, snapshot.contains("← 502"))
        // Not a JSON envelope, so there is nothing to summarise — and nothing to leak either.
        assertFalse(snapshot, snapshot.contains("bad gateway"))
    }

    @Test
    fun theSummaryNeverGrowsIntoAWholeRecord() {
        val long = "x".repeat(5_000)
        val summary = WireLog.summary(200, 12, """{"error":10000,"message":"$long"}""")

        assertTrue(summary.contains("len=${"""{"error":10000,"message":"$long"}""".length}"))
        assertTrue("message must be capped: ${summary.length}", summary.length < 200)
    }

    @Test
    fun describeKeepsTheRowAndOnlyTheParameterNames() {
        assertEquals("gmttime", WireLog.describe("gmttime", emptyList()))
        assertEquals("gmttime{ts,uid}", WireLog.describe("gmttime", listOf("uid", "ts")))
    }

    @Test
    fun anEmptyBodyIsSummarisedWithoutAnEnvelope() {
        assertEquals("← 204 7ms len=0", WireLog.summary(204, 7, ""))
    }

    private fun record(
        endpoint: String,
        queryNames: List<String> = emptyList(),
        body: String,
        status: Int = 200,
        params: String = "",
    ) {
        WireLog.record(
            endpoint = endpoint,
            queryNames = queryNames,
            params = params,
            reply = ApiReply(endpoint, status, body),
            elapsedMs = 12,
            debug = false,
        )
    }
}
