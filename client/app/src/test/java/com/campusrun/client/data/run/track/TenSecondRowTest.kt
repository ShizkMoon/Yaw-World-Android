package com.campusrun.client.data.run.track

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 10 秒采样时间轴：触发点、快照差值、暂停断档，以及两个实体序列化后的 JSON 键。
 *
 * 规格来自 `core/sport/plugin/OooOo00.java:39-56`（每 10 个跑步秒一行）与
 * `oo00oO/OooOO0O.java:228-272`（行内是两次快照的差，不是累计值）。
 */
class TenSecondRowTest {
    /** 起跑墙钟，用作 `flag` 与跑步秒 0 的墙钟。 */
    private val startWall = 1_700_000_000_000L

    private fun sampler() = TenSecondSampler().apply {
        begin(
            runningElapsedMillis = 0L,
            wallMillis = startWall,
            stepsSoFar = 0L,
            distanceMeters = 0.0,
            flag = startWall,
        )
    }

    @Test
    fun aRunShorterThanTenRunningSecondsWritesNoRows() {
        val sampler = sampler()

        assertFalse(sampler.onElapsed(9_999, 15, 25.0, startWall + 9_999))
        assertTrue(sampler.rows().steps.isEmpty())
        assertTrue(sampler.rows().speeds.isEmpty())
    }

    @Test
    fun theTenthRunningSecondClosesExactlyOneWindow() {
        val sampler = sampler()

        assertTrue(sampler.onElapsed(10_000, 15, 25.0, startWall + 10_000))

        val steps = sampler.rows().steps.single()
        val speed = sampler.rows().speeds.single()
        assertEquals(15, steps.stepsNum)
        assertEquals(startWall, steps.beginTime)
        assertEquals(startWall + 10_000, steps.endTime)
        assertEquals(startWall, steps.flag)
        assertEquals(25.0, speed.distance, 0.0)
        assertEquals(steps.beginTime, speed.beginTime)
        assertEquals(steps.endTime, speed.endTime)
        assertEquals(startWall, speed.flag)
    }

    @Test
    fun eachRowCarriesTheWindowsDeltaNotTheRunningTotal() {
        val sampler = sampler()

        sampler.onElapsed(10_000, stepsSoFar = 15, distanceMeters = 25.0, nowWallMillis = startWall + 10_000)
        sampler.onElapsed(20_000, stepsSoFar = 33, distanceMeters = 64.5, nowWallMillis = startWall + 20_000)

        val rows = sampler.rows()
        assertEquals(listOf(15, 18), rows.steps.map { it.stepsNum })
        assertEquals(listOf(25.0, 39.5), rows.speeds.map { it.distance })
        assertEquals(
            "第二行的 beginTime 必须是上一行的 endTime",
            rows.steps[0].endTime,
            rows.steps[1].beginTime,
        )
    }

    @Test
    fun theFirstTickAtOrAfterTheBoundaryClosesTheWindow() {
        val sampler = sampler()

        // ticker 仍是 1 秒一拍（跑步时钟，与 GPS 采样间隔无关），计时器被唤醒得晚一点时在
        // 10.5 秒结算，时间戳用触发瞬间的墙钟。
        assertTrue(sampler.onElapsed(10_500, 10, 15.0, startWall + 10_500))
        assertEquals(startWall + 10_500, sampler.rows().steps.single().endTime)
        // 下一边界仍是 20 秒点，而不是 10.5 秒再往后 10 秒。
        assertFalse(sampler.onElapsed(15_000, 12, 18.0, startWall + 15_000))
        assertTrue(sampler.onElapsed(20_000, 14, 21.0, startWall + 20_000))
        assertEquals(2, sampler.rows().steps.size)
        assertEquals(startWall + 10_500, sampler.rows().steps[1].beginTime)
    }

