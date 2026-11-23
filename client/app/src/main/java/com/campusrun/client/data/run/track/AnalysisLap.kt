package com.campusrun.client.data.run.track

/**
 * 官方圈表 `entity/database/LapsBean` 的一行（`@Table(name = "laps_data")`），进信封的
 * `laps_json`。
 *
 * 字段名与 `LapsBean` 的字段名逐一相同（`LapsBean.java:9-72`），Gson 直接序列化即官方列名，
 * 不需要 `@SerializedName`；**声明顺序就是字段顺序**，也是官方 `@Column` 的声明顺序。
 */
data class AnalysisLap(
    val avgCadence: Double = 0.0,
    val avgPace: Double = 0.0,
    val avgStride: Double = 0.0,
    val cumulativeDuration: Long = 0L,
    val distance: Double = 0.0,
    val duration: Long = 0L,
    val elevationGain: Double = 0.0,
    val endAltAbs: Double = 0.0,
    val endAltRel: Double = 0.0,
    val flag: Long = 0L,
    val id: Long = 0L,
    val isFullLap: Boolean = false,
    val lapIndex: Int = 0,
    val step: Int = 0,
)

/**
 * `laps_json` 的行：每满 1 km 一行，**末尾再补一条收尾行**。
 *
 * 官方在圈累加之后写（`OooOOO0.java:697-730`）：`totalDis - lapStartDis >= 1000` 时结算一圈，
 * `distance = 1000.0`、`isFullLap = true`，然后把 `lapStartDis += 1000`、`lapStartSec` /
 * `lapStartStep` 挪到当前点。跑完由 `OooOo0()`（`:288-340`）再写一行：剩余 ≥ 1000 时也是一整圈，
 * 否则是残圈，`distance = totalDis - lapStartDis`（**不四舍五入**）。所以：
 *
 * - 残圈行**总是**存在，正好跑满 1 km 的整数倍时留下一条 `distance = 0`、`duration = 0`、
 *   `step = 0` 的行——官方也是这么写的；
 * - `cumulativeDuration` 是**跑步秒**的绝对值（与 `MyLocation.totalTime` 同口径），`duration` 是
 *   本圈净时长；
 * - 两个 `avgPace` 公式不混用：整圈是 `duration / 60.0`（1 km 的 min/km 就是分钟数），残圈是
 *   `duration * 1000.0 / (distance * 60.0)`（`OooOOO0.java:715-729`）；
 * - `avgStride`：整圈 `100000.0 / step`（1 km = 100000 cm），残圈 `distance * 100.0 / step`；
 * - `elevationGain` 是本圈内**逐点原始海拔正增量**之和（`:437-446`，只在前后两点都 > 0 时累加），
 *   与正文的 `totalAscent` 不是同一个数；
 * - `endAltRel` 相对**全程第一个点**的海拔（`OooOo.OooOo00()`），不是相对本圈起点。
 */
object AnalysisLaps {

    private const val LAP_METERS = 1000.0

    fun rowsOf(
        points: List<RowPoint>,
        steps: List<StepsPerTenSec>,
        flagMillis: Long,
    ): List<AnalysisLap> {
        if (points.isEmpty()) return emptyList()
        val laps = ArrayList<AnalysisLap>()
        val cumulativeSteps = cumulativeSteps(points, steps)
        val startAltitude = points.first().altitudeMeters
        var lapStartDis = 0.0
        var lapStartSec = 0L
        var lapStartStep = 0
        var lapAscent = 0.0
        var previousAltitude = 0.0
        var lapIndex = 1

        for (index in points.indices) {
            val point = points[index]
            if (point.altitudeMeters > 0.0 && previousAltitude > 0.0) {
                val climb = point.altitudeMeters - previousAltitude
                if (climb > 0.0) lapAscent += climb
            }
            previousAltitude = point.altitudeMeters
            // 末点不在这里开满圈：满圈判定跳过最后一行，最后一行永远归收尾圈。
            if (point.totalDis - lapStartDis >= LAP_METERS && index + 1 < points.size) {
                laps += lap(
                    id = laps.size + 1L,
                    lapIndex = lapIndex,
                    fullLap = true,
                    distance = LAP_METERS,
                    duration = point.totalTime - lapStartSec,
                    cumulativeDuration = point.totalTime,
                    step = cumulativeSteps[index] - lapStartStep,
                    endAltitude = point.altitudeMeters,
                    startAltitude = startAltitude,
                    elevationGain = lapAscent,
                    flagMillis = flagMillis,
                )
                lapStartDis += LAP_METERS
                lapStartSec = point.totalTime
                lapStartStep = cumulativeSteps[index]
                lapIndex++
                lapAscent = 0.0
            }
        }

        val lastPoint = points.last()
        // 收尾只写一行，且**永远是残圈**（`isFullLap = false`）：真机记录的最后一行都带完整的
        // 统计（1348067741 是 168.5 m / 172 s / 355 步 / 配速 17.01），哪怕剩余正好 1000 m。
        // 旧实现在「剩余 ≥ 1000」时把这行写成满圈并把零头丢掉，跑在整公里上时还会写出一整行 0。
        val remaining = lastPoint.totalDis - lapStartDis
        val full = false
        laps += lap(
            id = laps.size + 1L,
            lapIndex = lapIndex,
            fullLap = full,
            distance = if (full) LAP_METERS else remaining,
            duration = lastPoint.totalTime - lapStartSec,
            cumulativeDuration = lastPoint.totalTime,
            step = cumulativeSteps.last() - lapStartStep,
            endAltitude = lastPoint.altitudeMeters,
            startAltitude = startAltitude,
            elevationGain = lapAscent,
            flagMillis = flagMillis,
        )
        return laps
    }

    /** 每个点上的计步器累计值：到该时刻已经收口的 10 秒窗口之和（官方 `Oooo0oo`）。 */
    private fun cumulativeSteps(points: List<RowPoint>, steps: List<StepsPerTenSec>): IntArray {
        val cumulative = IntArray(points.size)
        var cursor = 0
        var sum = 0
        for (index in points.indices) {
            while (cursor < steps.size && steps[cursor].endTime <= points[index].timestampMillis) {
                sum += steps[cursor].stepsNum
                cursor++
            }
            cumulative[index] = sum
        }
        return cumulative
    }

    private fun lap(
        id: Long,
        lapIndex: Int,
        fullLap: Boolean,
        distance: Double,
        duration: Long,
        cumulativeDuration: Long,
        step: Int,
        endAltitude: Double,
        startAltitude: Double,
        elevationGain: Double,
        flagMillis: Long,
    ): AnalysisLap {
        var avgCadence = 0.0
        var avgPace = 0.0
        var avgStride = 0.0
        if (duration > 0L) {
            avgCadence = step * 60.0 / duration
            avgPace = when {
                fullLap -> duration / 60.0
                distance > 0.0 -> duration * 1000.0 / (distance * 60.0)
                else -> 0.0
            }
        }
        if (step > 0) {
            avgStride = if (fullLap) 100000.0 / step else distance * 100.0 / step
        }
        return AnalysisLap(
            avgCadence = avgCadence,
            avgPace = avgPace,
            avgStride = avgStride,
            cumulativeDuration = cumulativeDuration,
            distance = distance,
            duration = duration,
            elevationGain = elevationGain,
            endAltAbs = endAltitude,
            endAltRel = endAltitude - startAltitude,
            flag = flagMillis,
            id = id,
            isFullLap = fullLap,
            lapIndex = lapIndex,
            step = step,
        )
    }
}
