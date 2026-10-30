package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoMathTest {
    @Test
    fun oneDegreeOfLatitudeIsAbout111Kilometres() {
        val a = GeoPoint(30.0, 120.0)
        val b = GeoPoint(31.0, 120.0)
        assertEquals(111_195.0, GeoMath.distanceMeters(a, b), 50.0)
    }

    @Test
    fun zeroZeroAndOutOfRangeAreRejected() {
        assertFalse(GeoPoint(0.0, 0.0).isValid)
        assertFalse(GeoPoint(91.0, 120.0).isValid)
        assertFalse(GeoPoint(30.0, 181.0).isValid)
        assertFalse(GeoPoint(Double.NaN, 120.0).isValid)
        assertTrue(GeoPoint(30.0, 120.0).isValid)
    }

    @Test
    fun compassLabelsCoverTheCircle() {
        assertEquals("北", GeoMath.compassLabel(0.0))
        assertEquals("北", GeoMath.compassLabel(359.0))
        assertEquals("东", GeoMath.compassLabel(90.0))
        assertEquals("南", GeoMath.compassLabel(180.0))
        assertEquals("西", GeoMath.compassLabel(270.0))
    }

    @Test
    fun pathLengthSkipsImpossibleJumps() {
        val a = GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02)
        val b = GeoPoint(30.0010, 120.0000, CoordinateSystem.GCJ02)   // ~111 m
        val jump = GeoPoint(30.5000, 120.0000, CoordinateSystem.GCJ02) // ~55 km away
        val c = GeoPoint(30.5005, 120.0000, CoordinateSystem.GCJ02)
        assertEquals(111.0, GeoMath.pathLengthMeters(listOf(a, b)), 3.0)
        // The 55 km jump contributes 0, only the short second leg counts.
        val withJump = GeoMath.pathLengthMeters(listOf(a, b, jump, c))
        assertEquals(111.0 + GeoMath.distanceMeters(jump, c), withJump, 3.0)
    }

    @Test
    fun pointInPolygon() {
        val ring = listOf(
            GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
            GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
        )
        assertTrue(GeoMath.contains(GeoPoint(30.0050, 120.0050, CoordinateSystem.GCJ02), ring))
        assertFalse(GeoMath.contains(GeoPoint(29.9900, 120.0050, CoordinateSystem.GCJ02), ring))
    }

    @Test
    fun distanceToPolygonEdgeIsZeroInsideAndPositiveOutside() {
        val ring = listOf(
            GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
            GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
        )
        assertEquals(0.0, GeoMath.distanceToPolygonEdge(GeoPoint(30.005, 120.005, CoordinateSystem.GCJ02), ring), 0.0)
        val outside = GeoPoint(29.9990, 120.0050, CoordinateSystem.GCJ02) // ~111 m south of the edge
        assertEquals(111.0, GeoMath.distanceToPolygonEdge(outside, ring), 3.0)
        // The nearest point must sit on the southern edge.
        val nearest = GeoMath.nearestPointOnPolygon(outside, ring)
        assertEquals(30.0000, nearest.latitude, 1e-6)
    }

    @Test
    fun centroidOfASquareIsItsCentre() {
        val ring = listOf(
            GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
            GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
        )
        val centre = GeoMath.centroid(ring)
        assertEquals(30.005, centre.latitude, 1e-9)
        assertEquals(120.005, centre.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, centre.system)
    }
}
