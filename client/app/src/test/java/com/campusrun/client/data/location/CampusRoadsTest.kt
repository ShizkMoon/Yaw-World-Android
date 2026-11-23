package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `assets/campus-roads.json` → [CampusRoads].
 *
 * The asset is shipped geometry, so the risks are "silently empty" (bad asset → no basemap and
 * nobody notices) and "wrong datum" (roads drawn ~600 m from the fence). Both are asserted here.
 */
class CampusRoadsTest {
    @Test
    fun aMissingOrBrokenAssetDegradesToNoRoads() {
        assertTrue(CampusRoads.parse(null).isEmpty)
        assertTrue(CampusRoads.parse("").isEmpty)
        assertTrue(CampusRoads.parse("{not json").isEmpty)
        assertTrue(CampusRoads.parse("""{"roads":[{"p":[[22.48,113.41]]}]}""").isEmpty)
    }

    @Test
    fun waysBecomePolylinesWithTheirKind() {
        val roads = CampusRoads.parse(
            """
            {"roads":[
              {"k":"residential","n":"","p":[[22.4800,113.4150],[22.4801,113.4151]]},
              {"k":"footway","n":"","p":[[22.4790,113.4140],[22.4791,113.4141]]}
            ]}
            """.trimIndent(),
        )

        assertEquals(2, roads.roads.size)
        assertEquals("residential", roads.roads[0].kind)
        assertFalse(roads.roads[0].isFoot)
        assertTrue(roads.roads[1].isFoot)
        assertEquals(2, roads.roads[0].points.size)
    }

    @Test
    fun impossibleCoordinatesAreDroppedRatherThanDrawn() {
        val roads = CampusRoads.parse(
            """{"roads":[{"k":"residential","p":[[91.0,113.41],[22.48,113.41],[22.4801,113.4101]]}]}""",
        )

        // The 91° latitude vertex is not a place; the way survives on its two real points.
        assertEquals(2, roads.roads.single().points.size)
    }

    @Test
    fun theBundledAssetIsNotSilentlyEmpty() {
        // Read the real file from the module, not the app context, so the test also guards the
        // asset actually being on the classpath of the APK.
        val text = java.io.File(ASSET_PATH).takeIf { it.isFile }?.readText()
        org.junit.Assume.assumeTrue("asset not found at $ASSET_PATH (run from client/)", text != null)

        val roads = CampusRoads.parse(text)
        assertFalse("bundled basemap parsed to zero roads", roads.isEmpty)
        assertTrue("basemap is unexpectedly small", roads.roads.size >= 100)
        assertTrue("basemap is unexpectedly large", roads.roads.size <= 5_000)
        // Every point must sit near the demo fence (frame ± 500 m), in GCJ-02, or it is off-frame.
        // The box matches `assets/campus-zones.json`: the fallback must be the demo campus itself,
        // not another school 900 km away, or demo mode draws nothing without a network.
        val points = roads.roads.flatMap { it.points }
        val offBox = points.count {
            it.latitude !in 30.24..30.27 || it.longitude !in 120.10..120.14
        }
        assertEquals("$offBox road points outside the campus box — wrong datum?", 0, offBox)
        assertEquals(CoordinateSystem.GCJ02, points.first().system)
    }

    /**
     * The basemap must not degrade back to "roads only": the polygons are what makes the map a
     * campus instead of a set of lines, and a generator change could silently drop them.
     */
    @Test
    fun theBundledAssetCarriesAreasAndNames() {
        val text = java.io.File(ASSET_PATH).takeIf { it.isFile }?.readText()
        org.junit.Assume.assumeTrue("asset not found at $ASSET_PATH (run from client/)", text != null)

        val roads = CampusRoads.parse(text)

        assertTrue("no buildings/water/grounds in the basemap", roads.areas.size >= 10)
        assertTrue("no building polygons", roads.areas.any { it.kind == "building" })
        assertTrue("no vegetation layer", roads.areas.any { it.kind == "green" })
        assertTrue("no off-limits layer", roads.restricted.isNotEmpty())
        // A ring must be closed and plausible; an open way parsed as an area would draw a wedge.
        roads.areas.forEach { area ->
            assertEquals("${area.name} ring is not closed", area.points.first().latitude, area.points.last().latitude, 1e-9)
            assertEquals(area.points.first().longitude, area.points.last().longitude, 1e-9)
        }
    }

