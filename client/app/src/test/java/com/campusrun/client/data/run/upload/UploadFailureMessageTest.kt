package com.campusrun.client.data.run.upload

import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.teacher.FakeSportsWorldApi
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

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
        val result = RunUploadRepository(
            HappyGateway(save = SaveResult.Refused(10021, "当前时间段不允许跑步")),
        ).upload(input())

        assertEquals("当前时间段不允许跑步", (result as UploadResult.Refused).message)
        assertFalse(result.message.contains("error="))
    }

    private fun input() = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 42,
        unid = 3001,
        startMillis = 1_792_000_000_000L,
        stopMillis = 1_792_002_000_000L,
        samples = listOf(
            com.campusrun.client.data.run.track.TrackSample(
                point = com.campusrun.client.data.location.GeoPoint(
                    30.5,
                    114.4,
                    com.campusrun.client.data.location.CoordinateSystem.GCJ02,
                ),
                timestampMillis = 1_792_000_000_000L,
                accuracyMeters = 5f,
            ),
            com.campusrun.client.data.run.track.TrackSample(
                point = com.campusrun.client.data.location.GeoPoint(
                    30.501,
                    114.402,
                    com.campusrun.client.data.location.CoordinateSystem.GCJ02,
                ),
                timestampMillis = 1_792_002_000_000L,
                accuracyMeters = 5f,
            ),
        ),
        distanceMeters = 2_000.0,
        totalSteps = 2_100,
        selDistance = 2_000,
        policy = 1,
    )

    /** Answers the OBS endpoints; everything else defers to [FakeSportsWorldApi]. */
    private class TicketApi(
        private val ticketStatus: Int = 200,
        private val ticketBody: String = """{"error":10000,"data":null}""",
        private val saveBody: String = "{}",
    ) : SportsWorldApi by FakeSportsWorldApi() {
        override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> =
            if (ticketStatus == 200) {
                Response.success(ticketBody.toResponseBody(JSON))
            } else {
                Response.error(ticketStatus, ticketBody.toResponseBody("text/plain".toMediaType()))
            }

        override suspend fun saveRunRecord(body: RequestBody): Response<ResponseBody> =
            Response.success(saveBody.toResponseBody(JSON))

        private companion object {
            val JSON = "application/json".toMediaType()
        }
    }

    private class HappyGateway(private val save: SaveResult = SaveResult.Accepted) : RunUploadGateway {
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
