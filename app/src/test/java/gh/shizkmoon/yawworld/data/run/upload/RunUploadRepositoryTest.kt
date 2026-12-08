package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.diagnostics.LogCollector
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The upload sequence of one run, which is the order `OutdoorRunViewModel.startUpload` uses:
 * `gmttime` gate → OBS ticket → `PUT` envelope → `save/record`.
 *
 * - A successful `gmttime` whose device clock is off by more than 5 minutes blocks the run with
 *   `请修改为准确的北京时间后再上传` (`.agents/knowledge/run-session-contract.md` §6.1). Exactly 5 minutes, a failed call, or a null
 *   server time proceeds.
 * - `10304` means the row is already on the server, so it counts as success.
 * - The exact sentence `验证签名失败` makes the client re-post `{uuid, originalSign}` once.
 *
 * The gateway is faked, so every assertion is about the wire sequence, not about internals.
 */
class RunUploadRepositoryTest {
    /** The device clock; the gateway reports a server time relative to it. */
    private val now = NOW
    private val start = now - 600_000L

    /** Where the trace lines land. The store is the export's ring; it must start empty per test. */
    private lateinit var storeDirectory: File

    @Before
    fun setUp() {
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        storeDirectory = kotlin.io.path.createTempDirectory("upload-trace-test").toFile()
        DiagnosticsStore.install(storeDirectory) { NOW }
    }

    @After
    fun tearDown() {
        LogCollector.resetForTests()
        DiagnosticsStore.clearForTests()
        storeDirectory.deleteRecursively()
    }

