package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import android.content.Context
import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import gh.shizkmoon.yawworld.data.run.track.CHECKPOINT_RADIUS_METERS
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * The zone and checkpoint set for the place the runner currently is.
 *
 * [zone] carries the polygon used by the canvas map; [checkpoints] are the points that count as
 * passed. [policy] is the server's run-mode decision the data was built under, and [fence] the
 * polygon it came from.
 *
 * [zone] and [fence] are kept **independently** of the points: a chain that got the fence and then
 * failed on the points still hands the map a polygon, so the failure does not erase what the
 * server did send. [zone] therefore may have no checkpoints while [fence] is non-null.
 */
data class RunZoneData(
    val zone: CampusZone?,
    val checkpoints: List<RunCheckpoint>,
    val policy: RunPolicy = RunPolicy.EMPTY,
    val fence: RunFence? = null,
    /** `SportRecord.geoFencesJson` of this area: the rings the server sent, as the record posts them. */
    val geoFencesJson: String = "",
) {
    companion object {
        val EMPTY = RunZoneData(zone = null, checkpoints = emptyList())
    }
}

/** Which step of the run chain failed. The UI copy differs per step. */
enum class RunChainStage {
    /** `v70103/runModePolicy` did not answer. */
    POLICY,

    /** The server says this campus has no fixed-destination run (`policy=2`) — or one we can't run. */
    MODE_UNAVAILABLE,

    /** `v1/getGeoFenceForRun` did not answer, or returned no usable ring. */
    FENCE,

    /** `v560/get/1/distance/{d}` did not answer, or answered without points. */
    POINTS,
}

/**
 * A run-chain failure whose [message] is already the sentence to show.
 *
 * It exists so that "no points today" never turns into bundled fake points: the previous
 * repository silently fell back to the asset data on every error, which made the app look like
 * it was running a real campus route when it was not.
 *
 * [partial] is what the chain had already obtained when it failed — in practice the fence, which
 * the map can still draw. It never contains points, so it can never make a run startable.
 */
class RunChainUnavailable(
    message: String,
    val stage: RunChainStage,
    cause: Throwable? = null,
    val partial: RunZoneData? = null,
) : IOException(message, cause) {
    /**
     * The sentence to show when the fence arrived but the points did not, so the card does not
     * read as "nothing at all came back" while the map behind it is drawing the run area.
     */
    fun pointsOnly(): String =
        if (partial?.fence != null && stage == RunChainStage.POINTS) {
            "跑区已拿到，$message"
        } else {
            message.orEmpty()
        }
}

interface CheckpointRepository {
    /** The policy of the last [load], or null when it has not succeeded yet. */
    val policy: RunPolicy?

    /**
     * Picks the run area containing [anchor] (else the nearest one) and loads its checkpoint
     * points. Any failure is a failure: there is no bundled fallback.
     */
    suspend fun load(anchor: GeoPoint?): Result<RunZoneData>
}

/**
 * Live run chain, in the order `.agents/knowledge/client-architecture.md` §4.3 requires:
 *
 * 1. `POST api/v70103/runModePolicy` → `policy`, `minDistance`, `runAreaModels[]`;
 * 2. `policy == 2` stops here ("该校未开定点跑") — `destinationRun/points` is a 404 and the
 *    official client has no fallback;
 * 3. `POST api/v1/getGeoFenceForRun` → the polygon of the selected area (zonelist has none);
 * 4. `POST api/v560/get/1/distance/{minDistance}` → the points.
 *
 * Step 4's body is built to `.agents/knowledge/run-session-contract.md` §2.3/§3 but **has never been accepted by the live server**
 * (the only captured attempt answered `10137 请求不合法` with `sign=""`, `runAreaId=0`, `uuid=""`).
 * Until a session proves it, treat a 10137 here as "not verified yet", not as a client bug.
 */
