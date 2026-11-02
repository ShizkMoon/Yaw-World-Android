package com.campusrun.client.data.run.track

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分析分段号（官方 `queueNum`）的可证明口径。
 *
 * 规格见 `analysis/findings/2026-11-02-queue-num.md`：0 基，`timeInterval < 10` 不启用分段恒 0；
 * 官方换号由有效 GPS 点触发、与 10 秒边界异步，所以这里只要求「段数一致、换号处至多差一行」。
 * 三处（`step_freq_json`、`speed_json`、`run_data`）必须调用同一个 [analysisQueueNum]。
 */
class AnalysisQueueNumTest {
    private val startWall = 1_700_000_000_000L

    private fun sampler(timeIntervalSeconds: Int) = TenSecondSampler().apply {
        begin(
            runningElapsedMillis = 0L,
            wallMillis = startWall,
            stepsSoFar = 0L,
            distanceMeters = 0.0,
            flag = startWall,
            timeIntervalSeconds = timeIntervalSeconds,
        )
    }

    @Test
    fun tenSecondSegmentsAdvanceOneQueueNumPerBoundary() {
        assertEquals(0, analysisQueueNum(0, 10))
        assertEquals("0–9 跑步秒仍在第 0 段", 0, analysisQueueNum(9, 10))
        assertEquals("第 10 秒起进入第 1 段", 1, analysisQueueNum(10, 10))
        assertEquals(1, analysisQueueNum(19, 10))
        assertEquals(2, analysisQueueNum(20, 10))
        assertEquals(2, analysisQueueNum(29, 10))
        assertEquals(3, analysisQueueNum(30, 10))
    }

    @Test
    fun aTimeIntervalBelowTenSecondsDisablesSegmentation() {
        for (interval in listOf(0, 1, 5, 9, -3)) {
            for (seconds in listOf(0L, 10L, 120L, 3_600L)) {
                assertEquals(
                    "timeInterval=$interval 时官方没有分段插件，号必须恒 0",
                    0,
                    analysisQueueNum(seconds, interval),
                )
            }
        }
    }

    @Test
    fun aBelowTenRuleLeavesEveryTenSecondRowAtZero() {
        for (interval in listOf(0, 5)) {
            val sampler = sampler(timeIntervalSeconds = interval)
            repeat(3) { index ->
                val elapsed = (index + 1) * 10_000L
                sampler.onElapsed(elapsed, elapsed / 1_000, elapsed / 500.0, startWall + elapsed)
            }
            assertEquals(
                "timeInterval=$interval 时两个 10 秒数组的每一行都必须写 0",
                List(3) { 0 },
                sampler.rows().steps.map { it.queueNum },
            )
            assertSeriesAgree(sampler)
        }
    }

    @Test
    fun thirtySecondSegmentsKeepThreeTenSecondRowsOnTheSameNumber() {
        val sampler = sampler(timeIntervalSeconds = 30)

        sampler.onElapsed(10_000, 10, 20.0, startWall + 10_000)
        sampler.onElapsed(20_000, 20, 40.0, startWall + 20_000)
        sampler.onElapsed(30_000, 30, 60.0, startWall + 30_000)
        sampler.onElapsed(40_000, 40, 80.0, startWall + 40_000)

        assertEquals(
            "30 秒一段：前三行同段，第四行跨段",
            listOf(0, 0, 1, 1),
            sampler.rows().steps.map { it.queueNum },
        )
        assertSeriesAgree(sampler)
    }

    @Test
    fun bothTenSecondSeriesCarryTheSameQueueNum() {
        val sampler = sampler(timeIntervalSeconds = 10)
        repeat(5) { index ->
            val elapsed = (index + 1) * 10_000L
            sampler.onElapsed(elapsed, elapsed / 1_000, elapsed / 500.0, startWall + elapsed)
        }
        assertEquals(listOf(1, 2, 3, 4, 5), sampler.rows().steps.map { it.queueNum })
        assertSeriesAgree(sampler)
    }

    /**
     * 暂停只让墙钟变长，跑步秒不动：恢复后的第一行仍按跑步秒算号，不能被墙钟跨度推高。
     */
    @Test
    fun aPauseDoesNotAdvanceTheQueueNum() {
        val sampler = sampler(timeIntervalSeconds = 10)
        sampler.onElapsed(10_000, 12, 20.0, startWall + 10_000)
        // 跑步秒 15 秒时暂停，暂停期间墙钟过了 90 秒（不调用 onElapsed、不写行）。
        val resumedWall = startWall + 100_000
        sampler.onElapsed(20_000, 20, 31.0, resumedWall)

        assertEquals(
            "第二行结束于跑步秒 20，与墙钟 100 秒无关",
            listOf(1, 2),
            sampler.rows().steps.map { it.queueNum },
        )
        assertSeriesAgree(sampler)
    }

    /** 磁盘上接回来的旧行保留它落盘时的号；新行照常按跑步秒算，不受旧行影响。 */
    @Test
    fun restoredRowsKeepTheirStoredNumberAndNewRowsAreNumberedFromTheirOwnSeconds() {
        val restored = TenSecondRows(
            steps = listOf(
                StepsPerTenSec(stepsNum = 9, beginTime = startWall, endTime = startWall + 10_000, queueNum = 1),
            ),
            speeds = listOf(
                SpeedPerTenSec(distance = 14.0, beginTime = startWall, endTime = startWall + 10_000, queueNum = 1),
            ),
        )
        val sampler = TenSecondSampler()
        sampler.begin(
            runningElapsedMillis = 35_000,
            wallMillis = startWall + 500_000,
            stepsSoFar = 0L,
            distanceMeters = 0.0,
            flag = startWall,
            initialRows = restored,
            timeIntervalSeconds = 10,
        )
        sampler.onElapsed(40_000, 6, 8.0, startWall + 510_000)

        assertEquals(listOf(1, 4), sampler.rows().steps.map { it.queueNum })
        assertSeriesAgree(sampler)
    }

    @Test
    fun theQueueNumStillSerialisesUnderTheOfficialKey() {
        val gson = GsonBuilder().serializeSpecialFloatingPointValues().create()
        val steps = JsonParser.parseString(
            gson.toJson(StepsPerTenSec(stepsNum = 1, queueNum = 7)),
        ).asJsonObject
        val speed = JsonParser.parseString(
            gson.toJson(SpeedPerTenSec(distance = 1.0, queueNum = 7)),
        ).asJsonObject

        assertEquals(7, steps["queueNum"].asInt)
        assertEquals(7, speed["queueNum"].asInt)
    }

    private fun assertSeriesAgree(sampler: TenSecondSampler) {
        val rows = sampler.rows()
        assertTrue(rows.steps.size == rows.speeds.size)
        assertEquals(rows.steps.map { it.queueNum }, rows.speeds.map { it.queueNum })
    }
}
