package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import android.content.Context
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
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
            "围栏已拿到，$message"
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
    private val modZone: (suspend () -> Pair<String, Int>?)? = null,
    private val modZoneSource: ModRunZoneSource? = null,
    /** 点位门（[NativeCore.fivePoint]），注入以便 JVM 单测喂 canned 应答。 */
    internal val fivePoint: (String) -> String = { input -> NativeSession.fivePoint(input) },
    /** 会话文档按次现取（`CoreGateway.sessionDocumentFor`）；缺省时点位请求无法成形，由 [load] 报出。 */
    internal val session: (() -> String?)? = null,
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
            val (modJson, sex) = mod
            val fromMod = modZoneSource?.load(modJson, sex)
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
        if (policy.minDistance <= 0) {
            // The route segment would be `distance/0`, a value the server never sends.
            throw RunChainUnavailable("服务端没有下发最小距离，暂时取不到点位", RunChainStage.POINTS)
        }

        val fenceSet = fenceRepository.load().getOrElse { error ->
            throw RunChainUnavailable(
                ApiErrorText.forDisplay(error, "围栏"),
                RunChainStage.FENCE,
                error,
            )
        }
        val fence = pickFence(policy, fenceSet.fences, anchor)
            ?: throw RunChainUnavailable("这个区域没有可用的围栏", RunChainStage.FENCE)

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
        // 点位请求整个在 core 成形（body、`sign` 与占位符替换），应答直接成表——这是最后一个
        // 还在 Kotlin 拼 body 的请求（2026-12-07 收编）。错误沿用链上自己的话术。
        val origin = anchor?.asSystem(CoordinateSystem.GCJ02) ?: fence.centroid()
        val session = session?.invoke() ?: throw RunChainUnavailable("会话不可用，暂取不到点位", RunChainStage.POINTS)
        val answer = try {
            coreAnswer(
                fivePoint(
                    coreRequest {
                        add("session", JsonParser.parseString(session))
                        addProperty("longitude", origin.longitude)
                        addProperty("latitude", origin.latitude)
                        addProperty("selectedUnid", unid)
                        addProperty("runAreaId", policy.runAreaId)
                        addProperty("distance", policy.minDistance)
                        addProperty("uuid", UUID.randomUUID().toString())
                    },
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw RunChainUnavailable(ApiErrorText.forDisplay(error, "点位"), RunChainStage.POINTS, error)
        }
        // 结果文档的两层拒绝：`error`（业务错误码）带 `message`（服务端原话），`ok=false` 是
        // 传输失败。原话优先，与链上其它步骤同读法。
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.takeIf { it.asString.isNotBlank() }?.let { error ->
            throw RunChainUnavailable(
                answer.textAt("message").ifBlank { error.asString },
                RunChainStage.POINTS,
            )
        }
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean == false) {
            throw RunChainUnavailable(
                answer.textAt("message").ifBlank { "点位请求被拒" },
                RunChainStage.POINTS,
            )
        }
        val points = answer.getAsJsonArray("points") ?: return emptyList()
        return points.mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val gcj = row.get("gcj02")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            RunCheckpoint(
                id = row.get("id")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                name = row.get("name")?.takeIf { it.isJsonPrimitive }?.takeIf { !it.isJsonNull }?.asString ?: "打卡点",
                gcj02 = GeoPoint(gcj.get("latitude").asDouble, gcj.get("longitude").asDouble, CoordinateSystem.GCJ02),
                radiusMeters = row.get("radiusMeters")?.takeIf { it.isJsonPrimitive }?.asDouble ?: CHECKPOINT_RADIUS_METERS,
                isFixed = row.get("isFixed")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
            )
        }
    }

    /**
     * `SportRecord.geoFencesJson` 的 blob，经 [NativeCore.geoFencesJson]（拼装在 core：
     * 顶点带双基准，服务端自带的裸对原样引用）。
     */
    private fun geoFencesBlob(fences: List<RunFence>): String {
        val fencesJson = com.google.gson.JsonArray().apply {
            fences.forEach { fence ->
                add(
                    com.google.gson.JsonObject().apply {
                        addProperty("id", fence.id)
                        addProperty("name", fence.name)
                        add(
                            "points",
                            com.google.gson.JsonArray().apply {
                                fence.boundary.forEach { point ->
                                    add(
                                        com.google.gson.JsonObject().apply {
                                            addProperty("latitude", point.asSystem(CoordinateSystem.GCJ02).latitude)
                                            addProperty("longitude", point.asSystem(CoordinateSystem.GCJ02).longitude)
                                        },
                                    )
                                }
                            },
                        )
                        fence.bareBoundary?.let { bare ->
                            add(
                                "barePoints",
                                com.google.gson.JsonArray().apply {
                                    bare.forEach { point ->
                                        add(
                                            com.google.gson.JsonObject().apply {
                                                addProperty("latitude", point.asSystem(CoordinateSystem.BD09).latitude)
                                                addProperty("longitude", point.asSystem(CoordinateSystem.BD09).longitude)
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }
        return coreAnswer(
            NativeSession.geoFencesJson(
                coreRequest { add("fences", fencesJson) },
            ),
        ).textAt("geoFencesJson")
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
        geoFencesJson = geoFencesBlob(listOf(fence)),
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
