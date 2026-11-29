package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `POST api/v560/get/1/distance/{d}` → checkpoints.
 *
 * The live data object is `{pointsResModels[], prizeResModel, sportStartTime}` (analysis
 * `.agents/knowledge/run-session-contract.md` §E). The parser used to look for `pointList` /
 * `points` / … — keys this endpoint never sends — so a 200 with five points became zero points,
 * `canStart` stayed false and the run screen had no start button at all.
 *
 * Each element carries **two** coordinate pairs: `glon/glat` in GCJ-02 and a bare `lon/lat` that is
 * **not** WGS-84 — across 109 live points the bare pair sits a steady ~962 m `+dlon/+dlat` from the
 * GCJ pair, BD-09 magnitude (`.agents/knowledge/geo-datums.md` §3). The fence,
 * the device fixes and the map are all GCJ-02, so `glon/glat` must win; the bare pair is a last
 * resort that goes through the BD-09 inverse, not the WGS-84 one (which would land 1289 m off).
 */
class CheckpointParserTest {
    @Test
    fun theLivePointsResModelsShapeIsParsed() {
        val points = CheckpointParser.parseEnvelope(LIVE_BODY)

        assertEquals(5, points.size)
        assertEquals("西南门旁", points.first().name)
        assertEquals(CoordinateSystem.GCJ02, points.first().point.system)
    }

    @Test
    fun theGcjPairWinsOverTheBarePair() {
        val points = CheckpointParser.parseEnvelope(LIVE_BODY)

        // Fourth point (学生宿舍4): glat/glon is what the map and the fence speak.
        val dorm = points[3]
        assertEquals("学生宿舍4", dorm.name)
        assertEquals(22.4771, dorm.point.latitude, 1e-9)
        assertEquals(113.4152, dorm.point.longitude, 1e-9)
        // The bare lon/lat copy sits ~962 m away and must not leak into the model.
        assertFalse(dorm.point.latitude == 22.4831)
        assertFalse(dorm.point.longitude == 113.4218)
        assertEquals(CoordinateSystem.GCJ02, dorm.point.system)
    }

    @Test
    fun aPointWithoutGlonGlatFallsBackThroughTheBd09Inverse() {
        val body = """
            {"error":10000,"data":{"pointsResModels":[
              {"lon":113.4218,"lat":22.4831,"isFixed":0,"pointName":"只有裸坐标的点"}
            ]}}
        """.trimIndent()

        val point = CheckpointParser.parseEnvelope(body).single()
        val expected = CoordinateTransforms.bd09ToGcj02(
            GeoPoint(22.4831, 113.4218, CoordinateSystem.BD09),
        )

        assertEquals(expected.latitude, point.point.latitude, 1e-9)
        assertEquals(expected.longitude, point.point.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, point.point.system)
        // Live measurement: the bare pair is ~962 m north-east of the GCJ pair (bearing 349–351°
        // from GCJ), so the inverse walks south-west.
        val shift = GeoMath.distanceMeters(GeoPoint(22.4831, 113.4218, CoordinateSystem.GCJ02), point.point)
        assertTrue("fallback must shift ~960 m, got $shift", shift in 900.0..1020.0)
        assertTrue("and toward the south-west", point.point.latitude < 22.4831 && point.point.longitude < 113.4218)
    }

    @Test
    fun isFixedIsReadAndDefaultsToFalse() {
        val points = CheckpointParser.parseEnvelope(LIVE_BODY)

        assertTrue(points[3].isFixed)
        assertEquals(1, points.count { it.isFixed })
        assertFalse(points[0].isFixed)
    }

    @Test
    fun legacyPointListKeysStillParse() {
        val body = """
            {"error":10000,"data":{"pointList":[
              {"id":1,"name":"东门","lat":22.4801,"lng":113.4201}
            ]}}
        """.trimIndent()

        val point = CheckpointParser.parseEnvelope(body).single()

        assertEquals("东门", point.name)
        // No `glat/glon`: the bare pair goes through the BD-09 inverse, labelled GCJ-02 after.
        assertEquals(CoordinateSystem.GCJ02, point.point.system)
        assertEquals(
            CoordinateTransforms.bd09ToGcj02(GeoPoint(22.4801, 113.4201, CoordinateSystem.BD09)).latitude,
            point.point.latitude,
            1e-9,
        )
    }

    private companion object {
        /** Key names and types copied from the captured response; the values are made up. */
        val LIVE_BODY = """
            {"error":10000,"message":"成功","data":{
              "pointsResModels":[
                {"lon":113.4220,"lat":22.4830,"isFixed":0,"pointName":"西南门旁","glon":113.4154,"glat":22.4770},
                {"lon":113.4210,"lat":22.4840,"isFixed":0,"pointName":"主干道2","glon":113.4144,"glat":22.4780},
                {"lon":113.4200,"lat":22.4850,"isFixed":0,"pointName":"学生宿舍6","glon":113.4134,"glat":22.4790},
                {"lon":113.4218,"lat":22.4831,"isFixed":1,"pointName":"学生宿舍4","glon":113.4152,"glat":22.4771},
                {"lon":113.4208,"lat":22.4841,"isFixed":0,"pointName":"图书馆","glon":113.4142,"glat":22.4781}
              ],
              "prizeResModel":{"prizeName":null,"logoUrl":null,"saveTime":0,"get":false,"open":false},
              "sportStartTime":1761782400000
            }}
        """.trimIndent()
    }
}
