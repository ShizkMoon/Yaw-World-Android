package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TenSecondSampler
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `run_data`（逐点行）的 `queueNum` 是**分析分段号**，不是行号。
 *
 * 官方逐点行写的是建点瞬间的分段号（`core/sport/PluginableLocationManager.java:219`）：同一段内
 * 所有点同号，`timeInterval` 秒推进一次。这里证明三件事：
 *
 * 1. `timeInterval = 10` 时，跑步秒 0–9 的点为 0、10–19 为 1、20–29 为 2 …；
 * 2. `timeInterval < 10` 时全 0（官方不启用分段）；
 * 3. `run_data` 与两个 10 秒数组（`step_freq_json` / `speed_json`）对同一组跑步秒给出**完全
 *    相同**的号 —— 三处调用同一个纯函数，物理上不可能分叉。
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

    /** The same run's 10-second rows, produced by the real sampler on the same running clock. */
    private fun tenSecondRows(timeIntervalSeconds: Int) = TenSecondSampler().apply {
        begin(0L, startWall, 0L, 0.0, startWall, timeIntervalSeconds = timeIntervalSeconds)
        repeat(4) { index ->
            val elapsed = (index + 1) * 10_000L
            onElapsed(elapsed, elapsed / 1_000, elapsed / 500.0, startWall + elapsed)
        }
    }.rows()

    private fun runDataQueueNums(
        timeIntervalSeconds: Int,
        runDurationMillis: Long = 40_000L,
    ): List<Int> {
        val report = RunReportBuilder.build(input(timeIntervalSeconds, runDurationMillis), rrid = "0")
        return JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }
            .map { it.asJsonObject.get("queueNum").asInt }
    }

    @Test
    fun rowQueueNumFollowsTheRunningClockNotTheRowIndex() {
        assertEquals(listOf(0, 1, 2, 3, 4), runDataQueueNums(timeIntervalSeconds = 10))
    }

    @Test
    fun aTimeIntervalBelowTenSecondsLeavesEveryRowAtZero() {
        assertEquals(List(5) { 0 }, runDataQueueNums(timeIntervalSeconds = 0))
        assertEquals(List(5) { 0 }, runDataQueueNums(timeIntervalSeconds = 5))
    }

    /**
     * 暂停不进号：墙钟跨度 40 秒，但跑步时钟只有 20 秒（中间暂停 20 秒），号最多到
     * `floor(20 / 10) = 2`，不能照墙钟走到 4。行内 `totalTime` 是暂停已扣除的口径。
     */
    @Test
    fun aPausedRowUsesTheRunClockNotTheWallClock() {
        val paused = runDataQueueNums(timeIntervalSeconds = 10, runDurationMillis = 20_000L)

        assertEquals(listOf(0, 0, 1, 1, 2), paused)
        assertEquals("没有任何一行按墙钟 40 秒换号", 2, paused.max())
    }

    @Test
    fun bothTenSecondSeriesAndRunDataAgreeForTheSameRunningSeconds() {
        val rows = tenSecondRows(timeIntervalSeconds = 10)
        assertEquals(
            "两个 10 秒数组逐行同号",
            rows.steps.map { it.queueNum },
            rows.speeds.map { it.queueNum },
        )
        // run_data 的第 0 行是起跑行（跑步秒 0，号 0）；10 秒数组的第一行结束于跑步秒 10。
        assertEquals(
            "run_data 与 10 秒数组对同一跑步秒给出相同的号",
            rows.steps.map { it.queueNum },
            runDataQueueNums(timeIntervalSeconds = 10).drop(1),
        )
    }
}
