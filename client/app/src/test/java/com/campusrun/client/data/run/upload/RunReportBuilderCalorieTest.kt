package com.campusrun.client.data.run.upload

import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * `calorie` 的口径：**每满 10 个跑步秒**按当时的累计时间 / 累计距离取一次 MET，乘 `10/3600` 小时，
 * 用 double 累加，最后截断一次。
 *
 * 官方出处逐条（全部可 `sed` 复核）：
 *
 * - 累加循环 `B/mvi/sport/BaseRunPImpl.java:2280-2302`（`timeChanged(long)`）：
 *   `while (time >= lastConsumptionTime + 10) { totalConsumptionKcal +=
 *   o0000O0O.OooO0OO(mTotalTime, mTotalDis, 10); lastConsumptionTime += 10;
 *   saveConsumptionSegment(segStart, (int) totalConsumptionKcal); }`，累加在 `:2292`；
 * - 公式 `B/core/o0000O0O.java:25-28`（`OooO0OO`）：`d2 = d/1000`；`d2 <= 0 || d < 10` → 12 min/km；
 *   第三参 `i` 是**段长**，`OooO00o` 里乘 `i/3600.0` 小时；
 * - MET 表 `B/core/o0000O0O.java:31-47`（`OooO0Oo`）：`Math.rint(x * 10) / 10.0`；
 * - 打包 `BaseRunPImpl.java:1497` → `E/entity/room/RunConsumptionDao_Impl.java:105`
 *   `SELECT COALESCE(MAX(total_kcal), 0) FROM RunConsumption WHERE session_timestamp = ?`
 *   ⇒ 取落库序列的**最大值**，即最后一个 10 秒点的 `(int)`，不是最后一段的增量。
 *
 * 本文件里的每个期望值都是按上面公式手算的（注释里写了算式），不是从实现里回声出来的。
 */
class RunReportBuilderCalorieTest {

    /** 一行 `distance` 米的 10 秒窗口。 */
    private fun row(distance: Double) = SpeedPerTenSec(distance = distance)

    private fun calories(rows: List<SpeedPerTenSec>, durationSeconds: Long, weight: Double = 67.0, male: Boolean = true) =
        RunReportBuilder.caloriesByTenSecondSegments(
            speedPerTenSec = rows,
            durationSeconds = durationSeconds,
            profileWeightKg = weight,
            male = male,
        )

    /**
     * 不足 10 秒（一行都没有）时**必须是 0**，不是整场公式的某个值。
     *
     * 官方这时一个 `RunConsumption` 行都不会写，打包的 `MAX(total_kcal)` 查不到行，
     * `COALESCE(..., 0)` 给 0（`RunConsumptionDao_Impl.java:105`）。整场平均公式那套
     * （`duration 8 s` 且无距离）会给出别的数字，所以这条用例同时钉住了「不回落」。
     */
    @Test
    fun aRunWithNoTenSecondRowBurnsZero() {
        assertEquals(0, calories(emptyList(), durationSeconds = 8L))
        // 时长再长也一样：没有行 = 没有 10 秒点 = 没有落库 = 0。
        assertEquals(0, calories(emptyList(), durationSeconds = 3_600L))
        // 官方 `timeChanged` 的守卫是 `time < lastConsumptionTime + 10`，恰好 10 秒才推进。
        // 但 10 秒只够一行；一行都没有的 10 秒同样写不出段（行由采样器每满 10 秒写）。
        assertEquals(0, calories(emptyList(), durationSeconds = 10L))
    }

    /**
     * 10 行、每行 25 m ⇒ 每段累计 25/50/…/250 m、累计 10/20/…/100 s。
     *
     * 每段配速都是 `(t/60) / (d/1000)` = 6.6667 min/km，走 `< 10` 分支：
     * `33/6.6667 + 4.1 = 9.05` → `rint(90.5)/10` = **9.0** met（五成双，见下一条用例）。
     * 每段 `9.0 × 67 × 10/3600 = 1.675` kcal；10 段 = **16.75** → `toInt()` = **16**。
     *
     * 这条用例同时证明「逐段」而不是「只算最后一段」：最后一段单独只有 1.675。
     */
    @Test
    fun tenRowsOfTwentyFiveMetresAreAddedUpSegmentBySegment() {
        // 手算：10 × (9.0 * 67 * 10/3600) = 10 × 1.675 = 16.75 → 16
        assertEquals(16, calories(List(10) { row(25.0) }, durationSeconds = 100L))

        // 100 行同样的窗口 = 100 × 1.675 = 167.5 → 167（不是 1.675 的 1，也不是只算末段）。
        assertEquals(167, calories(List(100) { row(25.0) }, durationSeconds = 1_000L))

        // 两行、不同距离：25 m 一段（6.6667 min/km，met 9.0）+ 40 m 一段（累计 65 m / 20 s
        // = 5.1282 min/km，met rint(10.535)/10 = 10.5）。
        // 9.0 × 67 × 10/3600 + 10.5 × 67 × 10/3600 = 1.675 + 1.954 = 3.629 → 3。
        assertEquals(3, calories(listOf(row(25.0), row(40.0)), durationSeconds = 20L))
    }

