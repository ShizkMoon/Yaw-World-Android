package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.upload.RunFivePoint
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A run is only worth uploading once: the record carries a `uuid` the server keys on, and the
 * outcome decides whether the row says 已上传, 待上传 or why it failed. The codec must keep all of
 * that across a restart — a lost uuid means a duplicate record on the next attempt — and it must
 * still read runs stored before any of these fields existed.
 */
class TrackUploadStateTest {
    private fun run(
        id: String = "local-1",
        upload: RunUploadSnapshot? = null,
        points: List<RunFivePoint> = emptyList(),
    ) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
        durationMillis = 930_000,
        distanceMeters = 1_500,
        checkpointsPassed = 2,
        checkpointsTotal = 4,
        coachName = "林知夏",
        zoneName = "江城大学 · 东湖校区",
        samples = listOf(
            TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
        ),
        totalSteps = 1_742,
        unid = 3001,
        fivePoints = points,
        geoFencesJson = """{"updateTime":1}""",
        runAreaId = 88,
        freedomElectronicFence = true,
        upload = upload,
    )

    @Test
    fun theSnapshotSurvivesTheRoundTripIncludingTheUuidAndPolicies() {
        val snapshot = RunUploadSnapshot(
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            state = UploadState.PENDING,
            startedAtEpochMillis = 1_792_000_000_000L,
            stoppedAtEpochMillis = 1_792_000_930_000L,
            selDistance = 1_500,
            policy = 1,
            teacherName = "王红娟",
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(run(upload = snapshot)))).single()

        assertEquals(snapshot, restored.upload)
        assertEquals("0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f", restored.upload?.uuid)
        assertEquals(UploadState.PENDING, restored.upload?.state)
        // The rest of the upload inputs travel with the run.
        assertEquals(1_742, restored.totalSteps)
        assertEquals(3001, restored.unid)
        assertEquals(88, restored.runAreaId)
        assertTrue(restored.freedomElectronicFence)
        assertEquals("""{"updateTime":1}""", restored.geoFencesJson)
    }

    @Test
    fun theFivePointSnapshotKeepsItsDatumAndFlags() {
        val points = listOf(
            RunFivePoint(
                id = 7,
                name = "图书馆",
                gcj02 = GeoPoint(30.5123, 114.4123, CoordinateSystem.GCJ02),
                isFixed = true,
                passed = true,
                position = 1,
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(run(points = points)))).single()

        assertEquals(points, restored.fivePoints)
    }

    @Test
    fun aRunStoredBeforeUploadsExistedReadsAsNeverUploadedWithNoInventedValues() {
        // The exact shape TrackStore wrote before this change: no upload, steps, unid or points.
        val legacy = """[{"id":"local-9","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertNull(restored.upload)
        assertEquals(0, restored.totalSteps)
        assertEquals(-1, restored.unid)
        assertEquals(-1, restored.runAreaId)
        assertEquals(emptyList<RunFivePoint>(), restored.fivePoints)
    }

    @Test
    fun anUploadedRunRemembersThatItIsDone() {
        val run = run(
            upload = RunUploadSnapshot(
                uuid = "u",
                state = UploadState.UPLOADED,
                startedAtEpochMillis = 1,
                stoppedAtEpochMillis = 2,
                selDistance = 1_500,
                policy = 1,
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(run))).single()

        assertEquals(UploadState.UPLOADED, restored.upload?.state)
    }

    @Test
    fun aRefusalKeepsTheServersSentence() {
        val run = run(
            upload = RunUploadSnapshot(
                uuid = "u",
                state = UploadState.REFUSED,
                startedAtEpochMillis = 1,
                stoppedAtEpochMillis = 2,
                selDistance = 1_500,
                policy = 1,
                message = "当前时间段不允许跑步",
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(run))).single()

        assertEquals("当前时间段不允许跑步", restored.upload?.message)
    }
}
