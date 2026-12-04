package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.ObsReply
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ObsClient$putObst$2` as the app sees it: the ticket goes to core untouched, and every ending is
 * an [ObsUpload.Outcome] rather than an exception.
 *
 * The request itself (a bare `PUT`, `followRedirects(false)`, headers replaced not appended, the
 * body as `text/plain`, `2xx` as the only success) is core's `campus_obs_put` over `put_bytes`, and
 * `yaw-world-protocol/src/ffi.rs`'s `transport_tests` pin it against a recording client. What is left on this
 * side is the hand-off and the mapping, which is what these tests cover.
 */
class ObsUploadTest {
    private val ticket = ObsTicket(
        signedUrl = "https://obs.example/upload/run_data%2F2025103010%2Fuuid.json?X-Obs-Date=1",
        headers = mapOf(
            "X-Amz-Content-SHA256" to "UNSIGNED-PAYLOAD",
            "Authorization" to "OBS AK:signature",
            "Content-Type" to "text/plain",
        ),
    )

    @Test
    fun theTicketReachesCoreVerbatim() = runTest {
        val body = """{"rrid":"MA=="}"""
        val api = PutApi(ObsReply(status = 200, body = "", location = null, failure = null))

        val outcome = ObsUpload.put(api, ticket, body)

        assertTrue(outcome.isSuccess)
        assertEquals(200, outcome.status)
        assertEquals(ticket.signedUrl, api.url)
        assertEquals(ticket.headers, api.headers)
        assertEquals(body, api.body)
    }

    @Test
    fun aForbiddenAnswerIsAFailureCarryingTheServersText() = runTest {
        val api = PutApi(
            ObsReply(status = 403, body = "<Error><Code>SignatureDoesNotMatch</Code></Error>", location = null, failure = null),
        )

        val outcome = ObsUpload.put(api, ticket, "{}")

        assertFalse(outcome.isSuccess)
        assertEquals(403, outcome.status)
        assertTrue(outcome.body.contains("SignatureDoesNotMatch"))
        assertNull(outcome.failure)
    }

    /** `followRedirects(false)`: the signed location is reported, never fetched. */
    @Test
    fun aRedirectIsReportedWithItsLocationInsteadOfFollowed() = runTest {
        val api = PutApi(
            ObsReply(status = 307, body = "", location = "http://127.0.0.1:1/elsewhere", failure = null),
        )

        val outcome = ObsUpload.put(api, ticket, "{}")

        assertFalse(outcome.isSuccess)
        assertEquals(307, outcome.status)
        assertEquals("http://127.0.0.1:1/elsewhere", outcome.location)
    }

    @Test
    fun aTransportFailureIsStatusZeroWithItsSentence() = runTest {
        val api = PutApi(error = IOException("connection reset"))

        val outcome = ObsUpload.put(api, ticket, "{}")

        assertFalse(outcome.isSuccess)
        assertEquals(0, outcome.status)
        assertEquals("connection reset", outcome.failure)
    }

    @Test
    fun theOutcomeHookFiresOnceForEveryEnding() = runTest {
        val seen = mutableListOf<ObsUpload.Outcome>()

        ObsUpload.put(PutApi(ObsReply(200, "", null, null)), ticket, "{}") { seen += it }
        ObsUpload.put(PutApi(ObsReply(403, "x", null, null)), ticket, "{}") { seen += it }
        ObsUpload.put(PutApi(error = IOException("timeout")), ticket, "{}") { seen += it }

        assertEquals(3, seen.size)
        assertEquals(listOf(200, 403, 0), seen.map { it.status })
    }

    private class PutApi(
        private val reply: ObsReply? = null,
        private val error: Exception? = null,
    ) : FakeGateway() {
        var url: String? = null
        var headers: Map<String, String>? = null
        var body: String? = null

        override suspend fun obsPut(url: String, headers: Map<String, String>, body: String): ObsReply {
            this.url = url
            this.headers = headers
            this.body = body
            error?.let { throw it }
            return reply!!
        }
    }
}
