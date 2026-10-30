package com.campusrun.client.data.location

import android.content.Context
import com.campusrun.client.data.api.ApiErrorText
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Campus zones + checkpoints. Remote in Live mode, bundled demo data otherwise. */
interface CampusZoneRepository {
    suspend fun loadZones(): Result<List<CampusZone>>
}

/**
 * Reads `assets/campus-zones.json`. Debug builds prefer `files/zones.json` on the device, the same
 * escape hatch as `autologin.json`, so a real polygon can be dropped in without a rebuild.
 */
class AssetCampusZoneRepository(
    context: Context,
    private val allowFileOverride: Boolean = true,
) : CampusZoneRepository {
    private val appContext = context.applicationContext

    override suspend fun loadZones(): Result<List<CampusZone>> = withContext(Dispatchers.IO) {
        runCatching {
            val override = if (allowFileOverride) {
                appContext.getExternalFilesDir(null)?.resolve("zones.json")
                    ?.takeIf { it.isFile }
            } else {
                null
            }
            val text = if (override != null) {
                override.readText()
            } else {
                appContext.assets.open("campus-zones.json").bufferedReader().use { it.readText() }
            }
            CampusZoneParser.parse(text)
        }
    }
}

/**
 * Live source: the polygons of `POST api/v1/getGeoFenceForRun`.
 *
 * `GET api/v61101/campus/zonelist` is **not** the zone source: it returns campus identities only
 * (`name`/`unid`/`allowChange`), and parsing it as geometry produced 0 zones — the reason the run
 * screen used to have nothing to draw (docs/27 §4.2). The fences carry a real ring in `glon/glat`,
 * which is what [RunFenceParser] reads.
 *
 * A failure stays a failure with a readable sentence ("服务端暂时不可用（401），拿不到跑区围栏"):
 * never an empty list pretending the campus has no area, and never a raw HTTP status line.
 */