    /**
     * 暂停期间跑步计时不动，也不该写行；恢复后计时从暂停前的累计值继续，前一窗口剩下的零头
     * 并入恢复后的第一行。官方 `this.OooO0oO`（下一行的 beginTime）只在写行时更新，所以暂停后
     * 第一行的 beginTime 仍停在暂停前最后一次写行的时刻，两行之间的墙钟差把整段暂停包了进去。
     */
    @Test
    fun aPauseWritesNothingAndTheLeftoverJoinsTheResumedRow() {
        val sampler = sampler()
        sampler.onElapsed(10_000, stepsSoFar = 12, distanceMeters = 20.0, nowWallMillis = startWall + 10_000)

        // 跑到 15 秒暂停：计时停在 15 秒，下一边界（20 秒）还没到，暂停期间没有调用。
        assertFalse(sampler.onElapsed(15_000, stepsSoFar = 18, distanceMeters = 29.0, nowWallMillis = startWall + 15_000))
        assertEquals(1, sampler.rows().steps.size)

        // 恢复跑步 90 秒后，累计跑步秒来到 20 秒：结算一行。
        val resumedWall = startWall + 100_000
        assertTrue(sampler.onElapsed(20_000, stepsSoFar = 20, distanceMeters = 31.0, nowWallMillis = resumedWall))

        val rows = sampler.rows()
        assertEquals(2, rows.steps.size)
        val resumed = rows.steps[1]
        assertEquals("10..15 的零头 + 恢复后的 5 秒都算进这一行", 8, resumed.stepsNum)
        assertEquals(11.0, rows.speeds[1].distance, 0.0)
        assertEquals(
            "beginTime 停在暂停前最后一次写行的时刻（官方 beginTime = 上次 now）",
            startWall + 10_000,
            resumed.beginTime,
        )
        assertEquals(resumedWall, resumed.endTime)
    }

    /**
     * 进程被冻结后计时一次越过多个 10 秒点：只结算一行（这段时间传感器也没有读数，补行只会
     * 伪造增量），随后边界顺延到下一个 10 秒点。
     */
    @Test
    fun aFrozenClockJumpingSeveralBoundariesWritesOnlyOneRow() {
        val sampler = sampler()

        assertTrue(sampler.onElapsed(35_000, 40, 60.0, startWall + 35_000))
        assertEquals(1, sampler.rows().steps.size)
        assertFalse(sampler.onElapsed(39_000, 45, 66.0, startWall + 39_000))
        assertTrue(sampler.onElapsed(40_000, 46, 68.0, startWall + 40_000))
        assertEquals(2, sampler.rows().steps.size)
        assertEquals(6, sampler.rows().steps[1].stepsNum)
    }

    @Test
    fun restoredRowsAreKeptAndTheWindowRestartsFromTheRestorePoint() {
        val restored = TenSecondRows(
            steps = listOf(StepsPerTenSec(stepsNum = 9, beginTime = startWall, endTime = startWall + 10_000, flag = startWall)),
            speeds = listOf(SpeedPerTenSec(distance = 14.0, beginTime = startWall, endTime = startWall + 10_000, flag = startWall)),
        )
        val sampler = TenSecondSampler()
        sampler.begin(
            runningElapsedMillis = 30_000,
            wallMillis = startWall + 500_000,
            stepsSoFar = 0L,
            distanceMeters = 0.0,
            flag = startWall,
            initialRows = restored,
        )

        assertFalse(sampler.onElapsed(39_999, 5, 7.0, startWall + 509_999))
        assertTrue(sampler.onElapsed(40_000, 6, 8.0, startWall + 510_000))

        val rows = sampler.rows()
        assertEquals(2, rows.steps.size)
        assertEquals("恢复前落盘的行原样保留", 9, rows.steps[0].stepsNum)
        assertEquals(startWall + 500_000, rows.steps[1].beginTime)
        assertEquals(6, rows.steps[1].stepsNum)
    }

    @Test
    fun bothSeriesUseTheOfficialJsonKeys() {
        val gson = GsonBuilder().serializeSpecialFloatingPointValues().create()

        val steps = JsonParser.parseString(
            gson.toJson(StepsPerTenSec(stepsNum = 1, beginTime = 2L, endTime = 3L, flag = 4L)),
        ).asJsonObject
        assertEquals(
            setOf(
                "stepsNum", "beginTime", "endTime", "flag",
                "maxDiff", "minDiff", "avgDiff", "state", "queueNum", "id",
            ),
            steps.keySet(),
        )
        assertEquals(0f, steps["maxDiff"].asFloat, 0f)
        assertEquals(1_000f, steps["minDiff"].asFloat, 0f)
        assertEquals(0f, steps["avgDiff"].asFloat, 0f)
        assertEquals(0, steps["state"].asInt)

        val speed = JsonParser.parseString(
            gson.toJson(SpeedPerTenSec(distance = 12.5, beginTime = 2L, endTime = 3L, flag = 4L)),
        ).asJsonObject
        assertEquals(
            setOf("distance", "beginTime", "endTime", "flag", "state", "queueNum", "id"),
            speed.keySet(),
        )
        assertEquals(12.5, speed["distance"].asDouble, 0.0)
        assertEquals(0, speed["state"].asInt)
    }
}
