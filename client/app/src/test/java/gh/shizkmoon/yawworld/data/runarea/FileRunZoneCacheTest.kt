package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.runarea.RunZoneCacheTest.Companion.usableEntry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The file key the cache is filed under. The app passes a 64-hex school-name digest, so the
 * filing must keep all 64 characters: two schools whose digests differ only past character 40
 * must not share a file, and two accounts of the same school must.
 */
class FileRunZoneCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun cache(key: () -> String): FileRunZoneCache =
        FileRunZoneCache(tmp.root.resolve("run-zones").apply { mkdirs() }, account = key)

    /** Two 64-hex keys identical in the first 40 characters and nowhere else. */
    private val schoolA = "a".repeat(40) + "0".repeat(24)
    private val schoolB = "a".repeat(40) + "1".repeat(24)

    @Test
    fun keysThatDifferOnlyPastCharacterFortyGetSeparateFiles() = runBlocking {
        val store = cache { schoolA }
        store.write(usableEntry())
        val other = cache { schoolB }
        assertTrue(other.read().isEmpty())
        assertEquals(1, cache { schoolA }.read().size)
    }

    @Test
    fun theSameKeyReopensTheSameFileAcrossInstances() = runBlocking {
        cache { schoolA }.write(usableEntry())
        assertEquals(1, cache { schoolA }.read().size)
    }

    @Test
    fun anEmptyKeyFilesUnderAnonymous() = runBlocking {
        cache { "" }.write(usableEntry())
        val anonymous = File(tmp.root, "run-zones/anonymous.json")
        assertTrue(anonymous.isFile)
        assertEquals(1, cache { "" }.read().size)
    }
}

/** Shared fixtures. */
class RunZoneCacheTest {
    companion object {
        /** One `usable` answer: a checkpoint, a policy with a distance, a three-point fence. */
        fun usableEntry(): CachedRunZone {
            val ring = listOf(
                GeoPoint(22.4757, 113.4118, CoordinateSystem.GCJ02),
                GeoPoint(22.4770, 113.4135, CoordinateSystem.GCJ02),
                GeoPoint(22.4755, 113.4130, CoordinateSystem.GCJ02),
            )
            return CachedRunZone(
                savedAtMillis = 1_764_465_000_000,
                zone = RunZoneData(
                    zone = null,
                    checkpoints = listOf(
                        RunCheckpoint(
                            id = 1,
                            name = "point",
                            gcj02 = GeoPoint(22.4760, 113.4125, CoordinateSystem.GCJ02),
                            radiusMeters = 10.0,
                        ),
                    ),
                    policy = RunPolicy(
                        policy = 0,
                        mode = RunMode.UNKNOWN,
                        minDistanceMeters = 1000,
                        areas = emptyList(),
                    ),
                    fence = RunFence(id = 1, name = "fence", boundary = ring),
                ),
            )
        }
    }
}
