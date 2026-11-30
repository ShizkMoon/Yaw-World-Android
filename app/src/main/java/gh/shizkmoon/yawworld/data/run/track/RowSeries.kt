package gh.shizkmoon.yawworld.data.run.track

import com.google.gson.JsonObject

/**
 * 分析分段号（官方 `queueNum`）的推进器，与官方定位管理器同一个状态机
 * （`core/sport/OooO00o.java:198-203` 的 `OooO0oo`）：
 *
 * ```
 * if (runningSeconds - lastAnchor >= timeInterval) { lastAnchor = runningSeconds; queueNum++ }
 * ```
 *
 * **写在下标上的那一行仍然拿旧号**，号是在这一行写完之后才推进的：调用方先取 [next] 的返回值，
 * 推进发生在返回之后（`core/sport/OooOOO.java:443-444` 的 `OooO0OO(this.OooO0oo, this.Oooo0O0); this.Oooo0O0++`）。
 *
 * 这与 `floor(跑步秒 / 时间间隔)` 不是同一个函数。边界落在「第一个跨过间隔的定位点」上，不在
 * 时间轴的整数倍上：定位点之间差 7 秒时，换号发生在 35、65、95 秒，而 `floor` 会给 35 秒的
 * 行标 1、给 65 秒的行标 2。段数一致、换号处差一行，官方就是这么偏一行。
 *
 * `timeInterval < 10` 时官方**不挂分段插件**（`entity/RunRuleModel.java:9` 的
 * `timeInterval_minValue`，`core/sport/OooO0O0.java:25` 的 `>= 10` 判断），号恒 0：整场只有
 * 一段。
 */
class SegmentClock(private val intervalSeconds: Int) {

    private var lastAnchorSeconds = 0L
    private var queueNum = 0

    fun next(runningSeconds: Long): Int {
        if (intervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS) return 0
        val current = queueNum
        if (runningSeconds - lastAnchorSeconds >= intervalSeconds) {
            lastAnchorSeconds = runningSeconds
            queueNum++
        }
        return current
    }
}

/**
 * 一行上传数据的分段依据，四个数字**只从写好的行里读**，不重算：`run_data` 的行、`segment_json`
 * 的段和 `laps_json` 的圈因此不可能出现两套口径（官方三者也来自同一个累加器，
 * `OooOOO0.java:459-462`）。
 */
data class RowPoint(
    val index: Int,
    val timestampMillis: Long,
    /** `MyLocation.totalTime`：跑步秒，暂停不推进。 */
    val totalTime: Long,
    /** `MyLocation.totalDis`：累计里程，米，**未四舍五入**（官方 `setTotalDis(this.OooOoO0)`）。 */
    val totalDis: Double,
    val queueNum: Int,
    /** `MyLocation.bdA`，即 `bdAOf` 的值：缺失海拔按 0.0。 */
    val altitudeMeters: Double,
)

object RowSeries {

    /**
     * 从 [rows] 与生成这些行的 [samples] 里读回逐点序列。[rows] 与 [samples] 一一对应（行是按
     * 样本 `mapIndexed` 出来的），所以时间戳直接取样本的，不从 `gainTime` 文本反解。
     */
    fun pointsOf(
        rows: List<JsonObject>,
        samples: List<TrackSample>,
        altitudeOf: (TrackSample) -> Double,
    ): List<RowPoint> {
        if (rows.size != samples.size) return emptyList()
        return rows.mapIndexed { index, row ->
            RowPoint(
                index = index,
                timestampMillis = samples[index].timestampMillis,
                totalTime = row.longOf("totalTime"),
                totalDis = row.doubleOf("totalDis"),
                queueNum = row.intOf("queueNum"),
                altitudeMeters = altitudeOf(samples[index]),
            )
        }
    }

    private fun JsonObject.longOf(name: String): Long =
        get(name)?.takeIf { !it.isJsonNull }?.asLong ?: 0L

    private fun JsonObject.doubleOf(name: String): Double =
        get(name)?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0

    private fun JsonObject.intOf(name: String): Int =
        get(name)?.takeIf { !it.isJsonNull }?.asInt ?: 0
}

/**
 * 10 秒行**写下那一刻**读到的分段号：官方 `OooOOO.Ooooo00()` 用的是当时的分段号游标
 * `this.Oooo0O0`（`core/sport/OooOOO.java:669` 的末参），而游标是在换号行写完之后才 +1 的
 * （`:443-444`），所以落在换号行之后的 10 秒行读到的是**已经 +1 的号**。这是它与
 * `floor(跑步秒 / 间隔)` 唯一的差别，也是它与 `run_data` 在换号处恒差一行的成因。
 *
 * 号从 [points] 反推，不重新计时：一行写完之后游标的值就是**下一行**拿到的那一号（下一行的号
 * 就是它被写下时的游标），所以取 [wallMillis] 之后的第一行即可。没有下一行时（10 秒行在最后
 * 一个定位点之后才建）只能用最后一行自己的号加「它是否换号」，判定与 [SegmentClock] 同形：
 * 跑步秒距上一个锚点 ≥ 间隔，锚点 = 最后一次换号那一行的跑步秒。
 */
fun queueNumAt(points: List<RowPoint>, wallMillis: Long, timeIntervalSeconds: Int): Int {
    if (timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS) return 0
    if (points.isEmpty()) return 0
    val next = points.indexOfFirst { it.timestampMillis > wallMillis }
    if (next >= 0) return points[next].queueNum
    var anchor = 0L
    for (index in 0 until points.size - 1) {
        if (points[index + 1].queueNum != points[index].queueNum) anchor = points[index].totalTime
    }
    val last = points.last()
    return last.queueNum + if (last.totalTime - anchor >= timeIntervalSeconds) 1 else 0
}
