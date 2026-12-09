package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.run.track.CHECKPOINT_RADIUS_METERS
import com.google.gson.JsonParser
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * The point leg of the run chain — one official request, `POST api/v560/get/1/distance/{d}` —
 * shared by the callers that already hold a fence and a policy when they ask:
 *
 * - the live run chain ([RemoteCheckpointRepository]), as the final step after its own
 *   policy/fence round-trips or after the mod prefix;
 * - the simulator's document-backed request (2026-12-09 官方退化链退役：模拟页不再问
 *   `runModePolicy`/`getGeoFenceForRun`，fence/policy 来自 campus 文档，只向官方现取打卡点).
 *
 * 打卡点永远向官方请求，不自造（2026-12-05 用户口径）；this class adds nothing of its own —
 * it is the projection the old `RemoteCheckpointRepository` privates made, in one place.
 */
class PointChain(
    /** 点位门（[NativeSession.fivePoint]），注入以便 JVM 单测喂 canned 应答。 */
    internal val fivePoint: (String) -> String = { input -> NativeSession.fivePoint(input) },
    /** 会话文档按次现取（`CoreGateway.sessionDocumentFor`）；缺省时点位请求无法成形，由 [points] 报出。 */
    internal val session: (() -> String?)? = null,
) {

    /** One point request: [policy] and [fence] shape the wire call, [anchor] picks the origin. */
    suspend fun points(
        policy: RunPolicy,
        fence: RunFence,
        anchor: GeoPoint?,
        unid: Int,
    ): List<RunCheckpoint> {
        // 点位请求整个在 core 成形（body、`sign` 与占位符替换），应答直接成表。错误沿用链上
        // 自己的话术。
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
        // 传输失败。原话优先，与链上其它步骤同读法。业务拒绝把错误码带进 cause：官方退化链
        // 退役后，模拟页的 11016（非计分时段）判定只能从点位应答的业务码来。0/10000 是成功
        // 码不算拒绝（历史应答曾把信封成功码原样带出）。
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() && it != "0" && it != "10000" }?.let { error ->
            val message = answer.textAt("message").ifBlank { error }
            throw RunChainUnavailable(
                message,
                RunChainStage.POINTS,
                ApiException(message, code = error.toIntOrNull()),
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
     * The full answer for a caller with no further chain to fall back on: the points, or a named
     * refusal. An empty point list is the server's own verdict ("服务端没有返回可用点位"), and
     * any failure carries the fence as `partial` — the map keeps drawing the ring the caller
     * already had ([RunZoneData]'s separate lifespans).
     */
    suspend fun zone(
        policy: RunPolicy,
        fence: RunFence,
        anchor: GeoPoint?,
        unid: Int,
    ): RunZoneData {
        val points = try {
            points(policy, fence, anchor, unid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (chain: RunChainUnavailable) {
            throw RunChainUnavailable(
                chain.message.orEmpty(),
                chain.stage,
                chain.cause,
                partial = zoneData(policy, fence, checkpoints = emptyList()),
            )
        }
        if (points.isEmpty()) {
            throw RunChainUnavailable(
                "服务端没有返回可用点位",
                RunChainStage.POINTS,
                partial = zoneData(policy, fence, checkpoints = emptyList()),
            )
        }
        return zoneData(policy, fence, points)
    }

    /**
     * The zone the map draws: the fence ring plus whatever points are known (none when the point
     * request failed). The fence and the points have separate lifespans — see [RunZoneData].
     */
    fun zoneData(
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
     * `SportRecord.geoFencesJson` 的 blob，经 [NativeSession.geoFencesJson]（拼装在 core：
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
}

/**
 * The simulator's point face (2026-12-09 官方退化链退役)：the campus document already delivered
 * the fence and the policy, so the page asks for the points alone — no policy/fence round-trips,
 * no official fallback. A refusal is a refusal the page states; there is no chain behind it.
 */
fun interface SimulatorPointSource {
    /** The document's (fence, policy) plus where the runner stands → the full [RunZoneData]. */
    suspend fun load(policy: RunPolicy, fence: RunFence, anchor: GeoPoint?): Result<RunZoneData>
}