class RemoteCheckpointRepository(
    private val api: SportsWorldApi,
    private val policyRepository: RunPolicyRepository,
    private val fenceRepository: RunFenceRepository,
    /** `selectedUnid` as an int: `sp_key_run_unid`, else the account's unid; -1 when unknown. */
    private val selectedUnid: () -> Int = { -1 },
    /**
     * The school mod as a run-area source, with the mod text and the account's gender. Null or a
     * null answer falls back to the official chain — the mod path is a prefix, not a replacement
     * (2026-12-05 用户口径：无缓存先 mod 后官方；打卡点永远向官方请求，不自造). Suspending so the
     * gender can come from the profile repository's own cached read.
     */
    private val modZone: (suspend () -> Pair<String, String>?)? = null,
    private val modZoneSource: ModRunZoneSource? = null,
) : CheckpointRepository {
    override var policy: RunPolicy? = null
        private set

    override suspend fun load(anchor: GeoPoint?): Result<RunZoneData> {
        // The mod prefix: fence and rules from the mod document, points still from the official
        // v560 route (runAreaId -1 is proven acceptable; sign is the only variable the server
        // checks). A refusal anywhere in the prefix falls through to the official chain, which
        // also owns the error wording the screens show.
        val mod = modZone?.invoke()?.takeIf { modZoneSource != null }
        if (mod != null) {
            val (modJson, gender) = mod
            val fromMod = modZoneSource?.load(modJson, gender)
            if (fromMod != null) {
                val (fence, policy) = fromMod
                this.policy = policy
                val points = try {
                    fetchPoints(policy, fence, anchor, selectedUnid())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    DiagnosticsLog.w(TAG, "mod-zone points failed, falling back: ${error.message}")
                    null
                }
                when {
                    // The whole mod path answered: fence, policy and points, no policy/geofence
                    // round-trips spent.
                    !points.isNullOrEmpty() -> return Result.success(zoneData(policy, fence, points))
                    // The point request answered but empty: that is the chain's own verdict, the
                    // fence the mod delivered stays on the map.
                    points != null -> throw RunChainUnavailable(
                        "服务端没有返回可用点位",
                        RunChainStage.POINTS,
                        partial = zoneData(policy, fence, checkpoints = emptyList()),
                    )
                    // The request blew up: fall through to the official chain and let it try.
                    else -> Unit
                }
            }
        }
        return loadFromOfficialChain(anchor)
    }

    private suspend fun loadFromOfficialChain(anchor: GeoPoint?): Result<RunZoneData> = try {
        val unid = selectedUnid()
        val policy = policyRepository.fetch(selectUnid = unid).getOrElse { error ->
            throw RunChainUnavailable(
                ApiErrorText.forDisplay(error, "跑法配置"),
                RunChainStage.POLICY,
                error,
            )
        }
        this.policy = policy

        if (policy.mode == RunMode.DESTINATION) {
            throw RunChainUnavailable(
                policy.message?.takeIf(String::isNotBlank) ?: "该校未开定点跑",
                RunChainStage.MODE_UNAVAILABLE,
            )
        }
        if (!policy.usesDistanceChain) {
            throw RunChainUnavailable(
                policy.message?.takeIf(String::isNotBlank) ?: "服务端返回了未知跑法（policy=${policy.policy}）",
                RunChainStage.MODE_UNAVAILABLE,
            )
        }
        if (policy.minDistanceMeters <= 0) {
            // The route segment would be `distance/0`, a value the server never sends.
            throw RunChainUnavailable("服务端没有下发最小距离，暂时取不到点位", RunChainStage.POINTS)
        }

        val fenceSet = fenceRepository.load().getOrElse { error ->
            throw RunChainUnavailable(
                ApiErrorText.forDisplay(error, "跑区围栏"),
                RunChainStage.FENCE,
                error,
            )
        }
        val fence = pickFence(policy, fenceSet.fences, anchor)
            ?: throw RunChainUnavailable("这个跑区没有可用的围栏范围", RunChainStage.FENCE)

        // From here on the fence is a fact the server delivered. A point failure must not erase
        // it: the map draws what was received and the card says only the points are missing.
        val fenceOnly = zoneData(policy, fence, checkpoints = emptyList())

        val points = try {
            fetchPoints(policy, fence, anchor, unid)
        } catch (chain: RunChainUnavailable) {
            throw RunChainUnavailable(
                chain.message.orEmpty(),
                chain.stage,
                chain.cause,
                partial = fenceOnly,
            )
        }
        if (points.isEmpty()) {
            throw RunChainUnavailable("服务端没有返回可用点位", RunChainStage.POINTS, partial = fenceOnly)
        }

        Result.success(zoneData(policy, fence, points))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (chain: RunChainUnavailable) {
        Result.failure(chain)
    } catch (error: Exception) {
        Result.failure(
            RunChainUnavailable(
                ApiErrorText.forDisplay(error, "点位"),
                RunChainStage.POINTS,
                error,
            ),
        )
    }

    private suspend fun fetchPoints(
        policy: RunPolicy,
        fence: RunFence,
        anchor: GeoPoint?,
        unid: Int,
    ): List<RunCheckpoint> {
        val origin = anchor?.asSystem(CoordinateSystem.GCJ02) ?: fence.centroid()
        val path = "api/v560/get/1/distance/${policy.minDistanceMeters}"
        // `sign` is core's `md5((origin + path).replace("https","http") + salt5)`; the field
        // belongs to this body, so it is asked for here rather than added by the row.
        val sign = api.pathSign(path)
        val body = JsonObject().apply {
            addProperty("longitude", origin.longitude)
            addProperty("latitude", origin.latitude)
            addProperty("selectedUnid", unid)
            addProperty("uuid", UUID.randomUUID().toString())
            addProperty("runec", "")
            addProperty("runAreaId", policy.runAreaId)
            addProperty("sign", sign)
        }.toString()

        val reply = try {
            api.runDistancePoints(policy.minDistanceMeters, body)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw RunChainUnavailable(ApiErrorText.forDisplay(error, "点位"), RunChainStage.POINTS, error)
        }
        val envelope = try {
            ApiEnvelopes.read(reply)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            // A business error (e.g. 10137 请求不合法) keeps the server's own wording.
            throw RunChainUnavailable(ApiErrorText.forDisplay(error, "点位"), RunChainStage.POINTS, error)
        }
        val data = envelope.data ?: return emptyList()
        return CheckpointParser.parseEnvelope(data.toString())
    }

    /**
     * The zone the map draws: the fence ring plus whatever points are known (none when the point
     * request failed). The fence and the points have separate lifespans — see [RunZoneData].
     */
    private fun zoneData(
        policy: RunPolicy,
        fence: RunFence,
        checkpoints: List<RunCheckpoint>,
    ): RunZoneData = RunZoneData(
        zone = CampusZone(
            id = policy.selectedArea?.id ?: fence.id,
            name = policy.selectedArea?.name?.takeIf(String::isNotBlank) ?: fence.name,
            boundary = fence.boundary,
            checkpoints = checkpoints,
        ),
        checkpoints = checkpoints,
        policy = policy,
        fence = fence,
        geoFencesJson = RunGeoFences.json(listOf(fence)),
    )

    /**
     * The polygon of the selected area: an area names its fences by id. Without ids the whole set
     * is a candidate, and the one containing the runner (else the nearest) wins.
     */
    private fun pickFence(policy: RunPolicy, fences: List<RunFence>, anchor: GeoPoint?): RunFence? {
        val wanted = policy.fenceIds.toSet()
        val candidates = if (wanted.isEmpty()) fences else fences.filter { it.id in wanted }
        val available = candidates.ifEmpty { fences }
        if (available.isEmpty()) return null
        val gcj = anchor?.asSystem(CoordinateSystem.GCJ02)
        if (gcj == null || !gcj.isValid) return available.first()
        available.firstOrNull { it.contains(gcj) }?.let { return it }
        return available.minByOrNull { it.distanceToEdgeMeters(gcj) }
    }

    private companion object {
        const val TAG = "RunChain"
    }
}


/**
 * `POST api/v560/get/1/distance/{d}` → checkpoints.
 *
 * The live object is `{pointsResModels[], prizeResModel, sportStartTime}` (captured 2026-10-30).
 * The parser used to accept only candidate shapes (`pointList`, `points`, …) and therefore read
 * zero points out of a perfectly good 200 — which silently disabled the start button. The live
 * key now comes first; the older spellings stay for the destination-run endpoint and fixtures.
 *
 * Coordinates: every element carries a bare `lon/lat` **and** `glon/glat` (GCJ-02). The fence,
 * the device fixes and the map are GCJ-02, so `glon/glat` is read first. The bare pair is not
 * WGS-84 — it sits ~962 m from the GCJ pair in BD-09 magnitude — so a point carrying only it goes
 * through the BD-09 inverse rather than being copied as GCJ-02 (see [CheckpointParser.gcj02]).
 *
 * An empty result is *not* filled in from anywhere: the caller reports it.
 */
object CheckpointParser {
    private val listKeys = listOf(
        "pointsResModels",
        "pointList", "points", "runPointList", "fixedPoints", "destinationRunPoints", "list", "records",
    )

    fun parseEnvelope(text: String): List<RunCheckpoint> {
        if (text.isBlank()) return emptyList()
        val root = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return emptyList()
        return parseElement(root)
    }

    private fun parseElement(element: JsonElement): List<RunCheckpoint> = when {
        element.isJsonArray -> parseArray(element.asJsonArray)

        element.isJsonObject -> {
            val obj = element.asJsonObject
            val nested: JsonArray? = listKeys.firstNotNullOfOrNull { key ->
                obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
            }
            when {
                nested != null -> parseArray(nested)
                obj.has("data") -> obj.get("data").let { data ->
                    if (data.isJsonNull) emptyList() else parseElement(data)
                }

                obj.has("point") -> parsePoint(obj.get("point"))?.let(::listOf).orEmpty()
                else -> emptyList()
            }
        }

        else -> emptyList()
    }

    private fun parseArray(array: JsonArray): List<RunCheckpoint> =
        array.mapNotNull(::parsePoint)

    private fun parsePoint(element: JsonElement): RunCheckpoint? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val point = gcj02(obj) ?: return null
        if (!GeoMath.isPlausible(point.latitude, point.longitude)) return null
        return RunCheckpoint(
            id = obj.int("id", "pointId", "checkpointId", "fpid") ?: (point.latitude * 1e5).toInt(),
            name = obj.string("name", "pointName", "checkpointName", "address") ?: "打卡点",
            gcj02 = point,
            // A server radius wins; today the server never sends one (every live `pointsResModels[]`
            // is `{lon,lat,isFixed,pointName,glon,glat}`), so this default is the value that judges.
            radiusMeters = obj.double("radius", "radiusMeters", "range")
                ?: CHECKPOINT_RADIUS_METERS,
            isFixed = (obj.int("isFixed", "fixed") ?: 0) == 1,
        )
    }

    /**
     * `glon/glat` first (GCJ-02, the live pair). A point carrying only `lon/lat` is **not** WGS-84:
     * measured over 109 live points the bare pair sits a steady `+0.00647°` lon / `+0.00625°` lat
     * from `glon/glat` (~962 m, bearing 169–171°), which is BD-09 magnitude — running it through
     * the WGS-84 transform would land 1289 m off, worse than copying it untouched
     * (`.agents/knowledge/geo-datums.md`). Mixed or missing halves fall
     * through to the next pair, not to a guess.
     */
    private fun gcj02(obj: JsonObject): GeoPoint? {
        val gcjLat = obj.double("glat", "gLat")
        val gcjLon = obj.double("glon", "gLng")
        if (gcjLat != null && gcjLon != null) return GeoPoint(gcjLat, gcjLon, CoordinateSystem.GCJ02)

        val bdLat = obj.double("lat", "latitude", "latituDe")
        val bdLon = obj.double("lon", "lng", "longitude", "longituDe")
        if (bdLat == null || bdLon == null) return null
        return CoordinateTransforms.bd09ToGcj02(GeoPoint(bdLat, bdLon, CoordinateSystem.BD09))
    }

    private fun JsonObject.string(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
    }

    private fun JsonObject.int(vararg keys: String): Int? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asInt }?.getOrNull()
    }

    private fun JsonObject.double(vararg keys: String): Double? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asDouble }?.getOrNull()
    }
}
