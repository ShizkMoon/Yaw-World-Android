package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.sensor.HeartRateSample
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stored-track codec is plain JSON in SharedPreferences; a regression here loses every run the
 * runner has recorded, so the round trip and the "corrupt blob" path are both pinned.
 */
class TrackStoreTest {
    private fun run(id: String, distance: Int = 1_500) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
        durationMillis = 930_000,
        distanceMeters = distance,
        checkpointsPassed = 2,
        checkpointsTotal = 4,
        coachName = "林知夏",
        zoneName = "江城大学 · 东湖校区",
        samples = listOf(
            TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
            TrackSample(GeoPoint(30.001, 120.001, CoordinateSystem.GCJ02), 2_000, Float.NaN),
        ),
    )

    @Test
    fun roundTripKeepsEveryFieldAndSample() {
        val original = listOf(run("a"), run("b", distance = 3_000))

        val restored = TrackCodec.decode(TrackCodec.encode(original))

        assertEquals(2, restored.size)
        assertEquals(original, restored)
        assertEquals(2, restored.first().samples.size)
        assertTrue(restored.first().samples[1].accuracyMeters.isNaN())
    }

    @Test
    fun paceIsDerivedFromDistanceAndDuration() {
        // 930 s for 1.5 km → 620 s/km.
        assertEquals(620.0, run("a").paceSecondsPerKm, 0.5)

        assertEquals(0.0, run("a", distance = 0).paceSecondsPerKm, 0.0)
    }

    @Test
    fun missingOrCorruptJsonReadsAsEmptyInsteadOfCrashing() {
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode(null))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode(""))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode("not json"))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode("""{"unexpected":true}"""))
    }

    @Test
    fun entriesWithUnparseableTimestampsAreSkippedIndividually() {
        val good = TrackCodec.encode(listOf(run("good")))
        val broken = """[{"id":"broken","startedAt":"nope","endedAt":"nope","durationMillis":1,"distanceMeters":1,"checkpointsPassed":0,"checkpointsTotal":0,"coachName":"x","zoneName":"y"}]"""

        val mixed = broken.dropLast(1) + "," + good.removePrefix("[")

        val restored = TrackCodec.decode(mixed)
        assertEquals(listOf("good"), restored.map { it.id })
    }

    @Test
    fun theSensorFieldsSurviveTheRoundTrip() {
        val original = run("with-sensors").copy(
            totalSteps = 1_742,
            heartSamples = listOf(
                HeartRateSample(timestampMillis = 1_792_000_060_000L, bpm = 128),
                HeartRateSample(timestampMillis = 1_792_000_120_000L, bpm = 131),
            ),
            stepCounterAvailable = true,
            stepDetectorAvailable = false,
            heartRateSensorAvailable = true,
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(2, restored.heartSamples.size)
        assertEquals(131, restored.heartSamples.last().bpm)
        assertTrue(restored.stepCounterAvailable)
        assertTrue(restored.heartRateSensorAvailable)
    }

    @Test
    fun aLegacyBlobWithoutSensorFieldsDecodesWithHonestDefaults() {
        // The shape written before step/heart collection existed: no sensor keys at all.
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(0, restored.totalSteps)
        assertEquals(emptyList<HeartRateSample>(), restored.heartSamples)
        org.junit.Assert.assertFalse(restored.stepCounterAvailable)
        org.junit.Assert.assertFalse(restored.stepDetectorAvailable)
        org.junit.Assert.assertFalse(restored.heartRateSensorAvailable)
        org.junit.Assert.assertNull(restored.upload)
        assertEquals(1, restored.samples.size)

        // The upgraded blob must read back as the same run: defaults are now written explicitly.
        val upgraded = TrackCodec.decode(TrackCodec.encode(listOf(restored))).single()
        assertEquals(restored, upgraded)
    }
}
