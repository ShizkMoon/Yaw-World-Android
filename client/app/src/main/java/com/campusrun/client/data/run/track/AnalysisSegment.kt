package com.campusrun.client.data.run.track

import kotlin.math.ceil

/**
 * 官方分析分段表 `entity/database/AnalysisStateDB` 的一行（`@Table(name = "analysisState")`）。
 *
 * 字段名与 `@Column` 名**逐一相同**（`entity/database/AnalysisStateDB.java:14-40`），所以
 * `Gson` 直接序列化即为官方列名，不需要 `@SerializedName`。这些行进上传信封的 `segment_json`；
 * 正文的 `segmentJson` 官方会无条件清空（见 `RunReportBuilder.bodyOf` 的注释），与本类无关。
 *
 * 与官方落库值的差异只剩 `id`：官方是 xUtils 自增主键，这里按
 * [AnalysisSegments.rowsOf] 的说明取 1 基行号。
 */
data class AnalysisSegment(
    val avgSpeed: Double = 0.0,
    val avgStep: Int = 0,
    val distance: Double = 0.0,
    val endTime: Long = 0L,
    val flag: Long = 0L,
    val id: Int = 0,
    val intervalStepModel: Int = 0,
    val originAvgStep: Int = 0,
    val speedStandard: Int = 0,
    val startTime: Long = 0L,
    val state: Int = 0,
)

/**
 * 一次分段结算的产物：[segments] 是 `segment_json` 的行，[speedRowStates] 是同一批结算写进
 * `speed_json` 每行的 `state`。两样必须来自同一次遍历：段是否合格和段的 `state` 是同一个值。
 *
 * **只有配速行带这个 `state`，步骤行恒 0。** `OooO00o.OooO0o(boolean z, List list, List list2)`
 * （`core/sport/OooO00o.java:133-144`）前半段把步骤行**整表**写成 0：入参来自
 * `OooOo.OooOoO`（`core/sport/OooOo.java:253-266`），那个查询只带 `flag`、没有 state 条件，
 * 返回的是整场跑步的全部步骤行。后半段才按段是否合格给配速行写 `z ? 0 : 2`，入参来自
 * `OooOo.OooOoO0`（`OooOo.java:270-283`），带 `state = 1` 条件，只捞到还没结算的那批。
 * 再加上 `entity/database/StepsPerTenSec.java:127-137` 的构造器把 `state` 硬编码成 0，
 * 官方 `step_freq_json` 的 `state` 从头到尾是 0，正文 `totalSteps`
 * （`BaseDueRunPImpl.java:1228-1236` 对步骤行的 `state == 0` 求和）因此包含全部步骤行。
 * 2026-11-22 的审计报告说「步骤行也写 0/2、不合格段整段剔出步数」，与上面三处证据矛盾，
 * 不要按它改回去。
 */
data class SegmentSettlement(
    val segments: List<AnalysisSegment>,
    /**
     * 与 [AnalysisSegments.rowsOf] 的 `steps`（10 秒窗口）同序：0 = 覆盖它的段合格，
     * 2 = 段不合格，1 = 还没有段结算过这一行（官方建行时的值）。
     */
    val speedRowStates: List<Int>,
)

/** 配速行还没被任何一段结算：官方建行时写的值（`OooO00o.java:133-135` 的 `1 : 0` 里的 1）。 */
private const val TEN_SECOND_STATE_PENDING = 1

/** 覆盖这一行的分析段不合格（`OooO00o.java:140` 的 `z ? 0 : 2`）。 */
private const val TEN_SECOND_STATE_REJECTED = 2

/**
 * 用已有的 10 秒行（`step_freq_json` / `speed_json` 的行）拼出官方分析分段表。
 *
 * 官方那套（`core/sport/OooO00o.java:93-131`）按分析插件的分段边界取一段 `MyLocation`，算
 * `totalTime / totalDis / stepsNum`，再经 `OooO0oO`（`:155-196`）算状态位、最后
 * `OooO(bean, flag)`（`:67-79`）落库。本客户端没有那套分段插件，但有**同源**的 10 秒窗口
 * （引擎的 `core/src/collect/sampler.rs`，与 `StepsPerTenSec` / `SpeedPerTenSec` 的落库节奏一致），所以这里一个
 * 10 秒窗口落一行——数据粒度与官方落库相同，只是边界按 10 秒切而不是按规则切。
 *
 * 为什么不是「一行都不写」：官方正常跑完 `segment_json` 不是空的，服务端与官方详情页都按
 * 这张表判成绩；写空数组等于声明「跑不到 10 秒」，与轨迹时长矛盾。
 */
