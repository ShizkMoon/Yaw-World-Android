package com.campusrun.client.data.location

import com.campusrun.client.data.api.ApiException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The run-area polygons live in `api/v1/getGeoFenceForRun`, not in `campus/zonelist`.
 *
 * Before this change the repository parsed the zonelist (identity-only) response as geometry and
 * got 0 zones, so the map had nothing to draw. Two rules survive the change: a failure is a
 * readable failure, and an empty answer is never invented from bundled data.
 */
class RemoteCampusZoneRepositoryTest {
    @Test
    fun zonesComeFromTheGeofenceRings() = runTest {
        val fences = FakeFenceRepository(
            Result.success(
                RunFenceSet(
                    updateTime = 1_733_276_813_000L,
                    fences = listOf(
                        RunFence(
                            id = 1421,
                            name = "东区操场",
                            boundary = listOf(
                                GeoPoint(22.4855, 113.4168, CoordinateSystem.GCJ02),
                                GeoPoint(22.4856, 113.4227, CoordinateSystem.GCJ02),
                                GeoPoint(22.4793, 113.4226, CoordinateSystem.GCJ02),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val zones = RemoteCampusZoneRepository(fences).loadZones().getOrThrow()

        assertEquals(1, zones.size)
        assertEquals(1421, zones.single().id)
        assertEquals("东区操场", zones.single().name)
        assertEquals(3, zones.single().boundary.size)
        assertTrue(zones.single().boundary.all { it.system == CoordinateSystem.GCJ02 })
    }

    @Test
    fun anEmptyFenceSetIsAFailureAndNotAnEmptyZoneList() = runTest {
        val result = RemoteCampusZoneRepository(
            FakeFenceRepository(Result.success(RunFenceSet(0L, emptyList()))),
        ).loadZones()

        assertTrue(result.isFailure)
        assertEquals("服务端没有返回跑区围栏", result.exceptionOrNull()?.message)
        assertEquals(RunChainStage.FENCE, (result.exceptionOrNull() as RunChainUnavailable).stage)
    }

    @Test
    fun a401NeverSurfacesAsARawHttpStatusLine() = runTest {
        val error = ApiException("HTTP 401: 头信息不全", code = 401)
        val result = RemoteCampusZoneRepository(FakeFenceRepository(Result.failure(error))).loadZones()

        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("got: $message", message.contains("拿不到跑区围栏"))
        assertTrue("got: $message", !message.contains("HTTP 401"))
    }

    @Test
    fun aNetworkErrorIsReportedAsANetworkError() = runTest {
        val result = RemoteCampusZoneRepository(
            FakeFenceRepository(Result.failure(IOException("timeout"))),
        ).loadZones()

        assertEquals("网络连接失败，拿不到跑区围栏", result.exceptionOrNull()?.message)
    }

    @Test
    fun zonelistShapeStillCarriesNoPolygonAndIsNotInvented() {
        // Kept as documentation of the contract that caused the defect: identity only, 0 zones.
        val zones = CampusZoneParser.parseCampusList(
            """{"error":10000,"message":"成功","data":[
              {"name":"广东***","unid":18401,"allowChange":true},
              {"name":"广东***","unid":18402,"allowChange":true}
            ]}""",
        )

        assertTrue(zones.isEmpty())
    }

    private class FakeFenceRepository(private val result: Result<RunFenceSet>) : RunFenceRepository {
        override suspend fun load(): Result<RunFenceSet> = result
    }
}
