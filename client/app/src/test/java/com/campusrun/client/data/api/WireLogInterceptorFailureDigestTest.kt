package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsStore
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The failure-only request digest on [WireLogInterceptor].
 *
 * A rejected `save/record` is the one exchange worth explaining after the fact: the response line
 * says *that* it failed, and the digest says *what numbers the server saw* without turning the
 * export into a copy of the packet. These tests pin both halves of that contract — the allow-listed
 * fields that must appear, the identifiers that must not, the one-line budget a success keeps, and
 * the fact that the body is still forwarded byte for byte after being buffered.
 */
class WireLogInterceptorFailureDigestTest {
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
        val snapshot = callThrough(
            body = UPLOAD_FAILURE,
            request = Request.Builder()
                .url(SAVE_RECORD)
                .post(SAVE_PAYLOAD.toRequestBody(jsonMedia))
                .build(),
        )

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
        val snapshot = callThrough(
            body = SUCCESS_ENVELOPE,
            request = Request.Builder()
                .url(SAVE_RECORD)
                .post(SAVE_PAYLOAD.toRequestBody(jsonMedia))
                .build(),
        )

        assertEquals(snapshot, 1L, snapshot.lines().count { it.isNotBlank() }.toLong())
        assertFalse(snapshot, snapshot.contains("req="))
    }

    @Test
    fun theForwardedJsonBodyIsByteForByteTheOriginal() {
        val json = """{"sportType":1,"totalDis":289,"remark":"夜间跑步"}"""
        val forwarded = AtomicReference<String?>(null)
        // Sits *after* the wire interceptor, so it sees the request that was actually rebuilt from
        // the buffered bytes — the one that would have gone to the server.
        val inspector = Interceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            forwarded.set(buffer.readUtf8())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(SUCCESS_ENVELOPE.toResponseBody(jsonMedia))
                .build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(WireLogInterceptor(debug = false))
            .addInterceptor(inspector)
            .build()

        client.newCall(
            Request.Builder()
                .url(SAVE_RECORD)
                .post(json.toRequestBody(jsonMedia))
                .build(),
        ).execute().close()

        val actual = forwarded.get()
        assertNotNull(actual)
        assertEquals("forwarded body must be the original bytes", json, actual)
    }

    @Test
    fun getAndFormRequestsAreNotCaptured() {
        // A GET has no body to digest by construction.
        val getSnapshot = callThrough(
            body = UPLOAD_FAILURE,
            request = Request.Builder().url("$SAVE_RECORD?uid=42&unid=3001").build(),
        )
        assertEquals(getSnapshot, 1L, getSnapshot.lines().count { it.isNotBlank() }.toLong())
        assertFalse(getSnapshot, getSnapshot.contains("req="))

        DiagnosticsStore.clearForTests()

        // A urlencoded POST carries a body, but it is not JSON and is never read.
        val formSnapshot = callThrough(
            body = UPLOAD_FAILURE,
            request = Request.Builder()
                .url(SAVE_RECORD)
                .post(
                    "sportType=1&totalDis=289"
                        .toRequestBody("application/x-www-form-urlencoded".toMediaType()),
                )
                .build(),
        )
        assertEquals(formSnapshot, 1L, formSnapshot.lines().count { it.isNotBlank() }.toLong())
        assertFalse(formSnapshot, formSnapshot.contains("req="))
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
        val snapshot = callThrough(
            body = """{"error":-10000,"message":"$message","data":null}""",
            request = Request.Builder()
                .url(SAVE_RECORD)
                .post(longBody.toRequestBody(jsonMedia))
                .build(),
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
        assertEquals("unparseable", WireLogInterceptor.requestDigest("not json"))
        assertEquals("none", WireLogInterceptor.requestDigest("""{"foo":1}"""))
    }

    @Test
    fun requestDigestRendersSpeedInMinutesPerKilometre() {
        // The packet's `speed` is `round2(pace) * 1000`, and a real 6168 m / 2609 s run produces
        // 7050 — the same 7.05 min/km the read side returns. The digest shows that pace.
        assertEquals("speed=7.05", WireLogInterceptor.requestDigest("""{"speed":7050}"""))
        assertEquals("speed=0.00", WireLogInterceptor.requestDigest("""{"speed":0}"""))
    }

    @Test
    fun aFailedUploadKeepsTheSpeedFieldInsteadOfLettingTheDigitMaskEraseIt() {
        val snapshot = callThrough(
            body = UPLOAD_FAILURE,
            request = Request.Builder()
                .url(SAVE_RECORD)
                .post(
                    """{"sportType":1,"totalDis":6168,"totalTime":2609,"speed":7050}"""
                        .toRequestBody(jsonMedia),
                )
                .build(),
        )

        assertTrue(snapshot, snapshot.contains("speed=7.05"))
        assertFalse(snapshot, snapshot.contains("speed=***"))
        // The neighbouring fields are short and must keep their raw form.
        assertTrue(snapshot, snapshot.contains("totalDis=6168"))
        assertTrue(snapshot, snapshot.contains("totalTime=2609"))
        assertTrue(snapshot, snapshot.contains("error=-10000"))
    }

    private fun callThrough(
        body: String,
        status: Int = 200,
        request: Request = Request.Builder().url(DEFAULT_URL).build(),
    ): String {
        val synthetic = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(if (status == 200) "OK" else "Bad Gateway")
                .body(body.toResponseBody(jsonMedia))
                .build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(WireLogInterceptor(debug = false))
            .addInterceptor(synthetic)
            .build()
        client.newCall(request).execute().close()
        return DiagnosticsStore.snapshot()
    }

    private companion object {
        private const val DEFAULT_URL = "https://api.example.com/x"
        private const val SAVE_RECORD = "https://api.example.com/api/v70260/runnings/save/record"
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

    private val jsonMedia = "application/json".toMediaType()
}