    /**
     * The committed basemap must not name a real place.
     *
     * OSM labels are the one part of an extract that says *where* it was taken from — building
     * names, road names, the university's own name. The geometry is a public-data derivative and
     * stays, but the labels are stripped when the asset is committed (see `docs/33`), and the
     * campus name is the fictional demo one. A regenerated asset that quietly ships the real names
     * again would put a school name back in the repository, so it fails here.
     */
    @Test
    fun theBundledAssetNamesNoRealPlace() {
        val text = java.io.File(ASSET_PATH).takeIf { it.isFile }?.readText()
        org.junit.Assume.assumeTrue("asset not found at $ASSET_PATH (run from client/)", text != null)

        val roads = CampusRoads.parse(text)
        assertEquals("the campus name must be the demo one", DEMO_CAMPUS, roads.name)
        assertEquals(
            "feature labels must be stripped, not shipped",
            0,
            roads.roads.count { it.name.isNotBlank() } + roads.areas.count { it.name.isNotBlank() },
        )
    }

    /**
     * A basemap from another school must not be drawn under this school's fence.
     *
     * The asset is generated per campus. An account that signs in at a different university is
     * served a different fence, and the bundled geometry would then paint the wrong dormitories
     * inside it — which reads as a positioning bug rather than as missing data.
     */
    @Test
    fun aBasemapThatDoesNotBelongToTheFenceIsNotDrawn() {
        val oneRoad = CampusRoads.Road(
            kind = "residential",
            name = "",
            points = listOf(
                GeoPoint(22.4700, 113.4120, CoordinateSystem.GCJ02),
                GeoPoint(22.4701, 113.4121, CoordinateSystem.GCJ02),
            ),
        )
        val here = CampusRoads(
            roads = listOf(oneRoad),
            frame = CampusRoads.Frame(22.4698, 113.4119, 22.4796, 113.4175),
        )
        // 5 km north: a different campus in the same city.
        val elsewhere = CampusRoads.Frame(22.5148, 113.4119, 22.5246, 113.4175)

        assertTrue(here.belongsTo(here.frame!!))
        assertFalse(here.belongsTo(elsewhere))

        // The fence moved by a street: still this campus, still drawn.
        val nudged = CampusRoads.Frame(22.4690, 113.4110, 22.4800, 113.4180)
        assertTrue(here.belongsTo(nudged))
    }

    /**
     * The draw decision itself: `basemapFor` is what the map calls, so the drop has to happen
     * there and not only in `belongsTo`.
     */
    @Test
    fun aForeignFenceDrawsNoBasemapGeometry() {
        val road = CampusRoads.Road(
            kind = "residential",
            name = "",
            points = listOf(
                GeoPoint(22.4700, 113.4120, CoordinateSystem.GCJ02),
                GeoPoint(22.4701, 113.4121, CoordinateSystem.GCJ02),
            ),
        )
        val here = CampusRoads(
            roads = listOf(road),
            frame = CampusRoads.Frame(22.4698, 113.4119, 22.4796, 113.4175),
        )
        val ring = listOf(
            GeoPoint(22.5148, 113.4119, CoordinateSystem.GCJ02),
            GeoPoint(22.5148, 113.4175, CoordinateSystem.GCJ02),
            GeoPoint(22.5246, 113.4175, CoordinateSystem.GCJ02),
        )

        assertNull("a foreign fence must draw no basemap", basemapFor(here, listOf(ring)))
        // No fence yet (still loading): the basemap is the only thing to draw, so keep it.
        assertSame(here, basemapFor(here, emptyList()))
        // A fence on the same campus keeps it.
        val home = listOf(
            GeoPoint(22.4698, 113.4119, CoordinateSystem.GCJ02),
            GeoPoint(22.4698, 113.4175, CoordinateSystem.GCJ02),
            GeoPoint(22.4796, 113.4175, CoordinateSystem.GCJ02),
        )
        assertSame(here, basemapFor(here, listOf(home)))
    }

    private fun basemapFor(roads: CampusRoads?, fences: List<List<GeoPoint>>): CampusRoads? =
        com.campusrun.client.data.map.OfflineMapStyle.basemapFor(roads, fences)

    @Test
    fun theBundledAssetIsScopedToTheFenceItWasGeneratedFor() {
        val text = java.io.File(ASSET_PATH).takeIf { it.isFile }?.readText()
        org.junit.Assume.assumeTrue("asset not found at $ASSET_PATH (run from client/)", text != null)

        val roads = CampusRoads.parse(text)

        // Generated with `--fence` from the live `getGeoFenceForRun` ring, so the frame is the
        // fence's own bounds — the map fits it exactly.
        val fence = CampusRoads.Frame.of(roads.roads.flatMap { it.points })
        assertNotNull("basemap has no frame", roads.frame)
        assertTrue("basemap frame is not this campus", roads.belongsTo(fence!!))
        assertTrue("basemap has no campus outline", roads.campus != null)
        assertTrue("basemap carries no water", roads.areas.any { it.kind == "water" })
        assertTrue("basemap has no name to show", roads.name.isNotBlank())
    }

    private companion object {
        const val ASSET_PATH = "src/main/assets/campus-roads.json"
        /** The fictional campus `assets/campus-zones.json` declares; the basemap carries the same. */
        const val DEMO_CAMPUS = "江城大学 · 东湖校区"
    }
}