    /**
     * `Math.rint` 是**四舍六入五成双**：`OooO0Oo` 先 `rint(x * 10) / 10` 再乘体重。
     *
     * 25 m / 10 s 的原始 met 正好是 `33/6.6667 + 4.1 = 9.05` → `x*10 = 90.5` →
     * `rint(90.5) = 90` → **9.0**（偶数），不是四舍五入的 9.1。
     *
     * 100 行：9.0 → **167**；若误用 `round`（9.1）会是 `100 × 9.1 × 67 × 10/3600 = 169.36` → **169**。
     * 两个整数相差 2，足以把实现钉死。
     */
    @Test
    fun theMetIsRoundedHalfToEvenNotHalfUp() {
        val rows = List(100) { row(25.0) }

        assertEquals("9.05 met → rint → 9.0 → 167", 167, calories(rows, durationSeconds = 1_000L))
        assertNotEquals("round-half-up would give 169", 169, calories(rows, durationSeconds = 1_000L))
    }

    /**
     * `d2 <= 0 || d < 10` 时配速被**强制成 12 min/km**（`OooO0O0` 的走路档），而不是拿真实配速
     * 去算：5 m / 10 s 真实配速是 33.3 min/km，若走 `>= 12` 分支得 `1 + 33.6/33.3 = 2.0` met；
     * 强制 12 得 `1 + 33.6/12 = 3.8` met。
     *
     * 用 500 kg 把两个结果拉开：3.8 × 500 × 10/3600 = **5.28 → 5**；
     * 走错分支是 2.0 × 500 × 10/3600 = 2.78 → 2。
     */
    @Test
    fun aSegmentUnderTenMetresIsPricedAsATwelveMinuteWalk() {
        assertEquals(
            "d = 5 m < 10 m → pace forced to 12, met 3.8",
            5,
            calories(listOf(row(5.0)), durationSeconds = 10L, weight = 500.0),
        )
        // 距离为 0 的段同样落在这个分支（`d2 <= 0`），不是 1.0 met 的短路：1.0 会给出 1.39 → 1。
        // 12 min/km 的 3.8 met × 67 × 10/3600 = 0.707 → 0（截断），所以用 500 kg 才看得出差别。
        assertEquals(5, calories(listOf(row(0.0)), durationSeconds = 10L, weight = 500.0))
    }

    /**
     * **不是等价重构**：`met(pace)` 是分段线性函数且整条定义域上凸（`1 + 33.6/p`、`102/p - 3.7`、
     * `33/p + 4.1` 的二阶导都恒为正），所以逐段取值的平均 ≥ 对平均配速取一次（Jensen）。
     * 两个线性段在 10 min/km 换斜率，于是「先快后慢」与「先慢后快」往**相反**方向偏。
     *
     * 同一组 10 行（5 × 40 m + 5 × 12 m，共 260 m / 100 s）：
     *
     * - 先快后慢：前 5 段 4.1667 min/km（met 12.0），后 5 段累计配速 4.72 / 5.21 / 5.65 / 6.05 /
     *   6.41（met 11.1 / 10.4 / 9.9 / 9.6 / 9.2）→ **20** kcal；
     * - 先慢后快：同样的 10 段倒序 → **10** kcal；
     * - 旧实现（整场平均 6.4103 min/km → met 9.248 → 9.248 × 67 × 100/3600）→ **17** kcal。
     *
     * 三个数两两不等，而且新旧差 3 不是噪声：顺序一换方向就差 10。
     */
    @Test
    fun theSegmentSumIsNotTheWholeRunAverage() {
        val fastThenSlow = List(5) { row(40.0) } + List(5) { row(12.0) }
        val slowThenFast = List(5) { row(12.0) } + List(5) { row(40.0) }

        val newFastThenSlow = calories(fastThenSlow, durationSeconds = 100L)
        val newSlowThenFast = calories(slowThenFast, durationSeconds = 100L)

        // 旧实现：整场平均配速一次算完（`distanceMeters = 260`, `duration = 100`, 67 kg）。
        val old = RunReportBuilder.calorie(
            profileWeightKg = 0.0,
            male = true,
            distanceMeters = 260.0,
            durationSeconds = 100L,
        )

        assertEquals(20, newFastThenSlow)
        assertEquals(10, newSlowThenFast)
        assertEquals(17, old)

        // 顺序敏感、且新值不等于旧值 —— 这条重构改了数，必须有人知道。
        assertNotEquals(newFastThenSlow, old)
        assertNotEquals(newSlowThenFast, old)
        assertNotEquals(newFastThenSlow, newSlowThenFast)
    }

