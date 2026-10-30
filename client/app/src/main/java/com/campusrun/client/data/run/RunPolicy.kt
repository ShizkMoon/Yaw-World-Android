package com.campusrun.client.data.run

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * How the run tracks its checkpoints, as decided by the server (`RandomConfigBean.policy`).
 *
 * The client has no local constant and no override: everything here is what
 * `POST api/v70103/runModePolicy` returned (docs/27 §1). [UNKNOWN] is any value the server may
 * add later — the official client routes it to the random view model, and so do we.
 */
enum class RunMode(val policyValue: Int) {
    /** `policy=0`: random points. */
    RANDOM(0),

    /** `policy=1`: points in order. */
    SEQUENCE(1),

    /** `policy=2`: fixed destination. Unavailable on the live server — the point route is a 404. */
    DESTINATION(2),

    UNKNOWN(-1);

    /** Random and sequential share `v560/get/1/distance/{d}`; unknown falls in with them. */
    val usesDistanceChain: Boolean get() = this != DESTINATION

    companion object {
        fun fromPolicy(policy: Int): RunMode = entries.firstOrNull { it.policyValue == policy } ?: UNKNOWN
    }
}

/**
 * One run area (`RunAreaModels`): id / valid / name / fenceIds / select.
 *
 * `fenceIds` are the ids of the polygons in `api/v1/getGeoFenceForRun`; the area itself has no
 * coordinates.
 */
data class RunArea(
    val id: Int,
    val name: String,
    val valid: Boolean,
    val select: Boolean,
    val fenceIds: List<Int> = emptyList(),
)

/**
 * `RandomConfigBean` as far as the run chain needs it.
 *
 * [minDistanceMeters] is the `{d}` of `v560/get/1/distance/{d}` and must not be guessed: the
 * client's own `mDistance` starts at 0, so a point request made before this response asks for
 * `distance/0` (docs/27 §3.1). When the server sends no rule, the value stays 0 and the caller
 * refuses to build a request rather than sending one.
 */
data class RunPolicy(
    /** Raw `policy` from the server, kept for display and diagnostics. */
    val policy: Int,
    val mode: RunMode,
    val minDistanceMeters: Int,
    val areas: List<RunArea>,
    val geoFenceUpdateTime: Long = 0L,
    /**
     * `RunRuleModel.freedomElectronicFence`: whether this campus lets the runner leave the fence.
     * The official app stores it on the run (`SportRecord.setFreedomElectronicFence`) and posts it
     * back with `save/record`, so a run made under a permissive rule must not be reported as strict.
     */
    val freedomElectronicFence: Boolean = false,
    /** Server wording for a refusal ("该校暂未开放…"), shown verbatim. */
    val message: String? = null,
) {
    /** The area the runner picked, else the first usable one. Null when the server sent none. */
    val selectedArea: RunArea?
        get() = areas.firstOrNull { it.select && it.valid }
            ?: areas.firstOrNull { it.select }
            ?: areas.firstOrNull { it.valid }

    /** `runAreaId` of the point request: `-1` when there is no matching area (never 0). */
    val runAreaId: Int get() = selectedArea?.id ?: -1

    /** Fence ids whose polygons describe where this run may happen. */
    val fenceIds: List<Int> get() = selectedArea?.fenceIds.orEmpty()

    /** Random/sequential share one point route; the fixed-destination route is a 404 live. */
    val usesDistanceChain: Boolean get() = mode.usesDistanceChain

    /**
     * Sequential/random runs need a positive `minDistance`. Without one the point route would be
     * requested with 0, which is not a value the server ever sends.
     */
    val distanceChainReady: Boolean get() = mode.usesDistanceChain && minDistanceMeters > 0

    companion object {
        val EMPTY = RunPolicy(policy = -1, mode = RunMode.UNKNOWN, minDistanceMeters = 0, areas = emptyList())
    }
}

/**
 * `POST api/v70103/runModePolicy`.
 *
 * Body is the five fields `RunPolicyViewModel.getPolicy` sends (`docs/27 §1.2`); the two version
 * fields are 0 because this client keeps no rule/fence cache yet, which asks the server for the
 * full rules.
 */
interface RunPolicyRepository {
    /** [selectUnid] mirrors `Utils.Oooo000()`: the chosen campus, else the account's own unid. */
    suspend fun fetch(selectUnid: Int): Result<RunPolicy>
}

