package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import java.util.Random
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trajectory [TrackFabricator.fabricate] walks, measured the way the upload's ten-second rows
 * read it.
 *
 * A fabricated record has to look like a recording. Two failures are invisible in a screenshot and
 * in every other test: a fixed stride, which makes the distance series a straight ramp, and a
 * lateral wander keyed to the fix index, which replays the same sway every 80 s. Both survive the
 * server's checks and both show up the moment anyone plots the track.
 */
class TrackFabricatorPaceTest {
    /** The demo campus square, GCJ-02: 1.1 km on a side, so a 1.2 km run is one lap plus a corner. */
    private val square = listOf(
        GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
        GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
        GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
        GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
    )

    private val distanceMeters = 1_200.0
    private val durationMillis = 600_000L

    @Test
    fun everyFixReportsTheSpeedOfItsOwnHop() {
        val samples = fabricate().samples

        samples.drop(1).forEachIndexed { offset, sample ->
            val previous = samples[offset]
            val hop = GeoMath.distanceMeters(previous.point, sample.point)
            val expected = hop / (TrackFabricator.SAMPLE_INTERVAL_MILLIS / 1000.0)
            assertEquals(
                "fix ${offset + 1} speed disagrees with its hop",
                expected,
                sample.speedMetersPerSecond.toDouble(),
                1e-3,
            )
        }
    }

    @Test
    fun theAdvanceVariesAroundTheAveragePace() {
        val hops = gpsHopsOf(fabricate().samples)
        val mean = hops.average()
        val stddev = sqrt(hops.sumOf { (it - mean) * (it - mean) } / hops.size)

        assertTrue("hop stddev $stddev m is flat against a $mean m mean", stddev > mean * 0.04)
        assertTrue("a hop of ${hops.min()} m against a $mean m mean", hops.min() > mean * 0.7)
        assertTrue("a hop of ${hops.max()} m against a $mean m mean", hops.max() < mean * 1.3)
    }

    @Test
    fun theChordsTotalThePlannedDistanceWithinTheCorners() {
        // The plan advances along the route; a chord across a corner is shorter than the arc it cuts,
        // which is the only place the two totals can differ.
        val hops = hopsOf(fabricate().samples)
        assertEquals(distanceMeters, hops.sum(), distanceMeters * 0.02)
    }

    @Test
    fun theWanderDoesNotReplayOnAFixedFixPeriod() {
        val route = TrackFabricator.insetFence(square)
        val offsets = fabricate().samples.map { GeoMath.distanceToPolygonEdge(it.point, route) }
        // The generator this replaced swayed on `sin(2 * PI * index / 16)`: 80 s of period, so the
        // offset 16 fixes later was the same value plus noise and the correlation sat near 0.9.
        // A wander parameterised by the distance run has two channels of different wavelength, so
        // the old lag carries no echo of the old sway.
        val lag = 16
        assertTrue("too short to measure a lag of $lag", offsets.size > lag * 3)
        val correlation = correlation(offsets.dropLast(lag), offsets.drop(lag))
        assertTrue("offsets correlate $correlation at a lag of $lag fixes", correlation < 0.6)
    }

    @Test
    fun everyFixStaysInsideTheFenceTheCallerHandedIn() {
        fabricate().samples.forEachIndexed { index, sample ->
            assertTrue("fix $index left the fence", GeoMath.contains(sample.point, square))
        }
    }

    @Test
    fun theSamePlanGivesTheSameTrack() {
        assertEquals(fabricate().samples, fabricate().samples)
    }

    private fun fabricate(): TrackFabricator.FabricatedTrack {
        val plan = TrackFabricator.Plan(
            distanceMeters = distanceMeters,
            durationMillis = durationMillis,
            fenceRing = square,
            startEpochMillis = 1_760_000_000_000L,
            random = Random(11),
        )
        return TrackFabricator.fabricate(plan).getOrThrow()
    }

    private fun hopsOf(samples: List<TrackSample>): List<Double> =
        samples.zipWithNext { a, b -> GeoMath.distanceMeters(a.point, b.point) }

    /**
     * 只量两个 GPS 定点之间的位移：网络补点行按官方形态把坐标钉在上一个点上（位移 0），补点结束后
     * 的那一跳又把整段补点的距离一次补齐（一跳五六倍），两者都不是「步长抖动」，量出来会把带宽撑爆。
     */
    private fun gpsHopsOf(samples: List<TrackSample>): List<Double> =
        samples.zipWithNext { a, b -> a to b }
            .filter { (a, b) -> a.locType == 1 && b.locType == 1 }
            .map { (a, b) -> GeoMath.distanceMeters(a.point, b.point) }

    private fun correlation(xs: List<Double>, ys: List<Double>): Double {
        val mx = xs.average()
        val my = ys.average()
        var covariance = 0.0
        var varianceX = 0.0
        var varianceY = 0.0
        for (index in xs.indices) {
            val dx = xs[index] - mx
            val dy = ys[index] - my
            covariance += dx * dy
            varianceX += dx * dx
            varianceY += dy * dy
        }
        if (varianceX <= 0.0 || varianceY <= 0.0) return 0.0
        return covariance / sqrt(varianceX * varianceY)
    }
}