    private val samples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
        TrackSample(GeoPoint(30.5, 114.4005, CoordinateSystem.GCJ02), now, 5f),
    )

    /** 存档走门建包（真桌面 DLL）；十七个用例都吃同一份 [SavedRunPackets.SavedPacket]。 */

    private fun report(
        complete: Boolean = true,
        unCompleteReason: Int = 0,
        selRunTime: Int = 0,
    ): SavedRunPackets.SavedPacket = SavedRunPackets.build(
        run = SavedRun(
            id = "repo-run",
            startedAt = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(start), java.time.ZoneId.systemDefault()),
            endedAt = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), java.time.ZoneId.systemDefault()),
            startedAtEpochMillis = start,
            calibratedStartEpochMillis = start,
            stoppedAtEpochMillis = now,
            durationMillis = 600_000L,
            distanceMeters = 1_650,
            checkpointsPassed = 1,
            checkpointsTotal = 2,
            coachName = "",
            zoneName = "",
            samples = samples,
            stepsPerTenSec = emptyList(),
            speedPerTenSec = emptyList(),
            totalSteps = 2_100,
            unid = 3001,
            ownerUid = 123456,
            fivePoints = emptyList(),
            geoFencesJson = "",
            runAreaId = 0,
            complete = complete,
            unCompleteReason = unCompleteReason,
            upload = gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot(
                uuid = UUID,
                state = gh.shizkmoon.yawworld.data.run.track.UploadState.PENDING,
                startedAtEpochMillis = start,
                stoppedAtEpochMillis = now,
                selDistance = 1_500,
                policy = 1,
                selRunTime = selRunTime,
            ),
        ),
        context = UploadContext(uid = 123456, unid = 3001, selDistance = 1_500, policy = 1, selMinRunTimeSeconds = selRunTime),
        rrid = RunUploadRepository.PRE_UPLOAD_RRID,
        uuid = UUID,
        nowMillis = now,
    )!!

    private fun repository(gateway: FakeGateway) =
        RunUploadRepository(gateway = gateway, clock = { now })

    @Test
    fun aClockOffByExactlyFiveMinutesStillUploads() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 5 * 60_000L)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun aClockMoreThanFiveMinutesOffBlocksTheUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 5 * 60_000L + 1L)

        val result = repository(gateway).upload(report().report)

        assertEquals("请修改为准确的北京时间后再上传", (result as UploadResult.Refused).message)
        assertEquals(listOf("time"), gateway.verbs())
    }

    @Test
    fun aFailingClockCallStillLetsTheRunUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun theHappyPathPutsTheEnvelopeThenSavesTheSignedBody() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Uploaded)
        // The object is bucketed by the run's start hour, not by the upload time.
        assertEquals("run_data/${runHour()}/$UUID.json", gateway.objectKey)
        // The PUT body is the envelope: 10 keys (真机 11/10/9，差的只是没内容的列；这条没有
        // `extension_json` 但有圈），every value base64.
        assertEquals(10, JsonParser.parseString(gateway.putBody).asJsonObject.size())
        // The saved body carries the signatures it was hashed from.
        val body = JsonParser.parseString(gateway.saveBody).asJsonObject
        assertEquals(1, body.get("sportType").asInt)
        assertTrue(body.get("originalSign").asString.matches(HEX32))
        assertTrue(body.get("signature").asString.matches(HEX32))
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun error10304MeansTheRecordIsAlreadyThereAndCountsAsSuccess() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L, save = SaveResult.AlreadyRecorded)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Uploaded && result.duplicate)
        assertEquals(listOf("time", "ticket", "put", "save"), gateway.verbs())
    }

    @Test
    fun aSignatureRejectionResubmitsTheSignatureAndStops() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L, save = SaveResult.SignatureRejected)

        val result = repository(gateway).upload(report().report)

        assertEquals(listOf("time", "ticket", "put", "save", "resign"), gateway.verbs())
        val signature = JsonParser.parseString(gateway.saveBody).asJsonObject.get("signature").asString
        assertEquals(signature, gateway.resignSignature)
        assertEquals(SaveResult.SignatureRejected.MESSAGE, (result as UploadResult.Refused).message)
    }

    @Test
    fun aMissingObsTicketIsAFailureAndNeverTouchesTheRecordEndpoint() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L, ticketAvailable = false)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Failed)
        assertEquals(listOf("time", "ticket"), gateway.verbs())
    }

    @Test
    fun aFailedPutNeverPostsTheRecord() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L, putSucceeds = false)

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Failed)
        assertEquals(listOf("time", "ticket", "put"), gateway.verbs())
    }

    @Test
    fun theRecordEndpointsOwnSentenceIsShownWhenItRefuses() = runTest {
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = 10021, message = "当前时间段不允许跑步"),
        )

        val result = repository(gateway).upload(report().report)

        val refused = result as UploadResult.Refused
        assertEquals("当前时间段不允许跑步", refused.message)
        assertEquals("save/record error=10021", refused.subject)
        // A business refusal will not change by waiting, so it stays terminal.
        assertFalse(refused.retryable)
    }

    /** The 2026-11-01 live answer, verbatim, at the length it arrived (`len=71`). */
    @Test
    fun theServersCatchAllIsRetryableAndKeepsItsErrorNumber() = runTest {
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = -10000, message = SERVER_BUSY),
        )

        val result = repository(gateway).upload(report().report)

        val refused = result as UploadResult.Refused
        assertEquals(SERVER_BUSY, refused.message)
        assertEquals("save/record error=-10000", refused.subject)
        assertTrue(refused.retryable)
    }

    @Test
    fun aRefusalWhoseWordingAsksForALaterAttemptIsRetryable() = runTest {
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = 10021, message = "服务器繁忙，请稍后再试"),
        )

        assertTrue((repository(gateway).upload(report().report) as UploadResult.Refused).retryable)
    }

    /**
     * The export could not name the packet that `-10000` rejected. The summary is written before
     * the wire sees anything and reads the numbers back out of the serialised body.
     */
    @Test
    fun thePacketSummaryNamesTheNumbersTheBodyCarries() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = -10000, message = SERVER_BUSY),
        )

        // The verdict rides on its own line, in body order (`complete`, `selRunTime`,
        // `unCompleteReason`), and carries the values this run was signed with — not the history
        // builder's hardcoded `true` / `0` / `0`.
        repository(gateway).upload(report(complete = false, unCompleteReason = 9, selRunTime = 1_200).report)

        val export = DiagnosticsStore.snapshot()
        val fields = export.lines().single { it.contains("UploadPacket:fields") }
        val verdict = export.lines().single { it.contains("UploadPacket:verdict") }
        val identity = export.lines().single { line ->
            line.contains("UploadPacket") &&
                !line.contains("UploadPacket:fields") &&
                !line.contains("UploadPacket:verdict")
        }

        assertTrue(identity.contains("selDistance=1500"))
        // `calorie` 是逐 10 秒累加的结果（`BaseRunPImpl.timeChanged` → Room 的 `MAX(total_kcal)`）。
        // 本 fixture 只有两个定位点、没有 `speedPerTenSec` 行，官方也不会落任何段，所以是 0，
        // 不是整场平均公式在 1.65 km / 600 s 下算出的 85。逐段算法的用例在
        // 逐段算法的用例在 ywp 的 calorie 测试里。
        assertTrue(fields, fields.contains("calorie=0"))
        assertTrue(fields.contains("errorCode=-999"))
        assertTrue(fields.contains("sportType=1"))
        // The verdict rides on its own line, in body order (`complete`, `selRunTime`,
        // `unCompleteReason`), and names the reason this fixture's run would be refused for.
        assertTrue(verdict, verdict.contains("complete=false"))
        assertTrue(verdict, verdict.contains("selRunTime=1200"))
        assertTrue(verdict, verdict.contains("unCompleteReason=9"))
        // The store masks the 10-digit OBS hour as a long digit run; the prefix is what identifies it.
        assertTrue(identity.contains("obs=run_data/"))
        assertFalse("the uuid must not ride into the export", export.contains(UUID))
    }

    /**
     * The four `[UPLOAD-TRACE]` lines, in step order, for one attempt at the live `-10000` answer.
     *
     * The 2026-11-01 export only ever had the response; these are what make two attempts
     * comparable. The build line must carry the digest and never the body, and the save line must
     * carry the server's number and sentence.
     */
    @Test
    fun theUploadTraceNamesEveryStepOfARefusedAttempt() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = -10000, message = SERVER_BUSY),
        )

        repository(gateway).upload(report().report)

        val lines = traceLines()
        val built = report().report
        assertEquals(4, lines.size)
        // Grouped in fours: the store masks any digit run of 7+, so a contiguous uuid or digest
        // would come back as `***` about a third of the time (see `traceBuild`).
        val uuid = UUID.replace("-", "").chunked(4).joinToString("-")
        val bodyBytes = built.bodyJson.toByteArray(Charsets.UTF_8).size
        val bodyKeys = SavedRunPackets.bodyKeyCount(built.bodyJson)
        val digest = SavedRunPackets.signMaterialDigest(built.signFields).chunked(4).joinToString("-")
        assertEquals(
            "[UPLOAD-TRACE] build uuid=$uuid ok=true bodyKeys=$bodyKeys bodyLen=$bodyBytes signDigest=$digest",
            lines[0],
        )
        // The hour and the uuid are identifiers the store masks; the prefix is what names the run.
        assertEquals("[UPLOAD-TRACE] ticket ok=true key=run_data/***/***.json", lines[1])
        assertEquals("[UPLOAD-TRACE] obs status=200 len=0 failure=none", lines[2])
        assertEquals("[UPLOAD-TRACE] save error=-10000 msg=$SERVER_BUSY", lines[3])
        // The body itself never rides into the export: the digest and the lengths stand in for it.
        assertFalse(lines[0].contains("originalSign"))
        assertFalse(lines[0].contains("\"address\""))
    }

    /** A 403 on the `PUT` is its own line, and it is written even though `save/record` never runs. */
    @Test
    fun aRejectedPutIsTracedWithItsStatusAndBody() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            putSucceeds = false,
            putStatus = 403,
            putFailure = "<Error><Code>SignatureDoesNotMatch</Code></Error>",
        )

        val result = repository(gateway).upload(report().report)

        assertTrue(result is UploadResult.Failed)
        val lines = traceLines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("[UPLOAD-TRACE] build "))
        assertEquals("[UPLOAD-TRACE] ticket ok=true key=run_data/***/***.json", lines[1])
        assertEquals(
            "[UPLOAD-TRACE] obs status=403 len=49 failure=<Error><Code>SignatureDoesNotMatch</Code></Error>",
            lines[2],
        )
    }

    /** A transport failure has no status and no body; the line still exists. */
    @Test
    fun aTransportFailureOnThePutIsStillAStepLine() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            putSucceeds = false,
            putStatus = 0,
            putFailure = null,
        )

        repository(gateway).upload(report().report)

        assertEquals("[UPLOAD-TRACE] obs status=0 len=0 failure=none", traceLines()[2])
    }

    /** A ticket that never arrives stops the chain after two lines, and says so. */
    @Test
    fun aFailedTicketIsTracedBeforeTheChainStops() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(serverClockSkewMillis = 4 * 60_000L, ticketAvailable = false)

        repository(gateway).upload(report().report)

        val lines = traceLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("[UPLOAD-TRACE] build "))
        assertEquals("[UPLOAD-TRACE] ticket ok=false key=run_data/***/***.json", lines[1])
    }

    /**
     * Two attempts of the same run must print the same `signDigest`. That equality is exactly what
     * separates "the server refuses these values" from "the body changes between tries".
     */
    @Test
    fun twoAttemptsOfTheSameRunCarryTheSameSignDigest() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(
            serverClockSkewMillis = 4 * 60_000L,
            save = SaveResult.Refused(code = -10000, message = SERVER_BUSY),
        )
        val repository = repository(gateway)

        repository.upload(report().report)
        val first = traceLines().first { it.startsWith("[UPLOAD-TRACE] build ") }
        repository.upload(report().report)
        val second = traceLines().first { it.startsWith("[UPLOAD-TRACE] build ") }

        assertEquals(first, second)
        assertTrue(first.contains("signDigest="))
    }

    /**
     * The one failure the gateway cannot produce: core refuses to build a packet. Ten-second
     * columns that disagree (a speed row the step rows do not know about) are exactly what
     * `CoreRunPacket.windowsOf` refuses, and the repository must turn that `null` into a terminal
     * `UploadResult.Failed` — no ticket, no PUT, no save, one trace line saying why.
     */
    private fun traceLines(): List<String> =
        DiagnosticsStore.snapshot()
            .lines()
            .filter { it.contains("[UPLOAD-TRACE]") }
            // Keep the prefix: the assertions compare whole step lines.
            .map { it.substring(it.indexOf("[UPLOAD-TRACE]")) }
            .map { it.trim() }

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
        private val putStatus: Int = 403,
        private val putFailure: String? = null,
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

        override suspend fun put(
            ticket: ObsTicket,
            body: String,
            onOutcome: ((ObsUpload.Outcome) -> Unit)?,
        ): Boolean {
            calls += "put"
            putBody = body
            val outcome = if (putSucceeds) {
                ObsUpload.Outcome(status = 200, body = "")
            } else {
                ObsUpload.Outcome(status = putStatus, body = putFailure.orEmpty())
            }
            if (!outcome.isSuccess) {
                // Production records the reason here too (`HttpRunUploadGateway.put`); the
                // repository's fallback line and its failure sentence both read it back.
                UploadTrace.record(
                    UploadTrace.STEP_PUT,
                    UploadFailure(httpStatus = outcome.status, serverMessage = outcome.body),
                )
            }
            onOutcome?.invoke(outcome)
            return outcome.isSuccess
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

        /** `save/record`'s answer on the 2026-11-01 field run: `error=-10000`, 71 characters. */
        const val SERVER_BUSY = "成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传"
    }
}
