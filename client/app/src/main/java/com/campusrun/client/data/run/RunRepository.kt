package com.campusrun.client.data.run

import com.campusrun.client.data.model.RunOrigin
import com.campusrun.client.data.model.RunRecord
import com.campusrun.client.data.model.entity.RunHistoryBean
import com.campusrun.client.data.model.entity.RunHistoryDetailBean
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The fields a run card/detail needs, already unit-normalised.
 *
 * Kept separate from [RunRecord] because [RunRecord] is also the on-device format written by
 * [RunRecordPrefs]: the local file must not change when the server contract gains a field.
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

interface RunRepository {
    suspend fun loadRecords(): Result<List<RunRecord>>
    suspend fun saveRecord(record: RunRecord): Result<Unit>
    suspend fun clearRecords(): Result<Unit>

    /**
     * Full detail for one history row (`api/v70320/runnings/get_one_record`). Null when the
     * source has no detail for it — the demo store never does.
     */
    suspend fun loadRecordDetail(uuid: String?, rrid: Int): Result<RunRecordDetail?>
}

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
            durationMillis = secondsToMillis(bean.totalTime),
            // Neither the list entity nor the detail entity carries a coach or route name.
            coachName = "",
            routeName = "",
            origin = RunOrigin.REMOTE,
            complete = bean.complete,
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
            averageSpeed = bean.speed,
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
