package com.campusrun.client.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real names and phone numbers must not reach logcat.
 *
 * The live acceptance run found `user/info`'s `name` (the student's real name) printed in the
 * clear, and the old key set covered neither it nor `teacherName`/`className`/`telephone`/
 * `psign`/`alias`. These tests pin both halves of the fix: the redaction table, and the
 * interceptor never logging a `data` body at all.
 */
class SensitiveKeysTest {
    @Test
    fun newlySensitiveKeysAreRedacted() {
        val body = """
            {"error":10000,"data":{
              "name":"张三","teacherName":"李老师","className":"体适8班",
              "telephone":"13800138000","psign":"跑就完了","alias":"小张",
              "studentNo":"20231234","username":"20231234"
            }}
        """.trimIndent()

        val redacted = SensitiveLog.redactJson(body)

        listOf("张三", "李老师", "体适8班", "13800138000", "跑就完了", "小张", "20231234").forEach {
            assertFalse("$it must be redacted", redacted.contains("\"$it\""))
        }
        assertEquals(8, Regex("\"\\*\\*\\*\"").findAll(redacted).count())
        assertTrue(redacted.contains("\"error\":10000"))
    }

    @Test
    fun newSensitiveKeysAreAlsoRedactedAsHeaders() {
        assertEquals("***", SensitiveLog.redactHeaderValue("telephone", "13800138000"))
        assertEquals("***", SensitiveLog.redactHeaderValue("teacherName", "李老师"))
        assertEquals("keep-me", SensitiveLog.redactHeaderValue("X-Trace", "keep-me"))
    }

    @Test
    fun bodyLogLineCarriesOnlyTheEnvelopeSummary() {
        val body = """{"error":10000,"message":"成功","data":{"name":"张三","telephone":"13800138000"}}"""

        val line = WireLogInterceptor.summary(code = 200, elapsedMs = 137, body = body)

        assertTrue(line, line.startsWith("← 200 137ms len="))
        assertTrue(line, line.contains("error=10000"))
        assertTrue(line, line.contains("message=成功"))
        assertFalse("the data payload must not be printed, even redacted", line.contains("13800138000"))
        assertFalse(line, line.contains("\"data\""))
        assertTrue("no field of the data object may leak", !line.contains("张三"))
    }

    @Test
    fun nonJsonBodyIsLoggedAsALengthOnly() {
        val line = WireLogInterceptor.summary(code = 502, elapsedMs = 12, body = "<html>bad gateway</html>")

        assertEquals("← 502 12ms len=${"<html>bad gateway</html>".length}", line)
    }

    @Test
    fun urlLogKeepsThePathAndParameterNamesButNotTheirValues() {
        val url = okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("run.example.test")
            .addPathSegments("api/v61101/campus/zonelist")
            .addQueryParameter("unid", "14865409")
            .build()

        val described = WireLogInterceptor.describeUrl(url)

        assertEquals("https://run.example.test/api/v61101/campus/zonelist?{unid}", described)
        assertFalse(described.contains("14865409"))
    }
}
