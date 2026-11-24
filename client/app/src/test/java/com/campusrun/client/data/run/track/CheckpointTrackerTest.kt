package com.campusrun.client.data.run.track

import com.campusrun.client.data.run.track.CheckpointRules
import com.campusrun.client.data.run.track.NativeCheckpointRules
import com.campusrun.client.data.run.track.ScriptedCheckpointRules
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.RunCheckpoint
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointTrackerTest {
    @Before
    fun installCheckpointRules() {
        // No `.so` under a test JVM: the checkpoint rule is core's, so a test installs the double
        // that answers the same way. `cargo test` has the assertions about the rule itself.
        CheckpointRules.default = ScriptedCheckpointRules
    }

    @After
    fun restoreCheckpointRules() {
        CheckpointRules.default = NativeCheckpointRules
    }

    /** One metre of latitude at the test latitude, in degrees. */
    private val degPerMeterLat = 1.0 / 111_320.0

    private val origin = GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02)

    private fun pointAt(metersNorth: Double) = GeoPoint(
        30.0 + metersNorth * degPerMeterLat,
        120.0,
        CoordinateSystem.GCJ02,
    )

    private fun checkpoint(id: Int, metersNorth: Double, radius: Double = 0.0) = RunCheckpoint(
        id = id,
        name = "P$id",
        gcj02 = pointAt(metersNorth),
        radiusMeters = radius,
    )

    private fun checkpointAt(at: GeoPoint, id: Int = 1, radius: Double = 0.0) = RunCheckpoint(
        id = id,
        name = "P$id",
        gcj02 = at,
        radiusMeters = radius,
    )

    /**
     * The point due north of [from] whose distance [GeoMath] reports as the largest value still
     * `<= meters`. Bisecting on latitude (haversine is monotonic in it at this scale) makes the
     * boundary exact to the last double instead of "about 25 m", so a test can assert the closed
     * interval itself rather than an approximation of it.
     *
     * [GeoMath.distanceMeters] is a plain function, not a code path under test, so using it to build
     * the fixture cannot mask a bug in the comparison being tested.
     */
    private fun boundaryPointNorthOf(from: GeoPoint, meters: Double): GeoPoint {
        var low = 0.0
        // 1° of latitude ≈ 111 km, so half a degree overshoots a 25 m target by three orders.
        var high = 0.5
        repeat(64) {
            val mid = (low + high) / 2.0
            val distance = GeoMath.distanceMeters(from, from.copy(latitude = from.latitude + mid))
            if (distance <= meters) low = mid else high = mid
        }
        return from.copy(latitude = from.latitude + low)
    }

    @Test
    @Suppress("DEPRECATION") // the alias is asserted on purpose: it must stay 25 m, not re-diverge
    fun defaultRadiusIsTheOfficialTwentyFiveMetres() {
        // Pinned literal: all four official judgement sites compare with `<= 25.0d`.
        assertEquals(25.0, CHECKPOINT_RADIUS_METERS, 0.0)
        assertEquals(CHECKPOINT_RADIUS_METERS, DEFAULT_CHECKPOINT_RADIUS_METERS, 0.0)

        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))

        // 24 m north: inside the default 25 m radius.
        assertEquals(1, tracker.update(pointAt(24.0)).size)
        assertEquals(1, tracker.passedCount)
        assertTrue(tracker.all.single().passed)
    }

    @Test
    fun twentyNineMetresIsOutsideTheDefaultRadius() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))

        // 29 m north: inside the old 30 m default, outside the official 25 m radius.
        assertEquals(0, tracker.update(pointAt(29.0)).size)
        assertEquals(0, tracker.passedCount)
        assertEquals(29.0, tracker.all.single().distanceMeters, 0.5)
    }

    /** The official comparison is closed (`<= 25.0d`): standing exactly on the circle passes. */
    @Test
    fun exactlyTheRadiusPasses() {
        val onCircle = boundaryPointNorthOf(origin, 25.0)
        assertEquals(
            "expected a fix on the 25 m circle",
            CHECKPOINT_RADIUS_METERS,
            GeoMath.distanceMeters(origin, onCircle),
            1e-6,
        )

        val tracker = CheckpointTracker(listOf(checkpointAt(origin)))
        assertEquals(1, tracker.update(onCircle).size)
        assertTrue(tracker.all.single().passed)
    }

    /** One step past the circle: 25.1 m is outside, because the official comparison is `<=`. */
    @Test
    fun justPastTheRadiusDoesNotPass() {
        val justOutside = boundaryPointNorthOf(origin, 25.1)
        val measured = GeoMath.distanceMeters(origin, justOutside)
        assertTrue("expected a fix just past 25 m, got $measured", measured > CHECKPOINT_RADIUS_METERS)
        assertTrue("expected ≤ 25.1 m, got $measured", measured <= 25.1 + 1e-9)

        val tracker = CheckpointTracker(listOf(checkpointAt(origin)))
        assertEquals(0, tracker.update(justOutside).size)
        assertFalse(tracker.all.single().passed)
    }

    @Test
    fun justOutsideTheRadiusDoesNotPass() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))

        assertEquals(0, tracker.update(pointAt(31.0)).size)
        assertEquals(0, tracker.passedCount)
        assertEquals(31.0, tracker.all.single().distanceMeters, 0.5)
    }

    @Test
    fun serverRadiusOverridesTheDefault() {
        val tight = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0, radius = 5.0)))
        assertEquals(0, tight.update(pointAt(20.0)).size)

        val loose = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0, radius = 120.0)))
        assertEquals(1, loose.update(pointAt(100.0)).size)
    }

    @Test
    fun passingIsCumulativeAndReportedOnlyOnce() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
            ),
        )

        assertEquals(1, tracker.update(pointAt(2.0)).size)
        // Walking away must not un-pass the first checkpoint.
        assertEquals(0, tracker.update(pointAt(500.0)).size)
        assertEquals(1, tracker.passedCount)

        val second = tracker.update(pointAt(1_002.0))
        assertEquals(listOf(2), second.map { it.id })
        assertEquals(2, tracker.passedCount)
        assertNull(tracker.nextCheckpoint())
    }

    @Test
    fun nextCheckpointIsTheNearestUnpassedOne() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 300.0),
                checkpoint(2, metersNorth = 100.0),
                checkpoint(3, metersNorth = 200.0),
            ),
        )
        // With no fix every distance is unknown, so the tracker cannot rank the points yet.
        val beforeFix = tracker.nextCheckpoint()
        assertTrue("expected an unranked checkpoint", beforeFix != null && beforeFix.distanceMeters.isNaN())

        tracker.update(pointAt(0.0))
        assertEquals(2, tracker.nextCheckpoint()?.id)

        tracker.update(pointAt(100.0))
        assertEquals(3, tracker.nextCheckpoint()?.id)
    }

    @Test
    fun resetClearsEveryPassButKeepsTheList() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))
        tracker.update(pointAt(1.0))
        assertEquals(1, tracker.passedCount)

        tracker.reset()
        assertEquals(0, tracker.passedCount)
        assertEquals(1, tracker.total)
        assertFalse(tracker.all.single().passed)
        assertTrue(tracker.all.single().distanceMeters.isNaN())
    }

    @Test
    fun emptyTrackerIsNotAnError() {
        val tracker = CheckpointTracker.empty()
        assertEquals(0, tracker.total)
        assertEquals(0, tracker.update(pointAt(0.0)).size)
        assertNull(tracker.nextCheckpoint())
    }

    @Test
    fun invalidFixIsIgnored() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))
        val invalid = GeoPoint(0.0, 0.0, CoordinateSystem.GCJ02)

        assertEquals(0, tracker.update(invalid).size)
        assertEquals(0, tracker.passedCount)
    }

    // ---- policy: sequential (policy=1) vs random (policy=0) --------------------------------

    /** `policy=1` (`RunSequencePImpl`): jumping to the third point does not count as reaching it. */
    @Test
    fun aSequentialRunRefusesToPassASkippedCheckpoint() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
                checkpoint(3, metersNorth = 2_000.0),
            ),
            sequential = true,
        )

        // Standing on the third point, with the first still untouched, passes nothing.
        assertEquals(0, tracker.update(pointAt(2_000.0)).size)
        assertEquals(0, tracker.passedCount)
        assertEquals(listOf(false, false, false), tracker.all.map { it.passed })

        // The first point is the only one that may flip.
        assertEquals(listOf(1), tracker.update(pointAt(1.0)).map { it.id })
        assertEquals(listOf(true, false, false), tracker.all.map { it.passed })

        // Revisiting the third point now reaches the second, not the third: order is enforced.
        assertEquals(listOf(2), tracker.update(pointAt(1_000.0)).map { it.id })
        assertEquals(listOf(true, true, false), tracker.all.map { it.passed })
    }

    /** `policy=0` (`RunRandomPImpl`): any unpassed point inside the radius counts. */
    @Test
    fun aRandomRunPassesWhicheverPointTheRunnerReaches() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
                checkpoint(3, metersNorth = 2_000.0),
            ),
        )

        assertEquals(listOf(3), tracker.update(pointAt(2_000.0)).map { it.id })
        assertEquals(listOf(false, false, true), tracker.all.map { it.passed })
    }

    @Test
    fun sequentialNextIsTheFirstUnpassedPointNotTheNearest() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
                // Closer than point 2, but listed last: it cannot be "next" under policy=1.
                checkpoint(3, metersNorth = 100.0),
            ),
            sequential = true,
        )

        assertEquals(1, tracker.nextCheckpoint()?.id)
        tracker.update(pointAt(1.0))
        assertEquals(2, tracker.nextCheckpoint()?.id)
    }

    @Test
    fun randomNextIsTheNearestUnpassedPoint() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
                checkpoint(3, metersNorth = 100.0),
            ),
        )

        tracker.update(pointAt(1.0))
        assertEquals(3, tracker.nextCheckpoint()?.id)
    }

    @Test
    fun orderIsTheOneBasedServerArrayIndex() {
        val tracker = CheckpointTracker(
            (1..5).map { checkpoint(it, metersNorth = it * 100.0) },
            sequential = true,
        )

        assertEquals(listOf(1, 2, 3, 4, 5), tracker.all.map { it.order })
        assertEquals(1, tracker.all.first().order)
        assertEquals(5, tracker.all.last().order)
    }

    @Test
    fun rebuildingKeepsPassesByIDAndCanSwitchMode() {
        val checkpoints = listOf(checkpoint(1, 0.0), checkpoint(2, 1_000.0))
        val tracker = CheckpointTracker(checkpoints, sequential = true)
        tracker.update(pointAt(1.0))
        assertEquals(1, tracker.passedCount)

        val rebuilt = tracker.rebuilt(checkpoints, sequential = false)
        assertEquals(1, rebuilt.passedCount)
        assertEquals(listOf(true, false), rebuilt.all.map { it.passed })
        assertEquals(listOf(1, 2), rebuilt.all.map { it.order })
        assertFalse(rebuilt.sequential)
    }
}
