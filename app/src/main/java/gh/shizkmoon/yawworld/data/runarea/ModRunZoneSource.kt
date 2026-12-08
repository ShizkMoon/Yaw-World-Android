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
 * The mod's policy is the folded consumer-shaped object the mods repository publishes (see its
 * README); `distanceBandBySex` is the only per-sex read. What the mod does not carry is
 * `runAreaModels` — there is no server-side area list — so the built policy has none and the
 * point request rides `runAreaId = -1`, a value the capture proves the server accepts
 * (`.agents/knowledge/run-session-contract.md`: sign 是唯一变量).
 *
 * `null` on every refusal (no document, no policy band, no fence): the caller falls back to the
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
        val policy = root.getAsJsonObject("policy")?.takeIf { it.isJsonObject } ?: return null
        val bands = policy.getAsJsonArray("distanceBandBySex")
            ?.takeIf { it.isJsonArray && it.size() == 2 } ?: return null
        val band = bands[sex.takeIf { it == 0 || it == 1 } ?: 1]
            ?.takeIf { it.isJsonArray && it.asJsonArray.size() >= 2 }?.asJsonArray ?: return null
        fun scalarOf(key: String): Double {
            val element = policy.get(key) ?: return 0.0
            if (!element.isJsonPrimitive) return 0.0
            return runCatching { element.asDouble }.getOrNull() ?: 0.0
        }
        fun bandOf(key: String, at: Int): Double {
            val array = policy.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return 0.0
            val element = if (at < array.size()) array[at] else return 0.0
            if (!element.isJsonPrimitive) return 0.0
            return runCatching { element.asDouble }.getOrNull() ?: 0.0
        }
        val minDistance = band[0].takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asDouble }.getOrNull() }?.toInt() ?: 0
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
        // `runMode` 1 = 顺序跑；0 = 随机跑。上传包体的 `policy` 字段如实引用它。
        val policyValue = scalarOf("runMode").toInt().let { if (it == 1) 1 else 0 }
        val runPolicy = RunPolicy(
            policy = policyValue,
            mode = RunMode.fromPolicy(policyValue),
            minDistance = minDistance,
            // The mod carries no runAreaModels — there is no server-side area list — so the
            // point request rides runAreaId = -1 (proven acceptable, see the class KDoc).
            areas = emptyList(),
            minRunTime = scalarOf("minRunSeconds").toInt(),
            dayGoal = band[1].takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble }.getOrNull() } ?: 0.0,
            timeInterval = scalarOf("segmentSeconds").toInt(),
            unqualifiedRate = scalarOf("unqualifiedRate").toInt(),
            stepBottom = bandOf("cadenceBand", 0),
            intervalStepModel = scalarOf("intervalStepModel").toInt(),
            speedStandard = scalarOf("speedStandard").toInt(),
            speedTop = bandOf("paceBand", 0),
            stepTop = bandOf("cadenceBand", 1).toInt(),
            freedomElectronicFence = policy.get("allowOutsideFence")
                ?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
        )
        fence to runPolicy
    }.getOrNull()

    private fun com.google.gson.JsonObject.intOf(key: String): Int =
        get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0

    private fun com.google.gson.JsonObject.doubleOf(key: String): Double =
        get(key)?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0

    private fun com.google.gson.JsonObject.textOf(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
}
