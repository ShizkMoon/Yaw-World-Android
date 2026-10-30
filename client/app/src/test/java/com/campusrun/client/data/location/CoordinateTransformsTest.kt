package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateTransformsTest {
    // Reference vector produced by the public eviltransform algorithm for a Hangzhou point.
    private val hangzhouWgs = GeoPoint(30.2568, 120.1195, CoordinateSystem.WGS84)
    private val hangzhouGcj = GeoPoint(30.25451907185348, 120.12428020161751, CoordinateSystem.GCJ02)

    @Test
    fun wgs84ToGcj02MatchesReferenceVector() {
        val result = CoordinateTransforms.wgs84ToGcj02(hangzhouWgs)
        assertEquals(CoordinateSystem.GCJ02, result.system)
        assertEquals(hangzhouGcj.latitude, result.latitude, 1e-9)
        assertEquals(hangzhouGcj.longitude, result.longitude, 1e-9)
    }

    @Test
    fun offsetIsHundredsOfMetresNotNoise() {
        val offset = GeoMath.distanceMeters(hangzhouWgs, hangzhouGcj)
        assertTrue("offset was $offset m", offset in 300.0..800.0)
    }

    @Test
    fun roundTripReturnsOriginalWithinOneMetre() {
        val back = CoordinateTransforms.gcj02ToWgs84(hangzhouGcj)
        assertEquals(CoordinateSystem.WGS84, back.system)
        assertTrue(GeoMath.distanceMeters(hangzhouWgs, back) < 1.0)
    }

    @Test
    fun outsideChinaIsIdentity() {
        val tokyo = GeoPoint(35.681236, 139.767125, CoordinateSystem.WGS84)
        val converted = CoordinateTransforms.wgs84ToGcj02(tokyo)
        assertEquals(tokyo.latitude, converted.latitude, 0.0)
        assertEquals(tokyo.longitude, converted.longitude, 0.0)
        assertEquals(CoordinateSystem.GCJ02, converted.system)
        assertFalse(CoordinateTransforms.isInChina(tokyo.latitude, tokyo.longitude))
    }

    @Test
    fun bd09RoundTripReturnsGcj02() {
        val bd = CoordinateTransforms.gcj02ToBd09(hangzhouGcj)
        assertEquals(CoordinateSystem.BD09, bd.system)
        val back = CoordinateTransforms.bd09ToGcj02(bd)
        assertTrue(GeoMath.distanceMeters(hangzhouGcj, back) < 0.5)
    }

    @Test
    fun alreadyTaggedPointIsUntouched() {
        assertEquals(hangzhouGcj, CoordinateTransforms.wgs84ToGcj02(hangzhouGcj))
    }
}
