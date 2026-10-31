package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsStore
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
 * `debug = false` is what this test drives — the interceptor must not touch `android.util.Log`
 * there (a JVM unit test's `Log` is a stub), which is exactly the release code path.
 */
class WireLogInterceptorTest {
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
        callThrough(
            body = """{"error":10021,"message":"当前时间段不允许跑步","data":{"secret":"do-not-log"}}""",
            url = "https://api.example.com/api/v70260/runnings/save/record?uid=42&unid=3001",
        )

        val snapshot = DiagnosticsStore.snapshot()
        assertTrue(snapshot, snapshot.contains("← 200"))
        // The endpoint is part of the summary, or a 404 on `obs/temporary/url` and one on
        // `gmttime` read identically in the exported file.
        assertTrue(snapshot, snapshot.contains("/api/v70260/runnings/save/record"))
        assertTrue(snapshot, snapshot.contains("error=10021"))
        assertTrue(snapshot, snapshot.contains("message=当前时间段不允许跑步"))
        // The payload never leaves the response: neither the data value nor the body itself.
        assertFalse(snapshot, snapshot.contains("do-not-log"))
        assertFalse(snapshot, snapshot.contains("\"data\""))
        // Query values are identifiers and stay out. Only the *names* may appear, and only in the
        // endpoint prefix; a release build has no request line at all.
        assertFalse("request values must not be recorded", snapshot.contains("uid=42"))
        assertFalse("request query values must not be recorded", snapshot.contains("unid=3001"))
    }

    @Test
    fun anErrorStatusIsRecordedWithItsCode() {
        callThrough(status = 502, body = "bad gateway")

        val snapshot = DiagnosticsStore.snapshot()
        assertTrue(snapshot, snapshot.contains("← 502"))
        // Not a JSON envelope, so there is nothing to summarise — and nothing to leak either.
        assertFalse(snapshot, snapshot.contains("bad gateway"))
    }

    @Test
    fun theSummaryNeverGrowsIntoAWholeRecord() {
        val long = "x".repeat(5_000)
        val summary = WireLogInterceptor.summary(200, 12, """{"error":10000,"message":"$long"}""")

        assertTrue(summary.contains("len=${"""{"error":10000,"message":"$long"}""".length}"))
        assertTrue("message must be capped: ${summary.length}", summary.length < 200)
    }

    @Test
    fun describeUrlKeepsThePathAndOnlyTheParameterNames() {
        val url = "https://api.example.com/api/v3/getserver/gmttime?uid=42&ts=1".toHttpUrl()

        assertEquals(
            "https://api.example.com/api/v3/getserver/gmttime?{ts,uid}",
            WireLogInterceptor.describeUrl(url),
        )
    }

    @Test
    fun anEmptyBodyIsSummarisedWithoutAnEnvelope() {
        assertEquals("← 204 7ms len=0", WireLogInterceptor.summary(204, 7, ""))
    }

    private fun callThrough(body: String, status: Int = 200, url: String = "https://api.example.com/x") {
        val synthetic = okhttp3.Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(if (status == 200) "OK" else "Bad Gateway")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(WireLogInterceptor(debug = false))
            .addInterceptor(synthetic)
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().close()
    }
}
