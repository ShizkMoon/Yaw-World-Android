package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import com.google.gson.JsonParser

/**
 * The school mod as a run-area source: fence and rules out of the mod document, so the run chain
 * can skip the official policy/geofence steps when the mod carries them (2026-12-05 用户口径：
 * 无缓存先 mod 后官方——fence/rules 是准常量，官方链路只保打卡点这一步）。
 *
 * The mod's rule object is the same shape the official `runRuleModel` carries (the mod was
 * authored from a capture of it), so every `RunPolicy` rule field maps 1:1. What the mod does not
 * carry is `runAreaModels` — there is no server-side area list — so the built policy has none and
 * the point request rides `runAreaId = -1`, a value the capture proves the server accepts
 * (`.agents/knowledge/run-session-contract.md`: sign 是唯一变量).
 *
 * `null` on every refusal (no document, no gender side, no fence): the caller falls back to the
 * official chain, the same as when this source is absent entirely.
 */
fun interface ModRunZoneSource {
    /** The (fence, policy) pair the mod describes for [sex] (the server's 0/1), or null when it cannot. */
    fun load(modJson: String, sex: Int): Pair<RunFence, RunPolicy>?
}

/** The [ModRunZoneSource] over the mod's own JSON, reading with Gson like every other reader. */
object ModRunZoneParser {

    fun parse(modJson: String, sex: Int): Pair<RunFence, RunPolicy>? = runCatching {
        val root = JsonParser.parseString(modJson).asJsonObject
        val rules = root.getAsJsonArray("policy")?.get(sex)?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return null
        val minDistance = rules.intOf("minDistance")
        if (minDistance <= 0) return null
        val fencePoints = root.getAsJsonObject("fence")?.getAsJsonArray("points")
            ?.mapNotNull { pair ->
                val ring = pair.takeIf { it.isJsonArray && it.asJsonArray.size() >= 2 }?.asJsonArray
                    ?: return@mapNotNull null
                GeoPoint(ring[0].asDouble, ring[1].asDouble, CoordinateSystem.GCJ02)
                    .takeIf { it.isValid }
            }
            .orEmpty()
        if (fencePoints.size < 3) return null
        val fence = RunFence(
            id = root.getAsJsonObject("fence")?.intOf("id") ?: -1,
            // The school label lives in `meta.school` since the mods repository's 7192078; a bare
            // top-level `school` (the pre-meta shape) still answers for an old document.
            name = root.getAsJsonObject("meta")?.textOf("school")?.takeIf(String::isNotBlank)
                ?: root.textOf("school"),
            boundary = fencePoints,
        )
        // `sequenceRule` 1 = 顺序跑；0/缺失 = 随机跑。上传包体的 `policy` 字段如实引用它。
        val policyValue = rules.intOf("sequenceRule").let { if (it == 1) 1 else 0 }
        val policy = RunPolicy(
            policy = policyValue,
            mode = RunMode.fromPolicy(policyValue),
            minDistance = minDistance,
            // The mod carries no runAreaModels — there is no server-side area list — so the
            // point request rides runAreaId = -1 (proven acceptable, see the class KDoc).
            areas = emptyList(),
            minRunTime = rules.intOf("minRunTime"),
            dayGoal = rules.doubleOf("dayGoal"),
            timeInterval = rules.intOf("timeInterval"),
            unqualifiedRate = rules.intOf("unqualifiedRate"),
            stepBottom = rules.doubleOf("stepBottom"),
            intervalStepModel = rules.intOf("intervalStepModel"),
            speedStandard = rules.intOf("speedStandard"),
            speedTop = rules.doubleOf("speedTop"),
            stepTop = rules.intOf("stepTop"),
            freedomElectronicFence = rules.intOf("freedomElectronicFence") == 1,
        )
        fence to policy
    }.getOrNull()

    private fun com.google.gson.JsonObject.intOf(key: String): Int =
        get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0

    private fun com.google.gson.JsonObject.doubleOf(key: String): Double =
        get(key)?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0

    private fun com.google.gson.JsonObject.textOf(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
}
