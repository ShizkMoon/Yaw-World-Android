package com.campusrun.client.data.run.upload

import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.teacher.FakeSportsWorldApi
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * The gateway's only judgements: what `save/record`'s answer means, and how `data` of the two
 * odd-shaped endpoints is read.
 *
 * The `save/record` answers below are the two failure envelopes the dex treats as control flow —
 * `10304` (`RunUploadHelper$OooO0O0.onError`) and the verbatim `验证签名失败`
 * (`BaseRunPImpl.onError`) — plus a plain business refusal, which must stay distinguishable.
 */
class HttpRunUploadGatewayTest {

    private fun gateway(api: SportsWorldApi) = HttpRunUploadGateway(api)

    @Test
    fun theDuplicateCodeIsItsOwnOutcome() = runTest {
        val api = ScriptedApi(save = """{"error":10304,"message":"记录已存在","data":null}""")

        assertEquals(SaveResult.AlreadyRecorded, gateway(api).saveRecord("{}"))
    }

    @Test
    fun theSignatureSentenceIsMatchedVerbatimAndNotByPrefix() = runTest {
        val exact = ScriptedApi(save = """{"error":10001,"message":"验证签名失败","data":null}""")
        val loosely = ScriptedApi(save = """{"error":10001,"message":"验证签名失败，请重试","data":null}""")

        assertEquals(SaveResult.SignatureRejected, gateway(exact).saveRecord("{}"))
        assertEquals(
            SaveResult.Refused(10001, "验证签名失败，请重试"),
            gateway(loosely).saveRecord("{}"),
        )
    }

    @Test
    fun aBusinessRefusalKeepsTheServersOwnSentence() = runTest {
        val api = ScriptedApi(save = """{"error":10021,"message":"当前时间段不允许跑步","data":null}""")

        assertEquals(SaveResult.Refused(10021, "当前时间段不允许跑步"), gateway(api).saveRecord("{}"))
    }

    @Test
    fun anHttpFailureIsAFailedSaveNotARefusal() = runTest {
        val api = ScriptedApi(saveStatus = 502, save = "bad gateway")

        assertTrue(gateway(api).saveRecord("{}") is SaveResult.Failed)
    }

    @Test
    fun theClockIsReadFromDataAndAMissingValueIsNull() = runTest {
        assertEquals(1_792_000_000_000L, gateway(ScriptedApi(time = """{"error":10000,"data":1792000000000}""")).serverTimeMillis())
        assertNull(gateway(ScriptedApi(time = """{"error":10000,"data":null}""")).serverTimeMillis())
        assertNull(gateway(ScriptedApi(timeStatus = 500, time = "oops")).serverTimeMillis())
    }

    @Test
    fun theTicketRequestCarriesTheFourFieldsTheDexSends() = runTest {
        // The Java contract is `BasicBean<String>`, so the object arrives JSON-encoded inside a string.
        val ticketJson = """{"signedUrl":"https://obs/x?S=1","actualSignedRequestHeaders":{"Content-Type":"text/plain"}}"""
        val api = ScriptedApi(ticket = JsonObject().apply {
            addProperty("error", 10000)
            addProperty("data", ticketJson)
        }.toString())

        val ticket = gateway(api).fetchPutTicket("run_data/2025103010/uuid.json")

        val sent = JsonParser.parseString(api.lastObsBody).asJsonObject
        assertEquals("iydsj-hbase-hot", sent.get("bucketName").asString)
        assertEquals("run_data/2025103010/uuid.json", sent.get("objectKey").asString)
        assertEquals("Put", sent.get("method").asString)
        assertEquals("text/plain", sent.get("contentType").asString)
        assertEquals("https://obs/x?S=1", ticket!!.signedUrl)
    }

    @Test
    fun theResignBodyIsUuidPlusOriginalSign() = runTest {
        val api = ScriptedApi(resign = """{"error":10000,"data":"ok"}""")

        assertTrue(gateway(api).submitOriginalSign("uuid-1", "abc123"))

        val sent = JsonParser.parseString(api.lastResignBody).asJsonObject
        assertEquals(2, sent.size())
        assertEquals("uuid-1", sent.get("uuid").asString)
        assertEquals("abc123", sent.get("originalSign").asString)
    }

    private class ScriptedApi(
        private val time: String = "{}",
        private val timeStatus: Int = 200,
        private val ticket: String = "{}",
        private val save: String = "{}",
        private val saveStatus: Int = 200,
        private val resign: String = "{}",
    ) : SportsWorldApi by FakeSportsWorldApi() {
        var lastObsBody: String = ""
        var lastResignBody: String = ""

        override suspend fun serverTime(): Response<ResponseBody> =
            if (timeStatus == 200) Response.success(time.toResponseBody(JSON_TYPE))
            else Response.error(timeStatus, time.toResponseBody("text/plain".toMediaType()))

        override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> {
            lastObsBody = body.utf8()
            return Response.success(ticket.toResponseBody(JSON_TYPE))
        }

        override suspend fun saveRunRecord(body: RequestBody): Response<ResponseBody> =
            if (saveStatus == 200) Response.success(save.toResponseBody(JSON_TYPE))
            else Response.error(saveStatus, save.toResponseBody("text/plain".toMediaType()))

        override suspend fun uploadOriginalSign(body: RequestBody): Response<ResponseBody> {
            lastResignBody = body.utf8()
            return Response.success(resign.toResponseBody(JSON_TYPE))
        }
    }
}

/** Reads a Retrofit request body without consuming it for the assertions. */
private val JSON_TYPE = "application/json;charset=utf-8".toMediaType()

private fun RequestBody.utf8(): String = runCatching {
    val buffer = okio.Buffer()
    writeTo(buffer)
    buffer.readUtf8()
}.getOrDefault("")
