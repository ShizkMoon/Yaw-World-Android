package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SportRecord.geoFencesJson` is `toJson(List<GeoFencesBean>)` of the selected run area's rings.
 *
 * The shape is the entity's, not ours: `{distance, id, name, points[{glat, glng, lat, lng}]}`.
 * Field order is pinned by the string equality below — the server reads this blob back when it
 * re-checks the run — and a vertex that arrived with the server's own bare pair must be posted
 * back unchanged rather than re-converted.
 */
class RunGeoFencesTest {
    private fun ring(
        id: Int,
        name: String,
        south: Double,
        west: Double,
        bare: List<GeoPoint>? = null,
    ) = RunFence(
        id = id,
        name = name,
        boundary = listOf(
            GeoPoint(south, west, CoordinateSystem.GCJ02),
            GeoPoint(south, west + 0.02, CoordinateSystem.GCJ02),
            GeoPoint(south + 0.02, west, CoordinateSystem.GCJ02),
        ),
        bareBoundary = bare,
    )

    @Test
    fun theServersOwnBarePairIsPostedBackUnchanged() {
        // The live fence sends both pairs; those numbers are what the server already holds.
        val bare = listOf(
            GeoPoint(22.47629853485157, 113.4164612394691, CoordinateSystem.BD09),
            GeoPoint(22.476003886393826, 113.4365196187651, CoordinateSystem.BD09),
            GeoPoint(22.49629659296382, 113.41645137786547, CoordinateSystem.BD09),
        )

        val json = RunGeoFences.json(listOf(ring(1421, "东区", 22.47, 113.41, bare)))

        // `west + 0.02` is 113.42999999999999 in IEEE-754, so the ring's own GCJ value is quoted.
        assertEquals(
            """[{"distance":0.0,"id":1421,"name":"东区","points":[""" +
                """{"glat":22.47,"glng":113.41,"lat":22.47629853485157,"lng":113.4164612394691},""" +
                """{"glat":22.47,"glng":113.42999999999999,"lat":22.476003886393826,"lng":113.4365196187651},""" +
                """{"glat":22.49,"glng":113.41,"lat":22.49629659296382,"lng":113.41645137786547}]}]""",
            json,
        )
    }

    @Test
    fun aGcjOnlyRingIsConvertedForTheBarePair() {
        // Expected values computed independently with python3 (WGS/subset of the BD-09 formula).
        val points = JsonParser.parseString(RunGeoFences.json(listOf(ring(1, "A", 22.47, 113.41))))
            .asJsonArray[0].asJsonObject["points"].asJsonArray

        assertEquals(3, points.size())
        assertEquals(22.47629853485157, points[0].asJsonObject["lat"].asDouble, 1e-6)
        assertEquals(113.4164612394691, points[0].asJsonObject["lng"].asDouble, 1e-6)
        assertEquals(22.47, points[0].asJsonObject["glat"].asDouble, 0.0)
        assertEquals(113.41, points[0].asJsonObject["glng"].asDouble, 0.0)
    }

    @Test
    fun theEntityFieldOrderIsDistanceIdNamePointsAndPointOrderIsGcjFirst() {
        val json = RunGeoFences.json(listOf(ring(1, "A", 22.47, 113.41)))

        assertTrue(json.startsWith("""[{"distance":0.0,"id":1,"name":"A","points":[{"glat":"""))
        assertTrue(json.contains(""""glat":22.47,"glng":113.41,"lat":22.4762"""))
    }

    @Test
    fun noFenceIsAnEmptyStringNotAnEmptyArray() {
        // `OooOo.setGeoFencesJson` writes "" when it has no list.
        assertEquals("", RunGeoFences.json(emptyList()))
    }

    @Test
    fun everyFenceInTheListIsKeptInOrder() {
        val json = RunGeoFences.json(listOf(ring(1, "A", 22.47, 113.41), ring(2, "B", 22.50, 113.44)))

        assertEquals(
            listOf(1, 2),
            Regex("\"id\":(\\d+)").findAll(json).map { it.groupValues[1].toInt() }.toList(),
        )
    }
}
