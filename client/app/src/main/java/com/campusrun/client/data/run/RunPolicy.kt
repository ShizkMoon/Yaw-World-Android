package com.campusrun.client.data.run

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException

/**
 * How the run tracks its checkpoints, as decided by the server (`RandomConfigBean.policy`).
 *
 * The client has no local constant and no override: everything here is what
 * `POST api/v70103/runModePolicy` returned (`.agents/knowledge/client-architecture.md` §1). [UNKNOWN] is any value the server may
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
 * `distance/0` (`.agents/knowledge/client-architecture.md` §3.1). When the server sends no rule, the value stays 0 and the caller
 * refuses to build a request rather than sending one.
 */
data class RunPolicy(
    /** Raw `policy` from the server, kept for display and diagnostics. */
    val policy: Int,
    val mode: RunMode,
    val minDistanceMeters: Int,
    /**
     * `RunRuleModel.minRunTime`, in seconds. The official client copies it onto the run
     * (`SportRecord.setSelMinRunTime`) and posts it back as `save/record`'s `selRunTime`, and it is
     * what makes `mStatus == 1` (a complete record). A rule without it leaves 0, which is the value
     * `helper/OooO0O0.OooO00o` falls back to when `runRuleModel` is absent — never a guess.
     */
    val minRunTimeSeconds: Int = 0,
    /**
     * `RunRuleModel.dayGoal`, in metres: the school's daily scored-run goal, which students know
     * as the per-day cap (a run beyond it stops adding to the day's score). The server computes it
     * per account — a live capture from a male account at one school returned 8000; the female
     * figure is reported as 5000 but has not been captured yet — so it must be read, never derived
     * from [minDistanceMeters]. 0.0 is "the server sent none", the same value the official entity
     * defaults to.
     */
    val dayGoalMeters: Double = 0.0,
    /**
     * `RunRuleModel.timeInterval`, in seconds: the length of one official analysis segment, which
     * decides every uploaded row's `queueNum`. The official client stores it on the record
     * (`core/sport/OooOo.java:430` → `SportRecord.setTimeInterval`). 0 means the server sent none —
     * the same value `SportRecord` defaults to — and below 10 the official client does not run the
     * segmentation plugin at all (`RunRuleModel.timeInterval_minValue = 10`). Never a guessed 10.
     */
    val timeIntervalSeconds: Int = 0,
    /**
     * `RunRuleModel.unqualifiedRate`（百分数）：分析分段里「未达标」段占比的阈值，
     * `UploadFormatEntity.java:488` 用它决定 `useMobilityTools`。0 同时是「服务端没给」的
     * 落库默认值；本客户端不替服务端编一个阈值。
     */
    val unqualifiedRate: Int = 0,
    /**
     * `RunRuleModel.stepBottom`（**每 10 秒步数**，见 ``.agents/knowledge/api-endpoint-contracts.md`` 的「步频区间」行：
     * 一次线上规则是 `stepTop 300 / stepBottom 60`）。上传前用它改写 `avgStep <= 0` 的分段行
     * （`CreditRunPIml.java:539-547`），并参与 `OooO00o.OooO0oO` 的步频状态判断。
     */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel`：`== 1` 时 `useMobilityTools` 只数 256/131017 两种状态。 */
    val intervalStepModel: Int = 0,
    /**
     * `RunRuleModel.speedStandard`：分段行 `speedStandard` 列的值。规则对象里它的单位与
     * `avgSpeed` 不一致（线上一次取值是 900，而 `avgSpeed` 是 m/s），比较时官方按
     * `speedStandard / 60.0f` 换算，本客户端原样照抄、不替它改单位。
     */
    val speedStandard: Int = 0,
    /**
     * `RunRuleModel.speedTop`：分析分段状态位的配速上限（min/km）。`OooO0oO` 用它判 state 的
     * 256 位（`OooO00o.java:168-176`）：段配速慢于它（`totalTime` 不超过半个 `timeInterval` 时
     * 慢于它的 0.7 倍）就置 256。0 同时是「服务端没给」的默认值。
     */
    val speedTop: Double = 0.0,
    /**
     * `RunRuleModel.stepTop`：判不判步频的开关（`> 0` 才判）。131072 位比较的对象是
     * `stepBottom`，`stepTop` 只决定这一步要不要做（`OooO00o.java:169-176`）。
     */
    val stepTop: Int = 0,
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
 * Body is the five fields `RunPolicyViewModel.getPolicy` sends (``.agents/knowledge/client-architecture.md` §1.2`); the two version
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
        }.toString()
        val reply = api.runModePolicy(body)
        val envelope = ApiEnvelopes.read(reply)
        val data = envelope.data
            ?: throw ApiException(
                envelope.message?.takeIf(String::isNotBlank) ?: "跑法配置返回为空",
            )
        val policy = RunPolicyParser.parse(data)
        // The daily bounds are school/account configuration (`minDistance` lower, `dayGoal`
        // upper); one line here is what a field session needs to quote them without a body dump.
        DiagnosticsLog.i(
            "RunPolicy",
            "policy=${policy.policy} minDistance=${policy.minDistanceMeters}" +
                " minRunTime=${policy.minRunTimeSeconds} dayGoal=${policy.dayGoalMeters}",
        )
        Result.success(policy)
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

    }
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
            dayGoalMeters = rules?.doubleOrNull("dayGoal") ?: 0.0,
            minRunTimeSeconds = rules?.intOrNull("minRunTime") ?: 0,
            // `RunRuleModel.timeInterval`: same object the two rule fields above come from. A rule
            // without the key reads as 0, which the official record also carries when it has none.
            timeIntervalSeconds = rules?.intOrNull("timeInterval") ?: 0,
            // 分析分段行需要的四个规则值（`entity/RunRuleModel.java` 的 getter 顺序：
            // `OooOOo`=unqualifiedRate、`OooOOOO`=stepBottom、`OooO0Oo`=intervalStepModel、
            // `OooOOO0`=speedStandard）。缺失一律 0，不猜。
            unqualifiedRate = rules?.intOrNull("unqualifiedRate") ?: 0,
            stepBottom = rules?.doubleOrNull("stepBottom") ?: 0.0,
            intervalStepModel = rules?.intOrNull("intervalStepModel") ?: 0,
            speedStandard = rules?.intOrNull("speedStandard") ?: 0,
            // 分段状态位的两个门限（`OooOOO()`=speedTop、`OooOOOo()`=stepTop）。
            speedTop = rules?.doubleOrNull("speedTop") ?: 0.0,
            stepTop = rules?.intOrNull("stepTop") ?: 0,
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

    private fun JsonObject.doubleOrNull(key: String): Double? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asDouble }.getOrNull() }

    private fun JsonObject.longOrNull(key: String): Long? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() }

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
}
