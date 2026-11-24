package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.RowPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TenSecondRows
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.analysisQueueNum
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `run_data`（逐点行）的 `queueNum` 是**分析分段号**，不是行号。
 *
 * 官方逐点行写的是建点瞬间的分段号（`core/sport/PluginableLocationManager.java:219`）：同一段内
 * 所有点同号，`timeInterval` 秒推进一次。这里证明三件事：
 *
 * 1. 换号行保留**旧**号：官方先建行再 `this.Oooo0++`（`core/sport/OooOOO.java:443-444`），
 *    所以跑步秒 0 / 10 / 20 / 30 / 40 的五行为 `[0, 0, 1, 2, 3]`，不是 `floor(秒/10)`；
 * 2. `timeInterval < 10` 时全 0（官方不启用分段）；
 * 3. 10 秒数组的行在换号行**之后**建，读到的已经是 `+1` 的号，因此第一行（结束于跑步秒 10）
 *    是 1 —— 与 `run_data.drop(1)` 恒差一行，这是官方两处建行时机的差，不是分叉。上传时 core
 *    会把发出去的号换成从 `run_data` 行读回的同一个值（`core/src/report/series.rs` 的
 *    `queue_num_at`），最后一条用例钉的是这一层。
 */
class RunDataQueueNumTest {
    private val startWall = 1_761_792_000_000L

    /** 五个点，跑步秒 0 / 10 / 20 / 30 / 40，赤道附近每 10 秒约 111 m 的直线。 */
    private val samples = (0..4).map { index ->
        TrackSample(
            GeoPoint(30.5 + index * 0.001, 114.4, CoordinateSystem.GCJ02),
            startWall + index * 10_000L,
            5f,
            satellites = 12,
        )
    }

