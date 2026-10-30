package com.campusrun.client.ui.location

import com.campusrun.client.MainDispatcherRule
import com.campusrun.client.data.location.CampusLocator
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CoordinateTransforms
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.ZoneMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun build(
        source: FakeLocationSource = FakeLocationSource(),
        zones: FakeZoneRepository = FakeZoneRepository(listOf(TestGeo.zone)),
        permission: LocationPermission = LocationPermission.GRANTED,
    ): Pair<LocationViewModel, FakeLocationSource> {
        val provider = DefaultLocationProvider(
            source = source,
            permissions = FakePermissionGate(permission),
            nowMillis = { TestGeo.NOW },
        )
        return LocationViewModel(zones, provider) to source
    }

    @Test
    fun zonesLoadOnInit() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, _) = build()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.zones.size)
        assertEquals("江城大学 · 东湖校区", vm.uiState.value.zones.first().name)
        assertEquals(ZoneMatch.NoFix, vm.uiState.value.match)
    }

    @Test
    fun zoneFailureIsSurfacedAndRetryRecovers() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val repository = FakeZoneRepository(failure = "网络不可用")
        val (vm, _) = build(zones = repository)
        advanceUntilIdle()
        assertEquals("网络不可用", vm.uiState.value.zonesError)

        repository.failure = null
        repository.zones = listOf(TestGeo.zone)
        vm.reloadZones()
        advanceUntilIdle()

        assertEquals(null, vm.uiState.value.zonesError)
        assertEquals(1, vm.uiState.value.zones.size)
    }

    @Test
    fun fixInsideZoneProducesInsideMatch() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, source) = build()
        advanceUntilIdle()

        vm.onPermissionResult(LocationPermission.GRANTED)
        source.emit(TestGeo.insideZoneFix())
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.location is LocationState.Active)
        val match = state.match as ZoneMatch.Inside
        assertEquals("江城大学 · 东湖校区", match.zone.name)
        assertNotNull(match.nearestCheckpoint)
        assertTrue(match.checkpointDistanceMeters > 0)
    }

    @Test
    fun fixOutsideZoneReportsDistanceAndBearing() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, source) = build()
        advanceUntilIdle()
        vm.onPermissionResult(LocationPermission.GRANTED)

        // ~1.1 km south of the southern edge (GCJ-02 point, converted back for the WGS-84 fix).
        val outsideGcj = GeoPoint(29.9900, 120.0050, CoordinateSystem.GCJ02)
        val outsideWgs = CoordinateTransforms.gcj02ToWgs84(outsideGcj)
        source.emit(TestGeo.fix(outsideWgs.latitude, outsideWgs.longitude))
        advanceUntilIdle()

        val match = vm.uiState.value.match as ZoneMatch.Outside
        assertEquals(1_110.0, match.distanceMeters, 60.0)
        // The zone is to the north of us.
        assertTrue("bearing=${match.bearingDegrees}", match.bearingDegrees in 340.0..360.0 || match.bearingDegrees < 20.0)
    }

    @Test
    fun permissionDeniedLeavesLocationMissingNotFailed() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = FakeLocationSource()
        val (vm, _) = build(source = source, permission = LocationPermission.NOT_REQUESTED)
        advanceUntilIdle()

        vm.onPermissionResult(LocationPermission.DENIED)
        advanceUntilIdle()

        assertEquals(LocationPermission.DENIED, vm.uiState.value.permission)
        assertEquals(0, source.started)
        assertEquals("未启动", vm.uiState.value.statusLabel)
    }

    @Test
    fun mockFixIsLabelledInsteadOfHidden() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, source) = build()
        advanceUntilIdle()
        vm.onPermissionResult(LocationPermission.GRANTED)

        val inside = TestGeo.insideZoneFix()
        source.emit(inside.copy(isMock = true))
        advanceUntilIdle()

        assertEquals("模拟位置", vm.uiState.value.statusLabel)
    }

    @Test
    fun zoneListEmptyMeansNoZonesButFixIsStillShown() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, source) = build(zones = FakeZoneRepository(emptyList()))
        advanceUntilIdle()
        vm.onPermissionResult(LocationPermission.GRANTED)
        source.emit(TestGeo.fix(30.0, 120.0))
        advanceUntilIdle()

        assertEquals(ZoneMatch.NoZones, vm.uiState.value.match)
        assertTrue(vm.uiState.value.hasFix)
    }

    @Test
    fun coarseFixLabel() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val (vm, source) = build()
        advanceUntilIdle()
        vm.onPermissionResult(LocationPermission.GRANTED)
        source.emit(TestGeo.fix(30.0, 120.0, accuracy = 200f))
        advanceUntilIdle()

        assertEquals("精度较低", vm.uiState.value.statusLabel)
    }

    @Test
    fun locatorFormatsAndWalkTimesAreSane() {
        assertEquals("820 m", CampusLocator.formatDistance(820.0))
        assertEquals("1.2 km", CampusLocator.formatDistance(1234.0))
        assertEquals(10, CampusLocator.walkingMinutes(820.0))
        assertEquals(0, CampusLocator.walkingMinutes(0.0))
    }

    @Test
    fun walkHintIsSuppressedBeyondCampusScale() {
        assertEquals("走约 10 分钟", CampusLocator.walkingHint(820.0))
        assertEquals(null, CampusLocator.walkingHint(1_091_900.0))
        assertEquals(null, CampusLocator.walkingHint(Double.NaN))
    }
}
