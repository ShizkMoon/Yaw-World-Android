package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The canvas map is drawn with [MapProjection], so its geometry is pinned here rather than in
 * Compose instrumentation tests: a wrong projection puts the runner off their own map.
 */
class MapProjectionTest {
    private val origin = GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02)

    /** One degree of latitude at the test latitude, in metres (equirectangular approximation). */
    private val metersPerDegLat = 111_320.0

    @Test
    fun northIsUpAndEastIsRight() {
        val projection = MapProjection.around(origin, widthPx = 400f, heightPx = 400f, metersPerSide = 400.0)
        val centre = projection.toPixel(origin)
        val north = projection.toPixel(
            GeoPoint(origin.latitude + 0.001, origin.longitude, CoordinateSystem.GCJ02),
        )
        val east = projection.toPixel(
            GeoPoint(origin.latitude, origin.longitude + 0.001, CoordinateSystem.GCJ02),
        )

        assertEquals(400f / 2f, centre.x, 0.01f)
        assertEquals(400f / 2f, centre.y, 0.01f)
        assertTrue("north must be drawn above the centre", north.y < centre.y)
        assertTrue("east must be drawn right of the centre", east.x > centre.x)
    }

    @Test
    fun scaleIsMetricAndMatchesPixelsPerMeter() {
        val side = 400.0
        val projection = MapProjection.around(origin, widthPx = 400f, heightPx = 400f, metersPerSide = side)

        // 1 px = side/400 m, i.e. one metre per pixel for a 400 m square.
        assertEquals(1.0, projection.metersForPixels(1f), 1e-6)
        assertEquals(40.0, projection.metersForPixels(40f), 1e-6)

        // Moving 100 m north should move 100 px up.
        val moved = projection.toPixel(
            GeoPoint(
                origin.latitude + 100.0 / metersPerDegLat,
                origin.longitude,
                CoordinateSystem.GCJ02,
            ),
        )
        assertEquals(100f, 200f - moved.y, 0.5f)
    }

    @Test
    fun fitKeepsEveryInputPointInsideThePaddedCanvas() {
        val points = listOf(
            GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
            GeoPoint(30.0040, 120.0030, CoordinateSystem.GCJ02),
            GeoPoint(30.0020, 120.0050, CoordinateSystem.GCJ02),
        )
        val projection = MapProjection.fit(points, widthPx = 320f, heightPx = 260f, paddingPx = 20f)

        points.forEach { point ->
            val px = projection.toPixel(point)
            assertTrue("x out of canvas: ${px.x}", px.x in -0.5f..320.5f)
            assertTrue("y out of canvas: ${px.y}", px.y in -0.5f..260.5f)
        }
    }

    @Test
    fun degenerateInputFallsBackToAFixedScaleAroundThePoint() {
        val single = listOf(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02))
        val projection = MapProjection.fit(single, widthPx = 300f, heightPx = 300f, fallbackMetersPerSide = 300.0)

        assertTrue(projection.pixelsPerMeter > 0f)
        val centre = projection.toPixel(single.first())
        assertEquals(150f, centre.x, 0.5f)
        assertEquals(150f, centre.y, 0.5f)

        val empty = MapProjection.fit(emptyList(), widthPx = 300f, heightPx = 300f)
        assertTrue("an empty map must still be projectable", empty.pixelsPerMeter > 0f)
    }

    @Test
    fun scaleBarPicksARoundNumberThatFits() {
        val projection = MapProjection.around(origin, widthPx = 400f, heightPx = 400f, metersPerSide = 400.0)
        val bar = projection.scaleBar(maxPixels = 100f)

        assertEquals(100.0, bar.meters, 1e-9)
        assertEquals(100f, bar.pixels, 0.01f)

        val wide = MapProjection.around(origin, widthPx = 400f, heightPx = 400f, metersPerSide = 4_000.0)
        val wideBar = wide.scaleBar(maxPixels = 100f)
        assertEquals(1000.0, wideBar.meters, 1e-9)
        assertTrue(wideBar.pixels <= 100f)
    }

    @Test
    fun roundTripThroughPixelsLandsBackOnTheSameMetre() {
        val projection = MapProjection.around(origin, widthPx = 500f, heightPx = 500f, metersPerSide = 500.0)
        // Longitude degrees are shorter than latitude degrees by cos(lat).
        val cosLat = kotlin.math.cos(Math.toRadians(origin.latitude))
        val target = GeoPoint(
            origin.latitude + 37.0 / metersPerDegLat,
            origin.longitude + 21.0 / (metersPerDegLat * cosLat),
            CoordinateSystem.GCJ02,
        )
        val px = projection.toPixel(target)
        val metersPerPixel = 1.0 / projection.pixelsPerMeter
        val dxMeters = (px.x - 250f) * metersPerPixel
        val dyMeters = (250f - px.y) * metersPerPixel

        assertEquals(21.0, dxMeters, 1.0)
        assertEquals(37.0, dyMeters, 1.0)
    }
}
