package com.campusrun.client.data.run.track

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分析分段表（官方 `AnalysisStateDB`）与 `useMobilityTools` 的口径。
 *
 * 期望值全部来自 jadx，不来自本实现：
 * - 字段名/列名：`entity/database/AnalysisStateDB.java:14-40`；
 * - 每一列怎么算：`core/sport/OooO00o.java:67-79`、`:93-131`、`:155-195`；
 * - 上传前的 `avgStep <= 0` 改写：`mvi/sport/CreditRunPIml.java:539-547`；
 * - `useMobilityTools` 的整数除法：`entity/UploadFormatEntity.java:461-497`。
 */
class AnalysisSegmentsTest {
    private val flag = 1_700_000_000_000L

    private fun steps(vararg counts: Int) = counts.mapIndexed { index, count ->
        StepsPerTenSec(
            stepsNum = count,
            beginTime = flag + index * TEN_SECOND_INTERVAL_MILLIS,
            endTime = flag + (index + 1) * TEN_SECOND_INTERVAL_MILLIS,
            flag = flag,
        )
    }

    private fun speeds(vararg metres: Double) = metres.mapIndexed { index, distance ->
        SpeedPerTenSec(
            distance = distance,
            beginTime = flag + index * TEN_SECOND_INTERVAL_MILLIS,
            endTime = flag + (index + 1) * TEN_SECOND_INTERVAL_MILLIS,
            flag = flag,
        )
    }

    // ---- 行本身 -------------------------------------------------------------

    /** 一行 `run_data` 的分段依据：跑步秒、累计里程、分段号。 */
    private fun point(seconds: Long, totalDis: Double, queueNum: Int, index: Int) =
        RowPoint(
            index = index,
            timestampMillis = flag + seconds * 1_000L,
            totalTime = seconds,
            totalDis = totalDis,
            queueNum = queueNum,
            altitudeMeters = 0.0,
        )

