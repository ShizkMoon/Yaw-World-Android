package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The projection is the one transform everything shares; its contract is round-trip fidelity.
 *
 * The old renderer delegated this to MapLibre. The failure modes worth pinning without a device:
 * a tap must land on the point it was projected from, a drawn metre must be the same length
 * horizontally as vertically at the campus latitude (no east-west stretch), and the drawn window
 * must fill the canvas rather than clip.
 */
class MapProjectionTest {

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon, CoordinateSystem.GCJ02)

    // A window around the demo campus, about 1.2 km across.
    private val window = MapWindow(south = 22.469, west = 113.411, north = 22.480, east = 113.418)
    private val width = 1080f
    private val height = 800f
    private val projection = MapProjection(window, width, height)

    @Test
    fun aTapRoundTripsToTheSamePoint() {
        listOf(
            p(window.centreLat, window.centreLon),
            p(window.south + 1e-4, window.west + 1e-4),
            p(window.north - 1e-4, window.east - 1e-4),
        ).forEach { point ->
            val screen = projection.toScreen(point)
            val back = projection.toWorld(screen.x, screen.y)
            assertEquals(point.latitude, back.latitude, 1e-9)
            assertEquals(point.longitude, back.longitude, 1e-9)
        }
    }

    @Test
    fun theProjectedWindowFillsTheCanvasWithoutClipping() {
        val corners = listOf(
            projection.toScreen(p(window.south, window.west)),
            projection.toScreen(p(window.north, window.east)),
        )
        val drawnW = Math.abs(corners[1].x - corners[0].x)
        val drawnH = Math.abs(corners[1].y - corners[0].y)
        // The fit never exceeds the canvas on either axis, and fills the smaller one exactly.
        assertTrue(drawnW <= width + 0.5f)
        assertTrue(drawnH <= height + 0.5f)
        assertTrue("the window should span the full canvas height", drawnH > height * 0.95f)
    }

    @Test
    fun oneGroundMetreIsTheSameScreenLengthOnBothAxes() {
        val centre = p(window.centreLat, window.centreLon)
        val north = p(window.centreLat + 0.001, window.centreLon)
        val east = p(window.centreLat, window.centreLon + 0.001)
        val pxPerDegLat = Math.abs(projection.toScreen(north).y - projection.toScreen(centre).y)
        val pxPerDegLon = Math.abs(projection.toScreen(east).x - projection.toScreen(centre).x)
        // At ~22.5°N one degree of longitude covers cos(22.5°) ≈ 0.924 of the ground one degree
        // of latitude covers; after the aspect correction the screen lengths match.
        val ratio = (pxPerDegLon / pxPerDegLat).toDouble()
        val expected = Math.cos(Math.toRadians(window.centreLat))
        assertEquals(expected, ratio, 0.01)
    }

    @Test
    fun metresToPixelsAgreesWithTheGroundScale() {
        val centre = p(window.centreLat, window.centreLon)
        // 100 m north of the centre, measured through the projection itself.
        val dLat = 100.0 / MapWindow.LAT_METERS_PER_DEGREE
        val north = p(window.centreLat + dLat, window.centreLon)
        val measured = Math.abs(projection.toScreen(north).y - projection.toScreen(centre).y).toDouble()
        val claimed = projection.metersToPixels(100f).toDouble()
        assertEquals(claimed, measured, claimed * 0.01 + 1e-6)
    }
}
