package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.upload.RunCompletion
import com.campusrun.client.data.run.upload.RunFivePoint
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Rows stored while `RunSessionController.buildSavedRun` still numbered checkpoints from 1 must be
 * read back 0-based, or every queue retry keeps sending the inflated `position`. Current rows are
 * always `0..n-1`, so the `1..n` shape is the only one that needs shifting; anything else has to be
 * left exactly as it was.
 */
class TrackPositionNormalisationTest {
    private fun point(id: Int, position: Int) = RunFivePoint(
        id = id,
        name = "point-$id",
        gcj02 = GeoPoint(30.0 + id * 0.001, 120.0, CoordinateSystem.GCJ02),
        isFixed = id == 0,
        passed = id % 2 == 0,
        position = position,
    )

    private fun positions(vararg values: Int) = values.mapIndexed { index, position -> point(index, position) }

    @Test
    fun aLegacyOneBasedRowIsShiftedDownToOneStep() {
        val normalised = normaliseStoredPositions(positions(1, 2, 3))

        assertEquals(listOf(0, 1, 2), normalised.map { it.position })
    }

    @Test
    fun aCurrentZeroBasedRowIsLeftAlone() {
        val original = positions(0, 1, 2)

        assertEquals(original, normaliseStoredPositions(original))
    }

    @Test
    fun theSentinelIsNeverRenumbered() {
        val original = positions(1, 2, RunCompletion.SENTINEL_POSITION)

        assertEquals(original, normaliseStoredPositions(original))
        assertEquals(RunCompletion.SENTINEL_POSITION, normaliseStoredPositions(original)[2].position)
    }

    @Test
    fun aSingleLegacyPointBecomesZero() {
        assertEquals(listOf(0), normaliseStoredPositions(positions(1)).map { it.position })
    }

    @Test
    fun aSingleCurrentPointStaysZero() {
        assertEquals(listOf(0), normaliseStoredPositions(positions(0)).map { it.position })
    }

    @Test
    fun aGapIsNotTreatedAsLegacy() {
        val original = positions(1, 3)

        assertEquals(original, normaliseStoredPositions(original))
    }

    @Test
    fun aRepeatIsNotTreatedAsLegacy() {
        val original = positions(1, 1)

        assertEquals(original, normaliseStoredPositions(original))
    }

    @Test
    fun anEmptyListStaysEmpty() {
        assertEquals(emptyList<RunFivePoint>(), normaliseStoredPositions(emptyList()))
    }

    /** The other fields must survive the shift: only `position` is rewritten. */
    @Test
    fun shiftingKeepsEveryOtherFieldOfThePoint() {
        val original = positions(1, 2, 3)

        val normalised = normaliseStoredPositions(original)

        assertEquals(original.first().copy(position = 0), normalised.first())
        assertEquals(original.map { it.id }, normalised.map { it.id })
        assertEquals(original.map { it.gcj02 }, normalised.map { it.gcj02 })
        assertEquals(original.map { it.isFixed }, normalised.map { it.isFixed })
        assertEquals(original.map { it.passed }, normalised.map { it.passed })
    }

    /**
     * The wiring is what actually protects a queue retry: a stored blob from the previous build
     * must come back from [TrackCodec.decode] already 0-based.
     */
    @Test
    fun decodingALegacyBlobYieldsZeroBasedPositions() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00",
            "endedAt":"2026-10-29T07:45:30","durationMillis":930000,"distanceMeters":1500,
            "checkpointsPassed":2,"checkpointsTotal":4,"coachName":"林知夏",
            "zoneName":"江城大学 · 东湖校区",
            "fivePoints":[
                {"id":10,"name":"a","lat":30.0,"lng":120.0,"isFixed":true,"passed":true,"position":1},
                {"id":11,"name":"b","lat":30.001,"lng":120.001,"isFixed":false,"passed":false,"position":2},
                {"id":12,"name":"c","lat":30.002,"lng":120.002,"isFixed":false,"passed":true,"position":3}]}]"""
            .trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(listOf(0, 1, 2), restored.fivePoints.map { it.position })
        assertEquals(listOf(10, 11, 12), restored.fivePoints.map { it.id })
    }
}
