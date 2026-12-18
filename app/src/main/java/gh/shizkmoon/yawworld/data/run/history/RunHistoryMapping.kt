package gh.shizkmoon.yawworld.data.run.history

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The detail card's fields, read back out of core's `recordDetailForm` table
 * (`NativeCore.recordDetailForm` → `yaw-world-core/protocol/src/api/forms.rs`；单位归一与 canAppeal
 * 的判读都在那边，含 2026-11-30 实机验收定下的 `speed`×60）。这份 data class 是详情页说话的
 * 形状，屏幕与 ViewModel 继续用它。
 */
data class RunRecordDetail(
    val uuid: String?,
    val rrid: Int,
    val startedAt: LocalDateTime,
    val distanceMeters: Int,
    val validDistanceMeters: Int,
    val durationSeconds: Long,
    val calorieKcal: Int,
    val totalSteps: Int,
    val avgStepFreq: Int,
    /** 秒/公里；detail 的 `speed` 是分/公里的浮点（2026-11-30 实机验收确认），×60 归一在 core。 */
    val averageSpeed: Double,
    val statusInfo: String?,
    val appealStatus: Int,
    val canAppeal: Boolean,
    /** metres climbed, the server's own median-3 figure; 0 when the server sent nothing. */
    val totalAscentMeters: Int = 0,
    /** the server's power estimate (weight-derived); 0 when absent. */
    val averagePowerWatts: Int = 0,
    /** 达标（complete），详情键 complete(bool)；历史页的徽章判据。 */
    val complete: Boolean = false,
    /** 服务端复查判定的可疑标记（详情键 `isCheat`，列表侧对应 `status != 0`）。 */
    val isCheat: Boolean = false,
)

/** core 的表行 → 详情页的结构；`null` = 服务端没给 startTime（调用方按「没有详情」渲染）。 */
fun detailOf(record: com.google.gson.JsonObject): RunRecordDetail? {
    val startedAtMillis = record.get("startedAtMillis")?.takeIf { it.isJsonPrimitive }?.asLong ?: return null
    fun intAt(key: String): Int = record.get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
    fun longAt(key: String): Long = record.get(key)?.takeIf { it.isJsonPrimitive }?.asLong ?: 0
    fun doubleAt(key: String): Double = record.get(key)?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0
    return RunRecordDetail(
        uuid = record.get("uuid")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString,
        rrid = intAt("rrid"),
        startedAt = Instant.ofEpochMilli(startedAtMillis).atZone(ZoneId.systemDefault()).toLocalDateTime(),
        distanceMeters = intAt("distanceMeters"),
        validDistanceMeters = intAt("validDistanceMeters"),
        durationSeconds = longAt("durationSeconds"),
        calorieKcal = intAt("calorieKcal"),
        totalSteps = intAt("totalSteps"),
        avgStepFreq = intAt("avgStepFreq"),
        averageSpeed = doubleAt("paceSecondsPerKm"),
        statusInfo = record.get("statusInfo")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString,
        appealStatus = intAt("appealStatus"),
        canAppeal = record.get("canAppeal")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
        totalAscentMeters = intAt("totalAscentMeters"),
        averagePowerWatts = intAt("averagePowerWatts"),
        complete = record.get("complete")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
        isCheat = record.get("cheat")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
    )
}
