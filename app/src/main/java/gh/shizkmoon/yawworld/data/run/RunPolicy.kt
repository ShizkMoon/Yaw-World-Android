package gh.shizkmoon.yawworld.data.run

import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.bool
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.double
import gh.shizkmoon.yawworld.data.api.int
import gh.shizkmoon.yawworld.data.api.long
import gh.shizkmoon.yawworld.data.api.string
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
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
 * [minDistance] is the `{d}` of `v560/get/1/distance/{d}` and must not be guessed: the
 * client's own `mDistance` starts at 0, so a point request made before this response asks for
 * `distance/0` (`.agents/knowledge/client-architecture.md` §3.1). When the server sends no rule, the value stays 0 and the caller
 * refuses to build a request rather than sending one.
 */
data class RunPolicy(
    /** Raw `policy` from the server, kept for display and diagnostics. */
    val policy: Int,
    val mode: RunMode,
    val minDistance: Int,
    /**
     * `RunRuleModel.minRunTime`, in seconds. The official client copies it onto the run
     * (`SportRecord.setSelMinRunTime`) and posts it back as `save/record`'s `selRunTime`, and it is
     * what makes `mStatus == 1` (a complete record). A rule without it leaves 0, which is the value
     * `helper/OooO0O0.OooO00o` falls back to when `runRuleModel` is absent — never a guess.
     */
    val minRunTime: Int = 0,
    /**
     * `RunRuleModel.dayGoal`, in metres: the school's daily scored-run goal, which students know
     * as the per-day cap (a run beyond it stops adding to the day's score). The server computes it
     * per account — a live capture from a male account at one school returned 8000; the female
     * figure is reported as 5000 but has not been captured yet — so it must be read, never derived
     * from [minDistance]. 0.0 is "the server sent none", the same value the official entity
     * defaults to.
     */
    val dayGoal: Double = 0.0,
    /**
     * `RunRuleModel.timeInterval`, in seconds: the length of one official analysis segment, which
     * decides every uploaded row's `queueNum`. The official client stores it on the record
     * (`core/sport/OooOo.java:430` → `SportRecord.setTimeInterval`). 0 means the server sent none —
     * the same value `SportRecord` defaults to — and below 10 the official client does not run the
     * segmentation plugin at all (`RunRuleModel.timeInterval_minValue = 10`). Never a guessed 10.
     */
    val timeInterval: Int = 0,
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
    val distanceChainReady: Boolean get() = mode.usesDistanceChain && minDistance > 0

    companion object {
        val EMPTY = RunPolicy(policy = -1, mode = RunMode.UNKNOWN, minDistance = 0, areas = emptyList())
    }
}


/**
 * The rule values the packet door quotes as one snapshot object (`RunContext.rules`），按
 * 门内键名（`selDistance`/`selMinRunTimeSeconds` 与 [RunPolicy] 字段名的两处差异在此一次对齐）。
 * 建包时门内直读快照，调用方不再逐字段搬运（2026-12-12 TODO「建包门内读 mod 规则快照」）。
 */
fun RunPolicy.ruleSnapshot(): com.google.gson.JsonObject = com.google.gson.JsonObject().apply {
    addProperty("selDistance", minDistance)
    addProperty("policy", policy)
    addProperty("selMinRunTimeSeconds", minRunTime)
    addProperty("timeInterval", timeInterval)
    addProperty("unqualifiedRate", unqualifiedRate)
    addProperty("stepBottom", stepBottom)
    addProperty("intervalStepModel", intervalStepModel)
    addProperty("speedStandard", speedStandard)
    addProperty("speedTop", speedTop)
    addProperty("stepTop", stepTop)
}

/**
 * `POST api/v70103/runModePolicy`. Body is the five fields `RunPolicyViewModel.getPolicy` sends;
 * the two version fields are 0 because this client keeps no rule/fence cache yet.
 */