object AnalysisSegments {
    /**
     * 一段一行，**按 `id` 升序**返回，行就是官方 `AnalysisStateDB` 的 11 列
     * （`AnalysisStateDB.java:13-45` 的声明顺序 = Gson 输出顺序）。
     *
     * 段 = 同一 `queueNum` 的连续行（`queueNum` 由 [SegmentClock] 写在 [points] 里，`.totalDis`
     * 口径与 `run_data` 的行同源）。官方逐段结算（`OooO00o.java:93-131`）：
     *
     * - 基线 = 本段第一行的**前一行**；第 0 段的基线就是它自己的第一行，所以第一个点的时长与
     *   里程都不计入（`:100-101` 的 `i == 0 ? first.id : findById(first.id - 1)`）。
     * - `distance` = 末行 `totalDis` - 基线 `totalDis`，**不四舍五入**。
     * - `startTime` / `endTime` = 基线 / 末行的 `gainTime`，epoch 毫秒。
     * - `totalTime == 0` 的段**不落行**，也不推进步数游标（`:106-108` 先 `return null`，取步数的
     *   循环在它后面），于是这段的 10 秒窗口被算进下一段。
     * - `avgStep` = `(int) ((stepsNum * 60L) / totalTime)`，步/分钟，截断（`:160`）。
     * - `avgSpeed` = `totalDis > 0 ? (1000 * totalTime) / (ceil2(totalDis) * 60.0) : 0.0`，
     *   **min/km**（`:161`）。两个 `avgSpeed` 不是同一种东西：正文 `speed` 列是 min/km，
     *   `run_data` 行里的 `avgSpeed` 列是 m/s，各有各的公式，不共用。
     * - `state` 见 [stateOf]。
     *
     * 上传前还有一次改写（`RunUploadHelper.java:196-207`）：`timeInterval >= 10`、
     * `stepBottom > 0` 且至少有一行 `avgStep > 0` 时，每行 `originAvgStep` 改成改写前的
     * `avgStep`，`avgStep <= 0` 的行改成 `(int) stepBottom` 并把 `state` 清 0。
     *
     * 返回的 [SegmentSettlement.speedRowStates] 用的是**改写前**的 `state`：官方结算与上传
     * 改写是两个时刻，配速行的 0/2 在结算当时就写进库里（`OooO00o.java:138-141`），之后的
     * 改写只动 `AnalysisStateDB` 那几行。
     */
    fun rowsOf(
        points: List<RowPoint>,
        steps: List<StepsPerTenSec>,
        flagMillis: Long,
        intervalStepModel: Int,
        speedStandard: Int,
        stepBottom: Double,
        stepTop: Int,
        speedTop: Double,
        timeIntervalSeconds: Int,
    ): SegmentSettlement {
        val speedRowStates = IntArray(steps.size) { pendingTenSecondState(timeIntervalSeconds) }
        if (points.isEmpty()) return SegmentSettlement(emptyList(), speedRowStates.toList())
        val rows = ArrayList<AnalysisSegment>()
        var windowCursor = 0
        var first = 0
        while (first < points.size) {
            val queueNum = points[first].queueNum
            var end = first
            while (end + 1 < points.size && points[end + 1].queueNum == queueNum) end++
            val firstRow = points[first]
            val lastRow = points[end]
            val baseline = if (first == 0) firstRow else points[first - 1]
            first = end + 1

            val totalTime = lastRow.totalTime - baseline.totalTime
            if (totalTime == 0L) continue
            val totalDis = lastRow.totalDis - baseline.totalDis
            val windowsFrom = windowCursor
            var stepsNum = 0
            while (windowCursor < steps.size && steps[windowCursor].endTime <= lastRow.timestampMillis) {
                stepsNum += steps[windowCursor].stepsNum
                windowCursor++
            }
            val avgStep = ((stepsNum.toLong() * 60L) / totalTime).toInt()
            val avgSpeed = if (totalDis > 0.0) {
                (1000.0 * totalTime) / (ceil2(totalDis) * 60.0)
            } else {
                0.0
            }
            val state = stateOf(totalTime, avgSpeed, avgStep, stepTop, speedTop, stepBottom, timeIntervalSeconds)
            // 这一段结算掉的 10 秒窗口：合格写 0、不合格写 2。窗口游标与上面取 `stepsNum` 的
            // 是同一个（官方 `OooO00o.java:112-126` 的 `stepsNum` 与 `:138-141` 的 state 都对着
            // 同一批 `state = 1` 的行）。
            for (index in windowsFrom until windowCursor) {
                speedRowStates[index] =
                    if (state == 0) 0 else TEN_SECOND_STATE_REJECTED
            }
            rows += AnalysisSegment(
                avgSpeed = avgSpeed,
                avgStep = avgStep,
                distance = totalDis,
                endTime = lastRow.timestampMillis,
                flag = flagMillis,
                id = rows.size + 1,
                intervalStepModel = intervalStepModel,
                originAvgStep = avgStep,
                speedStandard = speedStandard,
                startTime = baseline.timestampMillis,
                state = state,
            )
        }
        return SegmentSettlement(
            segments = applyStepBottomRewrite(rows, stepBottom, timeIntervalSeconds),
            speedRowStates = speedRowStates.toList(),
        )
    }

