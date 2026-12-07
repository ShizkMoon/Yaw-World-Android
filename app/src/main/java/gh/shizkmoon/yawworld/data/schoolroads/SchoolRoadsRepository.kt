package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The road network for one school, fetched once and kept on disk.
 *
 * The record page draws the school's road network over the basemap. The source is the school **mod**
 * ([SchoolModRepository]): its `roads` segment is the overlay's FeatureCollection, published by
 * `yaw-world-school-modules` — the very document the record generator simulates against, so the
 * map layer and the generated route can never disagree about which campus draws what. There is no
 * second cache here: the mod repository's own copy is the stored truth, and a second shadow of it
 * once served a stale pre-mod snapshot for weeks ([force] never reached it and the mod and the
 * map drifted apart). A school with no published mod is "not published yet", not an error to
 * retry forever.
 */
interface SchoolRoadsRepository {
    /**
     * The network for [school] (the `campusName` the profile shows), or a failure whose message is
     * safe to display.
     *
     * [force] re-downloads the mod at the newest ref (the 我的 page's 重新下载); otherwise the
     * mod repository's cached copy is served without touching the network.
     */
    suspend fun load(school: String, force: Boolean = false): Result<SchoolRoads>

    /** The digest [SchoolRoadsRepository.load] would look up, for the page's diagnostics line. */
    fun digestOf(school: String): String = SchoolKey.digestOf(school)
}

/**
 * mod 文档 → 解析。取文与缓存都在 [SchoolModRepository]；这里只负责把 roads 段交给 core 并把失败
 * 翻译成一句话。
 */
class RemoteSchoolRoadsRepository(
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
            try {
                // The mod repository owns the fetch and its cache; its failure message is exactly
                // what the overlay wants to say, so it passes through.
                val mod = mods.load(school, force).getOrThrow().text
                val parsed = parseMod(mod, digest)
                    ?: return@withContext Result.failure(IllegalStateException("校内路网文件无法解析"))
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
