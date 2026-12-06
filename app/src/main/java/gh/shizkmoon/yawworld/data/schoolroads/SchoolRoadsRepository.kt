package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.campus.KeyedFileCache
import gh.shizkmoon.yawworld.data.campus.KeyPolicy

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The road network for one school, fetched once and kept on disk.
 *
 * The record page draws the school's road network over the basemap. The source is the school **mod**
 * ([SchoolModRepository]): its `roads` segment is the overlay's FeatureCollection, published by
 * `yaw-world-school-modules` — the very document the record generator simulates against, so the
 * map layer and the generated route can never disagree about which campus draws what. This class
 * caches the mod's own text per school and hands core the `roads` segment to parse; a school with
 * no published mod is "not published yet", not an error to retry forever.
 */
interface SchoolRoadsRepository {
    /**
     * The network for [school] (the `campusName` the profile shows), or a failure whose message is
     * safe to display.
     *
     * A cached copy is returned without touching the network. [force] is the 「重新加载路网」 tap
     * and is the only thing that re-fetches.
     */
    suspend fun load(school: String, force: Boolean = false): Result<SchoolRoads>

    /** The digest [SchoolRoadsRepository.load] would look up, for the page's diagnostics line. */
    fun digestOf(school: String): String = SchoolKey.digestOf(school)
}

/** Where a fetched network lives between launches. One file per school digest. */
interface SchoolRoadsCache {
    fun read(digest: String): String?
    fun write(digest: String, json: String)
    fun delete(digest: String)

    companion object {
        /** A mod document is ~45 KB; anything near this bound is not that document. */
        const val MAX_BYTES = 512 * 1024
    }
}

class FileSchoolRoadsCache(directory: File) : SchoolRoadsCache {

    private val files = KeyedFileCache(
        directory = directory,
        maxBytes = SchoolRoadsCache.MAX_BYTES,
        maxEntries = MAX_SCHOOLS,
        // Only a hex digest reaches the filesystem; anything else is a miss, never a path.
        policy = KeyPolicy.Digest,
    )

    override fun read(digest: String): String? = files.read(digest)

    override fun write(digest: String, json: String) = files.write(digest, json)

    override fun delete(digest: String) = files.delete(digest)

    private companion object {
        const val MAX_SCHOOLS = 16
    }
}

/**
 * mod 文档 → 解析 → 缓存。取文与限速都在 [SchoolModRepository]（它自带一层 mod 缓存）；这里只负责
 * 把 roads 段交给 core、按校区 digest 落盘，以及把失败翻译成一句话。
 */
class RemoteSchoolRoadsRepository(
    private val cache: SchoolRoadsCache,
    /** The mod document the overlay rides; see [SchoolRoadsRepository] for why it is the source. */
    private val mods: SchoolModRepository,
    /**
     * Debug escape hatch: a document on the device that wins over the mod and the cache, so a real
     * polygon can be inspected without a rebuild (the same idea as `zones.json` for the run area).
     * Null in release builds.
     */
    private val debugDocument: () -> java.io.File? = { null },
) : SchoolRoadsRepository {

    override suspend fun load(school: String, force: Boolean): Result<SchoolRoads> =
        withContext(Dispatchers.IO) {
            // A debug document is a complete answer on its own, so it is served before anything
            // else: inspecting a polygon on the device must not need a working network or a
            // published entry.
            debugDocument()?.takeIf { it.isFile }?.let { file ->
                val text = runCatching { file.readText() }.getOrNull()
                val parsed = text?.let { SchoolRoadsParser.parse(it, SchoolKey.digestOf(school), "debug", "") }
                if (parsed != null) {
                    DiagnosticsLog.i(TAG, "school road network read from ${file.name}")
                    return@withContext Result.success(parsed)
                }
                DiagnosticsLog.w(TAG, "debug document ${file.name} is not a road network; ignoring it")
            }
            val digest = SchoolKey.digestOf(school)
            if (digest.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("个人信息里没有学校，拿不到校内路网"),
                )
            }
            if (!force) {
                cache.read(digest)?.let { text ->
                    parseCached(text, digest)?.let { cached ->
                        DiagnosticsLog.i(TAG, "road network for ${cached.label.ifBlank { digest }} read from cache")
                        return@withContext Result.success(cached)
                    }
                    // A blob that no longer parses is not drawn and not kept.
                    cache.delete(digest)
                }
            }
            try {
                // The mod repository owns the fetch, its own cache and the "not published" verdict;
                // its failure message is exactly what the overlay wants to say, so it passes through.
                val mod = mods.load(school, force).getOrThrow().text
                val parsed = parseMod(mod, digest)
                    ?: return@withContext Result.failure(IllegalStateException("校内路网文件无法解析"))
                cache.write(digest, mod)
                DiagnosticsLog.i(
                    TAG,
                    "road network for ${parsed.label}: ${parsed.roads.size} roads, " +
                        "${parsed.rings.size} rings, ${parsed.areas.size} areas",
                )
                Result.success(parsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticsLog.w(TAG, "school road network load failed: ${error.message}")
                Result.failure(error)
            }
        }

    /**
     * The mod document → the network: the label is the mod's `school` field and the body is its
     * `roads` segment, which is already the FeatureCollection core's parser eats. Null when the
     * document carries no drawable roads — reported, not half-drawn.
     */
    private fun parseMod(mod: String, digest: String): SchoolRoads? {
        val root = runCatching { JsonParser.parseString(mod).asJsonObject }.getOrNull()
            ?: return null
        // The school label lives in `meta.school` since the mods repository's 7192078; a bare
        // top-level `school` (the pre-meta shape) still answers for an old document.
        val label = root.getAsJsonObject("meta")?.get("school")?.takeIf { it.isJsonPrimitive }?.asString
            ?.takeIf(String::isNotBlank)
            ?: root.get("school")?.takeIf { it.isJsonPrimitive }?.asString
            ?: ""
        val body = root.get("roads")?.takeIf { it.isJsonObject }?.toString()
            ?: return null
        return SchoolRoadsParser.parse(body, digest, label)
    }

    /**
     * A cached document → the network. The current cache holds the **mod's own text** (label and
     * roads both recoverable); the pre-mod cache held the bare FeatureCollection, which still
     * parses — only its label comes back empty, and an unparsable blob is a miss.
     */
    private fun parseCached(text: String, digest: String): SchoolRoads? {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: return null
        if (root.get("roads")?.isJsonObject == true) {
            val label = root.get("school")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            return SchoolRoadsParser.parse(root.getAsJsonObject("roads").toString(), digest, label)
        }
        // The legacy blob is the FeatureCollection itself.
        if (root.has("features")) {
            return SchoolRoadsParser.parse(text, digest, "")
        }
        return null
    }

    private companion object {
        const val TAG = "SchoolRoads"
    }
}

/**
 * Debug builds can drop a document on the device and have it win over the mod:
 * `Android/data/<pkg>/files/school-roads.geojson`. This wrapper supplies that path; release builds
 * pass no override at all, so the mod and the cache are the only sources.
 */
object SchoolRoadsDebug {
    const val FILE_NAME = "school-roads.geojson"
}