    /** 官方建行时的 `state`：`OooO00o.java:133-135` 的 `OooO00o >= 10 ? 1 : 0`。 */
    private fun pendingTenSecondState(timeIntervalSeconds: Int): Int =
        if (timeIntervalSeconds >= MIN_ANALYSIS_SEGMENT_SECONDS) TEN_SECOND_STATE_PENDING else 0

    /**
     * 官方 `OooO00o.OooO0oO` 的状态位（`:162-181`）：
     *
     * - `totalTime <= 5` → 0；
     * - 段长不超过半个 `timeInterval`（整数除）时用 0.7 倍的门限，否则用整门限；
     * - 配速慢于 `speedTop`（min/km）→ 256；`stepTop > 0` 且**步频**低于 `stepBottom` → 131072。
     *
     * 两个门限的比较对象都是 `avgStep`（步/分钟），不是段内步数：`i8` 在 `:160` 已经是
     * `(int) ((stepsNum * 60L) / totalTime)`，`:169-176` 拿它和 `stepBottom * 0.7` / `stepBottom`
     * 比。用原始步数比会让 30 秒段的门限高 30 倍，任何段都置位。
     *
     * `speedTop` 的比较方向是「慢于它才算不合格」，因为它是 min/km：数值越大越慢。`speedBottom`
     * 官方构造器读了、传了，但**从未参与比较**，所以这里没有这个参数。
     */
    private fun stateOf(
        totalTime: Long,
        pace: Double,
        avgStep: Int,
        stepTop: Int,
        speedTop: Double,
        stepBottom: Double,
        timeIntervalSeconds: Int,
    ): Int {
        if (totalTime <= 5L) return 0
        var state = 0
        if (totalTime <= timeIntervalSeconds / 2) {
            if (pace < speedTop * 0.7) state = state or STATE_SPEED_FAST
            if (stepTop > 0 && avgStep < stepBottom * 0.7) state = state or STATE_STEP_SLOW
        } else {
            if (pace < speedTop) state = state or STATE_SPEED_FAST
            if (stepTop > 0 && avgStep < stepBottom) state = state or STATE_STEP_SLOW
        }
        return state
    }

    /** `RunUploadHelper.java:196-207` 的改写，见 [rowsOf] 的说明。 */
    private fun applyStepBottomRewrite(
        rows: List<AnalysisSegment>,
        stepBottom: Double,
        timeIntervalSeconds: Int,
    ): List<AnalysisSegment> {
        if (timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS) return rows
        if (stepBottom <= 0.0) return rows
        if (rows.none { it.avgStep > 0 }) return rows
        return rows.map { row ->
            val rewritten = if (row.avgStep <= 0) {
                row.copy(avgStep = stepBottom.toInt(), state = 0)
            } else {
                row
            }
            rewritten.copy(originAvgStep = row.avgStep)
        }
    }
}

// ---- 官方等值判断（照抄，名字有误导，不要「修正」）------------------------
//
// `entity/database/AnalysisStateDB.java:94-117` 原文：
//
//   public boolean is131017() { return this.state == 131072; }
//   public boolean is256()    { return this.state == 256; }
//   public boolean is512()    { return this.state == 512; }
//   public boolean is65536()  { return this.state == 65536; }
//   public boolean isSpeedInValid() { return this.state != 0; }
//   public boolean isValid()  { return this.state == 0; }
//
// 注意 `is131017` 的常量是 131072 —— 方法名写错了，不是常量写错了。

