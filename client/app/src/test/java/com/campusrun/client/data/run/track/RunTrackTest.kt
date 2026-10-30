package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunTrackTest {
    private val degPerMeterLat = 1.0 / 111_320.0

    private fun sample(
        metersNorth: Double,
        atMillis: Long,
        accuracy: Float = 8f,
        lat: Double = 30.0,
    ) = TrackSample(
        point = GeoPoint(lat + metersNorth * degPerMeterLat, 120.0, CoordinateSystem.GCJ02),
        timestampMillis = atMillis,
        accuracyMeters = accuracy,
    )

    @Test
    fun distanceAccumulatesAcrossHops() {
        val track = RunTrack()
        assertEquals(0.0, track.append(sample(0.0, 0)).addedMeters, 0.0)

        val first = track.append(sample(10.0, 1_000))
        val second = track.append(sample(25.0, 2_000))

        assertTrue(first.appended)
        assertEquals(10.0, first.addedMeters, 0.2)
        assertEquals(15.0, second.addedMeters, 0.2)
        assertEquals(25.0, track.distanceMeters, 0.4)
        assertEquals(3, track.samples.size)
    }

    @Test
    fun mockFixesAreRefused() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0), isMock = true)

        assertFalse(result.appended)
        assertEquals(SampleRejection.MOCK, result.rejection)
        assertEquals(0.0, track.distanceMeters, 0.0)
        assertEquals(0, track.samples.size)
        assertEquals(1, track.rejected)
    }

    @Test
    fun lowAccuracyFixesAreRefused() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0, accuracy = TrackMath.MAX_ACCURACY_METERS + 5f))

        assertFalse(result.appended)
        assertEquals(SampleRejection.LOW_ACCURACY, result.rejection)
        assertEquals(0, track.samples.size)
    }

    @Test
    fun unknownAccuracyIsTrusted() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0, accuracy = Float.NaN))

        assertTrue(result.appended)
        assertEquals(1, track.samples.size)
    }

    @Test
    fun jitterCloserThanHalfAMetreIsDropped() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val jitter = track.append(sample(0.2, 500))

        assertFalse(jitter.appended)
        assertEquals(SampleRejection.TOO_CLOSE, jitter.rejection)
        assertEquals(1, track.samples.size)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    @Test
    fun gpsJumpIsDrawnButNotCounted() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val jump = track.append(sample(TrackMath.MAX_HOP_METERS + 50.0, 1_000))

        assertFalse(jump.appended)
        assertEquals(SampleRejection.IMPLAUSIBLE, jump.rejection)
        // The point still joins the polyline so the gap is visible on the map.
        assertEquals(2, track.samples.size)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    @Test
    fun invalidCoordinatesAreRefused() {
        val track = RunTrack()
        val result = track.append(
            TrackSample(
                point = GeoPoint(0.0, 0.0, CoordinateSystem.GCJ02),
                timestampMillis = 0,
                accuracyMeters = 8f,
            ),
        )

        assertFalse(result.appended)
        assertEquals(SampleRejection.IMPLAUSIBLE, result.rejection)
    }

    @Test
    fun pathLengthIgnoresJumpySegments() {
        val samples = listOf(
            sample(0.0, 0),
            sample(10.0, 1_000),
            sample(500.0, 2_000), // jump
            sample(510.0, 3_000),
        )

        // 0 → 10 counts, 10 → 500 is a jump and does not, 500 → 510 counts again.
        assertEquals(20.0, TrackMath.pathLengthMeters(samples), 0.5)
    }

    @Test
    fun resetBaselineStartsANewSegmentWithoutDistance() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.append(sample(20.0, 1_000))
        assertEquals(20.0, track.distanceMeters, 0.4)

        track.resetBaseline(sample(400.0, 2_000))
        val next = track.append(sample(410.0, 3_000))

        assertEquals(10.0, next.addedMeters, 0.2)
        assertEquals(30.0, track.distanceMeters, 0.6)
    }
}
