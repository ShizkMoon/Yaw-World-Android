package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.geocode.KeyedFileCache
import gh.shizkmoon.yawworld.data.geocode.KeyPolicy

import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The road network for one school, fetched once and kept on disk.
 *
 * The record page draws the school's `campus-nav` network over the basemap. It is **not** bundled:
 * the manifest ([SchoolRoadsCatalog]) points at jsDelivr, and this class is the other half — fetch
 * the pinned document, parse it, cache it per school, and read the cache first on every later
 * launch. A school with no manifest entry is "not published yet", not an error to retry forever.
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

/** A school the manifest has no entry for: a configuration gap, not a network failure. */
class SchoolNotPublishedException(val digest: String) :
    IllegalStateException("这所学校还没有发布校内路网")

/** Where a fetched network lives between launches. One file per school digest. */
interface SchoolRoadsCache {
    fun read(digest: String): String?
    fun write(digest: String, json: String)
    fun delete(digest: String)

    companion object {
        /** A `campus-nav` extract is ~12 KB; anything near this bound is not that document. */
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
 * jsDelivr → parse → cache. The same shape as [RemoteCampusBasemapRepository], for the same
 * reasons: work off the main thread, never cache a document that parsed into nothing, and report a
 * failure with a sentence instead of a status line.
 */
class RemoteSchoolRoadsRepository(
    private val cache: SchoolRoadsCache,
    /**
     * Where the manifest lives. `campus-nav` publishes it; there is no bundled copy, so this URL is
     * the only way to learn which schools exist. Null disables the feature outright (tests use it
     * to prove that a school with no published network costs no request).
     */
    private val catalogUrl: String? = SchoolRoadsCatalog.REMOTE_URL,
    /**
     * Debug escape hatch: a document on the device that wins over the manifest and the network, so
     * a real polygon can be inspected without a rebuild (the same idea as `zones.json` for the run
     * area). Null in release builds.
     */
    private val debugDocument: () -> java.io.File? = { null },
) : SchoolRoadsRepository {

    /**
     * The manifest, once fetched.
     *
     * Null until the first lookup needs it: the manifest is a network document with no local copy,
     * so it is fetched on demand rather than at launch, and a process that never opens a map never
     * pays for it. A failed fetch leaves it null so the next lookup tries again — the alternative,
     * latching the failure, would make one bad launch hide the school for the whole process.
     */
    @Volatile
    private var catalog: SchoolRoadsCatalog.Catalog? = null

    /**
     * Reads the manifest and adopts it when it parses into at least one school.
     *
     * Called from [load] when the catalog is not in memory yet. A manifest that parses into no
     * schools is treated as unreachable — a broken publish must not be read as "every school was
     * removed" — so it is not adopted and the next lookup retries.
     */
    suspend fun refreshCatalog(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (catalog != null && !force) return@withContext
        val url = catalogUrl ?: return@withContext
        // core keeps "the publish is broken" (empty) apart from "this launch could not reach it"
        // (unreachable). Both leave the catalog null so the next lookup retries; only the log
        // line differs, and the difference is what tells a reader which one happened.
        val answer = coreAnswer(
            NativeCore.sourceCatalog(coreRequest { addProperty("url", url) }),
        )
        if (answer.get("ok")?.asBoolean != true) {
            val reason = answer.textAt("reason")
            DiagnosticsLog.w(
                TAG,
                if (reason == "empty") {
                    "manifest parsed into no schools; ignoring it"
                } else {
                    "manifest unreachable: $url (${answer.textAt("failure")})"
                },
            )
            return@withContext
        }
        // core already parsed and validated the manifest, so the answer *is* the catalog.
        // Feeding it back through `SchoolRoadsCatalog.parse` would hand `catalog` a document
        // whose entries live under `entries`, not `schools` — it would answer "no schools"
        // for a perfectly good publish, which is exactly the bug this line used to have.
        val entries = answer.get("entries")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return@withContext
        val parsed = SchoolRoadsCatalog.Catalog(
            entries.mapNotNull { element ->
                val entry = element.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return@mapNotNull null
                SchoolRoadsSource(
                    digest = entry.textAt("digest"),
                    label = entry.textAt("label"),
                    url = entry.textAt("url"),
                )
            },
        )
        if (parsed.isEmpty) {
            DiagnosticsLog.w(TAG, "manifest parsed into no schools; ignoring it")
            return@withContext
        }
        catalog = parsed
        DiagnosticsLog.i(TAG, "manifest: ${parsed.entries.size} school(s)")
    }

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
            // The manifest is the only index there is, so a lookup has to have it. Fetching it here
            // (rather than at app start) keeps it off the critical path of a cold launch, and a
            // blank school above never pays for it.
            refreshCatalog()
            loadBlocking(digest, school, force)
        }

    private fun loadBlocking(digest: String, school: String, force: Boolean): Result<SchoolRoads> {
        // With no bundled copy, "no catalog" and "no entry for this school" are different facts and
        // must not be reported as one: the first is the manifest being unreachable, the second is
        // the school genuinely not being published.
        val known = catalog
            ?: return Result.failure(IllegalStateException("校内路网清单下载失败，稍后重试"))
        val source = known.sourceForDigest(digest)
            ?: return Result.failure(SchoolNotPublishedException(digest))

        if (!force) {
            cache.read(digest)?.let { text ->
                SchoolRoadsParser.parse(text, digest, source.label, source.url)?.let { cached ->
                    DiagnosticsLog.i(TAG, "road network for ${source.label} read from cache")
                    return Result.success(cached)
                }
                // A blob that no longer parses is not drawn and not kept.
                cache.delete(digest)
            }
        }

        return try {
            val body = fetch(source.url)
            val parsed = SchoolRoadsParser.parse(body, digest, source.label, source.url)
                ?: return Result.failure(IllegalStateException("校内路网文件无法解析"))
            cache.write(digest, body)
            DiagnosticsLog.i(
                TAG,
                "road network for ${source.label}: ${parsed.roads.size} roads, " +
                    "${parsed.rings.size} rings, ${parsed.areas.size} areas",
            )
            Result.success(parsed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DiagnosticsLog.w(TAG, "road network fetch failed: ${error.message}")
            Result.failure(
                IllegalStateException(ErrorMessages.forDisplay(error, "校内路网下载失败"), error),
            )
        }
    }

    /**
     * One GET, sent by core.
     *
     * The Accept header, the User-Agent and the 45-second budget are in `source::cdn`. The URL is
     * used exactly as the manifest gave it: absolute and complete, nothing appended.
     */
    private fun fetch(url: String, failure: String = "校内路网下载失败"): String {
        val answer = coreAnswer(
            NativeCore.sourceGeojson(coreRequest { addProperty("url", url) }),
        )
        if (answer.get("ok")?.asBoolean != true) {
            val detail = answer.textAt("failure")
            throw IllegalStateException(if (detail.isEmpty()) failure else "$failure（$detail）")
        }
        return answer.textAt("geojson")
    }

    companion object {
        private const val TAG = "SchoolRoads"
    }
}

/**
 * Debug builds can drop a document on the device and have it win over the manifest:
 * `Android/data/<pkg>/files/school-roads.geojson`. This wrapper supplies that path; release builds
 * pass no override at all, so the manifest and the cache are the only sources.
 */
object SchoolRoadsDebug {
    const val FILE_NAME = "school-roads.geojson"
}
