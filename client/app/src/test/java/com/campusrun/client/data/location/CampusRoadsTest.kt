package com.campusrun.client.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue("basemap is unexpectedly large", roads.roads.size in 5..200)
        // Every point must sit in the campus box, in GCJ-02, or it will be drawn off-frame.
        val offBox = roads.allPoints.count {
            it.latitude !in 22.46..22.49 || it.longitude !in 113.40..113.43
        }
        assertEquals("$offBox road points outside the campus box — wrong datum?", 0, offBox)
        assertEquals(CoordinateSystem.GCJ02, roads.allPoints.first().system)
    }

    private companion object {
        const val ASSET_PATH = "src/main/assets/campus-roads.json"
    }
}
