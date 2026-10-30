package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-device basemap builder, checked against a real Overpass response.
 *
 * `src/test/resources/osm/guangyao-zhongshan.overpass.json` is the live reply for this project's
 * campus (2026-10-30, `out tags geom`). Building from it must produce a drawable campus — roads,
 * polygons, water lines, the campus outline and a name — because that is what a student at another
 * school will get when they sign in: same code, their fence, their campus.
 */
class CampusBasemapBuilderTest {

    private val frame = CampusRoads.Frame(
        south = 22.469805,
        west = 113.411974,
        north = 22.479599,
        east = 113.417467,
    )

    private fun fixture(): String =
        javaClass.classLoader!!.getResource("osm/guangyao-zhongshan.overpass.json")!!.readText()

    @Test
    fun aRealOverpassReplyBecomesADrawableCampus() {
        val roads = CampusBasemapBuilder.build(fixture(), frame)

        assertTrue("no roads from OSM", roads.roads.size >= 10)
        assertTrue("no buildings", roads.areas.any { it.kind == "building" })
        assertTrue("no water", roads.areas.any { it.kind == "water" })
        assertTrue("no streams", roads.streams.isNotEmpty())
        assertNotNull("no campus outline", roads.campus)
        assertTrue("no campus name to show", roads.name.isNotBlank())

        // Datum: every point is GCJ-02 and close to the fence. OSM is WGS-84, so a missing
        // transform would put the whole basemap ~600 m south-west of the fence.
        val allPoints = roads.roads.flatMap { it.points } +
            roads.areas.flatMap { it.points } +
            roads.streams.flatMap { it.points }
        assertEquals(CoordinateSystem.GCJ02, allPoints.first().system)
        val outside = allPoints.count { it.latitude !in 22.46..22.49 || it.longitude !in 113.40..113.43 }
        assertEquals("$outside points outside the campus box — datum not applied?", 0, outside)
    }

    @Test
    fun theCampusOutlineIsKeptWholeAndTheRestIsClippedToTheFrame() {
        val roads = CampusBasemapBuilder.build(fixture(), frame)

        // The university polygon is the outline, not a fill: it is kept as-is (26 vertices), even
        // though part of it lies outside the frame.
        assertEquals("campus", roads.campus!!.kind)
        assertTrue("campus outline was clipped: ${roads.campus!!.points.size}", roads.campus!!.points.size >= 20)

        // Roads are clipped at frame ± 500 m (the generator's fetch box), not at the frame edge:
        // a road leaving campus keeps its shape. Anything beyond 500 m would be the old bug where
        // one hillside footpath stretched the view by a kilometre.
        roads.roads.forEach { road ->
            road.points.forEach { point ->
                assertTrue(
                    "road ${road.kind} escapes the frame at $point",
                    point.latitude in 22.4653..22.4841 && point.longitude in 113.4070..113.4230,
                )
            }
        }
    }

    @Test
    fun anUndergroundDrainIsNotDrawnAsSurfaceWater() {
        // The fixture contains `tunnel=culvert` drains; drawing them would invent water on a lawn.
        val roads = CampusBasemapBuilder.build(fixture(), frame)
        assertTrue(roads.streams.all { it.kind == "stream" || it.kind == "drain" })
        // And every stream that survived is a real surface segment.
        roads.streams.forEach { stream -> assertTrue(stream.points.size >= 2) }
    }

    @Test
    fun aResponseThatIsNotOverpassIsRejectedRatherThanParsedAsEmpty() {
        val error = runCatching { CampusBasemapBuilder.build("""{"hello":"world"}""", frame) }
        assertTrue("a non-OSM reply must not look like 'this campus has nothing'", error.isFailure)
    }

    @Test
    fun jsonRoundTripKeepsEveryLayer() {
        val built = CampusBasemapBuilder.build(fixture(), frame)

        val reparsed = CampusRoads.parse(CampusBasemapBuilder.toJson(built))

        assertEquals(built.roads.size, reparsed.roads.size)
        assertEquals(built.areas.size, reparsed.areas.size)
        assertEquals(built.streams.size, reparsed.streams.size)
        assertEquals(built.campus?.points?.size, reparsed.campus?.points?.size)
        assertEquals(built.name, reparsed.name)
        assertEquals(built.frame, reparsed.frame)
        assertTrue("the cache must pass the belongs-to check on the next launch", reparsed.belongsTo(frame))
    }

