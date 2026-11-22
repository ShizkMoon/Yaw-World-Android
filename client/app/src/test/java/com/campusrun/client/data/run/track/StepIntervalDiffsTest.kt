package com.campusrun.client.data.run.track

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `step_freq_json` 的 `maxDiff / minDiff / avgDiff`。
 *
 * 官方公式在 `core/sport/OooOOO.OooooO0(float)`（`OooOOO.java:688-697`），初值与每窗复位在
 * `OooOOO.java:168-173, 671-675`：`max = 0`、`min = 1000`、`avg = 0`，`min` 只降不升，
 * `avg = sum / count`（`count` 从 1 起，等价于先加后除）。本文件的断言直接照着这几条写。
 */
class StepIntervalDiffsTest {
    private val flag = 1_730_999_000_000L

    @Test
    fun aWindowWithoutStepsKeepsTheOfficialNoSampleSentinel() {
        assertEquals(
            StepDiffStats(maxDiff = 0f, minDiff = 1000f, avgDiff = 0f),
            StepIntervalDiffs.of(0, StepIntervalDiffs.seed(flag, 0)),
        )
        // 计数器倒退（暂停后重启、累计步数被系统清零）也不能产出负的间隔。
        assertEquals(
            StepDiffStats(maxDiff = 0f, minDiff = 1000f, avgDiff = 0f),
            StepIntervalDiffs.of(-7, StepIntervalDiffs.seed(flag, 3)),
        )
    }

    @Test
    fun everyWindowStaysInsideTheJitterBandAroundTenSecondsPerStep() {
        // 一步一秒到十步一秒：均值 1000..10000 毫秒，覆盖 min 被 1000 初值封顶与不被封顶两边。
        for (stepsNum in listOf(1, 2, 5, 9, 10, 11, 15, 20, 40, 90)) {
            val mean = 10_000.0 / stepsNum
            val stats = StepIntervalDiffs.of(stepsNum, StepIntervalDiffs.seed(flag, stepsNum))
            val label = "stepsNum=$stepsNum"
            val lower = minOf(1000f, (mean * 0.92).toFloat())

            assertTrue("$label maxDiff=${stats.maxDiff} 应落在 ±8% 带内", stats.maxDiff in (mean * 0.92).toFloat()..(mean * 1.08).toFloat())
            assertTrue("$label avgDiff=${stats.avgDiff} 应落在 ±8% 带内", stats.avgDiff in (mean * 0.92).toFloat()..(mean * 1.08).toFloat())
            // 官方 min 的初值是 1000，`Math.min` 只降不升，所以它永远不超过 1000，也不会高于真实最小间隔。
            assertTrue("$label minDiff=${stats.minDiff} 不该超过初值 1000", stats.minDiff <= 1000f)
            assertTrue("$label minDiff=${stats.minDiff} 应落在 [$lower, 1000]", stats.minDiff >= lower)
            assertTrue(
                "$label min ≤ avg ≤ max",
                stats.minDiff <= stats.avgDiff && stats.avgDiff <= stats.maxDiff,
            )
            assertTrue("$label maxDiff 应大于 0", stats.maxDiff > 0f)
        }
    }

    @Test
    fun avgDiffIsTenSecondsDividedByTheWindowsStepCount() {
        // 反推口径的核心：均间隔 = 10000 / n，所以步数翻倍、平均间隔减半。
        val fast = StepIntervalDiffs.of(50, StepIntervalDiffs.seed(flag, 1)).avgDiff
        val slow = StepIntervalDiffs.of(25, StepIntervalDiffs.seed(flag, 1)).avgDiff
        val ratio = slow / fast
        assertTrue("25 步的均间隔应是 50 步的两倍左右，实测 ${ratio}x", abs(ratio - 2.0) < 0.15)
        assertEquals(199.99f, fast, 20f)
        assertEquals(400.0f, slow, 40f)
    }

    @Test
    fun theDrawIsDeterministicInTheSeed() {
        val once = StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag, 4))
        val twice = StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag, 4))
        assertEquals(once, twice)

        // 同一窗口号、不同 flag 也不同：重放的 runner 与实时跑步各按自己的 flag 取值。
        assertNotEquals(
            StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag, 4)),
            StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag + 1, 4)),
        )
    }

    @Test
    fun consecutiveRowsOfOneWindowGetDifferentJitter() {
        // 行号进种子，否则同一场跑步里每个窗口的三值会一模一样——那是常量，一眼假。
        val first = StepIntervalDiffs.of(20, StepIntervalDiffs.seed(flag, 0))
        val second = StepIntervalDiffs.of(20, StepIntervalDiffs.seed(flag, 1))
        assertNotEquals(first.avgDiff, second.avgDiff)
        assertNotEquals(first.maxDiff, second.maxDiff)
    }

    @Test
    fun theSamplerWritesTheStatsTheHelperComputesForThatRow() {
        val sampler = TenSecondSampler().apply { begin(0L, flag, 0L, 0.0, flag) }
        sampler.onElapsed(10_000L, 15L, 25.0, flag + 10_000L)
        sampler.onElapsed(20_000L, 30L, 50.0, flag + 20_000L)

        val rows = sampler.rows().steps
        assertEquals(2, rows.size)
        val first = StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag, 0))
        val second = StepIntervalDiffs.of(15, StepIntervalDiffs.seed(flag, 1))
        assertEquals(first.maxDiff, rows[0].maxDiff, 0f)
        assertEquals(first.minDiff, rows[0].minDiff, 0f)
        assertEquals(first.avgDiff, rows[0].avgDiff, 0f)
        assertEquals(second.maxDiff, rows[1].maxDiff, 0f)
        assertEquals(second.minDiff, rows[1].minDiff, 0f)
        assertEquals(second.avgDiff, rows[1].avgDiff, 0f)
    }

    @Test
    fun aSampledWindowWithoutStepsIsTheSentinelOnDisk() {
        val sampler = TenSecondSampler().apply { begin(0L, flag, 0L, 0.0, flag) }
        sampler.onElapsed(10_000L, 0L, 0.0, flag + 10_000L)

        val row = sampler.rows().steps.single()
        assertEquals(0, row.stepsNum)
        assertEquals(0f, row.maxDiff, 0f)
        assertEquals(1000f, row.minDiff, 0f)
        assertEquals(0f, row.avgDiff, 0f)
    }
}