    private fun input(timeIntervalSeconds: Int, runDurationMillis: Long = 40_000L) = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = startWall,
        stopMillis = startWall + 40_000L,
        runDurationMillis = runDurationMillis,
        samples = samples,
        distanceMeters = 444.0,
        totalSteps = 60,
        selDistance = 1_500,
        policy = 1,
        timeIntervalSeconds = timeIntervalSeconds,
        stepsPerTenSec = tenSecondRows(timeIntervalSeconds).steps,
        speedPerTenSec = tenSecondRows(timeIntervalSeconds).speeds,
    )

    /**
     * 同一跑的 10 秒行：四个窗口，每个窗口 10 步、20 m，结束于跑步秒 10/20/30/40。
     *
     * 窗口怎么切、行结束时按哪个跑步秒打号都在判定引擎里（`core/src/collect/sampler.rs`），
     * 这里按引擎的出口形状直接摆出行，测的是上传层怎么读它们。
     */
    private fun tenSecondRows(timeIntervalSeconds: Int): TenSecondRows {
        fun windowEnd(index: Int): Long = index * 10_000L
        return TenSecondRows(
            steps = (1..4).map { index ->
                StepsPerTenSec(
                    beginTime = startWall + windowEnd(index) - 10_000L,
                    endTime = startWall + windowEnd(index),
                    flag = startWall,
                    id = index,
                    queueNum = analysisQueueNum(windowEnd(index) / 1_000, timeIntervalSeconds),
                    stepsNum = 10,
                )
            },
            speeds = (1..4).map { index ->
                SpeedPerTenSec(
                    beginTime = startWall + windowEnd(index) - 10_000L,
                    distance = 20.0,
                    endTime = startWall + windowEnd(index),
                    flag = startWall,
                    id = index,
                    queueNum = analysisQueueNum(windowEnd(index) / 1_000, timeIntervalSeconds),
                )
            },
        )
    }

    private fun runDataQueueNums(
        timeIntervalSeconds: Int,
        runDurationMillis: Long = 40_000L,
    ): List<Int> {
        val report = RunReportBuilder.build(input(timeIntervalSeconds, runDurationMillis), rrid = "0")!!
        return JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }
            .map { it.asJsonObject.get("queueNum").asInt }
    }

    @Test
    fun theRowThatCrossesASegmentBoundaryKeepsTheOldNumber() {
        assertEquals(listOf(0, 0, 1, 2, 3), runDataQueueNums(timeIntervalSeconds = 10))
    }

    @Test
    fun aTimeIntervalBelowTenSecondsLeavesEveryRowAtZero() {
        assertEquals(List(5) { 0 }, runDataQueueNums(timeIntervalSeconds = 0))
        assertEquals(List(5) { 0 }, runDataQueueNums(timeIntervalSeconds = 5))
    }

    /**
     * 暂停不进号：墙钟跨度 40 秒，但跑步时钟只有 20 秒（中间暂停 20 秒），只在跑步秒 10 和 20
     * 各换一次号，最后一行的号是 1，不能照墙钟走到 3。行内 `totalTime` 是暂停已扣除的口径。
     */
    @Test
    fun aPausedRowUsesTheRunClockNotTheWallClock() {
        val paused = runDataQueueNums(timeIntervalSeconds = 10, runDurationMillis = 20_000L)

        assertEquals(listOf(0, 0, 0, 1, 1), paused)
        assertEquals("没有任何一行按墙钟 40 秒换号", 1, paused.max())
    }

    @Test
    fun bothTenSecondSeriesAndRunDataAgreeForTheSameRunningSeconds() {
        val rows = tenSecondRows(timeIntervalSeconds = 10)
        assertEquals(
            "两个 10 秒数组逐行同号",
            rows.steps.map { it.queueNum },
            rows.speeds.map { it.queueNum },
        )
        // run_data 的换号行（跑步秒 10）仍是 0，随后 `Oooo0++`；10 秒数组的第一行结束于同一秒，
        // 建行时读到的已是 1。两者恒差这一行，正是官方两处建行时机的差。
        assertEquals(
            "10 秒数组第一行比同秒的 run_data 行大一号",
            rows.steps.map { it.queueNum },
            runDataQueueNums(timeIntervalSeconds = 10).drop(1).map { it + 1 },
        )
    }

    /**
     * 发出去的 10 秒行取的是**写下那一刻**的分段号游标（`core/sport/OooOOO.java:669` 的末参
     * `this.Oooo0O0`），不是 `floor(跑步秒 / 间隔)`。游标只在换号行写完之后才 +1（`core/sport/OooOOO.java:443-444`），
     * 所以 10 秒行读到的是换号行**之后**的号。
     *
     * 7 秒一个点的轨迹里换号发生在 14 s 和 28 s，两条口径在每一行上都不同（旧口径 [1,2,3,4]），
     * 这条用例能分辨两种实现。
     */
    @Test
    fun tenSecondRowsReadTheSegmentCounterOfTheMomentTheyAreWritten() {
        val seconds = listOf(0L, 7L, 14L, 21L, 28L, 35L)
        val queueNums = listOf(0, 0, 0, 1, 1, 2)
        val points = seconds.mapIndexed { index, second ->
            RowPoint(
                index = index,
                timestampMillis = startWall + second * 1_000L,
                totalTime = second,
                totalDis = second * 2.5,
                queueNum = queueNums[index],
                altitudeMeters = 0.0,
            )
        }
        // core 的窗口行号从 `run_data` 自己的行读回，所以样本必须真的在 input 里——与手摆的
        // `points` 同一组时间戳。跑步钟无暂停（runDuration = 墙钟跨度 35 s），每行的
        // `totalTime` 就是墙钟秒，`SegmentClock` 在同一组秒上推出同 `queueNums` 的号。
        val runSamples = seconds.mapIndexed { index, second ->
            TrackSample(
                GeoPoint(30.5 + index * 0.000_157, 114.4, CoordinateSystem.GCJ02),
                startWall + second * 1_000L,
                5f,
                satellites = 12,
            )
        }
        val input = RunReportInput(
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            uid = 123456,
            unid = 3001,
            startMillis = startWall,
            stopMillis = startWall + 35_000L,
            runDurationMillis = 35_000L,
            samples = runSamples,
            distanceMeters = 100.0,
            totalSteps = 80,
            selDistance = 1_500,
            policy = 1,
            timeIntervalSeconds = 10,
            stepsPerTenSec = (1..4).map { window ->
                StepsPerTenSec(
                    stepsNum = 20,
                    beginTime = startWall + (window - 1) * 10_000L,
                    endTime = startWall + window * 10_000L,
                    flag = startWall,
                    id = window,
                )
            },
            speedPerTenSec = (1..4).map { window ->
                SpeedPerTenSec(
                    distance = 20.0,
                    beginTime = startWall + (window - 1) * 10_000L,
                    endTime = startWall + window * 10_000L,
                    flag = startWall,
                    id = window,
                )
            },
        )

        // `tenSecondRowsOf` 在 core 里了：发出去的 `step_freq_json` 的号就是这里断言的形状。
        val report = RunReportBuilder.build(input, rrid = "0")!!
        val envelope = JsonParser.parseString(report.envelopeJson).asJsonObject
        val plain = envelope.get("step_freq_json").asString
            .let { java.util.Base64.getDecoder().decode(it) }
            .let { java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(it)).use { g ->
                g.readBytes().toString(Charsets.UTF_8)
            } }
        val rows = JsonParser.parseString(plain).asJsonArray

        assertEquals(listOf(0, 1, 2, 2), rows.map { it.asJsonObject.get("queueNum").asInt })
    }
}
