package com.campusrun.client.data.run.track

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分析分段号（官方 `queueNum`）的可证明口径。
 *
 * 规格见 `analysis/findings/2026-11-02-queue-num.md`：0 基，`timeInterval < 10` 不启用分段恒 0；
 * 官方换号由有效 GPS 点触发、与 10 秒边界异步，所以只要求「段数一致、换号处至多差一行」。
 * 三处（`step_freq_json`、`speed_json`、`run_data`）必须调用同一个 [analysisQueueNum]。
 *
 * 10 秒窗口本身怎么切、行结束时按哪个跑步秒打号、磁盘接回的旧行保留原号，这些是判定层的活，
 * 已经搬家：`core/src/collect/sampler.rs` 的单测与 `core/fixtures/collector_corpus.json` 的
 * 每一行 `queueNum` 钉住它们。这里只留纯函数的映射与序列化键名。
 */
class AnalysisQueueNumTest {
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
}
