package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusZoneParserTest {
    private val assetJson = """
        {
          "zones": [
            {
              "id": 1,
              "name": "测试校区",
              "boundary": [[30.0, 120.0], [30.0, 120.01], [30.01, 120.01], [30.01, 120.0]],
              "checkpoints": [
                {"id": 11, "name": "东门", "lat": 30.0, "lng": 120.01, "radiusMeters": 40}
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesAssetShape() {
        val zones = CampusZoneParser.parse(assetJson)
        assertEquals(1, zones.size)
        val zone = zones.first()
        assertEquals(1, zone.id)
        assertEquals("测试校区", zone.name)
        assertEquals(4, zone.boundary.size)
        assertTrue(zone.boundary.all { it.system == CoordinateSystem.GCJ02 })
        assertEquals(1, zone.checkpoints.size)
        assertEquals(40.0, zone.checkpoints.first().radiusMeters, 0.0)
    }

    /**
     * A checkpoint that carries no radius gets the official 25 m rule, not the old 50 m default.
     * The value also has to be the tracker's own constant: a 50 here silently overrode the tracker's
     * default (`radiusMeters.takeIf { it > 0.0 }`), so the two code paths judged differently.
     */
    @Test
    fun checkpointWithoutARadiusGetsTheServerStandard() {
        val json = """
            {"zones":[{"id":8,"name":"r","boundary":[[30.0,120.0],[30.0,120.01],[30.01,120.01]],
              "checkpoints":[{"id":21,"name":"图书馆","lat":30.005,"lng":120.005}]}]}
        """.trimIndent()
        val checkpoint = CampusZoneParser.parse(json).single().checkpoints.single()
        assertEquals(RunCheckpoint.DEFAULT_RADIUS_METERS, checkpoint.radiusMeters, 0.0)
        assertEquals(25.0, checkpoint.radiusMeters, 0.0)
    }

    @Test
    fun repeatedClosingVertexIsDropped() {
        val json = """
            {"zones":[{"id":2,"name":"x","boundary":[
              [30.0,120.0],[30.0,120.01],[30.01,120.01],[30.0,120.0]
            ]}]}
        """.trimIndent()
        val zone = CampusZoneParser.parse(json).single()
        assertEquals(3, zone.boundary.size)
    }

    @Test
    fun zoneWithoutBoundaryIsSkipped() {
        val json = """{"zones":[{"id":3,"name":"no-shape"},{"id":4,"name":"ok","boundary":[[30.0,120.0],[30.0,120.01],[30.01,120.01]]}]}"""
        val zones = CampusZoneParser.parse(json)
        assertEquals(1, zones.size)
        assertEquals(4, zones.single().id)
    }

    @Test
    fun envelopeWithErrorFails() {
        val error = assertThrows(IllegalStateException::class.java) {
            CampusZoneParser.parseEnvelope("""{"error":1,"message":"token 失效","data":null}""")
        }
        assertEquals("token 失效", error.message)
    }

    @Test
    fun envelopeWithBareArray() {
        val zones = CampusZoneParser.parseEnvelope(
            """{"error":0,"message":"ok","data":[{"id":5,"name":"z","boundary":[[30.0,120.0],[30.0,120.01],[30.01,120.01]]}]}""",
        )
        assertEquals(5, zones.single().id)
    }

    @Test
    fun envelopeWithKnownListKey() {
        val zones = CampusZoneParser.parseEnvelope(
            """{"error":0,"data":{"campusZoneList":[{"campusZoneId":6,"campusZoneName":"z2",
               "boundary":[{"lat":30.0,"lng":120.0},{"lat":30.0,"lng":120.01},{"lat":30.01,"lng":120.01}]}]}}""",
        )
        assertEquals(6, zones.single().id)
        assertEquals("z2", zones.single().name)
    }

    @Test
    fun unknownEnvelopeShapeRaisesInsteadOfReturningEmpty() {
        assertThrows(IllegalStateException::class.java) {
            CampusZoneParser.parseEnvelope("""{"error":0,"data":{"unexpected":1}}""")
        }
    }

    @Test
    fun checkpointWithImplausibleCoordinatesIsDropped() {
        val json = """
            {"zones":[{"id":7,"name":"c","boundary":[[30.0,120.0],[30.0,120.01],[30.01,120.01]],
            "points":[{"id":1,"name":"bad","lat":0,"lng":0},{"id":2,"name":"good","lat":30.005,"lng":120.005}]}]}
        """.trimIndent()
        val checkpoints = CampusZoneParser.parse(json).single().checkpoints
        assertEquals(1, checkpoints.size)
        assertEquals("good", checkpoints.single().name)
    }
}
