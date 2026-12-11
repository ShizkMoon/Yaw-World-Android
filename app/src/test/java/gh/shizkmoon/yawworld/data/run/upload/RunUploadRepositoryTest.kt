package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.diagnostics.LogCollector
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SavedRun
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
 * The upload of one run: the clock gate (Kotlin) and the submission chain (core's door).
 *
 * - A successful `gmttime` whose device clock is off by more than 5 minutes blocks the run with
 *   `请修改为准确的北京时间后再上传`. Exactly 5 minutes, a failed call, or a null server time proceeds.
 * - Everything after the gate is one `NativeSession.submitChain` call: the wire order
 *   (`time → ticket → put → save(→ resign)`) and the branches (10304 duplicate = acceptance,
 *   `验证签名失败` = one re-post then stop) are core's tests (`session/submit.rs`, `cargo test`);
 *   the assertions here pin the door request's shape and the Kotlin side's mapping — which
 *   result the runner sees for each chain outcome, and what the `[UPLOAD-TRACE]` lines say.
 *
 * The chain door is scripted, so every assertion is about the mapping, not about internals.
 */

/** 门内 `RunRuleSnapshot` 的最小快照：字段名与 `RunContext.rules` 一致。 */
private fun ruleSnapshotOf(selDistance: Int = 0, selRunTime: Int = 0): com.google.gson.JsonObject =
    com.google.gson.JsonObject().apply {
        addProperty("selDistance", selDistance)
        addProperty("policy", 1)
        addProperty("selMinRunTimeSeconds", selRunTime)
    }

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

    /** 存档走门建包（真桌面 DLL）；所有用例都吃同一份 [SavedRunPackets.SavedPacket]。 */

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
        context = UploadContext(uid = 123456, unid = 3001, ruleSnapshot = ruleSnapshotOf(1_500, selRunTime = selRunTime)),
        rrid = RunUploadRepository.PRE_UPLOAD_RRID,
        uuid = UUID,
        nowMillis = now,
    )!!

    private fun repository(gateway: FakeGateway, chain: ((String) -> String)? = null): RunUploadRepository =
        RunUploadRepository(gateway = gateway, clock = { now }).apply { chain?.let { chainDoor = it } }

    // ------------------------------------------------------------------
    // The clock gate: still decided on this side of the door.
    // ------------------------------------------------------------------

    @Test
    fun aClockOffByExactlyFiveMinutesStillUploads() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 5 * 60_000L)

        val result = repository(gateway, chain = okChain()).upload(report().report)

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time"), gateway.verbs())
    }

    @Test
    fun aClockMoreThanFiveMinutesOffBlocksTheUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = 5 * 60_000L + 1L)

        val result = repository(gateway, chain = okChain()).upload(report().report)

        assertEquals("请修改为准确的北京时间后再上传", (result as UploadResult.Refused).message)
        assertEquals(listOf("time"), gateway.verbs())
    }

    @Test
    fun aFailingClockCallStillLetsTheRunUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = okChain()).upload(report().report)

        assertTrue(result is UploadResult.Uploaded)
        assertEquals(listOf("time"), gateway.verbs())
    }

    // ------------------------------------------------------------------
    // The chain request: the door's input names the session, the draft and the windows.
    // ------------------------------------------------------------------

    @Test
    fun theChainRequestCarriesTheSessionTheDraftAndTheWindows() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)
        var seen: String? = null

        repository(gateway, chain = { request ->
            seen = request
            okChain()(request)
        }).upload(report().report)

        val request = JsonParser.parseString(seen).asJsonObject
        val session = request.getAsJsonObject("session")
        assertEquals(123456, session.get("uid").asInt)
        val draft = request.getAsJsonObject("draft")
        val input = draft.getAsJsonObject("input")
        assertEquals(RunUploadSigner.SALT5, input.get("salt5").asString)
        assertEquals(RunUploadRepository.PRE_UPLOAD_RRID, input.get("rrid").asString)
        assertEquals(NOW, draft.get("now_millis").asLong)
        assertEquals(600L, draft.get("duration_seconds").asLong)
        assertTrue(draft.get("fallback_seed").isJsonPrimitive)
        // The empty default: no mod windows → no spans → the door refuses before sending.
        assertTrue(request.get("validTime").asJsonArray.isEmpty)
    }

    @Test
    fun theWindowsRideIntoTheRequestFromTheInjection() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)
        var seen: String? = null

        val repository = RunUploadRepository(
            gateway = gateway,
            clock = { now },
            validTimeOf = { listOf("06:00:00" to "21:00:00") },
        ).apply { chainDoor = { request -> seen = request; okChain()(request) } }
        repository.upload(report().report)

        val spans = JsonParser.parseString(seen).asJsonObject.getAsJsonArray("validTime")
        assertEquals(1, spans.size())
        assertEquals("06:00:00", spans[0].asJsonArray[0].asString)
        assertEquals("21:00:00", spans[0].asJsonArray[1].asString)
    }

    // ------------------------------------------------------------------
    // The mapping: each chain outcome becomes the result the runner sees.
    // ------------------------------------------------------------------

    @Test
    fun fourAcceptedStepsAreAnUpload() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = okChain()).upload(report().report)

        assertTrue(result is UploadResult.Uploaded && !result.duplicate)
    }

    @Test
    fun error10304MeansTheRecordIsAlreadyThereAndCountsAsSuccess() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = okChain(save = """{"error":"10304","message":"记录已存在"}""")).upload(report().report)

        assertTrue(result is UploadResult.Uploaded && result.duplicate)
    }

    @Test
    fun aSignatureRejectionIsARefusalThatNamesTheSignature() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(
            gateway,
            chain = okChain(save = """{"error":10001,"message":"验证签名失败"}""", stopped = true),
        ).upload(report().report)

        assertEquals(SaveResult.SignatureRejected.MESSAGE, (result as UploadResult.Refused).message)
        assertEquals(RunUploadRepository.SUBJECT_SIGN, result.subject)
    }

    @Test
    fun theRecordEndpointsOwnSentenceIsShownWhenItRefuses() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(
            gateway,
            chain = okChain(save = """{"error":10021,"message":"当前时间段不允许跑步"}""", stopped = true),
        ).upload(report().report)

        val refused = result as UploadResult.Refused
        assertEquals("当前时间段不允许跑步", refused.message)
        assertEquals("save/record error=10021", refused.subject)
        // A business refusal will not change by waiting, so it stays terminal.
        assertFalse(refused.retryable)
    }

    /** The 2026-11-01 live answer, verbatim, at the length it arrived (`len=71`). */
    @Test
    fun theServersCatchAllIsRetryableAndKeepsItsErrorNumber() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(
            gateway,
            chain = okChain(save = """{"error":-10000,"message":"$SERVER_BUSY"}""", stopped = true),
        ).upload(report().report)

        val refused = result as UploadResult.Refused
        assertEquals(SERVER_BUSY, refused.message)
        assertEquals("save/record error=-10000", refused.subject)
        assertTrue(refused.retryable)
    }

    @Test
    fun aRefusalWhoseWordingAsksForALaterAttemptIsRetryable() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(
            gateway,
            chain = okChain(save = """{"error":10021,"message":"服务器繁忙，请稍后再试"}""", stopped = true),
        ).upload(report().report)

        assertTrue((result as UploadResult.Refused).retryable)
    }

    @Test
    fun aStoppedTicketIsAFailureWithTheStepName() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        // The door stops early on a refused ticket: two steps is the whole answer.
        val result = repository(
            gateway,
            chain = stepsChain(
                """{"state":"accepted","result":{}}""",
                """{"state":"stopped","result":{"error":"10001","message":"obsTicket 拒绝"}}""",
            ),
        ).upload(report().report)

        assertTrue(result is UploadResult.Failed)
        assertTrue((result as UploadResult.Failed).reason.contains("获取上传凭证失败"))
    }

    @Test
    fun aFailedStepIsAFailureCarryingItsReason() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(
            gateway,
            chain = stepsChain(
                """{"state":"accepted","result":{}}""",
                """{"state":"failed","reason":"obs ticket answer carries no usable signedUrl"}""",
            ),
        ).upload(report().report)

        assertTrue((result as UploadResult.Failed).reason.contains("signedUrl"))
    }

    @Test
    fun anAdmissionRefusalIsAResultNothingWasSentFor() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = { """{"refusal":"StopOutsideWindow{..}"}""" })
            .upload(report().report)

        assertTrue(result is UploadResult.Refused)
        assertEquals(RunUploadRepository.ADMISSION_MESSAGE, (result as UploadResult.Refused).message)
        assertEquals(listOf("time"), gateway.verbs())
    }

    @Test
    fun aDoorThatThrowsIsAFailureNotASilentPass() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = { error("core unavailable") }).upload(report().report)

        assertTrue(result is UploadResult.Failed)
        assertEquals(RunUploadRepository.CHAIN_UNAVAILABLE_MESSAGE, (result as UploadResult.Failed).reason)
    }

    @Test
    fun aDoorErrorIsAFailureNotASilentPass() = runTest {
        val gateway = FakeGateway(serverClockSkewMillis = null)

        val result = repository(gateway, chain = { """{"error":"draft: missing field `salt5`"}""" })
            .upload(report().report)

        assertTrue(result is UploadResult.Failed)
    }

    // ------------------------------------------------------------------
    // The diagnostics: the build line and the chain's step lines.
    // ------------------------------------------------------------------

    /**
     * The export could not name the packet that `-10000` rejected. The summary is written before
     * the wire sees anything and reads the numbers back out of the serialised body.
     */
    @Test
    fun thePacketSummaryNamesTheNumbersTheBodyCarries() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(serverClockSkewMillis = null)

        // The verdict rides on its own line, in body order (`complete`, `selRunTime`,
        // `unCompleteReason`), and carries the values this run was signed with — not the history
        // builder's hardcoded `true` / `0` / `0`.
        repository(gateway, chain = okChain(save = """{"error":-10000,"message":"$SERVER_BUSY"}""", stopped = true))
            .upload(report(complete = false, unCompleteReason = 9, selRunTime = 1_200).report)

        val export = DiagnosticsStore.snapshot()
        val fields = export.lines().single { it.contains("UploadPacket:fields") }
        val verdict = export.lines().single { it.contains("UploadPacket:verdict") }
        val identity = export.lines().single { line ->
            line.contains("UploadPacket") &&
                !line.contains("UploadPacket:fields") &&
                !line.contains("UploadPacket:verdict")
        }

        assertTrue(identity.contains("selDistance=1500"))
        // `calorie` 是逐 10 秒累加的结果：本 fixture 只有两个定位点、没有 `speedPerTenSec` 行，
        // 官方也不会落任何段，所以是 0。逐段算法的用例在 ywp 的 calorie 测试里。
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
     * The `[UPLOAD-TRACE]` lines for one attempt at the live `-10000` answer: the build line, the
     * three early steps (the door ran them; this side reports what the door's answer said), and
     * the save refusal the mapping produced.
     */
    @Test
    fun theUploadTraceNamesEveryStepOfARefusedAttempt() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(serverClockSkewMillis = null)

        repository(gateway, chain = okChain(save = """{"error":-10000,"message":"$SERVER_BUSY"}""", stopped = true))
            .upload(report().report)

        val lines = traceLines()
        val built = report().report
        assertEquals(5, lines.size)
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
        assertEquals("[UPLOAD-TRACE] time ok=true", lines[1])
        assertEquals("[UPLOAD-TRACE] ticket ok=true", lines[2])
        assertEquals("[UPLOAD-TRACE] put ok=true", lines[3])
        assertEquals("[UPLOAD-TRACE] save error=-10000 msg=$SERVER_BUSY", lines[4])
        // The body itself never rides into the export: the digest and the lengths stand in for it.
        assertFalse(lines[0].contains("originalSign"))
        assertFalse(lines[0].contains("\"address\""))
    }

    /** A door refusal has its own line, and it is written even though nothing was sent. */
    @Test
    fun anAdmissionRefusalIsTracedWithItsKind() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(serverClockSkewMillis = null)

        repository(gateway, chain = { """{"refusal":"StopOutsideWindow{start_millis: 1, stop_millis: 2}"}""" })
            .upload(report().report)

        val lines = traceLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("[UPLOAD-TRACE] build "))
        assertTrue(lines[1].startsWith("[UPLOAD-TRACE] chain refusal="))
    }

    /**
     * Two attempts of the same run must print the same `signDigest`. That equality is exactly what
     * separates "the server refuses these values" from "the body changes between tries".
     */
    @Test
    fun twoAttemptsOfTheSameRunCarryTheSameSignDigest() = runTest {
        DiagnosticsStore.clearForTests()
        val gateway = FakeGateway(serverClockSkewMillis = null)
        val repository = repository(gateway, chain = okChain(save = """{"error":-10000,"message":"$SERVER_BUSY"}""", stopped = true))

        repository.upload(report().report)
        val first = traceLines().first { it.startsWith("[UPLOAD-TRACE] build ") }
        repository.upload(report().report)
        val second = traceLines().first { it.startsWith("[UPLOAD-TRACE] build ") }

        assertEquals(first, second)
        assertTrue(first.contains("signDigest="))
    }

    // ------------------------------------------------------------------
    // Scripted chain answers, in the door's own shape (`ffi::submit_chain_json`).
    // ------------------------------------------------------------------

    /** Four accepted steps: the chain's happy path. */
    private fun okChain(save: String = """{"error":"","message":""}""", stopped: Boolean = false): (String) -> String {
        val saveStep = if (stopped) {
            """{"state":"stopped","result":$save}"""
        } else {
            """{"state":"accepted","result":$save}"""
        }
        return stepsChain(
            """{"state":"accepted","result":{"error":"","message":"成功"}}""",
            """{"state":"accepted","result":{"error":"","message":"成功"}}""",
            """{"state":"accepted","result":{"error":"","message":"成功"}}""",
            saveStep,
        )
    }

    /** A chain answer with exactly the steps given; the packet rides so the mapping can read it. */
    private fun stepsChain(vararg steps: String): (String) -> String {
        val body = steps.joinToString(",") { it }
        return { """{"steps":[$body],"packet":{"body":"{}","envelope":"{}","objectKey":"run_data/2026121214/test.json","signature":"sig"},"startMillis":$NOW,"stopMillis":$NOW}""" }
    }

    private fun traceLines(): List<String> =
        DiagnosticsStore.snapshot()
            .lines()
            .filter { it.contains("[UPLOAD-TRACE]") }
            // Keep the prefix: the assertions compare whole step lines.
            .map { it.substring(it.indexOf("[UPLOAD-TRACE]")) }
            .map { it.trim() }

    private class FakeGateway(
        /** `null` = the gmttime request failed; otherwise the server's clock minus ours. */
        private val serverClockSkewMillis: Long?,
    ) : RunUploadGateway {
        override fun sessionDocumentFor(): String = SESSION_DOCUMENT
        val calls = mutableListOf<String>()

        fun verbs(): List<String> = calls.map { it.substringBefore(':') }

        override suspend fun serverTimeMillis(): Long? {
            calls += "time"
            return serverClockSkewMillis?.let { NOW + it }
        }

        // The chain door replaced the three wire verbs; a test that reaches one of these has
        // mapped the chain wrong, so the failure is loud.
        override suspend fun fetchPutTicket(objectKey: String): ObsTicket =
            error("the chain door must own the ticket step, not the gateway")

        override suspend fun put(
            ticket: ObsTicket,
            body: String,
            onOutcome: ((ObsUpload.Outcome) -> Unit)?,
        ): Boolean = error("the chain door must own the PUT step, not the gateway")

        override suspend fun saveRecord(bodyJson: String): SaveResult =
            error("the chain door must own the save step, not the gateway")

        override suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean =
            error("the chain door must own the resign step, not the gateway")
    }

    private companion object {
        const val NOW = 1_792_000_000_000L
        const val UUID = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"

        /** `save/record`'s answer on the 2026-11-01 field run: `error=-10000`, 71 characters. */
        const val SERVER_BUSY = "成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传"

        /** A logged-in session document the chain door accepts (`Session::from_json`'s shape). */
        const val SESSION_DOCUMENT =
            """{"uid":123456,"token":"t0ken","unid":3001,"sid":0,"account":"13800000000",""" +
                """"device":["deviceName","model","systemVersion","deviceid","aid","vn","vc","pc","op"]}"""
    }
}
