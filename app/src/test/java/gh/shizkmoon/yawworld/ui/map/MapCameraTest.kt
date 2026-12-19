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

    private fun visibleSpans(camera: MapCamera, widthPx: Float, heightPx: Float): Pair<Double, Double> {
        val window = camera.window
        val lonAdj = window.lonScaleFactor(window.centreLat)
        val scale = minOf(widthPx / (window.lonSpan * lonAdj), heightPx / window.latSpan)
        return (heightPx / scale) to (widthPx / (scale * lonAdj))
    }

    @Test
    fun aZoomedOutPanMayHideAtMostHalfTheDataPerSide() {
        val camera = MapCamera.fromFrame(campusFrame)
        val (visibleLat, visibleLon) = visibleSpans(camera, 1000f, 1000f)
        val centreLat = (campusFrame.south + campusFrame.north) / 2
        val centreLon = (campusFrame.west + campusFrame.east) / 2
        val panEast = camera.pannedBy(0.0, 10.0).clampedTo(campusFrame, 1000f, 1000f)
        assertEquals(centreLon + visibleLon / 2, panEast.window.centreLon, 1e-12)
        val panWest = camera.pannedBy(0.0, -10.0).clampedTo(campusFrame, 1000f, 1000f)
        assertEquals(centreLon - visibleLon / 2, panWest.window.centreLon, 1e-12)
        val panNorth = camera.pannedBy(10.0, 0.0).clampedTo(campusFrame, 1000f, 1000f)
        assertEquals(centreLat + visibleLat / 2, panNorth.window.centreLat, 1e-12)
        val panSouth = camera.pannedBy(-10.0, 0.0).clampedTo(campusFrame, 1000f, 1000f)
        assertEquals(centreLat - visibleLat / 2, panSouth.window.centreLat, 1e-12)
    }

    @Test
    fun aLetterboxedCanvasGetsTheSameHalfOverhangSideways() {
        // Tall, narrow data in a wide canvas: the projection centres the drawn window, so the
        // old window-based clamp allowed only a sliver of horizontal overhang.
        val tall = GeoFrame(south = 0.0, west = 0.0, north = 10.0, east = 1.0)
        val camera = MapCamera.fromFrame(tall)
        val (_, visibleLon) = visibleSpans(camera, 1000f, 600f)
        val pan = camera.pannedBy(0.0, 100.0).clampedTo(tall, 1000f, 600f)
        assertEquals(0.5 + visibleLon / 2, pan.window.centreLon, 1e-12)
        // The canvas's west edge sits on the data centre: half the data width is off-canvas.
        assertEquals(0.5, pan.window.centreLon - visibleLon / 2, 1e-12)
    }

    @Test
    fun aTinyPanDoesNotSnapTheWindowToTheDataEdge() {
        val camera = MapCamera.fromFrame(campusFrame)
        val moved = camera.pannedBy(0.0, 1e-4).clampedTo(campusFrame, 1000f, 1000f)
        assertEquals(camera.window.centreLon + 1e-4, moved.window.centreLon, 1e-12)
    }

    @Test
    fun aZoomedInWindowStaysInsideTheData() {
        val bounds = GeoFrame(south = 0.0, west = 0.0, north = 10.0, east = 10.0)
        val far = MapCamera(MapWindow(south = 19.0, west = 19.0, north = 21.0, east = 21.0))
        val clamped = far.clampedTo(bounds, 200f, 200f)
        // A 2-degree window inside 10-degree data still stops flush at the data edge.
        assertEquals(10.0, clamped.window.east, 1e-12)
        assertEquals(8.0, clamped.window.west, 1e-12)
        assertEquals(10.0, clamped.window.north, 1e-12)
        assertEquals(8.0, clamped.window.south, 1e-12)
    }

    @Test
    fun fenceBoundsTakeTheValidFencePoints() {
        val fence = GeoFrame(south = 1.0, west = 1.0, north = 2.0, east = 2.0)
        assertEquals(fence, MapCamera.fenceBounds(listOf(rect(fence))))
        assertNull(MapCamera.fenceBounds(emptyList()))
        // Invalid points (and lone spots, which cannot form a polygon) do not reach the bounds.
        val withGarbage = rect(fence) + p(30.0, 120.0).copy(latitude = Double.NaN)
        assertEquals(fence, MapCamera.fenceBounds(listOf(withGarbage)))
    }
}
