package com.campusrun.client.data.map

import com.campusrun.client.data.location.GeoFrame
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.SchoolRoads
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The school network is a fourth source group, drawn on the record page only.
 *
 * Three things must stay true, and each of them is a bug a screenshot would not show: the overlay
 * must not leak into the run sources (the run console would start drawing it), the gate roads must
 * be their own layer (otherwise the "never picked" stretch looks like a normal road), and a map
 * with no school network must be byte-for-byte the map that existed before.
 */
class SchoolOverlayStyleTest {

    private val frame = GeoFrame(south = 22.469, west = 113.411, north = 22.480, east = 113.418)

    /**
     * 四层各自的样本：两条普通路、一条 gate 路、一条环、一个广场。
     *
     * 从 `campus-nav` 的 GeoJSON 解析出这个形状是 core 的事（`data::school_roads`，由
     * `cargo test` 钉住），这里直接构造，测的是「这个形状画出来是不是四层」。
     */
    private val school: SchoolRoads = SchoolRoads(
        digest = "digest",
        label = "Demo University Main Campus",
        sourceUrl = "ref",
        roads = listOf(
            SchoolRoads.Way("Main Road", listOf(p(22.470, 113.412), p(22.471, 113.413))),
            SchoolRoads.Way("Lane", listOf(p(22.472, 113.412), p(22.4725, 113.413))),
            SchoolRoads.Way(
                name = "Gate",
                points = listOf(p(22.4695, 113.413), p(22.4695, 113.414)),
                excluded = true,
            ),
        ),
        rings = listOf(
            SchoolRoads.Way(
                name = "Running Track",
                points = listOf(
                    p(22.47679758, 113.41233331),
                    p(22.477, 113.414),
                    p(22.4765, 113.4145),
                    p(22.47679758, 113.41233331),
                ),
            ),
        ),
        areas = listOf(
            SchoolRoads.Area(
                name = "Plaza",
                points = listOf(p(22.470, 113.414), p(22.470, 113.415), p(22.4705, 113.415)),
            ),
        ),
        frame = frame,
    )

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon, CoordinateSystem.GCJ02)

    private fun count(json: String): Int =
        JsonParser.parseString(json).asJsonObject.getAsJsonArray("features").size()

    private fun features(roads: SchoolRoads? = school): Map<String, String> =
        OfflineMapStyle.sourceFeatures(
            OfflineMapStyle.RunLayers(schoolRoads = roads),
        )

    @Test
    fun theFourSchoolLayersCarryTheNetworksOwnSplit() {
        val sources = features()
        // 三条线要素：两条普通路、一条 `random_exclude` 的 gate 路；另有一个环、一个广场。
        assertEquals(2, count(sources.getValue(OfflineMapStyle.SCHOOL_ROAD)))
        assertEquals(1, count(sources.getValue(OfflineMapStyle.SCHOOL_RING)))
        assertEquals(1, count(sources.getValue(OfflineMapStyle.SCHOOL_AREA)))
        assertEquals(1, count(sources.getValue(OfflineMapStyle.SCHOOL_GATE)))
        // Every way is drawn exactly once across the two line layers.
        assertEquals(
            3,
            count(sources.getValue(OfflineMapStyle.SCHOOL_ROAD)) +
                count(sources.getValue(OfflineMapStyle.SCHOOL_GATE)),
        )
    }

    @Test
    fun theOverlayDoesNotLeakIntoTheRunSources() {
        val sources = features()
        OfflineMapStyle.RUN_SOURCE_IDS.forEach { id ->
            assertEquals("$id must stay empty on a plan-only map", 0, count(sources.getValue(id)))
        }
    }

    @Test
    fun withoutASchoolNetworkTheSchoolLayersAreEmpty() {
        val sources = features(roads = null)
        OfflineMapStyle.SCHOOL_SOURCE_IDS.forEach { id ->
            assertEquals("$id must be empty without a network", 0, count(sources.getValue(id)))
        }
    }

    @Test
    fun everySchoolSourceIsInlineAndEveryLayerPointsAtItsOwnSource() {
        val root = JsonParser.parseString(
            OfflineMapStyle.buildDocument(
                template = null,
                run = OfflineMapStyle.RunLayers(schoolRoads = school),
            ),
        ).asJsonObject
        val sources = root.getAsJsonObject("sources")
        OfflineMapStyle.SCHOOL_SOURCE_IDS.forEach { id ->
            val source = sources.getAsJsonObject(id)
            assertEquals("geojson", source.get("type").asString)
            assertEquals(
                "FeatureCollection",
                source.getAsJsonObject("data").get("type").asString,
            )
        }
        val layerIds = root.getAsJsonArray("layers").map { it.asJsonObject.get("id").asString }
        OfflineMapStyle.SCHOOL_SOURCE_IDS.forEach { id ->
            assertTrue("no layer draws $id", id in layerIds)
        }
        // And nothing in the document reaches out to the network.
        val text = root.toString()
        assertFalse(text.contains("http://"))
        assertFalse(text.contains("https://"))
    }

    @Test
    fun gateRoadsCarryTheExcludedFlagAndOrdinaryRoadsDoNot() {
        val sources = features()
        val gates = JsonParser.parseString(sources.getValue(OfflineMapStyle.SCHOOL_GATE))
            .asJsonObject.getAsJsonArray("features")
        gates.forEach { feature ->
            val properties = feature.asJsonObject.getAsJsonObject("properties")
            assertTrue("a gate road must be flagged", properties.get("excluded").asBoolean)
            assertEquals("gate", properties.get("kind").asString)
        }
        val roads = JsonParser.parseString(sources.getValue(OfflineMapStyle.SCHOOL_ROAD))
            .asJsonObject.getAsJsonArray("features")
        roads.forEach { feature ->
            val properties = feature.asJsonObject.getAsJsonObject("properties")
            assertFalse("a plain road must not be flagged", properties.get("excluded").asBoolean)
            assertEquals("road", properties.get("kind").asString)
        }
    }

    @Test
    fun coordinatesStayInGeoJsonLonLatOrder() {
        val sources = features()
        val feature = JsonParser.parseString(sources.getValue(OfflineMapStyle.SCHOOL_RING))
            .asJsonObject.getAsJsonArray("features")[0].asJsonObject
        val geometry = feature.getAsJsonObject("geometry")
        // A ring is dashed by geometry — this MapLibre build drops any layer carrying
        // `line-dasharray` — so it arrives as a MultiLineString: `coordinates[segment][position]`.
        assertEquals("MultiLineString", geometry.get("type").asString)
        val position = geometry.getAsJsonArray("coordinates")[0].asJsonArray[0].asJsonArray
        // Running Track's first vertex: lat 22.47679758, lon 113.41233331.
        assertEquals(113.41233331, position[0].asDouble, 1e-9)
        assertEquals(22.47679758, position[1].asDouble, 1e-9)
    }

    @Test
    fun aDashedRingIsSeveralRunsRatherThanOneClosedLine() {
        // The dash is real geometry now, so the ring must arrive as more than one run: a single
        // closed line would be the solid outline this replaced.
        val sources = features()
        val feature = JsonParser.parseString(sources.getValue(OfflineMapStyle.SCHOOL_RING))
            .asJsonObject.getAsJsonArray("features")[0].asJsonObject
        val segments = feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        assertTrue("a dashed ring needs several runs, got ${segments.size()}", segments.size() > 1)
        segments.forEach { segment ->
            assertTrue("every run is drawable", segment.asJsonArray.size() >= 2)
        }
    }

    @Test
    fun aPolygonWithNoNameStillDraws() {
        val unnamed = SchoolRoads(
            digest = "d",
            label = "L",
            sourceUrl = "",
            roads = emptyList(),
            rings = emptyList(),
            areas = listOf(
                SchoolRoads.Area(
                    name = "",
                    points = listOf(p(22.470, 113.412), p(22.470, 113.413), p(22.471, 113.413)),
                ),
            ),
            frame = frame,
        )
        val sources = features(unnamed)
        assertEquals(1, count(sources.getValue(OfflineMapStyle.SCHOOL_AREA)))
        val properties = JsonParser.parseString(sources.getValue(OfflineMapStyle.SCHOOL_AREA))
            .asJsonObject.getAsJsonArray("features")[0].asJsonObject
            .getAsJsonObject("properties")
        assertEquals("", properties.get("name").asString)
        assertEquals("area", properties.get("kind").asString)
    }
}
