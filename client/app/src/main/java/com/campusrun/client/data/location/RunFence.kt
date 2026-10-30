package com.campusrun.client.data.location

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * One polygon from `POST api/v1/getGeoFenceForRun`: `{id, name, points[{lon, lat, glon, glat,
 * pointsNumber}]}`.
 *
 * Only `glon/glat` are read. They are the GCJ-02 copy of the ring, which is what the official
 * run path feeds into its distance math (`RunSequencePImpl:200` builds `SWLatLng(glat, glon, …)`),
 * and what the device's GNSS fixes are converted to before comparison. The sibling `lon/lat`
 * pair is the same ring in the other datum; using it would put every runner 600–700 m off.
 */
data class RunFence(
    val id: Int,
    val name: String,
    val boundary: List<GeoPoint>,
    /**
     * The server's bare `lat/lng` pair for each vertex, index-aligned with [boundary]; `null` when
     * no vertex carried one. It is the BD-09 copy the server itself sent, kept so the uploaded
     * `geoFencesJson` can quote the server's numbers instead of a conversion of them.
     */
    val bareBoundary: List<GeoPoint>? = null,
) {
    init {
        require(boundary.all { it.system == CoordinateSystem.GCJ02 }) {
            "run fence boundary must be GCJ-02"
        }
    }

    fun contains(point: GeoPoint): Boolean = GeoMath.contains(point.asSystem(CoordinateSystem.GCJ02), boundary)

    fun centroid(): GeoPoint = GeoMath.centroid(boundary)

    fun distanceToEdgeMeters(point: GeoPoint): Double =
        GeoMath.distanceToPolygonEdge(point.asSystem(CoordinateSystem.GCJ02), boundary)

    /** Closed ring with the first vertex repeated, for display helpers that expect one. */
    fun closedBoundary(): List<GeoPoint> =
        if (boundary.size > 2) boundary + boundary.first() else boundary
}

/** The full fence set the server holds for this account's run, with its cache version. */
data class RunFenceSet(
    val updateTime: Long,
    val fences: List<RunFence>,
)

/** Geometry source for the run area. The polygon is here — `campus/zonelist` has none. */
interface RunFenceRepository {
    suspend fun load(): Result<RunFenceSet>
}

/**
 * Live source: `POST api/v1/getGeoFenceForRun` with `{"geoFenceUpdateTime": 0}` (0 = full set).
 *
 * Every failure is a failure, never an empty list dressed up as "this campus has no fences": the
 * run screen needs to say it could not get the area instead of drawing nothing.
 */
class RemoteRunFenceRepository(
    private val api: SportsWorldApi,
) : RunFenceRepository {
    override suspend fun load(): Result<RunFenceSet> = try {
        val body = JsonObject().apply { addProperty("geoFenceUpdateTime", 0L) }
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val envelope = ApiEnvelopes.read(api.runGeoFences(body))
        val data = envelope.data
        ?: throw ApiException(envelope.message?.takeIf(String::isNotBlank) ?: "围栏接口返回为空")
        Result.success(RunFenceParser.parse(data))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json;charset=utf-8".toMediaType()
    }
}

/** Demo source: ring drawn from the bundled fictional campus, so the map still has a shape. */
class DemoRunFenceRepository(
    private val zones: CampusZoneRepository,
) : RunFenceRepository {
    override suspend fun load(): Result<RunFenceSet> = zones.loadZones().map { zones ->
        RunFenceSet(
            updateTime = 0L,
            fences = zones.map { zone ->
                RunFence(id = zone.id, name = zone.name, boundary = zone.boundary)
            },
        )
    }
}

/**
 * `data` of `getGeoFenceForRun` → [RunFenceSet].
 *
 * Live shape (docs/16 §2.6, captured 2026-10-30): `{updateTime, geoFences:[{id, name, points}]}`,
 * 37 points per ring, first vertex not repeated at the end.
 */
object RunFenceParser {
    /** `glon/glat` are the GCJ-02 pair; `lng/glng` is NOT what this endpoint sends. */
    private val gcjLonKeys = listOf("glon", "gLng")
    private val gcjLatKeys = listOf("glat", "gLat")

