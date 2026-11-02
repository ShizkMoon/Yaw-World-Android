package com.campusrun.client.data.run.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 官方 `isValidPoint` 的四维分档与 65 分线，边界逐条钉住。
 *
 * 分档来源：`analysis/findings/2026-11-02-native-point-filter.md` §3 的反汇编化简；
 * `bdG` 固定 15 分是 `analysis/findings/2026-11-02-point-filter-scoring-plan.md` §6 阶段 2
 * 的既定口径（拿不到等价物，未知按最差算）。
 */
class TrackPointScoreTest {
    @Test
    fun satelliteTiersMatchTheOfficialBoundaries() {
        assertEquals(0, TrackPointScore.satellitePoints(-1))
        assertEquals(0, TrackPointScore.satellitePoints(0))
        assertEquals(0, TrackPointScore.satellitePoints(2))
        assertEquals(5, TrackPointScore.satellitePoints(3))
        assertEquals(5, TrackPointScore.satellitePoints(4))
        assertEquals(15, TrackPointScore.satellitePoints(5))
        assertEquals(15, TrackPointScore.satellitePoints(7))
        assertEquals(25, TrackPointScore.satellitePoints(8))
        assertEquals(25, TrackPointScore.satellitePoints(14))
        assertEquals(30, TrackPointScore.satellitePoints(15))
        assertEquals(30, TrackPointScore.satellitePoints(40))
    }

    @Test
    fun accuracyTiersUseHalfOpenRangesUpToTheBoundary() {
        assertEquals(30, TrackPointScore.accuracyPoints(0f))
        assertEquals(30, TrackPointScore.accuracyPoints(5f))
        assertEquals(30, TrackPointScore.accuracyPoints(9.999f))
        assertEquals(20, TrackPointScore.accuracyPoints(10f))
        assertEquals(20, TrackPointScore.accuracyPoints(49.999f))
        assertEquals(10, TrackPointScore.accuracyPoints(50f))
        assertEquals(10, TrackPointScore.accuracyPoints(99.999f))
        assertEquals(0, TrackPointScore.accuracyPoints(100f))
        assertEquals(0, TrackPointScore.accuracyPoints(1_000f))
    }

    /** NaN 是「平台没报」，按 `>=100` 同档给 0 分：与 native 的 `fcmp` 行为一致，也符合未知按最差。 */
    @Test
    fun unknownAccuracyScoresZero() {
        assertEquals(0, TrackPointScore.accuracyPoints(Float.NaN))
    }

    /** `> 0` 给 10；`0`、负值、NaN 都是 0 —— 边界 0 落在 0 分档。 */
    @Test
    fun onlyAPositiveSpeedScoresTen() {
        assertEquals(10, TrackPointScore.speedPoints(0.01f))
        assertEquals(10, TrackPointScore.speedPoints(2.8f))
        assertEquals(0, TrackPointScore.speedPoints(0f))
        assertEquals(0, TrackPointScore.speedPoints(-0.0f))
        assertEquals(0, TrackPointScore.speedPoints(-1f))
        assertEquals(0, TrackPointScore.speedPoints(Float.NaN))
    }

    /** 报告 §4 的四个算例，加上 `bdG` 固定 15 分。 */
    @Test
    fun theWorkedExamplesScoreAsTheReportSays() {
        // 例 1：静止点，0 星 / 30 m / 0 → 0 + 15 + 20 + 0 = 35。
        assertEquals(35, TrackPointScore.score(0, 30f, 0f))
        // 例 2：9 星 / 110 m / 2.3 m/s → 25 + 15 + 0 + 10 = 50（8–14 星是 25 分档）。
        // 报告 §4 该行写的是「15 + 30 + 0 + 10 = 65」，其中 9 星的 countTier 写成了 15、又用
        // 官方的 bdG=30；按分档表与 bdG=15 应为 25 + 15 + 0 + 10 = 50。结论（拒）不变。
        assertEquals(50, TrackPointScore.score(9, 110f, 2.3f))
        // 例 2 的第二行：15 星同一精度 → 30 + 15 + 0 + 10 = 55。
        assertEquals(55, TrackPointScore.score(15, 110f, 2.3f))
        // 例 3：14 星 / 5 m / 2.8 m/s → 25 + 15 + 30 + 10 = 80。报告 §4 该行写的是
        // 「30 + 15 + 30 + 10 = 85」，但 14 星落在 8–14 档（25 分），30 分要 >=15 星；
        // 结论（收）不变。
        assertEquals(80, TrackPointScore.score(14, 5f, 2.8f))
    }

    @Test
    fun theThresholdIsStrictlyGreaterThanSixtyFive() {
        assertFalse(TrackPointScore.accepts(65))
        assertTrue(TrackPointScore.accepts(66))
    }

    @Test
    fun gpsProviderIsTheLocationTypeApproximation() {
        assertTrue(TrackPointScore.isGps("gps"))
        assertFalse(TrackPointScore.isGps("network"))
        assertFalse(TrackPointScore.isGps("passive"))
        assertFalse(TrackPointScore.isGps("fused"))
        assertFalse(TrackPointScore.isGps("unknown"))
    }
}
