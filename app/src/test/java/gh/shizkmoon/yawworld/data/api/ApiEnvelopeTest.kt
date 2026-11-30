package gh.shizkmoon.yawworld.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiEnvelopeTest {
    @Test
    fun plainBasicBeanIsRead() {
        val envelope = ApiEnvelopes.read(
            reply("""{"error":0,"message":"ok","data":{"token":"t","uid":7}}"""),
        )

        assertEquals(0, envelope.code)
        assertEquals("t", (envelope.data as com.google.gson.JsonObject).get("token").asString)
    }

    @Test
    fun officialSuccessCodeIsAccepted() {
        val envelope = ApiEnvelopes.read(
            reply("""{"error":10000,"message":"成功","data":{"token":"t","uid":7}}"""),
        )

        assertEquals(10000, envelope.code)
        assertEquals("成功", envelope.message)
    }

    @Test
    fun businessErrorKeepsCodeAndMessage() {
        val error = runCatching {
            ApiEnvelopes.read(reply("""{"error":11101,"message":"没有课程","data":null}"""))
        }.exceptionOrNull() as ApiException

        assertEquals(11101, error.code)
        assertEquals("没有课程", error.message)
    }

    /** A non-2xx status is the HTTP layer's failure; the body is quoted, never decoded. */
    @Test
    fun aNonSuccessStatusIsAnHttpFailure() {
        val error = runCatching {
            ApiEnvelopes.read(reply("<html>bad gateway</html>", status = 502))
        }.exceptionOrNull() as ApiException

        assertEquals(502, error.code)
        assertEquals("HTTP 502: <html>bad gateway</html>", error.message)
        assertFalse(error.needsDecryption)
    }

    @Test
    fun anEmptyBodyIsNotAnEmptyEnvelope() {
        val error = runCatching { ApiEnvelopes.read(reply("")) }.exceptionOrNull() as ApiException

        assertEquals("服务器返回了空响应", error.message)
        assertFalse(error.needsDecryption)
    }

    @Test
    fun encryptedLookingBodyIsMarkedNeedsDecryption() {
        val error = runCatching {
            ApiEnvelopes.read(reply(""""U2FsdGVkX1+encrypted-looking-payload""""))
        }.exceptionOrNull() as ApiException

        assertTrue(error.needsDecryption)
    }

    @Test
    fun unknownRootShapeIsNotTreatedAsSuccess() {
        val error = runCatching {
            ApiEnvelopes.read(reply("""{"cipher":"abc","iv":"def"}"""))
        }.exceptionOrNull() as ApiException

        assertTrue(error.needsDecryption)
    }

    @Test
    fun loginGateErrorsStillThrowWithServerMessages() {
        val failures = listOf(
            10003 to "验证失败",
            11307 to "请求参数和期望请求参数不一致，参数不正确",
        )

        failures.forEach { (code, message) ->
            val error = runCatching {
                ApiEnvelopes.read(reply("""{"error":$code,"message":"$message","data":null}"""))
            }.exceptionOrNull() as ApiException

            assertEquals(code, error.code)
            assertEquals(message, error.message)
        }
    }

    private fun reply(body: String, status: Int = 200) = ApiReply("test", status, body)
}