    /** The bare pair is BD-09 magnitude, not WGS-84 (see [parseVertex]). */
    private val bdLonKeys = listOf("lon", "lng", "longitude", "glng")
    private val bdLatKeys = listOf("lat", "latitude")

    fun parseEnvelope(text: String): RunFenceSet {
        val root = runCatching { JsonParser.parseString(text) }.getOrNull()
            ?: throw ApiException("围栏数据不是合法 JSON")
        val obj = root as? JsonObject ?: throw ApiException("围栏数据不是 JSON 对象")
        val code = obj.get("error")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
        val message = obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString
        if (code != null && code != 0 && code != 10000) {
            throw ApiException(message?.takeIf(String::isNotBlank) ?: "围栏接口返回错误码 $code", code = code)
        }
        val data = obj.get("data")?.takeUnless { it.isJsonNull }
            ?: throw ApiException(message?.takeIf(String::isNotBlank) ?: "围栏接口返回为空")
        return parse(data)
    }

    fun parse(data: com.google.gson.JsonElement): RunFenceSet {
        val obj = data as? JsonObject ?: throw ApiException("围栏数据的 data 不是 JSON 对象")
        val array = obj.get("geoFences") as? JsonArray ?: throw ApiException("围栏数据缺少 geoFences 数组")
        val fences = array.mapNotNull { element ->
            val fence = element as? JsonObject ?: return@mapNotNull null
            val id = fence.get("id")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
                ?: return@mapNotNull null
            val name = fence.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val vertices = fence.get("points")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull(::parseVertex)
                .orEmpty()
            // A ring that repeats its first vertex at the end is accepted; the geometry helpers
            // assume an open ring, so drop the duplicate before handing it on.
            val open = if (vertices.size > 1 && vertices.first().gcj02 == vertices.last().gcj02) {
                vertices.dropLast(1)
            } else {
                vertices
            }
            if (open.size < 3) return@mapNotNull null
            RunFence(
                id = id,
                name = name,
                boundary = open.map { it.gcj02 },
                bareBoundary = open.map { it.bare }.takeIf { bare -> bare.any { it != null } }
                    ?.map { it ?: GeoPoint(-1.0, -1.0, CoordinateSystem.BD09) },
            )
        }
        val updateTime = obj.get("updateTime")?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asLong }.getOrNull() }
            ?: 0L
        return RunFenceSet(updateTime = updateTime, fences = fences)
    }

    /** The GCJ-02 ring (judged with) and, separately, the bare pair the server sent, if any. */
    private data class Vertex(val gcj02: GeoPoint, val bare: GeoPoint?)

    /**
     * `glon/glat` is the GCJ-02 pair and wins. A vertex carrying only the bare `lon/lat` is **not**
     * WGS-84: live samples put it a steady `+0.00647°` lon / `+0.00625°` lat from the GCJ pair
     * (~962 m), BD-09 magnitude — running it through the WGS-84 transform would land 1289 m off
     * (analysis/findings/2026-10-30-coordinate-pair-glon-lat.md). So it goes through the BD-09
     * inverse. The ring keeps whatever system its own field says.
     */
    private fun parseVertex(element: com.google.gson.JsonElement): Vertex? {
        val obj = element as? JsonObject ?: return null
        val bdLon = obj.doubleOrNull(bdLonKeys)
        val bdLat = obj.doubleOrNull(bdLatKeys)
        if (bdLon != null && bdLat != null && !GeoMath.isPlausible(bdLat, bdLon)) return null
        val bare = bdLat?.let { lat -> bdLon?.let { lon -> GeoPoint(lat, lon, CoordinateSystem.BD09) } }

        val gcjLon = obj.doubleOrNull(gcjLonKeys)
        val gcjLat = obj.doubleOrNull(gcjLatKeys)
        if (gcjLon != null && gcjLat != null) {
            if (!GeoMath.isPlausible(gcjLat, gcjLon)) return null
            return Vertex(GeoPoint(gcjLat, gcjLon, CoordinateSystem.GCJ02), bare)
        }
        if (bare == null) return null
        return Vertex(CoordinateTransforms.bd09ToGcj02(bare), bare)
    }

    private fun JsonObject.doubleOrNull(keys: List<String>): Double? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asDouble }.getOrNull() }
    }
}
