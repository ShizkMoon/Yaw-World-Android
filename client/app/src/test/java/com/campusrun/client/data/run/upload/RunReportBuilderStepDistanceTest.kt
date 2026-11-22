package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 行 `stepDistance` 在**整条轨迹**上的取值：它必须是官方 `PluginableLocationManager.Oooo00O`
 * 的累计位移累加器（逐分支语义见 [StepDistanceTest]），而不是旧实现的「累计步数 × 0.7」。
 *
 * 本文件只钉住两件事：
 *
 * 1. 这一列的取值只由 `absHop` 与挂账供给，**普通跑步（每跳都在前进、没有伪步补偿）整列恒 0.0**
 *    —— 这是官方算法在同样输入下的结果，不是客户端缺陷；
 * 2. 新增这一列**没有**动 `totalDis` / `validDis` / `steps`：分摊仍然落在签名的总额上。
 *
 * 后者的金标是改动**之前**抓的（2026-11-02，`distanceMeters = 200.0`、`totalSteps = 200` 的
 * 三行轨迹：`totalDis` 0.0 / 100.0 / 200.0），不是本测试自己的算术。
 */
class RunReportBuilderStepDistanceTest {
    private val start = 1_761_792_000_000L

    /** 60 秒一跳、每跳约 50 m（≈19.98 min/km，稳稳落在官方配速门内）。 */
    private val forwardSamples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
        TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), start + 60_000, 4f),
        TrackSample(GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02), start + 120_000, 6f),
    )

    private fun input(
        samples: List<TrackSample>,
        distanceMeters: Double,
        totalSteps: Int,
        stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
        speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
    ) = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = start,
        stopMillis = samples.last().timestampMillis,
        runDurationMillis = samples.last().timestampMillis - start,
        samples = samples,
        distanceMeters = distanceMeters,
        totalSteps = totalSteps,
        selDistance = 1_500,
        policy = 1,
        stepsPerTenSec = stepsPerTenSec,
        speedPerTenSec = speedPerTenSec,
    )

    private fun rowsOf(samples: List<TrackSample>, distanceMeters: Double, totalSteps: Int = 200): JsonArray =
        JsonParser.parseString(
            JsonParser.parseString(
                RunReportBuilder.build(input(samples, distanceMeters, totalSteps), rrid = "0").locJson,
            ).asJsonObject.get("allLocJson").asString,
        ).asJsonArray

    private fun JsonArray.stepDistance(index: Int): Double =
        get(index).asJsonObject.get("stepDistance").asDouble

    /** 起跑行（`type = 5`）：官方 `RunStartViewModel.java:230-236` 写 0.0，这里也必须是 0.0。 */
    @Test
    fun theStartRowWritesAZeroStepDistance() {
        val rows = rowsOf(forwardSamples, distanceMeters = 200.0)

        assertEquals(TrackSample.TYPE_START, rows.get(0).asJsonObject.get("type").asInt)
        assertEquals(0.0, rows.stepDistance(0), 0.0)
    }

    /**
     * 普通跑步：每一跳都在前进（`hop > 0` ⇒ `absHop = 0`），挂账与侧向累加都是 0，所以
     * `stepDistance` **整列不增长**。这正是官方 `Oooo00O` 的结果，不是「没实现」。
     */
    @Test
    fun normalRunningNeverGrowsTheStepDistanceColumn() {
        val rows = rowsOf(forwardSamples, distanceMeters = 200.0)

        assertEquals(3, rows.size())
        assertEquals(listOf(0.0, 0.0, 0.0), rows.map { it.asJsonObject.get("stepDistance").asDouble })
        // 里程走的是另一列：`totalDis` 仍按分摊铺到签名总额。
        assertEquals(200.0, rows.last().asJsonObject.get("totalDis").asDouble, 1e-9)
    }

    /**
     * 200 m / 60 s 的跳变：点被收下、行 `type = 7`、距离不计（官方 `< 2.0` 分支）。那一跳的
     * `absHop` 也是 0（它是**前进**的跳变），所以 `stepDistance` 在跳变行与下一行都不增长。
     */
    @Test
    fun aTooFastJumpRowKeepsTheStepDistanceFlat() {
        val samples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
            TrackSample(GeoPoint(30.501_8, 114.4, CoordinateSystem.GCJ02), start + 60_000, 5f),
            TrackSample(GeoPoint(30.502_0, 114.4, CoordinateSystem.GCJ02), start + 120_000, 5f),
        )

        val rows = rowsOf(samples, distanceMeters = 200.0)

        assertEquals(TrackSample.TYPE_TOO_FAST, rows.get(1).asJsonObject.get("type").asInt)
        assertEquals(listOf(0.0, 0.0, 0.0), rows.map { it.asJsonObject.get("stepDistance").asDouble })
    }

    /**
     * 被拒行（`type = -1`）不调用 `Oooo00O`，所以它**原样重复**上一个有效行的值，既不加也不清零；
     * 下一个有效点仍从被拒点之前那个基线量起。
     *
     * 用的是 `RunReportRowFieldsInvarianceTest` 的同一份六行输入（那里 `stepDistance` 的金标还是
     * 旧的 373.1 / 746.9 / 1120.0）。
     */
    @Test
    fun aRejectedRowRepeatsTheAccumulatorOfTheLastAcceptedRow() {
        val samples = listOf(
            TrackSample(GeoPoint(30.5000, 114.4, CoordinateSystem.GCJ02), start, 5f, satellites = 12),
            TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), start + 60_000, Float.NaN, satellites = 9),
            TrackSample(
                GeoPoint(30.5018, 114.4, CoordinateSystem.GCJ02),
                start + 120_000,
                8f,
                rowType = TrackSample.TYPE_REJECTED,
            ),
            TrackSample(
                GeoPoint(30.5027, 114.4, CoordinateSystem.GCJ02),
                start + 180_000,
                7f,
                startsNewSegment = true,
                rowType = TrackSample.TYPE_RESUMED,
                satellites = 14,
            ),
            TrackSample(GeoPoint(30.5036, 114.4, CoordinateSystem.GCJ02), start + 240_000, 6f, satellites = 15),
            TrackSample(GeoPoint(30.5045, 114.4, CoordinateSystem.GCJ02), start + 300_000, 6f, satellites = 16),
        )

        val rows = rowsOf(samples, distanceMeters = 1_234.56, totalSteps = 1_600)

        assertEquals(TrackSample.TYPE_REJECTED, rows.get(2).asJsonObject.get("type").asInt)
        assertEquals(TrackSample.TYPE_RESUMED, rows.get(3).asJsonObject.get("type").asInt)
        assertEquals(
            "a rejected row repeats its predecessor, it never resets the accumulator",
            rows.stepDistance(1),
            rows.stepDistance(2),
            0.0,
        )
        // 恢复行（分支 B）加的是挂账（0），不是这一跳的距离。
        assertEquals(rows.stepDistance(1), rows.stepDistance(3), 0.0)
        // 这一整份输入也没有负 hop、没有伪步补偿 ⇒ 整列 0.0。
        assertEquals(List(rows.size()) { 0.0 }, rows.map { it.asJsonObject.get("stepDistance").asDouble })
    }

    /**
     * 回归（验收第 6 条）：新列**没有**动 `totalDis` / `validDis` / `steps` 的构造。金标是改动前
     * 抓的三行值，`distanceMeters = 200.0`、`totalSteps = 200`。
     */
    @Test
    fun theStepDistanceColumnLeavesTheSignedTotalsUntouched() {
        val report = RunReportBuilder.build(input(forwardSamples, 200.0, 200), rrid = "0")
        val rows = JsonParser.parseString(
            JsonParser.parseString(report.locJson).asJsonObject.get("allLocJson").asString,
        ).asJsonArray

        // `totalDis` / `validDis` 现在是未舍入的累计值（规格第 11 条）：第 2 行是
        // 100.0000000007，不是 100.0，所以逐个按容差比而不是比列表。
        val totals = rows.map { it.asJsonObject.get("totalDis").asDouble }
        val validDis = rows.map { it.asJsonObject.get("validDis").asDouble }
        assertEquals(0.0, totals[0], 0.0)
        assertEquals(100.0, totals[1], 1e-6)
        assertEquals(200.0, totals[2], 1e-6)
        assertEquals(totals, validDis)
        assertEquals(listOf(5, 0, 6), rows.map { it.asJsonObject.get("type").asInt })
        assertEquals("200", report.signFields["totalDis"])
        assertEquals("200", report.signFields["validDis"])
        assertEquals("200", report.signFields["totalSteps"])
        assertEquals(200.0, report.distanceMeters, 0.0)

        // 这一列不进签名，也不进信封。
        assertTrue("stepDistance must not be a signed field", "stepDistance" !in report.signFields)
    }
}
