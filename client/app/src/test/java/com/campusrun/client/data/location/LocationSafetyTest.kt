package com.campusrun.client.data.location

import com.campusrun.client.ui.location.TestGeo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSafetyTest {

    private val now = TestGeo.NOW

    @Test
    fun `fresh tight gps fix is good`() {
        val verdict = LocationSafety.assess(TestGeo.fix(30.0, 120.0), now)

        assertEquals(LocationSafety.Trust.GOOD, verdict.trust)
        assertTrue(verdict.usableForTrack)
        assertTrue(verdict.issues.isEmpty())
    }

    @Test
    fun `mock outranks an otherwise perfect fix`() {
        val fix = TestGeo.fix(30.0, 120.0, accuracy = 3f, mock = true)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.MOCK, verdict.trust)
        assertFalse(verdict.usableForTrack)
        assertEquals(1, verdict.issues.size)
        assertTrue(verdict.issues.first().contains("模拟位置"))
    }

    @Test
    fun `stale fix is not usable even with high accuracy`() {
        val fix = TestGeo.fix(30.0, 120.0, accuracy = 3f, timestamp = now - 120_000L)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.STALE, verdict.trust)
        assertFalse(verdict.usableForTrack)
    }

    @Test
    fun `fix just inside the stale window is still good`() {
        val fix = TestGeo.fix(30.0, 120.0, timestamp = now - 29_000L)

        assertEquals(LocationSafety.Trust.GOOD, LocationSafety.assess(fix, now).trust)
    }

    @Test
    fun `missing accuracy is coarse`() {
        val fix = TestGeo.fix(30.0, 120.0, accuracy = Float.NaN)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.COARSE, verdict.trust)
        assertTrue(verdict.issues.single().contains("精度"))
    }

    @Test
    fun `accuracy beyond the coarse threshold is coarse and reports the number`() {
        val fix = TestGeo.fix(30.0, 120.0, accuracy = 120f)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.COARSE, verdict.trust)
        assertTrue(verdict.issues.single().contains("120"))
    }

    @Test
    fun `network provider is weak but still usable`() {
        val fix = TestGeo.fix(30.0, 120.0, accuracy = 20f, provider = "network")

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.WEAK, verdict.trust)
        assertTrue(verdict.usableForTrack)
        assertEquals("网络定位，精度和稳定性低于 GPS", verdict.issues.single())
    }

    @Test
    fun `gps with zero satellites is weak not wrong`() {
        val fix = TestGeo.fix(30.0, 120.0, satellites = 0)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.WEAK, verdict.trust)
        assertTrue(verdict.usableForTrack)
    }

    @Test
    fun `invalid point is refused before staleness is considered`() {
        val fix = TestGeo.fix(0.0, 0.0, timestamp = now - 120_000L)

        val verdict = LocationSafety.assess(fix, now)

        assertEquals(LocationSafety.Trust.COARSE, verdict.trust)
        assertFalse(verdict.usableForTrack)
    }

    @Test
    fun `sentinels mirror the values the official client sends`() {
        val verdict = LocationSafety.assess(TestGeo.fix(30.0, 120.0), now)

        assertEquals(1, verdict.mockGpsStrategy)
        assertEquals(0, verdict.mockGpsProbability)
        assertEquals(0.0, verdict.disToRealLocation, 0.0)
        assertEquals(1, LocationSafety.MOCK_GPS_STRATEGY_UNDETERMINED)
        assertEquals(0, LocationSafety.MOCK_GPS_PROBABILITY_UNKNOWN)
        assertEquals(0.0, LocationSafety.DIS_TO_REAL_LOCATION_UNAVAILABLE, 0.0)
    }
}
