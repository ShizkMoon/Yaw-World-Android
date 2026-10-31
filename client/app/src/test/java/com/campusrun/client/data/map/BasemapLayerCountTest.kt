package com.campusrun.client.data.map

import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.CheckpointState
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "The map lost its roads" had one client-side cause: a basemap that was fetched or bundled was
 * then filtered out of the style. These pin the *counts* the renderer would end up with, so a
 * classification or layer-order change that hides a whole road class fails here instead of on a
 * phone.
 */
class BasemapLayerCountTest {

    private val frame = CampusRoads.Frame(south = 30.000, west = 120.000, north = 30.010, east = 120.010)

    private fun point(lat: Double, lng: Double) = GeoPoint(lat, lng, CoordinateSystem.GCJ02)

    private fun road(kind: String, i: Int) = CampusRoads.Road(
        kind = kind,
        name = "road-$i",
        points = listOf(point(30.001 + i * 1e-5, 120.001), point(30.001 + i * 1e-5, 120.009)),
    )

    private fun building(i: Int) = CampusRoads.Area(
        kind = "building",
        points = listOf(
            point(30.002 + i * 1e-5, 120.002),
            point(30.002 + i * 1e-5, 120.003),
            point(30.0025 + i * 1e-5, 120.003),
        ),
        name = "building-$i",
    )

    /** 20 roads across every class a campus actually has, 30 buildings, one fence. */
    private fun campus(): CampusRoads = CampusRoads(
        roads = buildList {
            repeat(4) { add(road("residential", it)) }
            repeat(4) { add(road("pedestrian", it + 10)) }
            repeat(3) { add(road("service", it + 20)) }
            // One way per class, distinct: the "lands in exactly one layer" test compares kinds.
            add(road("footway", 30))
            add(road("path", 40))
            add(road("steps", 41))
            add(road("track", 42))
            add(road("living_street", 43))
            add(road("cycleway", 44))
            add(road("unclassified", 45))
            add(road("secondary", 46))
            add(road("tertiary", 47))
        },
        areas = (0 until 30).map(::building),
        frame = frame,
        name = "测试校区",
    )

    private val fence = listOf(
        point(30.000, 120.000),
        point(30.000, 120.010),
        point(30.010, 120.010),
        point(30.010, 120.000),
    )

    private fun featuresFor(
        roads: CampusRoads?,
        layers: OfflineMapStyle.RunLayers = OfflineMapStyle.RunLayers(fences = listOf(fence)),
    ): Map<String, String> = OfflineMapStyle.sourceFeatures(
        OfflineMapStyle.basemapFor(roads, layers.fences),
        layers,
    )

    private fun count(json: String): Int =
        JsonParser.parseString(json).asJsonObject.getAsJsonArray("features").size()

    @Test
    fun aTwentyRoadThirtyBuildingCampusDrawsEveryRoadAndBuilding() {
        val features = featuresFor(campus())

        val roads = count(features.getValue(OfflineMapStyle.ROAD)) +
            count(features.getValue(OfflineMapStyle.SERVICE)) +
            count(features.getValue(OfflineMapStyle.FOOTPATH))
        // 11 vehicular (4 residential + 4 pedestrian + unclassified + secondary + tertiary),
        // 3 service, 6 foot-only.
        assertEquals("road layer", 11, count(features.getValue(OfflineMapStyle.ROAD)))
        assertEquals("every one of the 20 roads must reach exactly one road layer", 20, roads)
        assertEquals("all 30 buildings", 30, count(features.getValue(OfflineMapStyle.BUILDING)))
    }

    @Test
    fun pedestrianSquaresAndServiceLanesAreDrawnRatherThanDropped() {
        val features = featuresFor(campus())
        // The old classifier put `pedestrian` in the footpath layer, where a 2 dp hairline made a
        // paved square read as empty grass. It belongs to the vehicular layer now.
        val roadKinds = kindsOf(features.getValue(OfflineMapStyle.ROAD))
        assertTrue("pedestrian: $roadKinds", "pedestrian" in roadKinds)
        assertFalse("pedestrian must not be a footpath any more", "pedestrian" in kindsOf(features.getValue(OfflineMapStyle.FOOTPATH)))

        // Service lanes get their own middle-width layer instead of being drawn at road width.
        val services = kindsOf(features.getValue(OfflineMapStyle.SERVICE))
        assertEquals(setOf("service"), services)
        assertFalse("service must not also be a road", "service" in roadKinds)

        // The narrow layer is where the *walking* classes live — including the ones the first
        // classifier never knew (`track`, `living_street`, `cycleway`), which used to be drawn at
        // full road width and made a campus look like a city.
        val footways = kindsOf(features.getValue(OfflineMapStyle.FOOTPATH))
        assertEquals(
            setOf("footway", "path", "steps", "track", "living_street", "cycleway"),
            footways,
        )
    }

    @Test
    fun everyRoadClassInTheFixtureLandsInExactlyOneLayer() {
        val features = featuresFor(campus())
        val road = kindsOf(features.getValue(OfflineMapStyle.ROAD))
        val service = kindsOf(features.getValue(OfflineMapStyle.SERVICE))
        val foot = kindsOf(features.getValue(OfflineMapStyle.FOOTPATH))
        // 12 distinct classes across the 20 ways; each must land in exactly one of the three.
        assertEquals("no class may be drawn twice", 12, road.size + service.size + foot.size)
        assertTrue("no class may be drawn twice", (road intersect service).isEmpty())
        assertTrue("no class may be drawn twice", (road intersect foot).isEmpty())
        assertTrue("no class may be drawn twice", (service intersect foot).isEmpty())
    }

