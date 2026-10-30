package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `POST api/v560/get/1/distance/{d}` → checkpoints.
 *
 * The live data object is `{pointsResModels[], prizeResModel, sportStartTime}` (analysis
 * findings 2026-10-30-run-points-probe-authed §E). The parser used to look for `pointList` /
 * `points` / … — keys this endpoint never sends — so a 200 with five points became zero points,
 * `canStart` stayed false and the run screen had no start button at all.
 *
 * Each element carries **two** coordinate pairs: `lon/lat` in WGS-84 and `glon/glat` in GCJ-02.
 * The fence, the device fixes and the map are all GCJ-02, so `glon/glat` must win; the WGS pair is
 * only a last resort and is marked as GCJ-02 when used (700 m opt-in, not 700 m silent shift).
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
    fun theGcjPairWinsOverTheWgsPair() {
        val points = CheckpointParser.parseEnvelope(LIVE_BODY)

        // Fourth point (学生宿舍4): glat/glon is what the map and the fence speak.
        val dorm = points[3]
        assertEquals("学生宿舍4", dorm.name)
        assertEquals(22.4771, dorm.point.latitude, 1e-9)
        assertEquals(113.4152, dorm.point.longitude, 1e-9)
        // The WGS-84 copy sits ~700 m away and must not leak into the model.
        assertFalse(dorm.point.latitude == 22.4831)
        assertFalse(dorm.point.longitude == 113.4218)
        assertEquals(CoordinateSystem.GCJ02, dorm.point.system)
    }

    @Test
    fun aPointWithoutGlonGlatFallsBackToLonLatTransformed() {
        val body = """
            {"error":10000,"data":{"pointsResModels":[
              {"lon":113.4218,"lat":22.4831,"isFixed":0,"pointName":"只有 WGS 的点"}
            ]}}
        """.trimIndent()

        val point = CheckpointParser.parseEnvelope(body).single()
        val expected = CoordinateTransforms.wgs84ToGcj02(
            GeoPoint(22.4831, 113.4218, CoordinateSystem.WGS84),
        )

        assertEquals(expected.latitude, point.point.latitude, 1e-9)
        assertEquals(expected.longitude, point.point.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, point.point.system)
        // Copying the WGS numbers as GCJ-02 would be ~500 m off; the transform is the whole point.
        assertTrue(
            "fallback must shift the point, not copy it",
            GeoMath.distanceMeters(GeoPoint(22.4831, 113.4218, CoordinateSystem.GCJ02), point.point) > 100,
        )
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
        // No `glat/glon`: the bare pair is WGS-84 and goes through the transform.
        assertEquals(CoordinateSystem.GCJ02, point.point.system)
        assertEquals(
            CoordinateTransforms.wgs84ToGcj02(GeoPoint(22.4801, 113.4201, CoordinateSystem.WGS84)).latitude,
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
