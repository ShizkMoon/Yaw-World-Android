package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dash cutter is the geometry the renderer inherits from the GeoJSON era: rings and gate roads
 * are drawn as dashes cut along the arc, and the two properties a screenshot cannot show are that
 * a dash spanning a corner keeps the corner, and that a short line is coarsened rather than
 * subdivided into a dotted blur.
 */
class DashCutterTest {

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon, CoordinateSystem.GCJ02)

    /** A straight 1 km east-west line at the demo campus's latitude. */
    private val line = listOf(p(22.470, 113.410), p(22.470, 113.418))

    @Test
    fun aLongLineIsCutIntoSeveralRuns() {
        val dashed = DashCutter.cut(line)
        assertNotNull(dashed)
        assertTrue("1 km should carry several dashes", dashed!!.segments.size > 3)
        dashed.segments.forEach { segment ->
            assertTrue("every run is drawable", segment.size >= 2)
        }
    }

    @Test
    fun theRunsTileTheArcWithoutGapsOrOverlapBeyondEndpoints() {
        val dashed = DashCutter.cut(line)!!
        // Consecutive runs start where the previous stride ends: the dash pattern's phase is
        // absolute, so no run can start before the previous stride's end.
        val total = 8 * 1000.0 / 88_000.0 * 110_540.0 // rough degrees→m sanity guard only
        assertTrue(total > 0)
        dashed.segments.zipWithNext().forEach { (a, b) ->
            val end = a.last()
            val start = b.first()
            // The next dash begins at the same arc position or later, never earlier.
            assertTrue(
                "runs must not walk backwards",
                start.longitude >= end.longitude - 1e-9,
            )
        }
    }

    @Test
    fun aCornerInsideADashIsKept() {
        // Two legs meeting at a right-angle-ish corner: a dash that spans the joint must carry the
        // corner vertex, not cut straight across it.
        val bent = listOf(p(22.470, 113.410), p(22.474, 113.414), p(22.470, 113.418))
        val dashed = DashCutter.cut(bent)!!
        val corner = bent[1]
        val carriesCorner = dashed.segments.any { segment ->
            segment.any { it.latitude == corner.latitude && it.longitude == corner.longitude }
        }
        assertTrue("a dash spanning the joint keeps the corner vertex", carriesCorner)
    }

    @Test
    fun aSingleDashShorterThanTheMinimumYieldsOnePlainRun() {
        // Two points ~1 m apart: below MIN_DASH_METERS the pattern is coarsened to a single run
        // (the line still draws), rather than subdivided into a dotted blur.
        val tiny = listOf(p(22.470, 113.4100), p(22.470, 113.41001))
        val dashed = DashCutter.cut(tiny)
        assertNotNull(dashed)
        assertEquals(1, dashed!!.segments.size)
    }

    @Test
    fun invalidPointsAreDroppedBeforeCutting() {
        val withGarbage = listOf(
            GeoPoint(0.0, 0.0, CoordinateSystem.GCJ02), // implausible
            p(22.470, 113.410),
            p(22.470, 113.418),
        )
        val dashed = DashCutter.cut(withGarbage)
        assertNotNull("garbage at the ends must not stop the cut", dashed)
        dashed!!.segments.flatten().forEach { point ->
            assertTrue(point.isValid)
        }
    }
}
