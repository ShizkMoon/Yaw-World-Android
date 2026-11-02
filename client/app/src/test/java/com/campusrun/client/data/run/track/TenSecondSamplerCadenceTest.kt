package com.campusrun.client.data.run.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样间隔与 10 秒行的关系：官方高德的 GPS 是 5 秒一个点（`setInterval(5000L)`），
 * `step_freq_json` / `speed_json` 却是 10 个**跑步秒**一行。
 *
 * 本文件用 5 秒一个 fix 的 fixture 证明两件事：
 *
 * 1. 窗口闭合读的是跑步计时（ticker 的 `RunSessionController.tickIntervalMillis`，1 秒一拍），
 *    不是 GPS 回调次数——5 秒粒度下仍是每 10 跑步秒**恰好一行**；
 * 2. 同一段跑步时间，fix 是 1 秒还是 5 秒，产出的行**逐字段相同**——[TenSecondSampler] 只做
 *    「两次累计快照之差」，与中间夹了几个 fix 无关。
 *
 * 这不是数值上的巧合：`TenSecondSampler.onElapsed` 的参数只有跑步秒和两个**累计值**
 * （`TenSecondRow.kt:146-180`），代码里根本不存在 fix 计数或按 fix 数等分的分支。
 */
class TenSecondSamplerCadenceTest {
    private val startWall = 1_700_000_000_000L

    @Test
    fun aFiveSecondFixCadenceStillWritesOneRowPerTenRunningSeconds() {
        val sampler = TenSecondSampler().apply {
            begin(0L, startWall, 0L, 0.0, startWall)
        }

        // 5 秒一个 fix 的累计快照：(跑步秒, 累计步数, 累计距离)。5 秒点只累积，不写行。
        val fixes = listOf(
            Triple(5_000L, 7L, 12.5),
            Triple(10_000L, 15L, 25.0),
            Triple(15_000L, 22L, 37.0),
            Triple(20_000L, 30L, 50.0),
        )
        val wrote = fixes.map { (elapsed, steps, distance) ->
            // 1 秒 ticker 恰好在同一跑步秒上拍的这一刻。
            sampler.onElapsed(elapsed, steps, distance, startWall + elapsed)
        }

        assertEquals("5 秒点不写行，10 与 20 秒点各写一行", listOf(false, true, false, true), wrote)
        val rows = sampler.rows()
        assertEquals(2, rows.steps.size)
        assertEquals(2, rows.speeds.size)
        assertEquals("第一行是 0..10 秒的步数增量", 15, rows.steps[0].stepsNum)
        assertEquals("第二行是 10..20 秒的步数增量", 15, rows.steps[1].stepsNum)
        assertEquals(listOf(25.0, 25.0), rows.speeds.map { it.distance })
        assertEquals(
            listOf(startWall, startWall + 10_000, startWall + 20_000),
            listOf(rows.steps[0].beginTime, rows.steps[0].endTime, rows.steps[1].endTime),
        )
    }

    /**
     * 整场 60 跑步秒、每 2 秒走一步频率固定的人：1 秒与 5 秒 fix 粒度产出的行必须逐字段相等。
     * 若哪天有人在采样器里按「每 N 个 fix」之类的方式累计，这条会立刻红。
     */
    @Test
    fun theRowSeriesIsIdenticalAtOneAndFiveSecondFixCadences() {
        fun run(cadenceMillis: Long): TenSecondRows {
            val sampler = TenSecondSampler().apply {
                begin(0L, startWall, 0L, 0.0, startWall)
            }
            // 累计值只由跑步秒决定：1.5 步/秒、2.5 m/s。
            var elapsed = cadenceMillis
            while (elapsed <= 60_000L) {
                sampler.onElapsed(
                    elapsed,
                    (elapsed / 1_000.0 * 1.5).toLong(),
                    elapsed / 1_000.0 * 2.5,
                    startWall + elapsed,
                )
                elapsed += cadenceMillis
            }
            return sampler.rows()
        }

        val atOneSecond = run(1_000L)
        val atFiveSeconds = run(5_000L)

        assertEquals(atOneSecond, atFiveSeconds)
        assertEquals(6, atOneSecond.steps.size)
        assertEquals(6, atOneSecond.speeds.size)
    }
}
