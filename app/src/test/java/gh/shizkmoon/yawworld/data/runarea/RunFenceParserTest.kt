package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `POST api/v1/getGeoFenceForRun` → polygons.
 *
 * The live payload sends **`lon/lat/glon/glat`** per point — not `lng/glng` (`.agents/knowledge/api-endpoint-contracts.md` §2.6,
 * `.agents/knowledge/api-endpoint-contracts.md` §3.2 note 5). A parser keyed on `lng` reads 0 points
 * from a perfectly good response, which is the shape of the old "0 zones" defect.
 */
class RunFenceParserTest {
    @Test
    fun theLiveLonLatGlonGlatShapeIsParsed() {
        val set = RunFenceParser.parseEnvelope(GEOFENCE_BODY)

        assertEquals(1_733_276_813_000L, set.updateTime)
        assertEquals(1, set.fences.size)
        val fence = set.fences.single()
        assertEquals(1421, fence.id)
        assertEquals("***", fence.name)
        assertEquals(3, fence.boundary.size)

        val first = fence.boundary.first()
        // glon/glat are the GCJ-02 pair and are what the ring must carry.
        assertEquals(22.479294, first.latitude, 1e-9)
        assertEquals(113.416801, first.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, first.system)
    }

    @Test
    fun lngGlngIsNotTheFieldPairThisEndpointSends() {
        // A payload with only glon/glat (the live spelling) must still parse; a payload in the
        // other entity's lng/glng spelling parses too, but glon/glat always wins when both exist.
        val set = RunFenceParser.parseEnvelope(
            """{"error":10000,"data":{"updateTime":1,"geoFences":[{"id":9,"name":"n","points":[
                 {"glat":22.5,"glon":113.4,"lat":22.49,"lon":113.41},
                 {"glat":22.51,"glon":113.4,"lat":22.49,"lon":113.41},
                 {"glat":22.51,"glon":113.5,"lat":22.49,"lon":113.41}
               ]}]}}""",
        )

        assertEquals(22.5, set.fences.single().boundary.first().latitude, 1e-9)
        assertEquals(113.4, set.fences.single().boundary.first().longitude, 1e-9)
    }

    @Test
    fun aRepeatedClosingVertexIsDroppedForTheGeometryHelpers() {
        val set = RunFenceParser.parseEnvelope(
            """{"error":10000,"data":{"updateTime":1,"geoFences":[{"id":9,"name":"n","points":[
                 {"glat":22.50,"glon":113.40},
                 {"glat":22.50,"glon":113.41},
                 {"glat":22.51,"glon":113.41},
                 {"glat":22.50,"glon":113.40}
               ]}]}}""",
        )

        assertEquals(3, set.fences.single().boundary.size)
    }

    @Test
    fun aRingWithFewerThanThreePointsIsDroppedInsteadOfDrawnAsAZone() {
        val set = RunFenceParser.parseEnvelope(
            """{"error":10000,"data":{"updateTime":1,"geoFences":[{"id":9,"name":"n","points":[
                 {"glat":22.50,"glon":113.40},{"glat":22.51,"glon":113.41}
               ]}]}}""",
        )

        assertTrue(set.fences.isEmpty())
    }

    @Test
    fun containmentUsesTheGcjRing() {
        // ~2 km square around (22.48, 113.42), the same order as a campus fence.
        val fence = RunFenceParser.parseEnvelope(
            """{"error":10000,"data":{"updateTime":1,"geoFences":[{"id":1421,"name":"n","points":[
                 {"glat":22.47,"glon":113.41},{"glat":22.47,"glon":113.43},
                 {"glat":22.49,"glon":113.43},{"glat":22.49,"glon":113.41}
               ]}]}}""",
        ).fences.single()

        assertTrue(fence.contains(GeoPoint(22.4800, 113.4200, CoordinateSystem.GCJ02)))
        // ~1 km east of the ring.
        assertFalse(fence.contains(GeoPoint(22.4800, 113.4400, CoordinateSystem.GCJ02)))
    }

    @Test
    fun aBusinessErrorKeepsTheServerMessage() {
        try {
            RunFenceParser.parseEnvelope("""{"error":10137,"message":"请求不合法","data":null}""")
            fail("expected an error")
        } catch (error: gh.shizkmoon.yawworld.data.api.ApiException) {
            assertEquals("请求不合法", error.message)
        }
    }

    private companion object {
        /** Trimmed from the captured 200/10000 response (ids / names masked, 37 → 3 points). */
        const val GEOFENCE_BODY = """
        {"error":10000,"message":"成功","data":{"updateTime":1733276813000,"geoFences":[
          {"id":1421,"name":"***","points":[
            {"lon":113.423275,"lat":22.485514,"glon":113.416801,"glat":22.479294,"pointsNumber":1},
            {"lon":113.422691,"lat":22.485622,"glon":113.416218,"glat":22.479394,"pointsNumber":2},
            {"lon":113.422493,"lat":22.48548,"glon":113.416021,"glat":22.479249,"pointsNumber":3}
          ]}
        ]}}
        """
    }
}
