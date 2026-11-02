package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PluginableLocationManager.Oooo00O`（`java:152-211`）的四个互斥分支，逐条对着字节码
 * `313ae8-313d24` 写；对账与证据见 `analysis/findings/2026-11-02-step-distance.md`。
 *
 * 关键语义（与本测试的断言一一对应）：
 *
 * - `hop = d − sideAccum − pending`（`:156`，减的是**侧向累加**，不是 `totalDis`）；
 * - `absHop` 只在 `hop < 0` 时取正值（`:157`），所以正常前进（`hop > 0`）对 `stepDistance`
 *   的增量是 **0**；
 * - 分支 A/B/C 提前返回，不累加官方 `totalDis`；只有 D/E 落到 `:209`；
 * - `pending`（挂账）、`sideAccum` 与基线在每个**有效点**收尾时清零/更新（`:510-512`），
 *   被拒点不调用 `Oooo00O`，所以它们都不动。
 */
class StepDistanceTest {
    private val origin = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02)

    /** 正北 [metres] 米处的点（本测试只关心两个点之间的真实球面距离）。 */
    private fun north(metres: Double): GeoPoint =
        GeoPoint(30.5 + metres / 111_320.0, 114.4, CoordinateSystem.GCJ02)

    private fun distance(from: GeoPoint, to: GeoPoint) = GeoMath.distanceMeters(from, to)

    /** 起跑行：官方还没有基线（`RunStartViewModel.java:230-236` 的 `type = 5` 行是 0.0）。 */
    @Test
    fun theStartRowEstablishesTheBaselineWithAZeroStepDistance() {
        val state = StepDistanceState()

        val type = StepDistance.advance(state, origin, paceMinPerKm = 0.0)

        assertEquals(0.0, state.stepDistance, 0.0)
        assertEquals(0.0, state.totalDis, 0.0)
        assertEquals(0, type)
        assertSame(origin, state.lastAccepted)
    }

    /**
     * 分支 E（`:196-208`，配速正常）：`stepDistance += absHop`，而正常前进 `hop > 0` ⇒ `absHop = 0`。
     * 正向里程只进官方 `totalDis`（`:209`）。
     */
    @Test
    fun aForwardHopGrowsTotalDisButNeverStepDistance() {
        val state = StepDistanceState()
        val second = north(41.67)
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)

        val type = StepDistance.advance(state, second, paceMinPerKm = 5.0)

        val hop = distance(origin, second)
        assertEquals(0, type)
        assertEquals("a forward hop is a positive hop: absHop is 0", 0.0, state.stepDistance, 0.0)
        assertEquals(hop, state.totalDis, 1e-9)
        assertTrue(hop in 41.0..42.5)

        // 再来一跳也一样：正常跑步整场该列不增长，这不是缺陷，是 `absHop` 的定义。
        StepDistance.advance(state, north(61.67), paceMinPerKm = 5.0)
        assertEquals(0.0, state.stepDistance, 0.0)
    }

    /**
     * 分支 D（`:192-195`，配速 `< 2.0` 或算不出）：`stepDistance += 挂账`、`hop = 0`、
     * `type = 7`。这是挂账并入 `stepDistance` 的两条路径之一，值**原样**写入（`double`，不取整）。
     *
     * 挂账取 41.67 是官方恢复时的真实形态：`OooOo0O()` 把
     * `last.totalDis − prev.totalDis`（`:470`）记成挂账，那是实测米数，天然带小数。
     */
    @Test
    fun aTooFastHopAddsTheWholePendingUnrounded() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.pending = 41.67

        val type = StepDistance.advance(state, north(200.0), paceMinPerKm = 0.42)

        assertEquals("branch D returns 7", 7, type)
        assertEquals("pending is copied verbatim, never rounded", 41.67, state.stepDistance, 0.0)
        assertEquals("branch D forces hop to 0, so totalDis does not grow", 0.0, state.totalDis, 0.0)
    }

    /**
     * 分支 E 的 `hop < 0` 形态：挂账比这一跳还大时，`absHop = pending − d`，**未取整**地写进
     * `stepDistance`（`:157`/`:199`）；`totalDis` 不加（`:209` 的 `max(hop, 0)`）。
     */
    @Test
    fun anOverdrawnPendingLeavesAPartialHopThatIsKeptUnrounded() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.pending = 41.67
        val next = north(20.5)
        val hop = distance(origin, next)

        val type = StepDistance.advance(state, next, paceMinPerKm = 5.0)

        assertEquals(0, type)
        assertEquals(
            "absHop = pending - d, written as a double (no round2)",
            41.67 - hop,
            state.stepDistance,
            1e-9,
        )
        assertTrue("the fixture must actually produce a negative hop", 41.67 - hop > 0.0)
        assertEquals("a negative hop adds nothing to totalDis", 0.0, state.totalDis, 1e-12)
    }

    /** 分支 A（`:159-168`，模式位 A）：只加 `stepDistance`、返回 3，`totalDis` 不动。 */
    @Test
    fun modeAAddsTheAbsHopAndReturnsThreeWithoutTouchingTotalDis() {
        val state = StepDistanceState()
        state.modeA = true
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.pending = 41.67
        val next = north(20.5)
        val hop = distance(origin, next)

        val type = StepDistance.advance(state, next, paceMinPerKm = 5.0, modeA = true)

        assertEquals("branch A returns 3", 3, type)
        assertEquals(41.67 - hop, state.stepDistance, 1e-9)
        assertEquals(0.0, state.totalDis, 1e-12)
    }

    /**
     * 分支 C（`:182-190`，围栏判定为「外」）：加的是 `absHop` 并返回 3，`totalDis` 不动。
     *
     * 注意它同样只加 `absHop`：一个「围栏外的**前进**跳」对 `stepDistance` 的增量也是 0。
     * 本客户端没有逐点围栏状态，生产路径恒传 `inFence = true`（不走分支 C），这里直接调
     * [StepDistance.advance] 钉住分支语义。
     */
    @Test
    fun aPointOutsideTheFenceReturnsThreeAndAddsOnlyTheAbsHop() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        val forward = north(41.67)

        val type = StepDistance.advance(state, forward, paceMinPerKm = 5.0, inFence = false)

        assertEquals("branch C returns 3", 3, type)
        assertEquals("forward hop ⇒ absHop 0", 0.0, state.stepDistance, 0.0)
        assertEquals("branch C returns before :209", 0.0, state.totalDis, 1e-12)
    }

    /** 分支 B（`:170-180`）：`stepDistance += 挂账`、`totalDis += 0`、清恢复标志/暂停，返回 8。 */
    @Test
    fun aResumeReleasesTheWholePendingAndClearsTheResumeFlag() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.pending = 41.67
        StepDistance.requestResume(state)

        val type = StepDistance.advance(state, north(500.0), paceMinPerKm = 5.0)

        assertEquals("branch B returns 8 (no 'pulled alive' notion in this client)", 8, type)
        assertEquals(41.67, state.stepDistance, 0.0)
        assertEquals(0.0, state.totalDis, 1e-12)
        assertFalse(state.resumePending)
        assertFalse(state.paused)
    }

    /**
     * 被拒点（行 `-1`）：官方**不调用** `Oooo00O`（`:522-525`），所以累加器、挂账、基线与侧向
     * 累加都不动，只把连续无效点数 +1。
     */
    @Test
    fun aRejectedPointOnlyBumpsTheInvalidStreak() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.pending = 41.67
        val before = state.lastAccepted

        StepDistance.reject(state)

        assertEquals(1, state.consecutiveInvalid)
        assertEquals(0.0, state.stepDistance, 0.0)
        assertEquals("pending survives a rejected point", 41.67, state.pending, 0.0)
        assertSame(before, state.lastAccepted)

        // 下一个有效点仍从被拒点之前那个基线量起：hop = d(origin, next) − pending。
        val next = north(20.5)
        val hop = distance(origin, next)
        StepDistance.advance(state, next, paceMinPerKm = 5.0)
        assertEquals(41.67 - hop, state.stepDistance, 1e-9)
        assertEquals("an accepted point resets the invalid streak", 0, state.consecutiveInvalid)
    }

    /**
     * 锁住「每个有效点收尾都清零挂账并更新基线」（`:510-512`）：若有人把复位顺序调了，下一跳的
     * `hop` 会静默变成另一套语义 —— 这条断言就是那个护栏。
     */
    @Test
    fun everyAcceptedPointClearsThePendingAndMovesTheBaseline() {
        val state = StepDistanceState()
        val first = origin
        val second = north(41.67)
        StepDistance.advance(state, first, paceMinPerKm = 0.0)
        state.pending = 41.67

        StepDistance.advance(state, second, paceMinPerKm = 5.0)

        assertEquals("finish() zeroes the pending", 0.0, state.pending, 0.0)
        assertEquals(0.0, state.sideAccum, 0.0)
        assertSame(second, state.lastAccepted)

        // 下一跳从 second 量起，而不是从 first：totalDis 的增量是第二段，不是两段之和。
        val third = north(82.5)
        StepDistance.advance(state, third, paceMinPerKm = 5.0)
        assertEquals(distance(second, third), state.totalDis, 1e-9)
    }

    /**
     * 伪步补偿的本体（`plugin/OooOOOO.java:33-72`）原样移植但**没有调用方**：官方每 1 秒 tick
     * 一次，我们只有 10 秒粒度的步数，用 10 秒增量去近似就是编数据。这里只钉住移植后的算术，
     * 避免以后接线时改错。
     */
    @Test
    fun thePseudoStepCompensationPortMatchesTheDexArithmetic() {
        val state = StepDistanceState()
        StepDistance.advance(state, origin, paceMinPerKm = 0.0)
        state.consecutiveInvalid = 3

        // 第一次 tick：没有上一拍步数 ⇒ 加 0，但记住这一拍的步数。
        StepDistance.compensate(state, stepsNow = 100, selDistance = 1_500)
        assertEquals(0.0, state.pending, 0.0)

        // 第二次 tick：+10 步 × 0.8 = 8 m，进挂账与官方 totalDis。
        StepDistance.compensate(state, stepsNow = 110, selDistance = 1_500)
        assertEquals(8.0, state.pending, 1e-9)
        assertEquals(8.0, state.totalDis, 1e-9)

        // cap = 0.2 × selDistance = 300：已到上限就停，并清掉上一拍步数。
        state.stepDistance = 300.0
        StepDistance.compensate(state, stepsNow = 130, selDistance = 1_500)
        assertEquals(0, state.prevStepCount)

        // 连续无效点数 ≤ 2 也停（官方 `OooOoO() > 2` 才补偿）。
        state.stepDistance = 0.0
        state.consecutiveInvalid = 2
        StepDistance.compensate(state, stepsNow = 150, selDistance = 1_500)
        assertEquals(0, state.prevStepCount)
    }
}