class RemoteRunPolicyRepository(
    private val api: SportsWorldApi,
) : RunPolicyRepository {
    override suspend fun fetch(selectUnid: Int): Result<RunPolicy> = try {
        val body = JsonObject().apply {
            addProperty("runMode", RUN_MODE_SCORED)
            addProperty("ruleUpdateTime", 0L)
            addProperty("geoFenceUpdateTime", 0L)
            addProperty("selectUnid", selectUnid)
            addProperty("operateType", OPERATE_TYPE_CONFIG)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val response = api.runModePolicy(body)
        val envelope = ApiEnvelopes.read(response)
        val data = envelope.data
            ?: throw ApiException(
                envelope.message?.takeIf(String::isNotBlank) ?: "跑法配置返回为空",
            )
        Result.success(RunPolicyParser.parse(data))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private companion object {
        /** `runMode=1` is the scored campus run; 4 free run, 5 indoor. */
        const val RUN_MODE_SCORED = 1

        /** `operateType=0` reads the configuration. */
        const val OPERATE_TYPE_CONFIG = 0

        val JSON_MEDIA_TYPE = "application/json;charset=utf-8".toMediaType()
    }
}

/** Demo source: the fictional campus behaves like a sequential run, so the chain is walkable. */
class DemoRunPolicyRepository : RunPolicyRepository {
    override suspend fun fetch(selectUnid: Int): Result<RunPolicy> = Result.success(
        RunPolicy(
            policy = RunMode.SEQUENCE.policyValue,
            mode = RunMode.SEQUENCE,
            minDistanceMeters = 2_000,
            areas = listOf(RunArea(id = 0, name = "演示校区", valid = true, select = true)),
        ),
    )
}

/**
 * `data` of `runModePolicy` → [RunPolicy].
 *
 * `minDistance` and the area list are the two values the rest of the chain cannot proceed
 * without, so a payload missing them is reported instead of silently becoming defaults.
 */
object RunPolicyParser {
    fun parseEnvelope(text: String): RunPolicy {
        val root = runCatching { JsonParser.parseString(text) }.getOrNull()
            ?: throw ApiException("跑法配置不是合法 JSON")
        val obj = root as? JsonObject ?: throw ApiException("跑法配置不是 JSON 对象")
        val code = obj.get("error")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
        val message = obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString
        if (code != null && code != 0 && code != 10000) {
            throw ApiException(message?.takeIf(String::isNotBlank) ?: "跑法配置返回错误码 $code", code = code)
        }
        val data = obj.get("data")?.takeUnless { it.isJsonNull }
            ?: throw ApiException(message?.takeIf(String::isNotBlank) ?: "跑法配置返回为空")
        return parse(data)
    }

    fun parse(data: JsonElement): RunPolicy {
        val obj = data as? JsonObject ?: throw ApiException("跑法配置的 data 不是 JSON 对象")
        val policy = obj.intOrNull("policy") ?: throw ApiException("跑法配置缺少 policy 字段")
        val rules = obj.get("runRuleModel")?.takeIf { it.isJsonObject }?.asJsonObject
        val areas = parseAreas(obj.get("runAreaModels"))
        val geoFence = obj.get("geoFence")?.takeIf { it.isJsonObject }?.asJsonObject
        return RunPolicy(
            policy = policy,
            mode = RunMode.fromPolicy(policy),
            minDistanceMeters = rules?.intOrNull("minDistance") ?: 0,
            areas = areas,
            geoFenceUpdateTime = geoFence?.longOrNull("updateTime") ?: 0L,
            freedomElectronicFence = rules?.intOrNull("freedomElectronicFence") == 1,
            message = obj.stringOrNull("message"),
        )
    }

    private fun parseAreas(element: JsonElement?): List<RunArea> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = obj.intOrNull("id") ?: return@mapNotNull null
            RunArea(
                id = id,
                name = obj.stringOrNull("name") ?: "跑区 $id",
                valid = obj.boolOrNull("valid") ?: true,
                select = obj.boolOrNull("select") ?: false,
                fenceIds = (obj.get("fenceIds") as? JsonArray)
                    ?.mapNotNull { element ->
                        element.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
                    }
                    .orEmpty(),
            )
        }
    }

    private fun JsonObject.intOrNull(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.longOrNull(key: String): Long? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() }

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
}