class RemoteCampusZoneRepository(
    private val fences: RunFenceRepository,
) : CampusZoneRepository {
    override suspend fun loadZones(): Result<List<CampusZone>> = try {
        fences.load().fold(
            onSuccess = { set ->
                val zones = set.fences.map { fence ->
                    CampusZone(
                        id = fence.id,
                        name = fence.name.ifBlank { "跑区 ${fence.id}" },
                        boundary = fence.boundary,
                    )
                }
                if (zones.isEmpty()) {
                    Result.failure(RunChainUnavailable("服务端没有返回跑区围栏", RunChainStage.FENCE))
                } else {
                    Result.success(zones)
                }
            },
            onFailure = { error ->
                Result.failure(
                    RunChainUnavailable(
                        ApiErrorText.forDisplay(error, "跑区围栏"),
                        RunChainStage.FENCE,
                        error,
                    ),
                )
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(
            RunChainUnavailable(ApiErrorText.forDisplay(error, "跑区围栏"), RunChainStage.FENCE, error),
        )
    }
}

/** Pure JSON → model mapping, shared by the asset and remote paths and unit-tested. */
object CampusZoneParser {
    /**
     * `GET api/v61101/campus/zonelist` → `{error, message, data: [{name, unid, allowChange}]}`.
     *
     * Kept for the zonelist contract only. These entries carry no polygon, so a zonelist payload
     * yields an empty list **by design**; zone geometry comes from `api/v1/getGeoFenceForRun`
     * ([RunFenceParser]) and the client no longer pretends otherwise.
     */
    fun parseCampusList(text: String): List<CampusZone> {
        val root = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return emptyList()
        val obj = root.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
        val error = obj.get("error")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
        if (error != null && error != 0 && error != 10000) return emptyList()
        val data = obj.get("data") ?: return emptyList()
        val array = data.takeIf { it.isJsonArray }?.asJsonArray
            ?: data.takeIf { it.isJsonObject }?.asJsonObject?.get("list")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return emptyList()
        return parseArray(array)
    }

    fun parse(text: String): List<CampusZone> {
        val root = JsonParser.parseString(text)
        val array = root.asJsonObject.getAsJsonArray("zones") ?: JsonArray()
        return array.mapNotNull { parseZone(it) }
    }

    /**
     * Accepts either a bare array or the app's `{error, message, data}` envelope. `data` may itself
     * be an array or an object holding one of the known list keys.
     */
    fun parseEnvelope(text: String): List<CampusZone> {
        val root = JsonParser.parseString(text)
        if (root.isJsonArray) return parseArray(root.asJsonArray)
        val obj = root.asJsonObject
        if (obj.has("error") && obj.get("error")!!.asInt != 0) {
            error(obj.get("message")?.asString ?: "校园区接口返回错误 ${obj.get("error")}")
        }
        val data: JsonElement = obj.get("data") ?: obj
        if (data.isJsonArray) return parseArray(data.asJsonArray)
        val listKey = listOf("campusZoneList", "zones", "list", "records")
            .firstOrNull { (data as JsonObject).has(it) }
            ?: error("校园区响应缺少已知列表字段")
        return parseArray((data as JsonObject).getAsJsonArray(listKey))
    }

    private fun parseArray(array: JsonArray): List<CampusZone> =
        array.mapNotNull { parseZone(it) }

    private fun parseZone(element: JsonElement): CampusZone? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        // `unid`/`allowChange` are the zonelist shape; `id`-style keys are the older union.
        val id = obj.intOrNull("id", "campusZoneId", "zoneId", "unid") ?: return null
        val name = obj.stringOrNull("name", "campusZoneName", "zoneName", "campusName") ?: "校园区 $id"
        val boundary = parseBoundary(obj) ?: return null
        if (boundary.size < 3) return null
        val checkpoints = (obj.getAsJsonArray("points") ?: obj.getAsJsonArray("checkpoints")
            ?: obj.getAsJsonArray("destinationRunPoints"))
            ?.mapNotNull { parseCheckpoint(it) }
            .orEmpty()
        return CampusZone(id = id, name = name, boundary = boundary, checkpoints = checkpoints)
    }

    /** Boundary may be a nested array of `[lat,lng]`, or an array of `{lat,lng}` objects. */
    private fun parseBoundary(obj: JsonObject): List<GeoPoint>? {
        val array = obj.getAsJsonArray("boundary")
            ?: obj.getAsJsonArray("points")
            ?: obj.getAsJsonArray("polygon")
            ?: obj.getAsJsonArray("coordinateList")
            ?: return null
        val points = array.mapNotNull { element ->
            when {
                element.isJsonArray -> {
                    val pair = element.asJsonArray
                    if (pair.size() < 2) return@mapNotNull null
                    GeoPoint(pair[0].asDouble, pair[1].asDouble, CoordinateSystem.GCJ02)
                }

                element.isJsonObject -> parseCheckpoint(element)?.point
                else -> null
            }
        }
        // A ring that repeats its first vertex at the end is fine for rendering, but the geometry
        // helpers assume an open ring.
        return if (points.size > 1 && points.first() == points.last()) {
            points.dropLast(1)
        } else {
            points
        }
    }

    private fun parseCheckpoint(element: JsonElement): RunCheckpoint? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val lat = obj.doubleOrNull("lat", "latitude", "latituDe") ?: return null
        val lng = obj.doubleOrNull("lng", "lon", "longitude", "longituDe") ?: return null
        if (!GeoMath.isPlausible(lat, lng)) return null
        return RunCheckpoint(
            id = obj.intOrNull("id", "pointId", "checkpointId") ?: (lat * 1e5).toInt(),
            name = obj.stringOrNull("name", "pointName", "checkpointName") ?: "打卡点",
            gcj02 = GeoPoint(lat, lng, CoordinateSystem.GCJ02),
            // Server radius wins; the fallback is the official 25 m because the field is not sent today.
            radiusMeters = obj.doubleOrNull("radius", "radiusMeters", "range")
                ?: RunCheckpoint.DEFAULT_RADIUS_METERS,
        )
    }

    private fun JsonObject.stringOrNull(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key ->
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }

    private fun JsonObject.intOrNull(vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { key ->
            get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asInt }?.getOrNull()
        }

    private fun JsonObject.doubleOrNull(vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { key ->
            get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asDouble }?.getOrNull()
        }
}
