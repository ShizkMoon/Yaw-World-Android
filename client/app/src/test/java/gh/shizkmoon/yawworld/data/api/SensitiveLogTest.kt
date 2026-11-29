package gh.shizkmoon.yawworld.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveLogTest {
    @Test
    fun redactsSessionFieldsFromResponseBodies() {
        val body = """{"error":10000,"data":{"token":"secret-token","uid":42,"username":"student"}}"""

        val redacted = SensitiveLog.redactJson(body)

        assertFalse(redacted.contains("secret-token"))
        assertFalse(redacted.contains("\"student\""))
        assertFalse(redacted.contains(":42"))
        assertTrue(redacted.contains("\"error\":10000"))
    }

    @Test
    fun redactsAuthorizationAndTokenHeaders() {
        assertEquals("***", SensitiveLog.redactHeaderValue("Authorization", "Basic abc"))
        assertEquals("***", SensitiveLog.redactHeaderValue("token", "abc"))
        assertEquals("application/json", SensitiveLog.redactHeaderValue("Accept", "application/json"))
    }
}
