package com.campusrun.client.data.run.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 圈行（`laps_json`）的算术：官方 `core/sport/OooOOO0.java:697-730`（满圈）与 `OooOo0()`（收尾行，
 * `:288-340`），列顺序照 `LapsBean` 的声明顺序。
 *
 * 两个公式不能混用：满圈 `avgPace = duration / 60`（秒每公里的倒数，即 min/km），收尾残圈
 * `avgPace = duration * 1000 / (distance * 60)` —— 后者按**这一圈的实际里程**算，前者因为
 * `distance` 恒为 1000 而退化成同一个数。
 */
class AnalysisLapsTest {
    private val flag = 1_761_792_000_000L

    private fun point(index: Int, seconds: Long, totalDis: Double, altitude: Double) = RowPoint(
        index = index,
        timestampMillis = flag + seconds * 1_000L,
        totalTime = seconds,
        totalDis = totalDis,
        queueNum = 0,
        altitudeMeters = altitude,
    )

    /** 每 100 秒收口一行、每行 100 步，`endTime` 是绝对 epoch（官方 `StepsPerTenSec.endTime`）。 */
    private fun stepsHundredEvery(rows: Int) = (1..rows).map { second ->
        StepsPerTenSec(
            stepsNum = 100,
            beginTime = flag + (second - 1) * 100_000L,
            endTime = flag + second * 100_000L,
            flag = flag,
            id = second - 1,
            queueNum = 0,
            state = 0,
        )
    }

    @Test
    fun twoFullLapsThenTheClosingResidualRow() {
        val laps = AnalysisLaps.rowsOf(
            points = listOf(
                point(index = 0, seconds = 0L, totalDis = 0.0, altitude = 5.0),
                point(index = 1, seconds = 500L, totalDis = 1_000.0, altitude = 15.0),
                point(index = 2, seconds = 1_000L, totalDis = 2_000.0, altitude = 10.0),
                point(index = 3, seconds = 1_250L, totalDis = 2_500.0, altitude = 20.0),
            ),
            steps = stepsHundredEvery(12),
            flagMillis = flag,
        )

        assertEquals(3, laps.size)
        assertEquals(listOf(1L, 2L, 3L), laps.map { it.id })
        assertEquals(listOf(1, 2, 3), laps.map { it.lapIndex })
        assertEquals(listOf(true, true, false), laps.map { it.isFullLap })
        assertTrue("每行都带同一个 flag", laps.all { it.flag == flag })

        val first = laps[0]
        assertEquals(1_000.0, first.distance, 0.0)
        assertEquals(500L, first.duration)
        assertEquals(500L, first.cumulativeDuration)
        assertEquals(500, first.step)
        // 500 步 / 500 秒 = 60 步/分钟。
        assertEquals(60.0, first.avgCadence, 1e-9)
        // 满圈口径：duration / 60 = 8.3333 min/km。
        assertEquals(500.0 / 60.0, first.avgPace, 1e-9)
        // 100000 / step = 每步 200 cm。
        assertEquals(200.0, first.avgStride, 1e-9)
        assertEquals(15.0, first.endAltAbs, 0.0)
        assertEquals(10.0, first.endAltRel, 0.0)
        assertEquals(10.0, first.elevationGain, 0.0)

        // 第 2 圈全程下坡（15 → 10）：负增量不计，爬升 0。10 → 20 的那 10 m 属于残圈。
        val second = laps[1]
        assertEquals(10.0, second.endAltAbs, 0.0)
        assertEquals(5.0, second.endAltRel, 0.0)
        assertEquals(0.0, second.elevationGain, 0.0)

        // 收尾残圈按实际里程算配速：250 秒走了 500 m，仍是 8.3333 min/km。
        val closing = laps[2]
        assertEquals(500.0, closing.distance, 0.0)
        assertEquals(250L, closing.duration)
        assertEquals(1_250L, closing.cumulativeDuration)
        assertEquals(200, closing.step)
        assertEquals(48.0, closing.avgCadence, 1e-9)
        assertEquals(250.0 * 1_000.0 / (500.0 * 60.0), closing.avgPace, 1e-9)
        assertEquals(250.0, closing.avgStride, 1e-9)
        assertEquals(20.0, closing.endAltAbs, 0.0)
        assertEquals(15.0, closing.endAltRel, 0.0)
        assertEquals(10.0, closing.elevationGain, 0.0)
    }

    /**
     * 正好的整公里**也要**多写一行零：官方收尾无条件建行（`OooOo0()`），剩余 0 时
     * `distance` 0、`duration` 0、两个公式都因分母条件不成立留 0。
     */
    @Test
    fun anExactKilometreStillGetsAClosingRowOfZeros() {
        val laps = AnalysisLaps.rowsOf(
            points = listOf(
                point(index = 0, seconds = 0L, totalDis = 0.0, altitude = 0.0),
                point(index = 1, seconds = 500L, totalDis = 1_000.0, altitude = 0.0),
            ),
            steps = stepsHundredEvery(5),
            flagMillis = flag,
        )

        assertEquals(2, laps.size)
        val closing = laps[1]
        assertFalse(closing.isFullLap)
        assertEquals(0.0, closing.distance, 0.0)
        assertEquals(0L, closing.duration)
        assertEquals(0, closing.step)
        assertEquals(0.0, closing.avgCadence, 0.0)
        assertEquals(0.0, closing.avgPace, 0.0)
        assertEquals(0.0, closing.avgStride, 0.0)
        // `cumulativeDuration` 是最后一个点的跑步秒，不是整场的时长。
        assertEquals(500L, closing.cumulativeDuration)
    }

    /**
     * 收尾**只写一行**：最后一个点一次跨过两公里时，圈循环只在它身上结算一圈，剩下的 1 400 m
     * 只写成**一条满圈**（`distance` 1000、`isFullLap` true），零头与这一行一起丢掉，不会再补
     * 一条残圈（`OooOo0()`）。旧写法会补一条滿圈再补一条 400 m 的残圈，共 4 行。
     */
    @Test
    fun aClosingRowThatStillCoversAKilometreIsOneFullLapAndNoResidual() {
        val laps = AnalysisLaps.rowsOf(
            points = listOf(
                point(index = 0, seconds = 0L, totalDis = 0.0, altitude = 0.0),
                point(index = 1, seconds = 500L, totalDis = 1_000.0, altitude = 0.0),
                point(index = 2, seconds = 1_500L, totalDis = 3_400.0, altitude = 0.0),
            ),
            steps = stepsHundredEvery(15),
            flagMillis = flag,
        )

        assertEquals(3, laps.size)
        assertEquals(listOf(true, true, true), laps.map { it.isFullLap })
        val closing = laps[2]
        assertEquals(1_000.0, closing.distance, 0.0)
        // 这一圈没有跨任何时间：圈起点已被最后一个点推到 "1 500 s。
        assertEquals(0L, closing.duration)
        assertEquals(1_500L, closing.cumulativeDuration)
        assertEquals(0, closing.step)
        assertEquals(0.0, closing.avgPace, 0.0)
    }

    @Test
    fun noPointsMeansNoLaps() {
        assertTrue(AnalysisLaps.rowsOf(emptyList(), stepsHundredEvery(1), flag).isEmpty())
    }
}
