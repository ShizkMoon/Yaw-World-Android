package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera is the only mutable state the renderer owns; its contract is what the runner feels.
 *
 * Three rules are checkable on the JVM and invisible in a screenshot: the fit subject order (fence
 * first, school frame as fallback, track alone on a history page), the clamp (a pan cannot push
 * the drawn geometry off the canvas), and the follow (a fix outside every fence must not move the
 * camera — a cold-start cell-tower fix cannot zoom the campus away).
 */
class MapCameraTest {

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon, CoordinateSystem.GCJ02)

    private val campusFrame = GeoFrame(south = 22.469, west = 113.411, north = 22.480, east = 113.418)

    private fun rect(frame: GeoFrame): List<GeoPoint> = listOf(
        p(frame.south, frame.west),
        p(frame.south, frame.east),
        p(frame.north, frame.east),
        p(frame.north, frame.west),
    )

    @Test
    fun theFitOpensOnTheFenceWhenThereIsOne() {
        val fence = rect(campusFrame)
        val school = SchoolRoads(
            digest = "d", label = "L", sourceUrl = "",
            roads = emptyList(), rings = emptyList(), areas = emptyList(),
            frame = GeoFrame(south = 20.0, west = 110.0, north = 25.0, east = 115.0),
        )
        val camera = MapCamera.fitted(fence, school.frame)
        // The window hugs the fence, not the (huge) school frame.
        assertTrue(camera.window.south > 20.0)
        assertTrue(camera.window.north < 25.0)
    }

    @Test
    fun withoutAFenceTheFitFallsBackToTheSchoolFrame() {
        val camera = MapCamera.fitted(emptyList(), campusFrame)
        // Padded by a quarter, so slightly larger than the frame itself.
        assertTrue(camera.window.south < campusFrame.south)
        assertTrue(camera.window.north > campusFrame.north)
        assertTrue(camera.window.west < campusFrame.west)
        assertTrue(camera.window.east > campusFrame.east)
    }

    @Test
    fun aZoomedCameraShrinksAroundTheCentre() {
        val camera = MapCamera.fromFrame(campusFrame)
        val zoomed = camera.zoomed(2.0)
        assertEquals(camera.window.centreLat, zoomed.window.centreLat, 1e-12)
        assertEquals(camera.window.centreLon, zoomed.window.centreLon, 1e-12)
        assertTrue(zoomed.window.latSpan < camera.window.latSpan)
        assertEquals(camera.window.latSpan / 2, zoomed.window.latSpan, 1e-12)
    }

    @Test
    fun zoomIsClampedToTheCameraBounds() {
        val camera = MapCamera.fromFrame(campusFrame)
        assertEquals(MapCamera.MAX_ZOOM, camera.zoomed(1e6).zoom, 0.0)
        assertEquals(MapCamera.MIN_ZOOM, camera.zoomed(1e-6).zoom, 0.0)
    }

    @Test
    fun aFixOutsideEveryFenceDoesNotMoveTheCamera() {
        val fences = listOf(rect(campusFrame))
        val outside = p(30.0, 120.0)
        assertTrue(!MapCamera.followsCamera(outside, fences))
        // Empty fences mean offline/demo: there is nothing to be outside of.
        assertTrue(MapCamera.followsCamera(outside, emptyList()))
        val inside = p(22.474, 113.414)
        assertTrue(MapCamera.followsCamera(inside, fences))
    }

    @Test
    fun centredOnShiftsTheWindowToThePoint() {
        val camera = MapCamera.fromFrame(campusFrame)
        val target = p(22.475, 113.416)
        val moved = camera.centredOn(target)
        assertEquals(target.latitude, moved.window.centreLat, 1e-12)
        assertEquals(target.longitude, moved.window.centreLon, 1e-12)
        // The window size is unchanged: follow recentres, never zooms.
        assertEquals(camera.window.latSpan, moved.window.latSpan, 1e-12)
    }
}