interface RunPolicyRepository {
    /** [selectUnid] mirrors `Utils.Oooo000()`: the chosen campus, else the account's own unid. */
    suspend fun fetch(selectUnid: Int): Result<RunPolicy>
}

/**
 * `POST api/v70103/runModePolicy` 的门读取：解析在 core（`NativeCore.runPolicy` →
 * `yaw-world-core/protocol/src/api/points.rs` 的规则表），这里把表拼回 [RunPolicy]。业务错误码
 * （除 0/10000）与缺 `policy` 的应答由门报错，走调用方的失败分支。
 */
class RemoteRunPolicyRepository(
    private val api: SportsWorldApi,
    /** 会话文档按次现取（`CoreGateway.sessionDocumentFor`）；门调用签名用。 */
    private val sessionDocument: () -> String = { "" },
) : RunPolicyRepository {
    /** 规则表门，注入以便 JVM 单测喂 canned 应答（与 [NativeCore.runPolicy] 同一契约）。 */
    internal var door: (String) -> String = { input -> NativeSession.runPolicy(input) }

    override suspend fun fetch(selectUnid: Int): Result<RunPolicy> = try {
        val session = sessionDocument()
        val answer = coreAnswer(
            door(
                coreRequest {
                    add("session", JsonParser.parseString(session))
                    addProperty("selectUnid", selectUnid)
                },
            ),
        )
        // 门契约是失败才回 `error`，但历史应答曾把信封成功码原样带出（`error:"10000"`）——
        // 与 `RunFence.parseEnvelope` 同读法：0/10000 不是失败，其余非空码按服务端原话报。
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() && it != "0" && it != "10000" }?.let { error ->
            throw ApiException(answer.textAt("message").ifBlank { error })
        }
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean == false) {
            throw ApiException(answer.textAt("message").ifBlank { "跑法配置被拒" })
        }
        val table = answer.get("policy")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ApiException("跑法配置返回为空")
        val policy = RunPolicy(
            policy = table.int("policy") ?: throw ApiException("跑法配置缺少 policy 字段"),
            mode = RunMode.fromPolicy(table.int("policy") ?: -1),
            minDistance = table.int("minDistance") ?: 0,
            dayGoal = table.double("dayGoal") ?: 0.0,
            minRunTime = table.int("minRunTime") ?: 0,
            timeInterval = table.int("timeInterval") ?: 0,
            unqualifiedRate = table.int("unqualifiedRate") ?: 0,
            stepBottom = table.double("stepBottom") ?: 0.0,
            intervalStepModel = table.int("intervalStepModel") ?: 0,
            speedStandard = table.int("speedStandard") ?: 0,
            speedTop = table.double("speedTop") ?: 0.0,
            stepTop = table.int("stepTop") ?: 0,
            freedomElectronicFence = table.int("freedomElectronicFence") == 1,
            areas = (table.getAsJsonArray("areas") ?: com.google.gson.JsonArray()).mapNotNull { element ->
                val area = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val id = area.int("id") ?: return@mapNotNull null
                RunArea(
                    id = id,
                    name = area.string("name") ?: "区域 $id",
                    valid = area.bool("valid") ?: true,
                    select = area.bool("select") ?: false,
                    fenceIds = (area.getAsJsonArray("fenceIds") ?: com.google.gson.JsonArray())
                        .mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.let { r -> runCatching { r.asInt }.getOrNull() } },
                )
            },
            geoFenceUpdateTime = table.long("geoFenceUpdateTime") ?: 0L,
            message = table.string("message"),
        )
        // The daily bounds are school/account configuration (`minDistance` lower, `dayGoal`
        // upper); one line here is what a field session needs to quote them without a body dump.
        DiagnosticsLog.i(
            "RunPolicy",
            "policy=${policy.policy} minDistance=${policy.minDistance}" +
                " minRunTime=${policy.minRunTime} dayGoal=${policy.dayGoal}",
        )
        Result.success(policy)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}