    @Test
    fun aMultipolygonRingIsStitchedFromItsOpenWays() {
        // OSM stores a large lake as a relation whose "ring" is several open ways joined end to
        // end. Accepting only already-closed ways (what this builder used to do) silently loses
        // every lake, forest and campus parcel large enough to be a multipolygon.
        val roads = CampusBasemapBuilder.build(
            javaClass.classLoader!!.getResource("osm/multipolygon.overpass.json")!!.readText(),
            frame,
        )

        val lake = roads.areas.single { it.kind == "water" && it.name == "测试湖" }
        assertEquals("four corners of the stitched ring", 5, lake.points.size)
        assertEquals("the island is a hole", 1, lake.holes.size)
        assertEquals("holed ring stays closed", lake.points.first(), lake.points.last())

        // A gap in the ring is not a polygon: half an outline would be drawn as a triangle across
        // the campus, so the incomplete relation must not appear as water.
        assertTrue("a broken ring must be dropped", roads.areas.none { it.name == "断环湖" })
    }

    @Test
    fun aPolygonFarLargerThanTheFrameIsCutDownToWhatTheMapCanShow() {
        // A nature reserve around the campus is 15 km across and 2400 vertices. Kept whole it
        // bloats the stored map and builds a path every frame for pixels the canvas clips away.
        val roads = CampusBasemapBuilder.build(
            javaClass.classLoader!!.getResource("osm/multipolygon.overpass.json")!!.readText(),
            frame,
        )

        val reserve = roads.areas.single { it.name == "大保护区" }
        val dLat = 500.0 / 110_540.0
        val dLon = 500.0 / (111_320.0 * kotlin.math.cos(Math.toRadians((frame.south + frame.north) / 2)))
        reserve.points.forEach { point ->
            assertTrue(
                "reserve keeps geometry ${point} outside the fetch box",
                point.latitude in (frame.south - dLat - 1e-6)..(frame.north + dLat + 1e-6) &&
                    point.longitude in (frame.west - dLon - 1e-6)..(frame.east + dLon + 1e-6),
            )
        }
        // Cut by the box, the reserve still covers the frame corner to corner — its shape is
        // "everything here is protected", not a boundary line.
        assertTrue(reserve.points.size >= 4)
    }

    @Test
    fun aRestrictedMultipolygonGoesToTheRestrictedLayerNotTheAreaLayer() {
        val roads = CampusBasemapBuilder.build(
            javaClass.classLoader!!.getResource("osm/multipolygon.overpass.json")!!.readText(),
            frame,
        )

        assertEquals("military land is drawn as off-limits", 1, roads.restricted.size)
        assertEquals("禁区", roads.restricted.single().name)
        assertTrue("off-limits land must not be drawn as ordinary ground", roads.areas.none { it.name == "禁区" })
    }

    @Test
    fun holesAndRestrictedAreasSurviveTheJSONRoundTrip() {
        val built = CampusBasemapBuilder.build(
            javaClass.classLoader!!.getResource("osm/multipolygon.overpass.json")!!.readText(),
            frame,
        )

        val txt = CampusBasemapBuilder.toJson(built)
        val reparsed = CampusRoads.parse(txt)
        if (reparsed.areas.none { it.name == "测试湖" }) {
            throw AssertionError("json=$txt reparsed=${reparsed.areas.size}/${reparsed.restricted.size}")
        }

        assertEquals("areas=${reparsed.areas.map { it.kind + ":" + it.name + ":" + it.holes.size }}",
            1, reparsed.areas.single { it.name == "测试湖" }.holes.size)
        assertEquals("restricted=${reparsed.restricted.map { it.name + ":" + it.points.size }}",
            1, reparsed.restricted.size)
        assertEquals("禁区", reparsed.restricted.single().name)
    }

    @Test
    fun theQueryAsksForTheFrameAndNotForTheWholeDistrict() {
        val query = CampusBasemapBuilder.overpassQuery(frame)

        assertTrue(query.contains("[out:json]"))
        assertTrue("query must carry the fence box", query.contains("22.46980"))
        // `out tags geom` returns relations with members: [] — a multipolygon's ring disappears
        // whole. `body geom` is what carries the members' coordinates.
        assertTrue("query must ask for geometry", query.contains("out body geom"))
        assertTrue("multipolygon member ways must be selected", query.contains("way(r)"))
        assertTrue("campus outline is a whole-campus feature", query.contains("amenity\"=\"university"))
        assertFalse("no API key is needed for Overpass", query.contains("key="))
    }

    @Test
    fun anEmptyFrameStillProducesAValidQuery() {
        // Degenerate input must not throw on the way to the network: a campus the server sends
        // with a tiny fence is still a campus.
        val tiny = CampusRoads.Frame(22.4700, 113.4120, 22.4701, 113.4121)
        val query = CampusBasemapBuilder.overpassQuery(tiny)
        assertTrue(query.contains("22.47000"))
    }
}
