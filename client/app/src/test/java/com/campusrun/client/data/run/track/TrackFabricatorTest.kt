package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two shapes the record page reads back out of the fabricator: the inset ring it hands the Rust
 * core, and the 10-second rows every record carries.
 *
 * Both fail silently when they drift. An inset of the wrong size moves the route the core is allowed
 * to walk; a row list that loses a window or pairs the arrays off by one still loads, still uploads,
 * and is only visible as a step/speed table the server's own analysis disagrees with.
 */
class TrackFabricatorTest {
    /** The demo campus square, GCJ-02: 1.1 km on a side. */
    private val square = listOf(
        GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
        GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
        GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
        GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
    )

    @Test
    fun insetFencePullsEachVertexFifteenPerCentTowardTheCentroid() {
        val centroid = GeoMath.centroid(square)
        val inset = TrackFabricator.insetFence(square)

        assertEquals(square.size, inset.size)
        square.indices.forEach { index ->
            val before = GeoMath.distanceMeters(centroid, square[index])
            val after = GeoMath.distanceMeters(centroid, inset[index])
            // 0.15 is `FENCE_INSET`; the tolerance covers the cos(latitude) term the projection
            // ignores across the 1.1 km side.
            assertEquals("vertex $index", before * 0.85, after, 0.1)
            assertEquals(CoordinateSystem.GCJ02, inset[index].system)
            assertTrue("vertex $index left the fence", GeoMath.contains(inset[index], square))
        }
    }

    @Test
    fun insetFenceReturnsARingTooSmallToInsetUntouched() {
        val two = square.take(2)
        assertEquals(two, TrackFabricator.insetFence(two))
    }

    @Test
    fun rowsForGivesOneAlignedRowPairPerTenSecondWindow() {
        // 673 fixes 5 s apart: 3360 s, i.e. 336 whole 10-second windows.
        val startMillis = 1_760_000_000_000L
        val samples = rampSamples(count = 673, startMillis = startMillis)
        val rows = TrackFabricator.rowsFor(
            samples = samples,
            stepFrequency = 180,
            timeIntervalSeconds = 10,
            random = Random(7),
        )

        assertEquals(336, rows.steps.size)
        assertEquals(336, rows.speeds.size)
        rows.steps.forEachIndexed { window, step ->
            val speed = rows.speeds[window]
            val windowStart = startMillis + window * TEN_SECOND_INTERVAL_MILLIS
            val windowEnd = windowStart + TEN_SECOND_INTERVAL_MILLIS
            // `queueNum` is the segment of the elapsed running second, not of the wall clock.
            val elapsedSecond = (window + 1L) * (TEN_SECOND_INTERVAL_MILLIS / 1000L)
            // The two arrays are the server's step/speed pair: same window, same `queueNum`.
            assertEquals("queueNum $window", step.queueNum.toLong(), speed.queueNum.toLong())
            assertEquals(
                "queueNum $window",
                analysisQueueNum(elapsedSecond, 10).toLong(),
                step.queueNum.toLong(),
            )
            assertEquals(windowStart, step.beginTime)
            assertEquals(windowEnd, step.endTime)
            assertEquals(step.beginTime, speed.beginTime)
            assertEquals(step.endTime, speed.endTime)
            assertEquals(startMillis, step.flag)
        }
        assertEquals(rows.steps.sumOf { it.stepsNum }, rows.totalSteps)
        // Every hop lands in exactly one window, so the rows carry the whole path. `pathLengthMeters`
        // would drop the 770 m lap seams, which the rows do not: sum the hops as they are.
        val hopMeters = samples.zipWithNext { a, b -> GeoMath.distanceMeters(a.point, b.point) }.sum()
        assertEquals(hopMeters, rows.speeds.sumOf { it.distance }, 1e-6)
        // 真机 `stepsNum` 的带宽是 0..33（96..120 步/分）；走/停段会落到 4..8 步，
        // 所以下限放到 4，上限按 180 spm 的冲刺校准到 45。
        assertTrue(rows.steps.all { it.stepsNum in 4..45 })
    }

    @Test
    fun rowsForRefusesAListThatCannotHoldAWindow() {
        val startMillis = 1_760_000_000_000L
        val rows = TrackFabricator.rowsFor(
            samples = rampSamples(count = 1, startMillis = startMillis),
            stepFrequency = 180,
            timeIntervalSeconds = 10,
            random = Random(7),
        )

        assertTrue(rows.steps.isEmpty())
        assertTrue(rows.speeds.isEmpty())
        assertEquals(0, rows.totalSteps)
    }

    /**
     * `type = 3` 没有概率门：真机 24 条记录每条都有这一段（1..96 行，占比 4.7%）。带门的时候
     * 只有六成轨迹有，总体掉到 2.8%，与注释和真机都对不上。段内其他规则（被拒行、type 2）占用
     * 的行保持原类型，但整段里至少得落到一行。
     */
    @Test
    fun everyTrackCarriesOneOutOfFenceSpan() {
        var rows = 0
        var outOfFence = 0
        for (seed in 1L..20L) {
            val samples = TrackFabricator.fabricate(fabricationPlan(seed)).getOrThrow().samples
            val span = samples.count { it.rowType == TrackSample.TYPE_OUT_OF_FENCE }
            assertTrue("seed $seed: no type 3 row", span >= 1)
            // 一段：首末之间不再有第二个窗口，所以每个 type 3 的下标都落在同一段里。
            val first = samples.indexOfFirst { it.rowType == TrackSample.TYPE_OUT_OF_FENCE }
            val last = samples.indexOfLast { it.rowType == TrackSample.TYPE_OUT_OF_FENCE }
            assertEquals(
                "seed $seed: type 3 rows are not one span",
                (first..last).count { samples[it].rowType == TrackSample.TYPE_OUT_OF_FENCE },
                span,
            )
            rows += samples.size
            outOfFence += span
        }
        // 期望占比 4.7%：20 条轨迹合计仍应落在 3..7%。
        assertTrue(
            "share ${outOfFence.toDouble() / rows}",
            outOfFence.toDouble() / rows in 0.03..0.07,
        )
    }

    private fun fabricationPlan(seed: Long) = TrackFabricator.Plan(
        distanceMeters = 3000.0,
        durationMillis = 1_260_000L,
        fenceRing = square,
        startEpochMillis = 1_760_000_000_000L,
        stepFrequency = 180,
        timeIntervalSeconds = 10,
        random = Random(seed),
    )

    /**
     * Fixes 5 s apart walking a 0.008° ramp, ~9.6 m per hop, wide enough that no window is empty.
     * The latitudes stay inside [square] so the numbers are ones this campus could have produced.
     */
    private fun rampSamples(count: Int, startMillis: Long): List<TrackSample> =
        (0 until count).map { index ->
            val lap = index % 80
            TrackSample(
                point = GeoPoint(
                    latitude = 30.0010 + 0.00002 * lap,
                    longitude = 120.0010 + 0.0001 * lap,
                    system = CoordinateSystem.GCJ02,
                ),
                timestampMillis = startMillis + index * TrackFabricator.SAMPLE_INTERVAL_MILLIS,
                accuracyMeters = 6f,
            )
        }
}
