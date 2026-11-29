package gh.shizkmoon.yawworld.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeeTestPayloadTest {
    private val valid = """
        {"lot_number":"4c1f0e6b9a","captcha_output":"abc123","pass_token":"token-xyz","gen_time":"1720000000"}
    """.trimIndent()

    @Test
    fun `parses the four fields the login request needs`() {
        val challenge = GeeTestPayload.parse(valid).getOrThrow()
        assertEquals("4c1f0e6b9a", challenge.lotNumber)
        assertEquals("abc123", challenge.captchaOutput)
        assertEquals("token-xyz", challenge.passToken)
        assertEquals("1720000000", challenge.genTime)
    }

    @Test
    fun `ignores extra fields the SDK adds`() {
        val raw = """
            {"lot_number":"l","captcha_output":"c","pass_token":"p","gen_time":"1","gee_guard":{"x":1}}
        """.trimIndent()
        val challenge = GeeTestPayload.parse(raw).getOrThrow()
        assertEquals("l", challenge.lotNumber)
    }

    @Test
    fun `rejects each missing field by name`() {
        listOf("lot_number", "captcha_output", "pass_token", "gen_time").forEach { missing ->
            val raw = """{"lot_number":"l","captcha_output":"c","pass_token":"p","gen_time":"1"}"""
            val stripped = raw.replace("\"$missing\":\"", "\"$missing\":\"\"")
            val result = GeeTestPayload.parse(stripped)
            assertTrue("blank $missing must fail", result.isFailure)
            assertTrue(
                "message must name $missing: ${result.exceptionOrNull()?.message}",
                result.exceptionOrNull()?.message?.contains(missing) == true,
            )
        }
    }

    @Test
    fun `rejects the sdk error object`() {
        val result = GeeTestPayload.parse("""{"error":"验证码加载失败"}""")
        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects malformed json`() {
        assertFalse(GeeTestPayload.parse("{not json").isSuccess)
    }
}
