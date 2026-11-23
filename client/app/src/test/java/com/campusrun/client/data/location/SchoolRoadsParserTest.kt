package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `campus-nav` GeoJSON → [SchoolRoads], checked against the document this project publishes.
 *
 * The fixture is the published document (`published-campus.map.json`, 12 KB, the same bytes
 * jsDelivr serves at the pinned ref). Two failures this pins, both silent on a phone:
 *
 *  - **axis order**: GeoJSON is `[lon, lat]` and [GeoPoint] is latitude-first. A swap puts the
 *    campus in the wrong hemisphere with no error anywhere;
 *  - **`traverse` handling**: a Polygon with `traverse: "ring"` is a boundary (the running track,
 *    the roundabout), `"area"` is a fill (the plaza), and a `random_exclude` LineString is a gate
 *    road. Merging any of these into the plain road list draws the wrong thing without failing.
 */
class SchoolRoadsParserTest {

    private val fixture: String =
        javaClass.classLoader!!.getResource("school/published-campus.map.json")!!.readText()

    @Test
    fun theRealDocumentParsesIntoRoadsRingsAndAreas() {
        val roads = SchoolRoadsParser.parse(fixture, "digest", "GDPU ZS", "https://example.invalid/map.geojson")
        assertNotNull("the published document must parse", roads)
        roads!!
        // The document has 28 features: 25 LineStrings, 2 rings (track, roundabout), 1 area (plaza).
        assertEquals(25, roads.roads.size)
        assertEquals(2, roads.rings.size)
        assertEquals(1, roads.areas.size)
        assertEquals("GDPU ZS", roads.label)
        assertEquals("digest", roads.digest)
        assertEquals("https://example.invalid/map.geojson", roads.sourceUrl)
        assertTrue(roads.roads.all { it.points.size >= 2 })
        assertTrue(roads.rings.all { it.points.size >= 4 })
        assertTrue("rings are closed for drawing", roads.rings.all { it.points.first() == it.points.last() })
        assertTrue(roads.areas.all { it.points.first() == it.points.last() })
    }

    @Test
    fun coordinatesAreSwappedFromGeoJsonOrderExactlyOnce() {
        val roads = SchoolRoadsParser.parse(fixture, "digest", "GDPU ZS")!!
        val all = roads.allPoints
        assertTrue(all.isNotEmpty())
        // The campus is in Zhongshan (22.47 N, 113.41 E). Reading `[lon, lat]` as `[lat, lon]`
        // would land near 113 N / 22 E, which GeoMath rejects outright, so a non-empty parse plus
        // these bounds is the proof the swap happened.
        all.forEach { point ->
            assertTrue("latitude out of campus range: $point", point.latitude in 22.46..22.49)
            assertTrue("longitude out of campus range: $point", point.longitude in 113.40..113.43)
            assertEquals(CoordinateSystem.GCJ02, point.system)
        }
        // And a known vertex, in both orders, pins the swap rather than the bounds.
        val track = roads.rings.first { it.name == "Running Track" }
        val first = track.points.first()
        assertEquals(22.47679758, first.latitude, 1e-9)
        assertEquals(113.41233331, first.longitude, 1e-9)
    }

    @Test
    fun theRunningTrackAndTheRoundaboutAreRingsNotRoads() {
        val roads = SchoolRoadsParser.parse(fixture, "digest", "GDPU ZS")!!
        val ringNames = roads.rings.map { it.name }.toSet()
        assertTrue("the running track is a ring: $ringNames", "Running Track" in ringNames)
        assertTrue(
            "the roundabout is a ring: $ringNames",
            ringNames.any { it.contains("Roundabout") },
        )
        assertTrue(
            "a ring must not also be a plain road",
            roads.roads.none { it.name == "Running Track" },
        )
    }

    @Test
    fun gateRoadsAreMarkedInsteadOfMergedIntoTheNetwork() {
        val roads = SchoolRoadsParser.parse(fixture, "digest", "GDPU ZS")!!
        val gates = roads.roads.filter { it.excluded }
        assertEquals("three random_exclude roads in the document", 3, gates.size)
        assertTrue(gates.all { it.name.startsWith("Campus Road - ") })
        // The rest are ordinary roads.
        assertEquals(25 - 3, roads.roads.count { !it.excluded })
    }

    @Test
    fun aFrameCoversEveryVertex() {
        val roads = SchoolRoadsParser.parse(fixture, "digest", "GDPU ZS")!!
        val frame = roads.frame
        assertNotNull(frame)
        roads.allPoints.forEach { point ->
            assertTrue(point.latitude in frame!!.south..frame.north)
            assertTrue(point.longitude in frame.west..frame.east)
        }
        // A camera fallback is only useful if it is the campus, not a single point.
        assertTrue(frame!!.north - frame.south > 0.005)
        assertTrue(frame.east - frame.west > 0.003)
    }

    @Test
    fun aDocumentWithNothingDrawableIsRejectedRatherThanCached() {
        assertNull(SchoolRoadsParser.parse("", "d", "l"))
        assertNull(SchoolRoadsParser.parse("not json", "d", "l"))
        assertNull(SchoolRoadsParser.parse("""{"type":"FeatureCollection","features":[]}""", "d", "l"))
        // A single-point LineString cannot be drawn; it must not become an empty-but-valid map.
        assertNull(
            SchoolRoadsParser.parse(
                """{"type":"FeatureCollection","features":[{"type":"Feature",
                   "geometry":{"type":"LineString","coordinates":[[113.41,22.47]]},
                   "properties":{}}]}""",
                "d",
                "l",
            ),
        )
    }

    @Test
    fun aFenceFeatureIsSkippedBecauseTheServerOwnsTheFence() {
        val withFence = """
            {"type":"FeatureCollection","features":[
              {"type":"Feature","properties":{"desc":"Server Fence","traverse":"fence"},
               "geometry":{"type":"Polygon","coordinates":[[[113.41,22.47],[113.42,22.47],[113.42,22.48],[113.41,22.47]]]}},
              {"type":"Feature","properties":{"desc":"Road"},
               "geometry":{"type":"LineString","coordinates":[[113.41,22.47],[113.42,22.48]]}}
            ]}
        """.trimIndent()
        val roads = SchoolRoadsParser.parse(withFence, "d", "l")
        assertNotNull(roads)
        assertEquals(1, roads!!.roads.size)
        assertTrue("the fence must not become a ring", roads.rings.isEmpty())
        assertEquals("Road", roads.roads.single().name)
    }
}