    @Test
    fun aBasemapForAnotherCampusIsNotDrawnUnderThisFence() {
        val far = CampusRoads(
            roads = listOf(road("residential", 0)),
            areas = listOf(building(0)),
            frame = CampusRoads.Frame(south = 39.900, west = 116.300, north = 39.910, east = 116.310),
            name = "别的学校",
        )
        val features = featuresFor(far)
        assertEquals(0, count(features.getValue(OfflineMapStyle.ROAD)))
        assertEquals(0, count(features.getValue(OfflineMapStyle.BUILDING)))
    }

    @Test
    fun aBasemapOneDegreeOfRoundingAwayStillDraws() {
        // Same campus, frame built from a fence whose vertices rounded one way and the endpoint's
        // other way: the old strict 25 % overlap test dropped a campus 1 km away, which is one
        // campus's worth of rounding at these latitudes.
        val built = campus()
        val shifted = CampusRoads(
            roads = built.roads,
            areas = built.areas,
            frame = CampusRoads.Frame(south = 30.008, west = 120.000, north = 30.018, east = 120.010),
            name = built.name,
        )
        val features = featuresFor(shifted)
        assertEquals(30, count(features.getValue(OfflineMapStyle.BUILDING)))
    }

    @Test
    fun theNextCheckpointGetsItsOwnRingFeature() {
        val next = CheckpointState(
            id = 11,
            name = "东门",
            point = point(30.0000, 120.0100),
            radiusMeters = 50.0,
            passed = false,
            order = 1,
        )
        val pending = CheckpointState(
            id = 12,
            name = "南操场",
            point = point(30.0100, 120.0000),
            radiusMeters = 50.0,
            passed = false,
            order = 2,
        )
        val layers = OfflineMapStyle.RunLayers(
            checkpoints = listOf(next, pending),
            nextCheckpoint = next,
            fences = listOf(fence),
        )
        val features = OfflineMapStyle.sourceFeatures(null, layers)

        val ring = JsonParser.parseString(features.getValue(OfflineMapStyle.CHECKPOINT_NEXT))
            .asJsonObject.getAsJsonArray("features")
        assertEquals(1, ring.size())
        val properties = ring[0].asJsonObject.getAsJsonObject("properties")
        assertEquals(11, properties.get("id").asInt)
        assertTrue("the ring layer filters on `next`", properties.get("next").asBoolean)
        assertEquals("the ring never replaces the pending layer", 2, count(features.getValue(OfflineMapStyle.CHECKPOINT_PENDING)))

        // Once passed, there is no ring left to draw.
        val finished = layers.copy(
            checkpoints = listOf(next.copy(passed = true), pending),
            nextCheckpoint = null,
        )
        assertEquals(0, count(OfflineMapStyle.sourceFeatures(null, finished).getValue(OfflineMapStyle.CHECKPOINT_NEXT)))
    }

    @Test
    fun theStyleDocumentCarriesEverySourceAndOneMoreLayer() {
        val document = OfflineMapStyle.buildDocument(
            template = null,
            roads = campus(),
            run = OfflineMapStyle.RunLayers(nextCheckpoint = null, fences = listOf(fence)),
            palette = OfflineMapStyle.Palette.light,
        )
        val root = JsonParser.parseString(document).asJsonObject
        val sources = root.getAsJsonObject("sources")
        OfflineMapStyle.SOURCE_IDS.forEach { id ->
            assertNotNull("missing source $id", sources.get(id))
        }
        // background + one layer per source.
        assertEquals(OfflineMapStyle.SOURCE_IDS.size + 1, root.getAsJsonArray("layers").size())
        assertTrue(document.contains(OfflineMapStyle.CHECKPOINT_NEXT))
    }

    @Test
    fun aBuildingIsNotDrawnAsGround() {
        // `areaKind()` drives which fill a polygon gets; a building classified as `ground` would be
        // painted at 0.35 alpha under the building layer, which is how a campus read as empty.
        val buildings = campus().areas
        assertTrue(buildings.all { it.kind == "building" })
        val features = featuresFor(campus())
        assertEquals(0, count(features.getValue(OfflineMapStyle.GROUND)))
        assertTrue(
            "a building must never appear in the ground layer",
            "building" !in kindsOf(features.getValue(OfflineMapStyle.GROUND)),
        )
    }

    @Test
    fun anEmptyBasemapProducesEmptyCollectionsInsteadOfMissingSources() {
        val features = featuresFor(null)
        OfflineMapStyle.BASEMAP_SOURCE_IDS.forEach { id ->
            assertEquals("source $id", 0, count(features.getValue(id)))
        }
    }

    private fun kindsOf(json: String): Set<String> =
        JsonParser.parseString(json).asJsonObject.getAsJsonArray("features")
            .map { it.asJsonObject.getAsJsonObject("properties") }
            .mapNotNull { properties: JsonObject -> properties.get("kind")?.asString }
            .toSet()
}
