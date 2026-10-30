package com.campusrun.client.ui.location

import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationProviderTest {
    private fun provider(
        source: FakeLocationSource = FakeLocationSource(),
        permission: LocationPermission = LocationPermission.GRANTED,
    ) = DefaultLocationProvider(
        source = source,
        permissions = FakePermissionGate(permission),
        nowMillis = { TestGeo.NOW },
    )

    @Test
    fun missingPermissionNeverTouchesSource() {
        val source = FakeLocationSource()
        val subject = provider(source, LocationPermission.NOT_REQUESTED)

        subject.start()

        assertEquals(LocationState.PermissionMissing, subject.state.value)
        assertEquals(0, source.started)
    }

    @Test
    fun disabledSystemLocationIsReportedSeparatelyFromPermission() {
        val source = FakeLocationSource(enabled = false)
        val subject = provider(source)

        subject.start()

        assertEquals(LocationState.ServiceDisabled, subject.state.value)
    }

    @Test
    fun validFixBecomesActive() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()
        assertEquals(LocationState.Acquiring, subject.state.value)

        val fix = TestGeo.fix(30.005, 120.005)
        source.emit(fix)

        val active = subject.state.value as LocationState.Active
        assertEquals(fix, active.fix)
    }

    @Test
    fun zeroZeroFixIsRejectedAndDoesNotBecomeActive() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()

        source.emit(TestGeo.fix(0.0, 0.0))

        assertTrue(subject.state.value is LocationState.Failed)
    }

    @Test
    fun invalidFixAfterAGoodOneKeepsTheGoodOne() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()
        val good = TestGeo.fix(30.005, 120.005)
        source.emit(good)

        source.emit(TestGeo.fix(0.0, 0.0))

        assertEquals(good, (subject.state.value as LocationState.Active).fix)
    }

    @Test
    fun startIsIdempotent() {
        val source = FakeLocationSource()
        val subject = provider(source)

        subject.start()
        subject.start()
        subject.start()

        assertEquals(1, source.started)
    }

    @Test
    fun stopReturnsToIdleAndAllowsRestart() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()
        source.emit(TestGeo.fix(30.005, 120.005))

        subject.stop()
        assertEquals(LocationState.Idle, subject.state.value)

        subject.start()
        assertEquals(2, source.started)
    }

    @Test
    fun recentLastKnownFixPaintsImmediately() {
        val source = FakeLocationSource(
            lastKnown = TestGeo.fix(30.004, 120.004, timestamp = TestGeo.NOW - 5_000),
        )
        val subject = provider(source)

        subject.start()

        assertTrue(subject.state.value is LocationState.Active)
    }

    @Test
    fun staleLastKnownFixIsIgnored() {
        val source = FakeLocationSource(
            lastKnown = TestGeo.fix(
                30.004,
                120.004,
                timestamp = TestGeo.NOW - DefaultLocationProvider.LAST_KNOWN_MAX_AGE_MILLIS - 1,
            ),
        )
        val subject = provider(source)

        subject.start()

        assertEquals(LocationState.Acquiring, subject.state.value)
    }

    @Test
    fun coarseOnlyPermissionStillStarts() {
        val source = FakeLocationSource()
        val subject = provider(source, LocationPermission.GRANTED_COARSE)

        subject.start()

        assertEquals(1, source.started)
    }

    @Test
    fun recheckNoticesTheToggleWentOffMidRunWithoutReRegistering() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()
        source.emit(TestGeo.fix(30.005, 120.005))
        assertEquals(1, source.started)

        source.enabled = false
        subject.recheck()

        assertEquals(LocationState.ServiceDisabled, subject.state.value)
        assertEquals(1, source.started)
    }

    @Test
    fun recheckKeepsALiveSubscriptionWhenNothingChanged() {
        val source = FakeLocationSource()
        val subject = provider(source)
        subject.start()
        val fix = TestGeo.fix(30.005, 120.005)
        source.emit(fix)

        subject.recheck()

        assertEquals(LocationState.Active(fix), subject.state.value)
        assertEquals(1, source.started)
    }

    @Test
    fun recheckStartsWhenUpdatesWereNotRunning() {
        val source = FakeLocationSource()
        val subject = provider(source)

        subject.recheck()

        assertEquals(LocationState.Acquiring, subject.state.value)
        assertEquals(1, source.started)
    }

    @Test
    fun refreshRestartsAfterSettingsChange() {
        val source = FakeLocationSource(enabled = false)
        val gate = FakePermissionGate(LocationPermission.GRANTED)
        val subject = DefaultLocationProvider(source, gate, nowMillis = { TestGeo.NOW })
        subject.start()
        assertEquals(LocationState.ServiceDisabled, subject.state.value)

        source.enabled = true
        subject.refresh()

        assertEquals(LocationState.Acquiring, subject.state.value)
    }
}
