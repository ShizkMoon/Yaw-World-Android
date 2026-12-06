package gh.shizkmoon.yawworld.data.run.history

import gh.shizkmoon.yawworld.data.model.RunRecord
import gh.shizkmoon.yawworld.data.model.entity.RunHistoryBean
import gh.shizkmoon.yawworld.data.model.entity.RunHistoryDetailBean
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The fields a run card/detail needs, already unit-normalised.
 *
 * Kept separate from [RunRecord]: [RunRecord] is the list row the history screen renders, while
 * this is the detail read, so a new server field on one must not silently change the other.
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
    /** 秒/公里；detail 的 `speed` 是分/公里的浮点（2026-11-30 实机验收确认），×60 归一。 */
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
)

/**
 * Mapping from the recovered entities to the client's own structures.
 *
 * Units (`.agents/knowledge/api-endpoint-contracts.md` §5.1): `totalDis` is metres and `totalTime` is seconds; the original passes
 * `RunHistoryBean.totalTime` to the same `dateUtil.OooOO0(long)` duration formatter it uses for
 * track durations. [secondsToMillis] keeps a tolerance for an already-millisecond value so a
 * contract change shows as a wrong-but-plausible duration rather than a 1000× error.
 */
object RunHistoryMapping {
    fun toRecord(bean: RunHistoryBean): RunRecord? {
        if (bean.startTime <= 0L) return null
        return RunRecord(
            id = bean.uuid?.takeIf(String::isNotBlank) ?: "remote-${bean.rrid}",
            startedAt = epochSecondsToLocalDateTime(bean.startTime),
            distanceMeters = bean.totalDis,
            // 单条判定里程；字段缺失（或服务端给 0）时退回 totalDis——线上的 validDis 恒有值，
            // 但一条缺字段的记录不该因此被当成「计入 0」。
            validDistanceMeters = bean.validDis.takeIf { it > 0 } ?: bean.totalDis,
            durationMillis = secondsToMillis(bean.totalTime),
            // Neither the list entity nor the detail entity carries a coach or route name.
            coachName = "",
            routeName = "",
            complete = bean.complete,
            rrid = bean.rrid.takeIf { it > 0 },
        )
    }

    fun toDetail(bean: RunHistoryDetailBean): RunRecordDetail? {
        if (bean.startTime <= 0L) return null
        return RunRecordDetail(
            uuid = bean.uuid?.takeIf(String::isNotBlank),
            rrid = bean.rrid,
            startedAt = epochSecondsToLocalDateTime(bean.startTime),
            distanceMeters = bean.totalDis,
            validDistanceMeters = bean.validDis,
            durationSeconds = bean.totalTime,
            calorieKcal = bean.calorie,
            totalSteps = bean.totalSteps,
            avgStepFreq = bean.avgStepFreq,
            // detail 的 speed 是分/公里的浮点（8.20 = 8'12"/km），×60 变秒/公里给 formatPaceValue。
            averageSpeed = bean.speed * 60.0,
            statusInfo = bean.statusInfo?.takeIf(String::isNotBlank),
            appealStatus = bean.appealStatus,
            canAppeal = bean.canAppeal == 1,
            totalAscentMeters = bean.totalAscent,
            averagePowerWatts = bean.avgPower,
            complete = bean.complete,
        )
    }

    /** `totalTime` is seconds; values above 100 000 are treated as already being milliseconds. */
    internal fun secondsToMillis(value: Long): Long =
        if (value > 100_000L) value else value * 1000L
}

/** `startTime` is epoch seconds; values above 1e11 are treated as already being millis. */
internal fun epochSecondsToLocalDateTime(value: Long): LocalDateTime {
    val millis = if (value > 100_000_000_000L) value else value * 1000L
    return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime()
}
