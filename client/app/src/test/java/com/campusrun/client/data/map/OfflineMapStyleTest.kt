package com.campusrun.client.data.map

import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.CheckpointState
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineMapStyleTest {

    private val frame = CampusRoads.Frame(south = 22.469, west = 113.411, north = 22.480, east = 113.418)

    private val roads = CampusRoads(
        roads = listOf(
            CampusRoads.Road(
                kind = "residential",
                name = "Main Road",
                points = listOf(p(22.4700, 113.4120), p(22.4710, 113.4130)),
            ),
            CampusRoads.Road(
                kind = "footway",
                name = "Lake Path",
                points = listOf(p(22.4720, 113.4140), p(22.4725, 113.4150), p(22.4730, 113.4155)),
            ),
        ),
        areas = listOf(
            CampusRoads.Area(
                kind = "green",
                name = "",
                points = rect(22.4695, 113.4115, 22.4705, 113.4125),
            ),
            CampusRoads.Area(
                kind = "water",
                name = "Lake",
                points = rect(22.4740, 113.4140, 22.4760, 113.4160),
                holes = listOf(rect(22.4748, 113.4148, 22.4752, 113.4152)),
            ),
            CampusRoads.Area(
                kind = "building",
                name = "Dorm 1",
                points = rect(22.4710, 113.4140, 22.4715, 113.4148),
            ),
            CampusRoads.Area(
                kind = "ground",
                name = "Pitch",
                points = rect(22.4730, 113.4120, 22.4740, 113.4130),
            ),
        ),
        frame = frame,
        streams = listOf(
            CampusRoads.Road(
                kind = "stream",
                name = "Creek",
                points = listOf(p(22.4770, 113.4160), p(22.4775, 113.4170)),
            ),
        ),
        campus = CampusRoads.Area(
            kind = "campus",
            name = "Test University",
            points = rect(22.4685, 113.4105, 22.4805, 113.4185),
        ),
        name = "Test University",
        restricted = listOf(
            CampusRoads.Area(
                kind = "restricted",
                name = "",
                points = rect(22.4765, 113.4110, 22.4775, 113.4120),
            ),
        ),
    )

    private val nearFence = rect(22.4695, 113.4115, 22.4795, 113.4175).dropLast(1)

    private val run = OfflineMapStyle.RunLayers(
        runner = p(22.4722, 113.4136),
        accuracyMeters = 12f,
        checkpoints = listOf(
            CheckpointState(
                id = 1,
                name = "Start",
                point = p(22.4700, 113.4120),
                radiusMeters = 25.0,
                passed = true,
                order = 1,
            ),
            CheckpointState(
                id = 2,
                name = "Finish",
                point = p(22.4750, 113.4160),
                radiusMeters = 25.0,
                passed = false,
                order = 2,
            ),
        ),
        track = listOf(p(22.4700, 113.4120), p(22.4710, 113.4130), p(22.4722, 113.4136)),
        fences = listOf(nearFence),
    )

    @Test
    fun documentIsValidJsonWithOneSourcePerLayer() {
        val root = parse(OfflineMapStyle.buildDocument(null, roads, run))

        assertEquals(8, root.get("version").asInt)
        val sources = root.getAsJsonObject("sources")
        val layers = root.getAsJsonArray("layers")

        assertEquals(OfflineMapStyle.SOURCE_IDS.size, sources.size())
        assertEquals(OfflineMapStyle.SOURCE_IDS.size + 1, layers.size())

        val references = mutableMapOf<String, Int>()
        layers.forEach { element ->
            val layer = element.asJsonObject
            val id = layer.get("id").asString
            if (id == OfflineMapStyle.BACKGROUND_LAYER) {
                assertEquals("background", layer.get("type").asString)
                return@forEach
            }
            val source = layer.get("source").asString
            assertTrue("layer $id points at a missing source", sources.has(source))
            assertEquals("layer id should be its source id", id, source)
            references[source] = (references[source] ?: 0) + 1
        }
        assertEquals(OfflineMapStyle.SOURCE_IDS.toSet(), references.keys)
        references.forEach { (source, count) ->
            assertEquals("source $source is referenced by $count layers", 1, count)
        }
    }

    @Test
    fun everySourceIsInlineGeoJsonAndNothingIsRemote() {
        val document = OfflineMapStyle.buildDocument(null, roads, run)
        assertFalse(document.contains("http://"))
        assertFalse(document.contains("https://"))
        assertFalse(document.contains("\"glyphs\""))
        assertFalse(document.contains("\"sprite\""))
        assertFalse(document.contains("\"text-field\""))

        val sources = parse(document).getAsJsonObject("sources")
        sources.entrySet().forEach { (id, element) ->
            val source = element.asJsonObject
            assertEquals("source $id is not a GeoJSON source", "geojson", source.get("type").asString)
            assertNotNull("source $id has no inline data", source.get("data"))
            assertEquals(
                "FeatureCollection",
                source.getAsJsonObject("data").get("type").asString,
            )
            assertNotNull(source.getAsJsonObject("data").get("features"))
        }
    }

    @Test
    fun coordinatesAreWrittenThroughWithoutReprojection() {
        val root = parse(OfflineMapStyle.buildDocument(null, roads, run))
        val road = root.getAsJsonObject("sources")
            .getAsJsonObject(OfflineMapStyle.ROAD)
            .getAsJsonObject("data")
            .getAsJsonArray("features")[0].asJsonObject
        val expected = roads.roads.first { !it.isFoot }.points.first()
        val position = road.getAsJsonObject("geometry")
            .getAsJsonArray("coordinates")[0].asJsonArray

        assertEquals(expected.longitude, position[0].asDouble, 1e-12)
        assertEquals(expected.latitude, position[1].asDouble, 1e-12)
    }

    @Test
    fun basemapIsDroppedForAFenceOnAnotherCampus() {
        val far = rect(30.2700, 120.1500, 30.2800, 120.1600).dropLast(1)
        val root = parse(
            OfflineMapStyle.buildDocument(
                null,
                roads,
                run.copy(fences = listOf(far)),
            ),
        )
        val sources = root.getAsJsonObject("sources")

        assertEquals(0, featureCount(sources, OfflineMapStyle.ROAD))
        assertEquals(0, featureCount(sources, OfflineMapStyle.BUILDING))
        assertEquals(1, featureCount(sources, OfflineMapStyle.FENCE))
        assertEquals(1, featureCount(sources, OfflineMapStyle.TRACK))
        assertEquals(1, featureCount(sources, OfflineMapStyle.CHECKPOINT_PASSED))
        assertEquals(1, featureCount(sources, OfflineMapStyle.CHECKPOINT_PENDING))
    }

    @Test
    fun noBasemapStillBuildsTheWholeStyle() {
        val root = parse(OfflineMapStyle.buildDocument(null, null, run))
        val sources = root.getAsJsonObject("sources")
        OfflineMapStyle.BASEMAP_SOURCE_IDS.forEach { id ->
            assertEquals("$id should be empty without a basemap", 0, featureCount(sources, id))
        }
        assertEquals(1, featureCount(sources, OfflineMapStyle.RUNNER))
        assertEquals(1, featureCount(sources, OfflineMapStyle.ACCURACY))
    }

    @Test
    fun sourceFeaturesCoverEveryRunLayer() {
        val features = OfflineMapStyle.sourceFeatures(roads, run)
        assertEquals(OfflineMapStyle.SOURCE_IDS, features.keys.toList())

        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.FENCE)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.TRACK)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.CHECKPOINT_PASSED)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.CHECKPOINT_PENDING)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.RUNNER)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.ACCURACY)))

        val withoutAccuracy = OfflineMapStyle.sourceFeatures(null, run.copy(accuracyMeters = null))
        assertEquals(0, featureCount(withoutAccuracy.getValue(OfflineMapStyle.ACCURACY)))
    }

    @Test
    fun checkpointFeaturesCarryOrdinalAndPassState() {
        val features = OfflineMapStyle.sourceFeatures(roads, run)
        val passed = parse(features.getValue(OfflineMapStyle.CHECKPOINT_PASSED))
            .getAsJsonArray("features")[0].asJsonObject
            .getAsJsonObject("properties")
        assertEquals(1, passed.get("order").asInt)
        assertEquals(1, passed.get("id").asInt)
        assertTrue(passed.get("passed").asBoolean)

        val pending = parse(features.getValue(OfflineMapStyle.CHECKPOINT_PENDING))
            .getAsJsonArray("features")[0].asJsonObject
            .getAsJsonObject("properties")
        assertEquals(2, pending.get("order").asInt)
        assertFalse(pending.get("passed").asBoolean)
    }

    @Test
    fun bundledStyleTemplateIsOfflineAndParseable() {
        val file = File("src/main/assets/map/campus-map-style.json")
        assertTrue("style template missing at ${file.absolutePath}", file.isFile)
        val text = file.readText()
        assertFalse(text.contains("http://"))
        assertFalse(text.contains("https://"))
        val root = parse(text)
        assertEquals(8, root.get("version").asInt)
        assertTrue(root.getAsJsonObject("sources").entrySet().isEmpty())
    }

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon, CoordinateSystem.GCJ02)

    private fun rect(south: Double, west: Double, north: Double, east: Double): List<GeoPoint> =
        listOf(
            p(south, west),
            p(south, east),
            p(north, east),
            p(north, west),
            p(south, west),
        )

    private fun parse(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

    private fun featureCount(source: JsonObject, id: String): Int =
        source.getAsJsonObject(id)
            .getAsJsonObject("data")
            .getAsJsonArray("features")
            .size()

    private fun featureCount(collection: String): Int =
        parse(collection).getAsJsonArray("features").size()
}
