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

    /** 条目自证归属：写入落的 digest 读回来原样；旧 schema 的条目（无字段）按几何兜底放行。 */
    @Test
    fun theSchoolDigestSurvivesARoundTripAndOldEntriesStayReadable() = runBlocking {
        val store = cache { schoolA }
        store.write(usableEntry(schoolDigest = "digest-A"))

        val readBack = cache { schoolA }.read()
        assertEquals(1, readBack.size)
        assertEquals("digest-A", readBack.single().schoolDigest)
        assertTrue(readBack.single().belongsTo("digest-A"))
        assertTrue(!readBack.single().belongsTo("digest-B"))

        // 存量文件没有 schoolDigest 键（Gson 缺省空串）：对任何当前账号都放行，几何判别照旧兜底。
        // toModel 要求 policy 非空，所以 legacy fixture 带上最小 policy。
        val legacy = RunZoneCodec.decode(
            """{"schemaVersion":1,"entries":[{"savedAt":1764465000000,""" +
                """"policy":{"policy":0,"minDistance":1000}}]}""",
        )
        assertEquals("legacy decode size", 1, legacy.size)
        assertEquals("", legacy[0].schoolDigest)
        assertTrue(legacy[0].belongsTo("digest-B"))
    }
}

/** Shared fixtures. */
class RunZoneCacheTest {
    companion object {
        /** One `usable` answer: a checkpoint, a policy with a distance, a three-point fence. */
        fun usableEntry(schoolDigest: String = ""): CachedRunZone {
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
                schoolDigest = schoolDigest,
            )
        }
    }
}