/** `state == 131072`（`AnalysisStateDB.java:94-96`）。 */
/** `AppExtendKt.OooO0o0`：距离**向上**取两位小数，官方段配速的分母（`OooO00o.java:161`）。 */
private fun ceil2(value: Double): Double = ceil(value * 100.0) / 100.0

fun AnalysisSegment.is131017(): Boolean = state == STATE_STEP_SLOW

/** `state == 256`（`AnalysisStateDB.java:98-100`）。 */
fun AnalysisSegment.is256(): Boolean = state == STATE_SPEED_FAST

/** `state == 512`（`AnalysisStateDB.java:102-104`）。 */
fun AnalysisSegment.is512(): Boolean = state == STATE_OTHER_512

/** `state == 65536`（`AnalysisStateDB.java:106-108`）。 */
fun AnalysisSegment.is65536(): Boolean = state == STATE_OTHER_65536

/** `state == 0`（`AnalysisStateDB.java:115-117`）。 */
fun AnalysisSegment.isValid(): Boolean = state == 0

/** `state != 0`（`AnalysisStateDB.java:111-113`）；本任务不用，同一张表里抄齐。 */
fun AnalysisSegment.isSpeedInValid(): Boolean = state != 0

/** `AnalysisStateBean.STATE_TYPE_STEP_SLOW`（`entity/sport/AnalysisStateBean.java:16-18`）。 */
private const val STATE_STEP_SLOW = 131_072

/** `AnalysisStateBean.STATE_TYPE_SPEED_FAST`（`entity/sport/AnalysisStateBean.java:16-18`）。 */
private const val STATE_SPEED_FAST = 256

/** 只在 `AnalysisStateDB.is512` 出现；`AnalysisStateBean` 没有为它起名字。 */
private const val STATE_OTHER_512 = 512

/** 只在 `AnalysisStateDB.is65536` 出现；`AnalysisStateBean` 没有为它起名字。 */
private const val STATE_OTHER_65536 = 65_536

/**
 * `UploadFormatEntity.setSegmentJson(String, int, boolean)`（`entity/UploadFormatEntity.java:461-497`）
 * 里那段 `useMobilityTools` 计算，逐字复刻。
 *
 * 关键点，每一条都影响结果：
 * - `i3 / list.size()` 是 **int ÷ int**（`:486`），先截断再 ×100：4 段里 2 段是 `2/4 = 0` ⇒
 *   **0%**，3 段里 1 段同样是 `0`。只有全部未达标才是 100%。按浮点比例算会得到 50 / 33，
 *   在 `unqualifiedRate` 落在两者之间时给出不同的 `useMobilityTools`；jadx 的 int 除法为准。
 * - 只有 `unqualifiedRate` 与 `openTimeInterval` 同时满足才置 1（`:488`）。
 * - `intervalStepModel == 1` 时只看 `256` / `131017` 两种状态（`:473-483`）；否则任何**非有效**
 *   （`state != 0`）且不是 `512` / `65536` 的行都算未达标（`:484-486`）。
 *
 * 空表返回 0：官方是空串早退（`:464-467`，字段初值 0），调用方在 `segment_json` 为空串时
 * 根本不会走到这里（[com.campusrun.client.data.run.upload.RunReportBuilder] 里 `null` 就传
 * `""`）。
 */
fun useMobilityToolsOf(segments: List<AnalysisSegment>, unqualifiedRate: Int, openTimeInterval: Boolean): Int {
    if (segments.isEmpty()) return 0
    var unqualified = 0
    for (segment in segments) {
        val bad = if (segment.intervalStepModel == 1) {
            when {
                segment.is256() -> true
                // 官方 `getAvgSpeed() < speedStandard / 60.0f`：右边是 **float** 除法。
                segment.is131017() -> segment.avgSpeed < segment.speedStandard / 60.0f
                else -> false
            }
        } else {
            !segment.isValid() && !segment.is512() && !segment.is65536()
        }
        if (bad) unqualified++
    }
    val percent = ((unqualified / segments.size) * 100.0f).toInt()
    return if (percent >= unqualifiedRate && openTimeInterval) 1 else 0
}
