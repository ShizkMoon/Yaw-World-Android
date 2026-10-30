package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The upload sequence of one run, which is the order `OutdoorRunViewModel.startUpload` uses:
 * `gmttime` gate → OBS ticket → `PUT` envelope → `save/record`.
 *
 * - A successful `gmttime` whose device clock is off by 5 minutes or less blocks the run with
 *   `请修改为准确的北京时间后再上传` (`RunUploadHelper$OooO00o.onSuccess`). A failed call, or a null
 *   server time, proceeds.
 * - `10304` means the row is already on the server, so it counts as success.
 * - The exact sentence `验证签名失败` makes the client re-post `{uuid, originalSign}` once.
 *
 * The gateway is faked, so every assertion is about the wire sequence, not about internals.
 */
class RunUploadRepositoryTest {
    /** The device clock; the gateway reports a server time relative to it. */
    private val now = NOW
    private val start = now - 600_000L

    private val samples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
        TrackSample(GeoPoint(30.5, 114.4005, CoordinateSystem.GCJ02), now, 5f),
    )

    private fun input() = RunReportInput(
        uuid = UUID,
        uid = 123456,
        unid = 3001,
        startMillis = start,
        stopMillis = now,
        samples = samples,
        distanceMeters = 1_650.0,
        totalSteps = 2_100,
        selDistance = 1_500,
        policy = 1,
    )

    private fun repository(gateway: FakeGateway) =
        RunUploadRepository(gateway = gateway, clock = { now })

    @Test
    fun aClockOffByFiveMinutesOrLessBlocksTheUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 5 * 60_000L)

        val result = repository(gateway).upload(input())

        assertEquals("请修改为准确的北京时间后再上传", (result as UploadResult.Refused).message)
        assertEquals(listOf("time"), gateway.verbs())
    }

    @Test
    fun aClockFarAheadOfTheServerStillUploads() = runTest {
        // Counter-intuitive but literal: `toMinutes(50 min) = 50 > 5`, so the dex proceeds.
        val gateway = FakeGateway(serverClockSkewMillis = 50 * 60_000L)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun aFailingClockCallStillLetsTheRunUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun theHappyPathPutsTheEnvelopeThenSavesTheSignedBody() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 30 * 60_000L)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Uploaded)
        // The object is bucketed by the run's start hour, not by the upload time.
        assertEquals("run_data/${runHour()}/$UUID.json", gateway.objectKey)
        // The PUT body is the envelope: 11 keys, every value base64.
        assertEquals(11, JsonParser.parseString(gateway.putBody).asJsonObject.size())
        // The saved body carries the signatures it was hashed from.
        val body = JsonParser.parseString(gateway.saveBody).asJsonObject
        assertEquals(1, body.get("sportType").asInt)
        assertTrue(body.get("originalSign").asString.matches(HEX32))
        assertTrue(body.get("signature").asString.matches(HEX32))
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun error10304MeansTheRecordIsAlreadyThereAndCountsAsSuccess() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 30 * 60_000L, save = SaveResult.AlreadyRecorded)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Uploaded && result.duplicate)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun aSignatureRejectionResubmitsTheSignatureAndStops() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 30 * 60_000L, save = SaveResult.SignatureRejected)

        val result = repository(gateway).upload(input())

        assertEquals(listOf("time", "ticket", "put", "save", "resign"), gateway.verbs())
        val signature = JsonParser.parseString(gateway.saveBody).asJsonObject.get("signature").asString
        assertEquals(signature, gateway.resignSignature)
        assertEquals(SaveResult.SignatureRejected.MESSAGE, (result as UploadResult.Refused).message)
    }

    @Test
    fun aMissingObsTicketIsAFailureAndNeverTouchesTheRecordEndpoint() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 30 * 60_000L, ticketAvailable = false)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Failed)
        assertEquals(listOf("time", "ticket"), gateway.verbs())
    }

    @Test
    fun aFailedPutNeverPostsTheRecord() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 30 * 60_000L, putSucceeds = false)

        val result = repository(gateway).upload(input())

        assertTrue(result is UploadResult.Failed)
        assertEquals(listOf("time", "ticket", "put"), gateway.verbs())
    }

    @Test
    fun theRecordEndpointsOwnSentenceIsShownWhenItRefuses() = runTest {
        val gateway = FakeGateway(
            serverClockSkewMillis = 30 * 60_000L,
            save = SaveResult.Refused(code = 10021, message = "当前时间段不允许跑步"),
        )

        val result = repository(gateway).upload(input())

        assertEquals("当前时间段不允许跑步", (result as UploadResult.Refused).message)
    }

    private fun runHour(): String =
        java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHH")
            .withZone(java.time.ZoneId.of("Asia/Shanghai"))
            .format(java.time.Instant.ofEpochMilli(start))

    private class FakeGateway(
        /** `null` = the gmttime request failed; otherwise the server's clock minus ours. */
        private val serverClockSkewMillis: Long?,
        private val save: SaveResult = SaveResult.Accepted,
        private val ticketAvailable: Boolean = true,
        private val putSucceeds: Boolean = true,
    ) : RunUploadGateway {
        val calls = mutableListOf<String>()
        var objectKey: String? = null
        var putBody: String = ""
        var saveBody: String = ""
        var resignSignature: String? = null

        fun verbs(): List<String> = calls.map { it.substringBefore(':') }

        override suspend fun serverTimeMillis(): Long? {
            calls += "time"
            return serverClockSkewMillis?.let { NOW + it }
        }

        override suspend fun fetchPutTicket(objectKey: String): ObsTicket? {
            calls += "ticket:$objectKey"
            this.objectKey = objectKey
            return if (ticketAvailable) ObsTicket("https://obs.example/$objectKey", emptyMap()) else null
        }

        override suspend fun put(ticket: ObsTicket, body: String): Boolean {
            calls += "put"
            putBody = body
            return putSucceeds
        }

        override suspend fun saveRecord(bodyJson: String): SaveResult {
            calls += "save"
            saveBody = bodyJson
            return save
        }

        override suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean {
            calls += "resign:$uuid"
            resignSignature = originalSign
            return true
        }
    }

    private companion object {
        const val NOW = 1_792_000_000_000L
        const val UUID = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"
        val HEX32 = Regex("[0-9a-f]{32}")
    }
}