    /** 30 秒一段、每段 90 m、每 10 秒 20 步：步频 120 步/分钟，配速 5.55 min/km。 */
    private fun threeSegments() = AnalysisSegments.rowsOf(
        points = listOf(
            point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0),
            point(seconds = 30, totalDis = 90.0, queueNum = 0, index = 1),
            point(seconds = 60, totalDis = 180.0, queueNum = 1, index = 2),
            point(seconds = 90, totalDis = 270.0, queueNum = 2, index = 3),
        ),
        steps = steps(20, 20, 20, 20),
        flagMillis = flag,
        intervalStepModel = 0,
        speedStandard = 900,
        stepBottom = 60.0,
        stepTop = 300,
        speedTop = 2.17,
        timeIntervalSeconds = 30,
    ).segments

    /**
     * 一段一行，按 `id` 升序（官方 `getAnalysisList` 是 `orderBy("id", false)`，
     * `AnalysisStateDB.java:47-49`）。
     *
     * 第 0 段的基线是它自己的第一行（`OooO00o.java:100-101`）：`totalTime` / `totalDis` 从第一个点
     * **之后**开始算，所以 30 秒 → 90 m。后两段的基线是上一段的最后一行（`findById(first.id - 1)`）。
     */
    @Test
    fun oneRowPerSegmentInAscendingIdOrder() {
        val rows = threeSegments()

        assertEquals(3, rows.size)
        assertEquals(listOf(1, 2, 3), rows.map { it.id })

        val first = rows[0]
        assertEquals(90.0, first.distance, 0.0)
        assertEquals(flag, first.startTime)
        assertEquals(flag + 30_000, first.endTime)
        assertEquals(flag, first.flag)
        assertEquals(0, first.intervalStepModel)
        assertEquals(900, first.speedStandard)
        // 1000 * 30 s / (90 m * 60) = 5.5555… min/km，不是 m/s（m/s 会是 3.0）。
        assertEquals(1000.0 * 30.0 / (90.0 * 60.0), first.avgSpeed, 1e-9)
        // 段内 60 步 / 30 秒 = 120 步/分钟，整数截断。
        assertEquals(120, first.avgStep)
        assertEquals(120, first.originAvgStep)
        assertEquals(0, first.state)
    }

    /**
     * `state` 的两个位：步频落到 `stepBottom` 以下置 131072，配速慢于 `speedTop`（min/km）置 256。
     *
     * 第 2 段只有 20 步（= 40 步/分钟）< 60，所以是 131072；官方在 `totalTime <= timeInterval/2`
     * 时才用 0.7 倍门限（`:168-176`），这里 30 s 已经超过 15 s。
     */
    @Test
    fun theCadenceBitIsSetWhenTheSegmentFallsBelowStepBottom() {
        val second = threeSegments()[1]

        assertEquals(40, second.avgStep)
        assertEquals(131072, second.state)
    }

    /**
     * `stepBottom` 比的是**步频**（步/分钟），不是段内步数：官方先算 `i8`（`:160`），再用它比
     * `stepBottom`（`:169-176`）。30 秒段 75 步 = 150 步/分钟，高于 120 的门限，不置位；
     * 若把 75 这个**步数**拿去比，就会置 131072。这条用例两种实现给不同结果。
     */
    @Test
    fun theCadenceBitComparesStepsPerMinuteNotTheSegmentStepCount() {
        val rows = AnalysisSegments.rowsOf(
            points = listOf(
                point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0),
                point(seconds = 30, totalDis = 90.0, queueNum = 0, index = 1),
                point(seconds = 60, totalDis = 180.0, queueNum = 1, index = 2),
            ),
            steps = steps(75),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 900,
            stepBottom = 120.0,
            stepTop = 300,
            speedTop = 2.17,
            timeIntervalSeconds = 30,
        ).segments

        val segment = rows.first()
        assertEquals(150, segment.avgStep)
        assertEquals(150, segment.originAvgStep)
        assertEquals(0, segment.state)
    }

    /**
     * 上传前那次改写（`RunUploadHelper.java:196-207`）：`timeInterval >= 10`、`stepBottom > 0`
     * 且至少一行 `avgStep > 0` 时，`avgStep <= 0` 的行改成 `(int) stepBottom`、`state` 清 0，
     * `originAvgStep` 留着改写前的值。
     */
    @Test
    fun aZeroCadenceRowIsRewrittenToStepBottomWhenTheRuleHasOne() {
        val third = threeSegments()[2]

        assertEquals(60, third.avgStep)
        assertEquals(0, third.state)
        assertEquals(0, third.originAvgStep)
    }

    @Test
    fun withoutStepBottomAZeroCadenceRowStaysZero() {
        val rows = AnalysisSegments.rowsOf(
            points = listOf(
                point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0),
                point(seconds = 30, totalDis = 90.0, queueNum = 1, index = 1),
            ),
            steps = steps(0),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
            stepTop = 0,
            speedTop = 0.0,
            timeIntervalSeconds = 0,
        ).segments

        assertEquals(0, rows[0].avgStep)
        assertEquals(0, rows[0].originAvgStep)
    }

    /**
     * `totalTime == 0` 的段不落行，也**不推进步数游标**（`OooO00o.java:106-108` 先 `return null`），
     * 于是这段的窗口被算进下一段。第 0 段只有一个点，时长因此是 0。
     */
    @Test
    fun aSegmentWithNoElapsedTimeProducesNoRow() {
        val rows = AnalysisSegments.rowsOf(
            points = listOf(
                point(seconds = 10, totalDis = 30.0, queueNum = 0, index = 0),
                point(seconds = 10, totalDis = 45.0, queueNum = 1, index = 1),
                point(seconds = 25, totalDis = 90.0, queueNum = 1, index = 2),
            ),
            steps = steps(10, 10),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
            stepTop = 0,
            speedTop = 0.0,
            timeIntervalSeconds = 30,
        ).segments

        assertEquals(1, rows.size)
        assertEquals(1, rows[0].id)
        // 基线是第 0 段的最后一行（10 s），不是这一行自己。
        assertEquals(flag + 10_000, rows[0].startTime)
        assertEquals(flag + 25_000, rows[0].endTime)
        assertEquals(60.0, rows[0].distance, 0.0)
        // 15 秒里 20 步 ⇒ 80 步/分钟（含被跳过那段没消费的窗口）。
        assertEquals(80, rows[0].avgStep)
    }

    @Test
    fun noPointsMeansNoSegments() {
        val rows = AnalysisSegments.rowsOf(
            points = emptyList(),
            steps = steps(20),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
            stepTop = 0,
            speedTop = 0.0,
            timeIntervalSeconds = 30,
        ).segments

        assertTrue(rows.isEmpty())
    }

    /**
     * 段结算把覆盖到的 10 秒窗口标成合格/不合格：`OooO00o.java:138-141` 给配速行写
     * `z ? 0 : 2`，窗口游标与取 `stepsNum` 的是同一个（`:112-126`）。
     *
     * 两段合格、一段不合格：段 0 的 120 步/分钟过了 `stepBottom = 100`，段 1 的 40 步/分钟不过，
     * 段 2 步频为 0 会被上传前那次改写清 0，但它已经没有窗口了。
     */
    @Test
    fun theSettlementMarksTheWindowsClosedByEachSegment() {
        val settlement = AnalysisSegments.rowsOf(
            points = listOf(
                point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0),
                point(seconds = 30, totalDis = 90.0, queueNum = 0, index = 1),
                point(seconds = 60, totalDis = 180.0, queueNum = 1, index = 2),
                point(seconds = 90, totalDis = 270.0, queueNum = 2, index = 3),
            ),
            steps = steps(20, 20, 20, 20),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 900,
            stepBottom = 100.0,
            stepTop = 300,
            speedTop = 2.17,
            timeIntervalSeconds = 30,
        )

        // 段 0 关掉结束于 10/20/30 s 的三个窗口（120 步/分钟，合格），段 1 关掉 40 s 那个
        // （40 步/分钟，131072）。段 2 没有窗口。
        assertEquals(listOf(0, 0, 0, 2), settlement.speedRowStates)
        assertEquals(listOf(0, 131072, 0), settlement.segments.map { it.state })
    }

    /**
     * 没有段结算到的窗口保留官方建行时的 `state`：`timeInterval >= 10` 时是 1
     * （`OooO00o.java:133-135`），不启用分段时构造参数直接传 0。
     */
    @Test
    fun windowsNoSegmentHasClosedKeepTheCreationState() {
        val open = AnalysisSegments.rowsOf(
            points = listOf(point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0)),
            steps = steps(20, 20),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
            stepTop = 0,
            speedTop = 0.0,
            timeIntervalSeconds = 30,
        )
        // 单个点 ⇒ `totalTime == 0` ⇒ 一个段都没有，两个窗口都还是待结算态。
        assertEquals(listOf(1, 1), open.speedRowStates)

        val closed = AnalysisSegments.rowsOf(
            points = listOf(point(seconds = 0, totalDis = 0.0, queueNum = 0, index = 0)),
            steps = steps(20, 20),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
            stepTop = 0,
            speedTop = 0.0,
            timeIntervalSeconds = 0,
        )
        assertEquals(listOf(0, 0), closed.speedRowStates)
    }

    /** Gson 直接序列化就是官方列名，且顺序 = `AnalysisStateDB` 的字段顺序。 */
    @Test
    fun theSerialisedRowCarriesExactlyTheElevenColumnNames() {
        val json = com.google.gson.Gson().toJson(threeSegments())

        assertEquals(
            listOf(
                "avgSpeed", "avgStep", "distance", "endTime", "flag", "id", "intervalStepModel",
                "originAvgStep", "speedStandard", "startTime", "state",
            ),
            com.google.gson.JsonParser.parseString(json).asJsonArray[0].asJsonObject.keySet().toList(),
        )
    }

    private fun segment(state: Int, intervalStepModel: Int = 0, avgSpeed: Double = 0.0, speedStandard: Int = 0) =
        AnalysisSegment(state = state, intervalStepModel = intervalStepModel, avgSpeed = avgSpeed, speedStandard = speedStandard)

    /**
     * 4 段里 2 段未达标。官方是 `(2 / 4) * 100.0f`（`UploadFormatEntity.java:487`），
     * 两个操作数都是 int，**先截断成 0** 再乘 ⇒ 0%，阈值 50 判 0。
     * （brief 里写的「2/4 = 50%」不符合 Java int 除法，以 jadx 为准。）
     */
    @Test
    fun halfTheSegmentsUnqualifiedAtRateFiftyStaysOff() {
        val segments = listOf(
            segment(state = 256, intervalStepModel = 1),
            segment(state = 256, intervalStepModel = 1),
            segment(state = 0),
            segment(state = 0),
        )
        assertEquals(0, useMobilityToolsOf(segments, unqualifiedRate = 50, openTimeInterval = true))
    }

    /** 4 段全未达标：`(4/4)*100 = 100`，阈值 50 且开启分段 ⇒ 1。 */
    @Test
    fun allTheSegmentsUnqualifiedAtRateFiftyTurnsItOn() {
        val segments = List(4) { segment(state = 256, intervalStepModel = 1) }
        assertEquals(1, useMobilityToolsOf(segments, unqualifiedRate = 50, openTimeInterval = true))
    }

    /**
     * 3 段里 1 段未达标：官方是 `(1 / 3) * 100.0f`，**int 除法先截断** ⇒ `0 * 100 = 0`，
     * 而不是 33.33。按浮点比例算会得到 33，两者在阈值 1..33 之间结论不同。
     */
    @Test
    fun theRatioIsIntegerDivisionNotFloatDivision() {
        val segments = listOf(
            segment(state = 256, intervalStepModel = 1),
            segment(state = 0),
            segment(state = 0),
        )
        // 1/3 = 0 ⇒ 0%，阈值 1 时判 0（浮点口径会得到 33 ≥ 1 ⇒ 1，是错的）。
        assertEquals(0, useMobilityToolsOf(segments, unqualifiedRate = 1, openTimeInterval = true))
        // 阈值 0 时 0 >= 0 成立，才置 1 —— 说明 0% 确实被算了出来。
        assertEquals(1, useMobilityToolsOf(segments, unqualifiedRate = 0, openTimeInterval = true))
    }

    @Test
    fun openTimeIntervalOffAlwaysKeepsItZero() {
        val segments = listOf(segment(state = 256, intervalStepModel = 1))
        assertEquals(0, useMobilityToolsOf(segments, unqualifiedRate = 0, openTimeInterval = false))
    }

    @Test
    fun noSegmentsKeepsItZero() {
        assertEquals(0, useMobilityToolsOf(emptyList(), unqualifiedRate = 0, openTimeInterval = true))
    }

    /**
     * `intervalStepModel != 1` 时任何「非 0 且不是 512/65536」的状态都算未达标；`512` / `65536`
     * 不算（`UploadFormatEntity.java:484-486`）。
     */
    @Test
    fun theOtherModelCountsEveryNonZeroStateExcept512And65536() {
        for (state in listOf(1, 256, 131072, 1024)) {
            assertEquals(
                "state=$state 应算未达标",
                1,
                useMobilityToolsOf(listOf(segment(state = state)), unqualifiedRate = 100, openTimeInterval = true),
            )
        }
        for (state in listOf(0, 512, 65536)) {
            assertEquals(
                "state=$state 不应算未达标",
                0,
                useMobilityToolsOf(listOf(segment(state = state)), unqualifiedRate = 1, openTimeInterval = true),
            )
        }
    }

    /** `intervalStepModel == 1` 时只有 256 与「131017 且速度不够」两类算未达标。 */
    @Test
    fun theIntervalModelOnlyCountsSpeedFastAndSlowStep() {
        // 131072 且 avgSpeed 低于 speedStandard/60 ⇒ 未达标。
        assertEquals(
            1,
            useMobilityToolsOf(
                listOf(segment(state = 131072, intervalStepModel = 1, avgSpeed = 10.0, speedStandard = 900)),
                unqualifiedRate = 0,
                openTimeInterval = true,
            ),
        )
        // 131072 但速度够 ⇒ 不算。阈值取 1，避免 0% >= 0 恒成立干扰判断。
        assertEquals(
            0,
            useMobilityToolsOf(
                listOf(segment(state = 131072, intervalStepModel = 1, avgSpeed = 16.0, speedStandard = 900)),
                unqualifiedRate = 1,
                openTimeInterval = true,
            ),
        )
    }
}
