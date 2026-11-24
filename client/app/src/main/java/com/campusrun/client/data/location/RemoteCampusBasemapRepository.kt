package com.campusrun.client.data.location

import com.campusrun.client.data.api.NativeCore
import com.campusrun.client.data.api.coreAnswer
import com.campusrun.client.data.api.coreRequest
import com.campusrun.client.data.api.textAt
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OSM Overpass + the same filtering/transform rules as `tools/osm/campus-roads.py`.
 *
 * The query is the one the Python generator issues (roads, polygons, open water lines), and
 * [CampusBasemapBuilder] applies the identical datum transform and the same "what is worth drawing"
 * rules, so a campus built here and a campus built by the script produce the same shape of JSON.
 * That equality is the test seam: `CampusBasemapBuilderTest` rebuilds this project's bundled asset
 * from the saved OSM response and compares the two.
 */
class RemoteCampusBasemapRepository(
    private val cache: CampusBasemapCache,
    private val endpoints: List<String> = ENDPOINTS,
    private val marginMeters: Double = MARGIN_METERS,
    /** Wall clock, injected so the "empty answer expires after a week" rule is testable. */
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : CampusBasemapRepository {

    // Request, parse and disk write all leave the main thread: `viewModelScope` runs on Main by
    // default, and a blocking OkHttp call there throws NetworkOnMainThreadException before the
    // request is even made.
    override suspend fun forFrame(frame: CampusRoads.Frame): Result<CampusRoads> =
        withContext(Dispatchers.IO) { build(frame) }

    override fun invalidate(frame: CampusRoads.Frame) {
        cache.delete(FileCampusBasemapCache.keyFor(frame))
    }

    private fun build(frame: CampusRoads.Frame): Result<CampusRoads> {
        val key = FileCampusBasemapCache.keyFor(frame)
        cache.read(key)?.let { text ->
            val cached = CampusRoads.parse(text)
            val staleEmpty = cached.isEmpty && fetchedAtMillis(text)?.let {
                nowMillis() - it >= CampusBasemapCache.EMPTY_RETRY_MILLIS
            } ?: true
            val usable = schemaVersionOf(text) == CampusBasemapCache.SCHEMA_VERSION &&
                cached.frame != null && cached.belongsTo(frame) && !staleEmpty
            if (!usable) {
                // A builder change, a different datum, a broken run, or an "empty campus" old
                // enough to re-ask. Either way the blob is not drawn and not kept.
                DiagnosticsLog.i(
                    "CampusBasemap",
                    "ignoring cache for $key (${cached.roads.size} roads, ${cached.areas.size} areas)",
                )
                cache.delete(key)
                return@let
            }
            return Result.success(cached)
        }
        if (!isInChina(frame)) {
            return Result.failure(
                IllegalStateException("这个校区在中国境外，自绘底图没有可用的坐标转换，先不画底图"),
            )
        }
        val query = CampusBasemapBuilder.overpassQuery(frame, marginMeters)
        var lastError: Exception? = null
        var sawEmpty = false
        for (endpoint in endpoints) {
            val response = runCatching { fetch(endpoint, query) }
            val body = response.getOrElse {
                lastError = it as? Exception ?: IllegalStateException(it)
                continue
            }
            val built = runCatching { CampusBasemapBuilder.build(body, frame) }
            built.onSuccess { roads ->
                if (!isDrawable(roads)) {
                    // A reply with no roads is almost never "this campus has none": it is Overpass
                    // answering `element: []` under load, or a campus outside China the query box
                    // missed. Caching it pinned the campus to a blank basemap forever — the exact
                    // "second render has only a green patch left" report. Remember the attempt as
                    // an *empty* answer (a week's grace) but keep trying the other mirror.
                    sawEmpty = true
                    lastError = IllegalStateException(
                        "OSM 返回了 ${roads.areas.size} 个区域但没有道路",
                    )
                    DiagnosticsLog.w(
                        "CampusBasemap",
                        "unusable reply from $endpoint for $key: ${roads.roads.size} roads, " +
                            "${roads.areas.size} areas",
                    )
                    return@onSuccess
                }
                runCatching {
                    cache.write(key, CampusBasemapBuilder.toJson(roads, nowMillis()))
                }
                DiagnosticsLog.i(
                    "CampusBasemap",
                    "built $key: ${roads.roads.size} roads, ${roads.areas.size} areas, " +
                        "${roads.streams.size} streams, campus=${roads.campus?.points?.size ?: 0}",
                )
                return Result.success(roads)
            }
            built.exceptionOrNull()?.let { lastError = it as? Exception }
        }
        if (sawEmpty) {
            // Last resort: remember that this campus answered empty, so the next launch within a
            // week does not repeat the request, but the answer expires and is retried after that.
            runCatching {
                cache.write(key, CampusBasemapBuilder.toJson(CampusRoads(emptyList(), frame = frame), nowMillis()))
            }
        }
        DiagnosticsLog.w("CampusBasemap", "basemap failed for $key: ${lastError?.message}")
        return Result.failure(
            lastError ?: IllegalStateException("拿不到这个校区的底图"),
        )
    }

    /**
     * A basemap worth drawing *and keeping*: at least one road.
     *
     * Polygons alone are not enough. Overpass under load answers with a partial reply — the
     * buildings come back and the ways do not — and caching that pinned the campus to a map with
     * buildings and no streets, which is the "底图丢了" report. A campus with genuinely no roads
     * pays for one request per week (see [CampusBasemapCache.EMPTY_RETRY_MILLIS]) instead.
     */
    private fun isDrawable(roads: CampusRoads): Boolean = roads.roads.isNotEmpty()

    private fun schemaVersionOf(text: String): Int = runCatching {
        com.google.gson.JsonParser.parseString(text).asJsonObject
            .get("schemaVersion")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
    }.getOrDefault(0)

    private fun fetchedAtMillis(text: String): Long? = runCatching {
        com.google.gson.JsonParser.parseString(text).asJsonObject
            .get("fetchedAtMillis")?.takeIf { it.isJsonPrimitive }?.asLong
    }.getOrNull()

    /**
     * One Overpass POST, sent by core.
     *
     * The form encoding, the User-Agent and the mirror list are in `source::overpass`; the
     * 90-second budget is a parameter so a caller can shorten it without a second copy of the
     * request. A failure is an exception here because every caller in this file already treats
     * it as "this mirror did not answer, try the next one".
     */
    private fun fetch(endpoint: String, query: String): String {
        val answer = coreAnswer(
            NativeCore.sourceOverpass(
                coreRequest {
                    addProperty("query", query)
                    add("endpoints", JsonArray().apply { add(endpoint) })
                },
            ),
        )
        if (answer.get("ok")?.asBoolean != true) {
            val failure = answer.textAt("failure")
            throw IllegalStateException(if (failure.isEmpty()) "OSM 返回了空响应" else "OSM 请求失败（$failure）")
        }
        return answer.textAt("body")
    }

    private fun isInChina(frame: CampusRoads.Frame): Boolean {
        val lat = (frame.south + frame.north) / 2
        val lon = (frame.west + frame.east) / 2
        return lat in 0.8..53.6 && lon in 73.5..135.1
    }

    companion object {
        /**
         * Mirrors, tried in order until one answers with roads.
         *
         * `overpass-api.de` is the canonical instance but its TLS handshake fails from mainland
         * networks (and it rate-limits hard); `kumi` and `openstreetmap.fr` keep the same query
         * working. Ordering a reachable mirror first matters more than canonicality: a failed
         * first endpoint cost a 90 s call timeout before the next was tried, and the runner saw a
         * blank map with 「timeout」 in the sheet.
         */
        val ENDPOINTS = listOf(
            "https://overpass.openstreetmap.fr/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
        )

        /** Geometry this far outside the fence still keeps its shape when clipped at the edge. */
        const val MARGIN_METERS = 250.0

    }
}
