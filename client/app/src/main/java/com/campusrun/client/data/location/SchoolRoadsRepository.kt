package com.campusrun.client.data.location

import com.campusrun.client.data.api.ErrorMessages
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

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

class FileSchoolRoadsCache(private val directory: File) : SchoolRoadsCache {

    override fun read(digest: String): String? = runCatching {
        fileFor(digest)?.takeIf { it.isFile && it.length() in 2..SchoolRoadsCache.MAX_BYTES }?.readText()
    }.getOrNull()

    override fun write(digest: String, json: String) {
        runCatching {
            val dir = directory.apply { mkdirs() }
            fileFor(digest)?.writeText(json)
            // Oldest-first eviction: the manifest has one entry today, and this keeps the folder
            // from growing if it grows to many.
            dir.listFiles()?.filter { it.isFile && it.extension == "json" }
                ?.sortedBy { it.lastModified() }
                ?.dropLast(MAX_SCHOOLS)
                ?.forEach { it.delete() }
        }
    }

    override fun delete(digest: String) {
        runCatching { fileFor(digest)?.delete() }
    }

    /** Only a hex digest reaches the filesystem; anything else is a miss, never a path. */
    private fun fileFor(digest: String): File? {
        if (digest.length != 64 || digest.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return File(directory, "$digest.json")
    }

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
    private val client: OkHttpClient = sharedClient,
    /**
     * The manifest to look schools up in. Read once, off the main thread, by [refreshCatalog]:
     * remote first, then the bundled seed. Injected so tests never touch the real asset.
     */
    private val catalog: () -> SchoolRoadsCatalog.Catalog,
    /** The authoritative manifest's URL, or null to use only the bundled seed. */
    private val catalogUrl: String? = SchoolRoadsCatalog.REMOTE_URL,
    /**
     * Debug escape hatch: a document on the device that wins over both the manifest and the
     * network, so a real polygon can be inspected without a rebuild (the same idea as
     * `zones.json` for the run area). Null in release builds.
     */
    private val debugDocument: () -> java.io.File? = { null },
) : SchoolRoadsRepository {

    /** The manifest in force: the seed until [refreshCatalog] adopts a newer one. */
    @Volatile
    private var active: SchoolRoadsCatalog.Catalog = catalog()

    /** Whether the remote manifest has been tried; it is a launch cost, not a per-load one. */
    @Volatile
    private var catalogFetched = false

    /**
     * Reads the published manifest and adopts it when it parses into at least one school.
     *
     * Called once at app start. Failure leaves the bundled seed in place — which is why the known
     * school works with no network at all: nothing here is allowed to be a precondition.
     */
    suspend fun refreshCatalog(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (catalogFetched && !force) return@withContext
        catalogFetched = true
        val url = catalogUrl ?: return@withContext
        val fetched = runCatching { fetch(url, "校内路网清单下载失败") }.getOrNull()
        if (fetched == null) {
            DiagnosticsLog.w(TAG, "manifest unreachable; using the bundled copy")
            return@withContext
        }
        val remote = SchoolRoadsCatalog.load(fetched)
        if (remote.isEmpty) {
            // A manifest with no schools is a broken publish, not "every school was removed":
            // keeping the seed is the difference between a missing school and a missing map.
            DiagnosticsLog.w(TAG, "manifest parsed into no schools; keeping the bundled copy")
            return@withContext
        }
        active = remote
        DiagnosticsLog.i(TAG, "manifest: ${remote.entries.size} school(s)")
    }

    override suspend fun load(school: String, force: Boolean): Result<SchoolRoads> =
        withContext(Dispatchers.IO) { loadBlocking(school, force) }

    private fun loadBlocking(school: String, force: Boolean): Result<SchoolRoads> {
        val digest = SchoolKey.digestOf(school)
        val debug = debugDocument()?.takeIf { it.isFile }
        if (debug != null) {
            val text = runCatching { debug.readText() }.getOrNull()
            val parsed = text?.let { SchoolRoadsParser.parse(it, digest, "debug", "") }
            if (parsed != null) {
                DiagnosticsLog.i(TAG, "school road network read from ${debug.name}")
                return Result.success(parsed)
            }
            DiagnosticsLog.w(TAG, "debug document ${debug.name} is not a road network; ignoring it")
        }
        if (digest.isEmpty()) {
            return Result.failure(IllegalStateException("个人信息里没有学校，拿不到校内路网"))
        }
        val source = active.sourceFor(school)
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

    private fun fetch(url: String, failure: String = "校内路网下载失败"): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/geo+json, application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("$failure（HTTP ${response.code}）")
            }
            return response.body?.string() ?: throw IllegalStateException("$failure（空响应）")
        }
    }

    companion object {
        private const val TAG = "SchoolRoads"
        private const val USER_AGENT = "campus-run-client/0.5 (school-roads; +https://github.com/demoliisher)"

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .build()
        }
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
