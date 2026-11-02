package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunTrackTest {
    private val degPerMeterLat = 1.0 / 111_320.0

    /**
     * 默认值刻意是「稳稳过线」的一组：14 颗星、8 m 精度、在动（2.8 m/s），
     * `25 + 15 + 30 + 10 = 80 > 65`。要测某个维度就单独改它，别让别的维度意外拖低总分。
     */
    private fun sample(
        metersNorth: Double,
        atMillis: Long,
        accuracy: Float = 8f,
        lat: Double = 30.0,
        satellites: Int = 14,
        speed: Float = 2.8f,
        provider: String = "gps",
    ) = TrackSample(
        point = GeoPoint(lat + metersNorth * degPerMeterLat, 120.0, CoordinateSystem.GCJ02),
        timestampMillis = atMillis,
        accuracyMeters = accuracy,
        satellites = satellites,
        speedMetersPerSecond = speed,
        provider = provider,
    )

    @Test
    fun distanceAccumulatesAcrossHops() {
        val track = RunTrack()
        assertEquals(0.0, track.append(sample(0.0, 0)).addedMeters, 0.0)

        // 5 s 一跳（官方采样间隔）：10 m / 5 s = 8.33 min/km，25 m 处那一跳 15 m / 5 s。
        val first = track.append(sample(10.0, 5_000))
        val second = track.append(sample(25.0, 10_000))

        assertTrue(first.appended)
        assertEquals(10.0, first.addedMeters, 0.2)
        assertEquals(15.0, second.addedMeters, 0.2)
        assertEquals(25.0, track.distanceMeters, 0.4)
        assertEquals(3, track.samples.size)
    }

    @Test
    fun mockFixesAreRefused() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0), isMock = true)

        assertFalse(result.appended)
        assertEquals(SampleRejection.MOCK, result.rejection)
        assertEquals(0.0, track.distanceMeters, 0.0)
        assertEquals(0, track.samples.size)
        assertEquals(1, track.rejected)
    }

    // ---- 收点：官方打分制（报告 §4 的算例） ---------------------------------------

    /**
     * 报告 §4 例 1：静止点 0 星、精度 30 m、速度 0 → `0 + 15 + 20 + 0 = 35`，拒，行 `-1`。
     *
     * 被拒的点不是「不存在」：官方 `getLocList` 不按 type 过滤（`SportRecord.java:154-156`），
     * 所以 `isValidPoint` 判否的点照样落库、照样进上传包，只是带 `type = -1`、不计距离。
     */
    @Test
    fun aStationaryZeroSatellitePointIsRefusedByTheScore() {
        val track = RunTrack()
        val result = track.append(
            sample(0.0, 0, accuracy = 30f, satellites = 0, speed = 0f),
        )

        assertFalse(result.appended)
        assertEquals(SampleRejection.SIGNAL, result.rejection)
        assertEquals(1, track.samples.size)
        assertEquals(TrackSample.TYPE_REJECTED, track.samples.single().rowType)
        assertEquals(0.0, track.distanceMeters, 0.0)
        assertEquals(1, track.rejected)
    }

    /**
     * 报告 §4 例 2：9 星、110 m 精度、2.3 m/s → `15 + 15 + 0 + 10 = 40`，拒。
     * 15 星同一精度 → `30 + 15 + 0 + 10 = 55`，仍拒 —— `bdG` 取 15 分下界后，官方靠
     * `GOOD=30` 才过线的 110 m 点我们**必然**拒（报告 §6 阶段 2 的既定代价）。它照样出行 `-1`。
     */
    @Test
    fun aHundredAndTenMetreAccuracyPointIsRefusedAtEitherSatelliteCount() {
        val nineSats = RunTrack().append(
            sample(0.0, 0, accuracy = 110f, satellites = 9, speed = 2.3f),
        )
        assertEquals(SampleRejection.SIGNAL, nineSats.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, nineSats.rowType)

        val fifteenSats = RunTrack().append(
            sample(0.0, 0, accuracy = 110f, satellites = 15, speed = 2.3f),
        )
        assertEquals(SampleRejection.SIGNAL, fifteenSats.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, fifteenSats.rowType)
    }

    /** 报告 §4 例 3：14 星、精度 5 m、2.8 m/s → `25 + 15 + 30 + 10 = 80`，收，行 `0`。 */
    @Test
    fun aNormalRunningPointIsAcceptedAsAValidRow() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0, accuracy = 5f, satellites = 14, speed = 2.8f))

        assertTrue(result.appended)
        assertEquals(SampleRejection.NONE, result.rejection)
        assertEquals(TrackSample.TYPE_VALID, track.samples.single().rowType)
    }

    /** `> 65` 才收：恰好 65 分也拒（报告 §4 例 2 的官方 9 星/110 m 组合正好是 65）。 */
    @Test
    fun aScoreOfExactlySixtyFiveIsRefused() {
        val track = RunTrack()
        // 精确落在 65：15 星(30) + bdG 15 + 50 m(10) + 速度 10 = 65。
        val result = track.append(
            sample(0.0, 0, accuracy = 50f, satellites = 15, speed = 1.0f),
        )

        assertFalse(TrackPointScore.accepts(TrackPointScore.score(15, 50f, 1.0f)))
        assertEquals(65, TrackPointScore.score(15, 50f, 1.0f))
        assertFalse(result.appended)
        assertEquals(SampleRejection.SIGNAL, result.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, result.rowType)
    }

    /** 坐标与上一个被接受的点**完全相等** → 拒（官方 `sWLatLng.equals` 的硬条件），分数够也不行。 */
    @Test
    fun aPointExactlyOnTheLastAcceptedPointIsRefusedEvenWithAFullScore() {
        val track = RunTrack()
        track.append(sample(10.0, 0))
        val duplicate = track.append(sample(10.0, 5_000))

        assertFalse(duplicate.appended)
        assertEquals(SampleRejection.SAME_AS_LAST, duplicate.rejection)
        assertEquals(2, track.samples.size)
        assertEquals(TrackSample.TYPE_REJECTED, track.samples[1].rowType)
        assertEquals(0.0, track.distanceMeters, 0.0)
        // 被拒点不推进基线：下一跳仍从 10 m 量起。
        val next = track.append(sample(20.0, 10_000))
        assertEquals(10.0, next.addedMeters, 0.2)
    }

    /**
     * 与上一点**不完全相等**就够了：0.2 m 的移动官方会收下（打分制管的是「收不收」，里程由
     * 配速分支判）。旧的 0.5 m 间距门已经删掉。
     */
    @Test
    fun aSubMetreMoveIsNoLongerRefusedForBeingTooClose() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val jitter = track.append(sample(0.2, 5_000))

        assertEquals(SampleRejection.NONE, jitter.rejection)
        assertEquals(TrackSample.TYPE_VALID, track.samples[1].rowType)
        // 0.2 m / 5 s 的配速 ~416 min/km，配速门放行，所以这一点也确实计了 0.2 m。
        assertEquals(0.2, track.distanceMeters, 0.05)
    }

    /** `provider != "gps"` → 拒：官方 `locationType == 1` 的近似，分数再高也不收。 */
    @Test
    fun aNonGpsFixIsRefusedRegardlessOfScore() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0, satellites = 20, accuracy = 3f, provider = "network"))

        assertFalse(result.appended)
        assertEquals(SampleRejection.SIGNAL, result.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, result.rowType)
        assertEquals(1, track.rejected)
    }

    /**
     * 精度 NaN（平台没报）按 `>=100` 档给 0 分：15 星 + 0 + 10 + 15 = 40，拒。
     * 旧实现把 NaN 当成「放行」，换打分制后变成「拒」——这是报告 §6 阶段 2 预告的行为变化。
     */
    @Test
    fun anUnknownAccuracyScoresZeroAndIsRefused() {
        val track = RunTrack()
        val result = track.append(sample(0.0, 0, accuracy = Float.NaN, satellites = 15))

        assertFalse(result.appended)
        assertEquals(SampleRejection.SIGNAL, result.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, track.samples.single().rowType)
    }

    @Test
    fun invalidCoordinatesAreKeptAsARejectedRow() {
        val track = RunTrack()
        val result = track.append(
            TrackSample(
                point = GeoPoint(0.0, 0.0, CoordinateSystem.GCJ02),
                timestampMillis = 0,
                accuracyMeters = 8f,
                satellites = 14,
                provider = "gps",
            ),
        )

        assertFalse(result.appended)
        assertEquals(SampleRejection.IMPLAUSIBLE, result.rejection)
        assertEquals(TrackSample.TYPE_REJECTED, track.samples.single().rowType)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    /**
     * 被拒点不吃掉下一跳的距离：官方 `dOooO0OO` 量的是当前点与「最后一个有效点」
     * （`OoooO0O` 只在有效分支里调用），所以 30 m 的有效跳不能因为中间夹了一个被拒点而消失。
     *
     * 中间的被拒点用 5 颗星（`15 + 15 + 30 + 10 = 70 > 65` 其实会过线）——所以这里改用
     * 0 星 + 静止：`0 + 15 + 30 + 0 = 45`，必拒。
     */
    @Test
    fun aRejectedPointDoesNotMoveTheHopBaseline() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.append(sample(10.0, 5_000, satellites = 0, speed = 0f))
        // 30 m / 10 s = 5.0 min/km：从 0 m 量起，中间那个被拒点不参与。
        val next = track.append(sample(30.0, 10_000))

        assertTrue(next.appended)
        assertEquals(3, track.samples.size)
        assertEquals(30.0, track.distanceMeters, 0.5)
        assertEquals(30.0, next.addedMeters, 0.5)
    }

    @Test
    fun pathLengthIgnoresJumpySegments() {
        val samples = listOf(
            sample(0.0, 0),
            sample(10.0, 1_000),
            sample(500.0, 2_000), // jump
            sample(510.0, 3_000),
        )

        // 0 → 10 counts, 10 → 500 is a jump and does not, 500 → 510 counts again.
        assertEquals(20.0, TrackMath.pathLengthMeters(samples), 0.5)
    }

    @Test
    fun resetBaselineStartsANewSegmentWithoutDistance() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.append(sample(20.0, 5_000))
        assertEquals(20.0, track.distanceMeters, 0.4)

        track.resetBaseline(sample(400.0, 7_000))
        val next = track.append(sample(410.0, 12_000))

        assertEquals(10.0, next.addedMeters, 0.2)
        assertEquals(30.0, track.distanceMeters, 0.6)
    }

    /**
     * 恢复点带官方的 `type = 8`（`PluginableLocationManager.java:174` 的未拉活分支）；它是正常
     * 点，不做 `-1`。从暂停恢复后**第一个被 `ingest` 接收**的点同样落在 8（由 `append` 依据
     * `startsNewSegment` 判定），而不是只能在 `resetBaseline` 这条路径上出现。
     *
     * 恢复分支的 `totalDis += 0.0`（`:179`）⇒ 恢复点这一跳**不加距离**，即便 10 m / 5 s 的配速
     * 完全过得去配速门。恢复点只开启新基线，下一跳从它量起。
     */
    @Test
    fun resumeRowsCarryTypeEight() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.resetBaseline(sample(400.0, 2_000))

        assertEquals(TrackSample.TYPE_RESUMED, track.samples[1].rowType)
        assertTrue(track.samples[1].startsNewSegment)
        assertEquals("the resume hop adds no distance", 0.0, track.distanceMeters, 0.0)

        val appended = RunTrack()
        appended.append(sample(0.0, 0))
        val resumed = appended.append(sample(10.0, 5_000).copy(startsNewSegment = true))
        assertEquals(TrackSample.TYPE_RESUMED, appended.samples[1].rowType)
        assertTrue("a resume row is a valid row, not a 7", resumed.appended)
        assertEquals(TrackSample.TYPE_RESUMED, resumed.rowType)
        assertEquals(0.0, resumed.addedMeters, 0.0)
        assertEquals("the resume hop adds no distance", 0.0, appended.distanceMeters, 1e-6)

        // 下一跳从恢复点（10 m）量起：10 → 24 是 14 m / 5 s，配速门放行。
        val next = appended.append(sample(24.0, 10_000))
        assertEquals(14.0, next.addedMeters, 0.1)
        assertEquals(14.0, appended.distanceMeters, 0.1)
    }

    /**
     * 恢复点**不参与配速门**：官方恢复分支（`PluginableLocationManager.java:170-180`）在 `d2`
     * 判定之前返回 8/9。这里恢复后第一个点离暂停前最后一个点 200 m、用时 5 s：
     * `5000 / (200 × 60) = 0.42 < 2.0` min/km —— 按配速门它是 7，按恢复分支它必须是 8。
     */
    @Test
    fun aResumePointIsNeverJudgedByThePaceGate() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val resumed = track.append(sample(200.0, 5_000).copy(startsNewSegment = true))

        assertTrue(resumed.appended)
        assertEquals(TrackSample.TYPE_RESUMED, resumed.rowType)
        assertEquals(TrackSample.TYPE_RESUMED, track.samples[1].rowType)
        assertEquals(0, track.rejected)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    /** `d2` 的边界是**严格小于**：`d2 = 1.9` 落 7 行，`d2 = 2.0` 落 0 行。 */
    @Test
    fun thePaceGateIsStrictlyLessThanTwoMinutesPerKilometre() {
        // 100 m / 11.4 s ⇒ ceil2(100) × 60 = 6000 ⇒ d2 = 1.9 min/km → 7。
        val tooFast = RunTrack()
        tooFast.append(sample(0.0, 0))
        val fast = tooFast.append(sample(100.0, 11_400))
        assertEquals(TrackSample.TYPE_TOO_FAST, fast.rowType)
        assertEquals(0.0, tooFast.distanceMeters, 0.0)

        // 100 m / 12 s ⇒ 12000 / 6000 = 2.0 min/km → 不过门，落 0 行、照加 100 m。
        val atThreshold = RunTrack()
        atThreshold.append(sample(0.0, 0))
        val slow = atThreshold.append(sample(100.0, 12_000))
        assertTrue(slow.appended)
        assertEquals(TrackSample.TYPE_VALID, slow.rowType)
        assertEquals(100.0, atThreshold.distanceMeters, 0.2)
    }

    /** 恢复后的第一个点若本身被拒，仍是 -1（官方恢复分支只在有效分支里跑），也不消耗基线。 */
    @Test
    fun aRejectedFirstFixAfterAResumeStaysMinusOne() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.append(
            sample(10.0, 1_000, satellites = 0, speed = 0f).copy(startsNewSegment = true),
        )

        assertEquals(TrackSample.TYPE_REJECTED, track.samples[1].rowType)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    /** 重放磁盘上的行不做任何重判：`rowType` 与距离原样接上，后续 `append` 继续累加。 */
    @Test
    fun restoreKeepsRowsAndTheStoredDistance() {
        val stored = listOf(
            sample(0.0, 0).copy(rowType = 0),
            sample(5.0, 1_000).copy(rowType = TrackSample.TYPE_REJECTED),
        )
        val track = RunTrack()
        track.restore(stored, distanceMeters = 123.0)

        assertEquals(stored, track.samples)
        assertEquals(123.0, track.distanceMeters, 0.0)
        assertEquals(TrackSample.TYPE_REJECTED, track.samples[1].rowType)

        // 15 m 处的点从最后一个**有效**点（0 m）量起，约 15 m；若误从被拒点（5 m）量起只有 10 m。
        // 5 s 一跳：15 m / 5 s = 20 min/km，配速门放行。
        val next = track.append(sample(15.0, 6_000))
        assertEquals(15.0, next.addedMeters, 0.5)
        assertEquals(138.0, track.distanceMeters, 1.0)
    }

    // ---- 「收不收点」与「算不算距离」是两件事 -------------------------------------

    /**
     * 200 m / 5 s 的跳变：**点收下**（行 7，不是 -1，也不是 mock 那样不建行），但配速
     * `5000 / (200 × 60) = 0.42 < 2.0` min/km，所以这一跳不计里程。
     *
     * 改动前这一跳会被 150 m 上限拒成 `-1`；两个版本在「距离」上相同，差别在行类型与基线：
     * 7 行是有效点，下一跳从它量起（官方 `Oooo` 返回 7 之后仍 `this.OooOo = 当前点`）。
     */
    @Test
    fun aTwoHundredMetreHopIsAcceptedAsTypeSevenAndAddsNoDistance() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val jump = track.append(sample(200.0, 5_000))

        assertFalse("type 7 is a valid row, not the 0/8 'appended' result", jump.appended)
        assertEquals(SampleRejection.TOO_FAST, jump.rejection)
        assertEquals(TrackSample.TYPE_TOO_FAST, jump.rowType)
        assertEquals(TrackSample.TYPE_TOO_FAST, track.samples[1].rowType)
        assertEquals(0.0, jump.addedMeters, 0.0)
        assertEquals(0.0, track.distanceMeters, 1e-6)
        assertEquals("a type 7 row is not a refusal", 0, track.rejected)
    }

    /**
     * `MAX_HOP_METERS` 作为平台抖动兜底：距离超过上限的跳一律不计，**不论配速多慢**。
     * 180 m / 60 s 是 3.0 min/km（配速门本身放行），只有 150 m 上限挡得住它；点仍收下成行 7。
     */
    @Test
    fun theHopCapStillBackstopsPlatformJitter() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val jump = track.append(sample(TrackMath.MAX_HOP_METERS + 30.0, 60_000))

        assertFalse(jump.appended)
        assertEquals(SampleRejection.TOO_FAST, jump.rejection)
        // The point still joins the polyline so the gap is visible on the map.
        assertEquals(2, track.samples.size)
        assertEquals(TrackSample.TYPE_TOO_FAST, track.samples[1].rowType)
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    /** 正常跑动 14 m / 5 s = 5.95 min/km：照加。 */
    @Test
    fun aNormalFourteenMetreHopStillCounts() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        val next = track.append(sample(14.0, 5_000))

        assertTrue(next.appended)
        assertEquals(SampleRejection.NONE, next.rejection)
        assertEquals(TrackSample.TYPE_VALID, next.rowType)
        assertEquals(14.0, next.addedMeters, 0.1)
        assertEquals(14.0, track.distanceMeters, 0.1)
    }

    /**
     * 45 m 的一跳按 `d2` 判、不按距离判：`45000 / (45 × 60) = 16.7` min/km，**不过快**，照加。
     *
     * 5 s 采样下 2.0 min/km 等价于单跳 41.67 m，这个 45 m 的跳只有把时间拉到 45 s 才过得了
     * 配速门；如果它发生在 1 s 内（`1000 / (45 × 60) = 0.37 < 2.0`），官方会判 `type = 7`、
     * 不计里程——但**点仍然收下**，不是 `-1`。下面把两种时长都覆盖。
     */
    @Test
    fun aFortyFiveMetreHopIsJudgedByPaceAndNotByDistance() {
        val slow = RunTrack()
        slow.append(sample(0.0, 10_000))
        val slowHop = slow.append(sample(45.0, 55_000))

        assertTrue(slowHop.appended)
        assertEquals(45.0, slowHop.addedMeters, 0.1)
        assertEquals(45.0, slow.distanceMeters, 0.1)

        val burst = RunTrack()
        burst.append(sample(0.0, 10_000))
        val burstHop = burst.append(sample(45.0, 11_000))

        assertFalse(burstHop.appended)
        assertEquals(SampleRejection.TOO_FAST, burstHop.rejection)
        assertEquals(TrackSample.TYPE_TOO_FAST, burst.samples[1].rowType)
        assertEquals(0.0, burst.distanceMeters, 0.0)
    }

    /**
     * 7 行**推进基线**：它之后的一跳从 7 行量起，而不是从 200 m 之前的 0 m 量起。
     * 若 7 行不推进基线，`200 → 214` 会被量成 `0 → 214`（214 m 跳变），连续丢距离。
     */
    @Test
    fun aTypeSevenRowMovesTheHopBaseline() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.append(sample(200.0, 5_000))
        val next = track.append(sample(214.0, 10_000))

        assertTrue(next.appended)
        assertEquals(14.0, next.addedMeters, 0.1)
        assertEquals(14.0, track.distanceMeters, 0.1)
    }

    /**
     * 恢复基线（`startsNewSegment`）与首点一样：没有「上一段」，`elapsedMillis` 为 0，
     * 配速算不出来 ⇒ 不计里程。官方恢复分支（`Oooo00O` 的 8/9）也是如此。
     * 下一跳才从恢复点量起。
     */
    @Test
    fun aResumeBoundaryAddsNoDistanceButTheNextHopDoes() {
        val track = RunTrack()
        track.append(sample(0.0, 0))
        track.resetBaseline(sample(400.0, 7_000))

        val next = track.append(sample(410.0, 12_000))
        assertEquals(10.0, next.addedMeters, 0.1)
        assertEquals(10.0, track.distanceMeters, 0.1)
    }

    /**
     * 量化的前后对比：一次「200 m / 5 s 跳变 + 正常跑动」的样本。
     *
     * 改动前（没有配速门）：`0 → 14` 加 14 m，`14 → 214` 是 200 m，被 150 m 上限拒成 -1，
     * `214 → 228` 加 14 m ⇒ 28 m。改动后：`14 → 214` 是 200 m / 5 s = 0.42 min/km ⇒ 行 7、
     * 不加油，但基线推进到 214 m，`214 → 228` 照加 ⇒ **28 m，同一个数**。
     *
     * 差值 **0 m**；变化在于中间那一行从 `-1` 变成 `7`，并且基线不再停在 14 m。
     */
    @Test
    fun theTwoHundredMetreJumpSampleQuantifiesTheDifference() {
        val track = RunTrack()
        listOf(
            sample(0.0, 0),
            sample(14.0, 5_000),
            sample(214.0, 10_000),
            sample(228.0, 15_000),
        ).forEach { track.append(it) }

        assertEquals(listOf(0, 0, TrackSample.TYPE_TOO_FAST, 0), track.samples.map { it.rowType })
        assertEquals(28.0, track.distanceMeters, 0.2)
    }
}
