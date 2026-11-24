package com.campusrun.client.data.map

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
        val root = parse(OfflineMapStyle.buildDocument(null, run))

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
        val document = OfflineMapStyle.buildDocument(null, run)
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
        val root = parse(OfflineMapStyle.buildDocument(null, run))
        val track = root.getAsJsonObject("sources")
            .getAsJsonObject(OfflineMapStyle.TRACK)
            .getAsJsonObject("data")
            .getAsJsonArray("features")[0].asJsonObject
        val expected = run.track.first()
        val position = track.getAsJsonObject("geometry")
            .getAsJsonArray("coordinates")[0].asJsonArray

        assertEquals(expected.longitude, position[0].asDouble, 1e-12)
        assertEquals(expected.latitude, position[1].asDouble, 1e-12)
    }

    @Test
    fun fenceLayersCarryTheGeometry() {
        val root = parse(OfflineMapStyle.buildDocument(null, run))
        val sources = root.getAsJsonObject("sources")

        assertEquals(1, featureCount(sources, OfflineMapStyle.FENCE))
        assertEquals(1, featureCount(sources, OfflineMapStyle.TRACK))
        assertEquals(1, featureCount(sources, OfflineMapStyle.CHECKPOINT_PASSED))
        assertEquals(1, featureCount(sources, OfflineMapStyle.CHECKPOINT_PENDING))
        assertEquals(1, featureCount(sources, OfflineMapStyle.RUNNER))
        assertEquals(1, featureCount(sources, OfflineMapStyle.ACCURACY))
    }

    @Test
    fun sourceFeaturesCoverEveryRunLayer() {
        val features = OfflineMapStyle.sourceFeatures(run)
        assertEquals(OfflineMapStyle.SOURCE_IDS, features.keys.toList())

        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.FENCE)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.TRACK)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.CHECKPOINT_PASSED)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.CHECKPOINT_PENDING)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.RUNNER)))
        assertEquals(1, featureCount(features.getValue(OfflineMapStyle.ACCURACY)))

        val withoutAccuracy = OfflineMapStyle.sourceFeatures(run.copy(accuracyMeters = null))
        assertEquals(0, featureCount(withoutAccuracy.getValue(OfflineMapStyle.ACCURACY)))
    }

    @Test
    fun checkpointFeaturesCarryOrdinalAndPassState() {
        val features = OfflineMapStyle.sourceFeatures(run)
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
