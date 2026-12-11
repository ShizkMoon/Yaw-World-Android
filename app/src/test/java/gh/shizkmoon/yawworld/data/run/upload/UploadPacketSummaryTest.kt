package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The diagnostics summary must print the three fields a server-side rejection can hinge on and that
 * the earlier packets got wrong: `complete`, `unCompleteReason` and `selRunTime`. The values are
 * read back out of the serialised body, so the test builds the real packet through the stored-run
 * door (the desktop DLL, like the packet tests do).
 */

/** 门内 `RunRuleSnapshot` 的最小快照：字段名与 `RunContext.rules` 一致。 */
private fun ruleSnapshotOf(selDistance: Int = 0, selRunTime: Int = 0): com.google.gson.JsonObject =
    com.google.gson.JsonObject().apply {
        addProperty("selDistance", selDistance)
        addProperty("policy", 1)
        addProperty("selMinRunTimeSeconds", selRunTime)
    }

class UploadPacketSummaryTest {
    private val run = SavedRun(
        id = "summary-run",
        startedAt = java.time.LocalDateTime.parse("2026-02-09T12:26:40"),
        endedAt = java.time.LocalDateTime.parse("2026-02-09T13:10:09"),
        startedAtEpochMillis = 1_761_792_000_000L,
        calibratedStartEpochMillis = 1_761_792_000_000L,
        stoppedAtEpochMillis = 1_761_794_609_000L,
        durationMillis = 2_609_000L,
        distanceMeters = 6_168,
        checkpointsPassed = 0,
        checkpointsTotal = 2,
        coachName = "",
        zoneName = "",
        samples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
            TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
            TrackSample(GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
        ),
        stepsPerTenSec = emptyList(),
        speedPerTenSec = emptyList(),
        totalSteps = 5_087,
        unid = 3001,
        ownerUid = 123456,
        fivePoints = listOf(
            RunFivePoint(
                id = 11,
                pointName = "start",
                gcj02 = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
                isFixed = true,
                isPass = false,
                position = 0,
            ),
        ),
        geoFencesJson = "",
        runAreaId = 0,
        complete = false,
        unCompleteReason = 9,
        upload = RunUploadSnapshot(
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            state = UploadState.PENDING,
            startedAtEpochMillis = 1_761_792_000_000L,
            stoppedAtEpochMillis = 1_761_794_609_000L,
            selDistance = 1_500,
            policy = 1,
            selRunTime = 1_200,
        ),
    )

    private fun build(): SavedRunPackets.SavedPacket {
        val packet = SavedRunPackets.build(
            run,
            UploadContext(uid = 123456, unid = 3001, ruleSnapshot = ruleSnapshotOf(1_500)),
            rrid = RunUploadRepository.PRE_UPLOAD_RRID,
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            nowMillis = 1_761_794_609_000L,
        )
        assertNotNull(packet)
        return packet!!
    }

    @Test
    fun theSummaryCarriesTheVerdictTheBodyWasSignedWith() {
        val report = build().report
        val verdict = UploadPacketSummary.verdictOf(report)
        assertTrue(verdict, verdict.contains(" complete=false"))
        assertTrue(verdict, verdict.contains(" unCompleteReason=9"))
        assertTrue(verdict, verdict.contains(" selRunTime=1200"))
    }

    @Test
    fun theIdentityLineQuotesTheRuleSetAndTheCheckpoints() {
        val packet = build()
        val identity = UploadPacketSummary.identityOf(packet.reportInput, packet.report)
        assertTrue(identity, identity.contains("unid=3001"))
        assertTrue(identity, identity.contains("area="))
        assertTrue(identity, identity.contains("point=0/1"))
    }

    /** 缺省输入的总行以 keys= 计数开头，永不报 body=unparseable。 */
    @Test
    fun theTotalsLineAlwaysStartsFromTheBodyKeyCount() {
        val fields = UploadPacketSummary.fieldsOf(build().report)
        assertTrue(fields, fields.startsWith("keys="))
    }
}
