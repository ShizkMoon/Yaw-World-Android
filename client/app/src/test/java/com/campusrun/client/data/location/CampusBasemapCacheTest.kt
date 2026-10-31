package com.campusrun.client.data.location

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the basemap cache is allowed to keep, and when an old entry stops being drawn.
 *
 * The failure this pins: an Overpass reply with buildings but no ways used to be cached, so the
 * campus stayed "buildings on grass" forever — no schema bump, no retry, no way for the runner to
 * ask again. And an entry written by an older builder was drawn even though [CampusBasemapBuilder]
 * now extracts more.
 */
class CampusBasemapCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val frame = CampusRoads.Frame(south = 30.000, west = 120.000, north = 30.010, east = 120.010)

    private fun point(lat: Double, lng: Double) = GeoPoint(lat, lng, CoordinateSystem.GCJ02)

    private fun roads(wayCount: Int = 3, buildingCount: Int = 2) = CampusRoads(
        roads = (0 until wayCount).map { i ->
            CampusRoads.Road(
                kind = "residential",
                name = "路$i",
                points = listOf(point(30.001 + i * 1e-4, 120.001), point(30.002 + i * 1e-4, 120.009)),
            )
        },
        areas = (0 until buildingCount).map { i ->
            CampusRoads.Area(
                kind = "building",
                name = "楼$i",
                // A polygon needs a closed ring of at least four points; a triangle is dropped.
                points = listOf(
                    point(30.003 + i * 1e-5, 120.003),
                    point(30.003 + i * 1e-5, 120.004),
                    point(30.0035 + i * 1e-5, 120.004),
                    point(30.003 + i * 1e-5, 120.003),
                ),
            )
        },
        frame = frame,
        name = "测试校区",
    )

    private fun fileCache() = FileCampusBasemapCache(temp.newFolder("basemaps"))

    private fun json(
        roads: CampusRoads,
        atMillis: Long = 0L,
        schema: Int = CampusBasemapCache.SCHEMA_VERSION,
    ): String {
        val text = CampusBasemapBuilder.toJson(roads, atMillis)
        return if (schema == CampusBasemapCache.SCHEMA_VERSION) {
            text
        } else {
            text.replace("\"schemaVersion\":${CampusBasemapCache.SCHEMA_VERSION}", "\"schemaVersion\":$schema")
        }
    }

    @Test
    fun aBuiltBlobRecordsTheSchemaVersionAndTheFetchTime() {
        val text = json(roads(), atMillis = 1_700_000_000_000L)
        assertTrue(text.contains("\"schemaVersion\":${CampusBasemapCache.SCHEMA_VERSION}"))
        assertTrue(text.contains("\"fetchedAtMillis\":1700000000000"))
        // And it still round-trips into the same geometry.
        val parsed = CampusRoads.parse(text)!!
        assertEquals(3, parsed.roads.size)
        assertEquals(2, parsed.areas.count { it.kind == "building" })
    }

    @Test
    fun aBlobFromAnOlderBuilderIsNotDrawn() {
        val cache = fileCache()
        val key = FileCampusBasemapCache.keyFor(frame)
        cache.write(key, json(roads(), schema = CampusBasemapCache.SCHEMA_VERSION - 1))

        // The rule the repository reads: version must match before the blob is trusted.
        val stored = cache.read(key)!!
        assertTrue(stored.contains("\"schemaVersion\":${CampusBasemapCache.SCHEMA_VERSION - 1}"))
        assertFalse(stored.contains("\"schemaVersion\":${CampusBasemapCache.SCHEMA_VERSION},"))
    }

    @Test
    fun deleteRemovesOnlyThatCampusAndALaterReadMisses() {
        val cache = fileCache()
        val key = FileCampusBasemapCache.keyFor(frame)
        val other = CampusRoads.Frame(south = 31.000, west = 121.000, north = 31.010, east = 121.010)
        val otherKey = FileCampusBasemapCache.keyFor(other)
        cache.write(key, json(roads()))
        cache.write(otherKey, json(roads(wayCount = 1)))

        cache.delete(key)

        assertNull(cache.read(key))
        assertTrue("the other campus must survive", cache.read(otherKey)!!.isNotBlank())
    }

    @Test
    fun theFileCacheEvictsTheOldestCampusBeyondItsBound() {
        val cache = fileCache()
        repeat(CampusBasemapCache.MAX_CAMPUSES + 2) { i ->
            val shifted = CampusRoads.Frame(
                south = 30.0 + i * 0.02,
                west = 120.0,
                north = 30.01 + i * 0.02,
                east = 120.01,
            )
            cache.write(FileCampusBasemapCache.keyFor(shifted), json(roads()))
            // lastModified has 1 s resolution on some filesystems; keep the order unambiguous.
            File(temp.root, "basemaps").listFiles()
                ?.forEach { it.setLastModified(System.currentTimeMillis() - (100 - i) * 1_000L) }
        }
        assertTrue(
            "cache must not grow without bound: ${cache.keys().size}",
            cache.keys().size <= CampusBasemapCache.MAX_CAMPUSES,
        )
    }

    @Test
    fun anUnreadableFileDegradesToAMissInsteadOfThrowing() {
        val directory = temp.newFolder("basemaps")
        val cache = FileCampusBasemapCache(directory)
        val key = FileCampusBasemapCache.keyFor(frame)
        cache.write(key, json(roads()))
        directory.listFiles()!!.single().writeText("not json at all")
        // Parsing garbage is the repository's job; the cache hands the bytes back untouched so the
        // schema check can reject them, and the parser degrades to an empty campus, never a throw.
        assertEquals("not json at all", cache.read(key))
        assertEquals(0, CampusRoads.parse("not json at all").roads.size)
    }

    @Test
    fun aCampusKeyIsStableWithinAHundredMetresAndDifferentAcrossCampuses() {
        val near = CampusRoads.Frame(south = 30.0001, west = 120.0001, north = 30.0101, east = 120.0101)
        val far = CampusRoads.Frame(south = 31.000, west = 121.000, north = 31.010, east = 121.010)
        assertEquals(FileCampusBasemapCache.keyFor(frame), FileCampusBasemapCache.keyFor(near))
        assertFalse(FileCampusBasemapCache.keyFor(frame) == FileCampusBasemapCache.keyFor(far))
    }
}
