package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A failed upload must say *what* failed, not just that something did.
 *
 * The 2026-10-31 field run ended on 「获取上传凭证失败」 and there was no way to tell a 500 from a
 * 403 from a dead connection, which are three different problems with three different responses.
 */
class UploadFailureMessageTest {

    @After
    fun clearTrace() = UploadTrace.clear()

    @Test
    fun aTicketHttpFailureCarriesItsStatusAndTheServersSentence() = runTest {
        val api = TicketApi(ticketStatus = 500, ticketBody = "boom")

        val ticket = HttpRunUploadGateway(api).fetchPutTicket("run_data/2026103119/uuid.json")

        assertEquals(null, ticket)
        val failure = UploadTrace.take(UploadTrace.STEP_TICKET)
        assertEquals(500, failure?.httpStatus)
        val message = RunUploadRepository(HappyGateway()).describeStep(
            RunUploadRepository.TICKET_MESSAGE,
            failure,
        )
        assertTrue(message, message.startsWith("获取上传凭证失败（HTTP 500"))
    }

    @Test
    fun theSentenceJoinsTheStatusAndTheServersOwnWordsExactlyOnce() {
        val repository = RunUploadRepository(HappyGateway())

        assertEquals(
            "轨迹上传失败（HTTP 403: AccessDenied）",
            repository.describeStep(
                RunUploadRepository.PUT_MESSAGE,
                UploadFailure(httpStatus = 403, serverMessage = "AccessDenied"),
            ),
        )
        // The gateway strips its `HTTP <code>: ` prefix before recording; a caller that passes the
        // whole line must still not print the status twice.
        assertEquals(
            "轨迹上传失败（HTTP 403: AccessDenied）",
            repository.describeStep(
                RunUploadRepository.PUT_MESSAGE,
                UploadFailure(httpStatus = 403, serverMessage = "HTTP 403: AccessDenied"),
            ),
        )
    }

    @Test
    fun aBusinessRefusalOnTheTicketKeepsTheServerSentence() = runTest {
        val api = TicketApi(ticketBody = """{"error":10021,"message":"配额已用完","data":null}""")

        HttpRunUploadGateway(api).fetchPutTicket("run_data/2026103119/uuid.json")

        val failure = UploadTrace.take(UploadTrace.STEP_TICKET)
        assertEquals(0, failure?.httpStatus)
        assertEquals(
            "获取上传凭证失败（配额已用完）",
            RunUploadRepository(HappyGateway()).describeStep(RunUploadRepository.TICKET_MESSAGE, failure),
        )
    }

    @Test
    fun anUnreadableSaveAnswerCarriesTheEnvelopeErrorNumber() = runTest {
        val api = TicketApi(saveBody = "<html>gateway error</html>")

        val result = HttpRunUploadGateway(api).saveRecord("{}")

        // Not an envelope: the status and the body are all there is, and both are reported.
        val reason = (result as SaveResult.Failed).reason
        assertTrue(reason, reason.contains("HTTP 200") || reason.contains("响应不是"))
    }

    @Test
    fun aSaveAnswerWithAnErrorEnvelopeYieldsItsNumber() {
        val gateway = HttpRunUploadGateway(TicketApi())

        val reason = gateway.parseFailureReason(
            raw = """{"error":10004,"message":"参数错误","data":null}""",
            fallback = null,
        )

        assertEquals("上传结果解析失败（error=10004）", reason)
    }

    @Test
    fun aStepWithNoRecordedReasonStaysThePlainLabel() {
        val repository = RunUploadRepository(HappyGateway())

        assertEquals("轨迹上传失败", repository.describeStep(RunUploadRepository.PUT_MESSAGE, null))
        assertEquals("轨迹上传失败", repository.describeStep("轨迹上传失败", UploadFailure()))
    }

    @Test
    fun aRefusalKeepsTheServersOwnSentence() = runTest {
        val repository = RunUploadRepository(
            HappyGateway(save = SaveResult.Refused(10021, "当前时间段不允许跑步")),
        )
        // The chain door answers a save refusal in the door's own shape; the mapping must pass
        // the server's own sentence through unaltered.
        repository.chainDoor = {
            """{"steps":[
                {"state":"accepted","result":{}},{"state":"accepted","result":{}},
                {"state":"accepted","result":{}},
                {"state":"stopped","result":{"error":10021,"message":"当前时间段不允许跑步"}}
            ],"packet":{"body":"{}","envelope":"{}","objectKey":"run_data/x/y.json","signature":"s"},
            "startMillis":0,"stopMillis":0}"""
        }

        val result = repository.upload(report())

        assertEquals("当前时间段不允许跑步", (result as UploadResult.Refused).message)
        assertFalse(result.message.contains("error="))
    }

    private fun report() = RunReport(
        bodyJson = "{}",
        envelopeJson = "{}",
        objectKey = "run_data/x/y.json",
        signFields = mapOf("uuid" to "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"),
        originalSign = "o",
        signature = "s",
        locJson = "[]",
        distanceMeters = 2_000.0,
        durationSeconds = 2_000,
        // The chain door reads the draft out of this document; a refusal test exercises the
        // mapping, so a minimal input document is enough to reach the door.
        reportInput = com.google.gson.JsonObject().apply {
            addProperty("uuid", "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f")
            addProperty("uid", 123456)
            addProperty("unid", 3001)
        },
    )

    /** Answers the OBS endpoints; everything else throws if touched. */
    private class TicketApi(
        private val ticketStatus: Int = 200,
        private val ticketBody: String = """{"error":10000,"data":null}""",
        private val saveBody: String = "{}",
    ) : FakeGateway() {
        override suspend fun obsTemporaryUrl(body: String): ApiReply =
            replyOf(ticketBody, status = ticketStatus)

        override suspend fun saveRunRecord(body: String): ApiReply = replyOf(saveBody)
    }

    private class HappyGateway(private val save: SaveResult = SaveResult.Accepted) : RunUploadGateway {
        override fun sessionDocumentFor(): String =
            """{"uid":123456,"token":"t0ken","unid":3001,"sid":0,"account":"13800000000",""" +
                """"device":["deviceName","model","systemVersion","deviceid","aid","vn","vc","pc","op"]}"""
        override suspend fun serverTimeMillis(): Long? = null
        override suspend fun fetchPutTicket(objectKey: String): ObsTicket =
            ObsTicket("https://obs.example/$objectKey", emptyMap())
        override suspend fun put(
            ticket: ObsTicket,
            body: String,
            onOutcome: ((ObsUpload.Outcome) -> Unit)?,
        ): Boolean {
            onOutcome?.invoke(ObsUpload.Outcome(status = 200, body = ""))
            return true
        }
        override suspend fun saveRecord(bodyJson: String): SaveResult = save
        override suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean = true
    }
}
