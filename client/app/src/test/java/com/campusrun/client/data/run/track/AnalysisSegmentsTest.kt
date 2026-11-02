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

    @Test
    fun threeWindowsProduceThreeRowsWithTheOfficialColumnValues() {
        val rows = AnalysisSegments.rowsOf(
            steps = steps(18, 21, 24),
            speeds = speeds(23.5, 26.0, 29.25),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 900,
            stepBottom = 3.0,
        )

        // 官方 `getAnalysisList` 是 `orderBy("id", false)`（降序），所以信封里是时间倒序。
        assertEquals(3, rows.size)
        assertEquals(listOf(3, 2, 1), rows.map { it.id })

        // 数组第 0 个 = 最后 10 秒那段。
        val last = rows[0]
        assertEquals(29.25, last.distance, 0.0)
        assertEquals(29.25 / 10.0, last.avgSpeed, 0.0)
        assertEquals(24, last.avgStep)
        assertEquals(24, last.originAvgStep)
        assertEquals(flag + 20_000, last.startTime)
        assertEquals(flag + 30_000, last.endTime)
        assertEquals(flag, last.flag)
        assertEquals(0, last.intervalStepModel)
        assertEquals(900, last.speedStandard)
        assertEquals(0, last.state)

        // 数组末尾 = 第一段。
        val first = rows[2]
        assertEquals(23.5, first.distance, 0.0)
        assertEquals(18, first.avgStep)
        assertEquals(flag, first.startTime)
        assertEquals(flag + 10_000, first.endTime)
    }

    @Test
    fun aZeroStepWindowIsRewrittenToStepBottomWhenTheRuleHasOne() {
        val rows = AnalysisSegments.rowsOf(
            steps = steps(0, 20, 22),
            speeds = speeds(20.0, 21.0, 22.0),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 60.0,
        )

        val rewritten = rows.single { it.startTime == flag }
        assertEquals(60, rewritten.avgStep)
        assertEquals(0, rewritten.state)
        // 官方先 `setOriginAvgStep(avgStep)` 再改写，所以 origin 记的是改写前的 0。
        assertEquals(0, rewritten.originAvgStep)
        // 其它行不受影响。
        assertEquals(20, rows.single { it.startTime == flag + 10_000 }.avgStep)
    }

    @Test
    fun withoutStepBottomAZeroStepWindowStaysZero() {
        val rows = AnalysisSegments.rowsOf(
            steps = steps(0, 20),
            speeds = speeds(20.0, 21.0),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
        )

        assertEquals(0, rows.single { it.startTime == flag }.avgStep)
    }

    /** 官方 `totalTime == 0 → return null`（`OooO00o.java:103-105`），不落行。 */
    @Test
    fun aWindowWithNoElapsedTimeIsSkipped() {
        val zeroWindow = listOf(
            StepsPerTenSec(stepsNum = 10, beginTime = flag, endTime = flag, flag = flag),
            StepsPerTenSec(
                stepsNum = 11,
                beginTime = flag + 10_000,
                endTime = flag + 20_000,
                flag = flag,
            ),
        )
        val speedZeroWindow = listOf(
            SpeedPerTenSec(distance = 5.0, beginTime = flag, endTime = flag, flag = flag),
            SpeedPerTenSec(
                distance = 6.0,
                beginTime = flag + 10_000,
                endTime = flag + 20_000,
                flag = flag,
            ),
        )

        val rows = AnalysisSegments.rowsOf(
            steps = zeroWindow,
            speeds = speedZeroWindow,
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
        )

        assertEquals(1, rows.size)
        assertEquals(flag + 10_000, rows[0].startTime)
        // 只剩一行，id 仍从 1 起。
        assertEquals(1, rows[0].id)
    }

    @Test
    fun noRowsMeansNoSegments() {
        val rows = AnalysisSegments.rowsOf(
            steps = emptyList(),
            speeds = emptyList(),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 0,
            stepBottom = 0.0,
        )
        assertTrue(rows.isEmpty())
    }

    // ---- 序列化形状 ---------------------------------------------------------

    @Test
    fun theSerialisedRowCarriesExactlyTheElevenColumnNames() {
        val row = AnalysisSegments.rowsOf(
            steps = steps(18),
            speeds = speeds(23.5),
            flagMillis = flag,
            intervalStepModel = 0,
            speedStandard = 900,
            stepBottom = 0.0,
        ).single()

        val json = JsonParser.parseString(Gson().toJson(row)).asJsonObject
        assertEquals(
            listOf(
                "avgSpeed", "avgStep", "distance", "endTime", "flag", "id",
                "intervalStepModel", "originAvgStep", "speedStandard", "startTime", "state",
            ),
            json.keySet().toList(),
        )
    }

    // ---- useMobilityTools ---------------------------------------------------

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
