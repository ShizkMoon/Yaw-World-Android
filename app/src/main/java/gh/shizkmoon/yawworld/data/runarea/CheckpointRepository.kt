package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import java.io.IOException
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
    private val policyRepository: RunPolicyRepository,
    private val fenceRepository: RunFenceRepository,
    /** `selectedUnid` as an int: `sp_key_run_unid`, else the account's unid; -1 when unknown. */
    private val selectedUnid: () -> Int = { -1 },
    /**
     * The school mod as a run-area source, with the campus name (the session's spelling — the
     * fence's display name and the uploaded `geoFencesJson` name), the mod text and the account's
     * gender. Null or a null answer falls back to the official chain — the mod path is a prefix,
     * not a replacement (2026-12-05 用户口径：无缓存先 mod 后官方；打卡点永远向官方请求，不自造).
     * Suspending so the gender can come from the profile repository's own cached read.
     */
    private val modZone: (suspend () -> Triple<String, String, Int>?)? = null,
    private val modZoneSource: ModRunZoneSource? = null,
    /** 点位门（[gh.shizkmoon.yawworld.data.api.NativeCore.fivePoint]），注入以便 JVM 单测喂 canned 应答。 */
    internal val fivePoint: (String) -> String = { input -> NativeSession.fivePoint(input) },
    /** 会话文档按次现取（`CoreGateway.sessionDocumentFor`）；缺省时点位请求无法成形，由 [load] 报出。 */
    internal val session: (() -> String?)? = null,
) : CheckpointRepository {
    /** The point leg, shared with the simulator's document-backed request ([PointChain]). */
    private val chain = PointChain(fivePoint, session)

    override var policy: RunPolicy? = null
        private set

    override suspend fun load(anchor: GeoPoint?): Result<RunZoneData> {
        // The mod prefix: fence and rules from the mod document, points still from the official
        // v560 route (runAreaId -1 is proven acceptable; sign is the only variable the server
        // checks). A refusal anywhere in the prefix falls through to the official chain, which
        // also owns the error wording the screens show.
        val mod = modZone?.invoke()?.takeIf { modZoneSource != null }
        if (mod != null) {
            val (school, modJson, sex) = mod
            val fromMod = modZoneSource?.load(school, modJson, sex)
            if (fromMod != null) {
                val (fence, policy) = fromMod
                this.policy = policy
                val points = try {
                    chain.points(policy, fence, anchor, selectedUnid())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    DiagnosticsLog.w(TAG, "mod-zone points failed, falling back: ${error.message}")
                    null
                }
                when {
                    // The whole mod path answered: fence, policy and points, no policy/geofence
                    // round-trips spent.
                    !points.isNullOrEmpty() -> return Result.success(chain.zoneData(policy, fence, points))
                    // The point request answered but empty: that is the chain's own verdict, the
                    // fence the mod delivered stays on the map.
                    points != null -> throw RunChainUnavailable(
                        "服务端没有返回可用点位",
                        RunChainStage.POINTS,
                        partial = chain.zoneData(policy, fence, checkpoints = emptyList()),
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
        // it: the map draws what was received and the card says only the points are missing —
        // [PointChain.zone] carries the fence as `partial` on every refusal.
        Result.success(chain.zone(policy, fence, anchor, unid))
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