    /**
     * 尾段口径：`TAIL_SEGMENT_INCLUDED = false`（默认），不满 10 秒的零头不进 `calorie`。
     *
     * 10 行 25 m（100 s，16 kcal）+ 5 秒零头：官方 `timeChanged` 的守卫是
     * `time >= lastConsumptionTime + 10`，105 s 时 `lastConsumptionTime` 停在 100，第 11 段不成立，
     * 所以落库序列仍是 10 行，`MAX(total_kcal)` 依然是 16。若把常量改成 true，这一条会变成 17
     * （尾段 8.8 met × 67 × 5/3600 = 0.82）。
     */
    @Test
    fun theRemainderUnderTenSecondsIsNotCountedByDefault() {
        // 口径本身在这里显式钉一次：如果谁把常量翻成 true，这条会和下面 105 s 的期望一起指出
        // 「尾段口径被切了」，而不是让整组数字静默漂移。
        assertFalse("P9 选的是「只算整 10 秒」：尾段从未落库", RunReportBuilder.TAIL_SEGMENT_INCLUDED)
        assertEquals(16, calories(List(10) { row(25.0) }, durationSeconds = 100L))
        assertEquals(
            "105 s: the 5 s remainder is not a 10 s point, so the saved max is unchanged",
            16,
            calories(List(10) { row(25.0) }, durationSeconds = 105L),
        )
    }

    /**
     * 签名与正文必须拿到**同一个**数：`build()` 里 `calorie` 只算一次，两个写出点共用。
     *
     * fixture：250 m / 100 s，10 行 25 m ⇒ 16 kcal（与前面同一套手算）。
     */
    @Test
    fun theBodyAndTheSignedMapShareOneCalorieValue() {
        val input = RunReportInput(
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            uid = 123456,
            unid = 3001,
            startMillis = 1_761_792_000_000L,
            stopMillis = 1_761_792_000_000L + 100_000L,
            runDurationMillis = 100_000L,
            samples = emptyList(),
            distanceMeters = 250.0,
            totalSteps = 300,
            selDistance = 1_500,
            policy = 1,
            // `RunReportInput` 的默认是 `male = false`（54 kg 回退），这里对齐前面手算的 67 kg。
            male = true,
            speedPerTenSec = List(10) { row(25.0) },
        )

        val report = RunReportBuilder.build(input, rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("16", report.signFields["calorie"])
        assertEquals(16, body.get("calorie").asInt)
        assertEquals(body.get("calorie").asInt.toString(), report.signFields["calorie"])
    }

    /**
     * 权重回退沿用 `weightOf`（`o0000O0O.OooO0O0()`）：未知体重时男 67 / 女 54，不得另写一份。
     *
     * 10 行 25 m：9.0 × 67 = 16.75 → 16；9.0 × 54 = 13.5 → 13。
     */
    @Test
    fun theWeightFallbackIsTheSameSixtySevenFiftyFourAsTheRestOfThePacket() {
        assertEquals(16, calories(List(10) { row(25.0) }, 100L, weight = 0.0, male = true))
        assertEquals(13, calories(List(10) { row(25.0) }, 100L, weight = 0.0, male = false))
        // 明确给出的体重优先于两个回退。
        assertEquals(17, calories(List(10) { row(25.0) }, 100L, weight = 70.0, male = false))
    }
}
