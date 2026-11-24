package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackSample
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The diagnostics summary must print the three fields a server-side rejection can hinge on and that
 * the earlier packets got wrong: `complete`, `unCompleteReason` and `selRunTime`. The values are
 * read back out of the serialised body, so the test builds the real packet instead of a fixture.
 */
class UploadPacketSummaryTest {
    private val samples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
        TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
        TrackSample(GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
    )

    private fun input(
        distanceMeters: Double = 6_168.0,
        durationMillis: Long = 2_609_000L,
        totalSteps: Int = 5_087,
        selRunTime: Int = 1_200,
        complete: Boolean = false,
        unCompleteReason: Int = 9,
    ) = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = 1_761_792_000_000L,
        stopMillis = 1_761_794_609_000L,
        samples = samples,
        distanceMeters = distanceMeters,
        totalSteps = totalSteps,
        fivePoints = listOf(
            RunFivePoint(
                id = 11,
                name = "起点",
                gcj02 = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
                isFixed = true,
                passed = false,
                position = 0,
            ),
        ),
        selDistance = 1_500,
        policy = 1,
        selRunTime = selRunTime,
        complete = complete,
        unCompleteReason = unCompleteReason,
    )

    @Test
    fun theSummaryCarriesTheVerdictTheBodyWasSignedWith() {
        val run = input()
        val report = RunReportBuilder.build(run, "0")!!

        val verdict = UploadPacketSummary.verdictOf(run, report)
        assertTrue(verdict, verdict.contains("selRunTime=1200"))
        // A boolean renders through `asString` as `true`/`false`, which is what the body carries.
        assertTrue(verdict, verdict.contains("complete=false"))
        assertTrue(verdict, verdict.contains("unCompleteReason=9"))

        // The rule inputs ride on the identity line; the totals line stays clear of both.
        val identity = UploadPacketSummary.identityOf(run, report)
        assertTrue(identity, identity.contains("point=0/1"))
        assertTrue(identity, identity.contains("selDistance=1500"))
        assertTrue(identity, identity.contains("policy=1"))

        val fields = UploadPacketSummary.fieldsOf(run, report)
        assertTrue(fields, fields.contains("totalDis=6168"))
        assertTrue(fields, fields.contains("totalTime=2609"))
        assertFalse(fields, fields.contains("selDistance="))
        assertFalse(fields, fields.contains("selRunTime="))
        assertFalse(fields, fields.contains("complete="))
        assertFalse(fields, fields.contains("unCompleteReason="))
    }

    @Test
    fun theThreeLinesStayInsideTheStoresLineCap() {
        val run = input()
        val report = RunReportBuilder.build(run, "0")!!

        // The stored line is `MM-dd HH:mm:ss I <tag> <summary>`, which `take(300)` must not cut.
        val lines = listOf(
            "11-01 20:00:10 I UploadPacket ${UploadPacketSummary.identityOf(run, report)}",
            "11-01 20:00:10 I UploadPacket:fields ${UploadPacketSummary.fieldsOf(run, report)}",
            "11-01 20:00:10 I UploadPacket:verdict ${UploadPacketSummary.verdictOf(run, report)}",
        )
        lines.forEach { assertTrue(it, it.length <= 300) }
    }
}
