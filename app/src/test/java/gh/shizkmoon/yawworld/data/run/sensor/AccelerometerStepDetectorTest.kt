package gh.shizkmoon.yawworld.data.run.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 加速度计兜底只靠三轴模长的峰谷差与间隔判步。序列按 50 Hz 的采样节奏手写，一次 [walk]
 * 就是若干个落脚回弹；模长含重力，所以静止时在 9.8 附近。
 */
class AccelerometerStepDetectorTest {
    @Test
    fun oneFootfallSwingCountsOneStep() {
        val detector = AccelerometerStepDetector()

        walk(detector, swings = 3, fromMillis = 1_000)

        assertEquals(3L, detector.steps)
    }

    @Test
    fun aSwingShallowerThanTheThresholdIsRestNotAStep() {
        val detector = AccelerometerStepDetector()

        // 0.8 m/s² 的起伏：手持走动时的常态抖动，够不上 1.0 的判定线。
        walk(detector, swings = 4, fromMillis = 1_000, high = 10.4f, low = 9.6f)

        assertEquals(0L, detector.steps)
    }

    @Test
    fun twoPeaksCloserThanTheMinimumIntervalCountOnce() {
        val detector = AccelerometerStepDetector()

        walk(detector, swings = 2, fromMillis = 1_000, gapMillis = 100)

        assertEquals("100 ms 一次是抖动不是两步", 1L, detector.steps)
    }

    @Test
    fun aPeakTwoHundredAndFiftyMillisecondsAfterTheLastOneStillCounts() {
        val detector = AccelerometerStepDetector()

        walk(
            detector,
            swings = 2,
            fromMillis = 1_000,
            gapMillis = AccelerometerStepDetector.MIN_STEP_INTERVAL_MILLIS,
        )

        assertEquals(2L, detector.steps)
    }

    @Test
    fun restingNoiseNeverAddsAStep() {
        val detector = AccelerometerStepDetector()

        var now = 0L
        repeat(200) { index ->
            detector.onMagnitude(9.81f + ((index % 5) - 2) * 0.05f, now)
            now += 20
        }

        assertEquals(0L, detector.steps)
    }

    @Test
    fun aBigSwingRaisesTheThresholdAndGentleStepsWalkItBackDown() {
        val detector = AccelerometerStepDetector()
        assertEquals(AccelerometerStepDetector.MIN_SWING, detector.currentThreshold, 0f)

        // 2.2 m/s² 的峰谷差越过 1.3 的自适应线，阈值抬一格。
        walk(detector, swings = 1, fromMillis = 1_000, high = 12.0f, low = 9.8f)

        assertTrue(detector.currentThreshold > AccelerometerStepDetector.MIN_SWING)

        // 1.1 m/s² 的普通步行：每计一步回落一点，最后停在 1.0，不会把自己关死。
        walk(detector, swings = 20, fromMillis = 5_000, high = 11.0f, low = 9.9f)

        assertEquals(AccelerometerStepDetector.MIN_SWING, detector.currentThreshold, 0.0001f)
    }

    @Test
    fun theThresholdNeverRisesAboveTheAdaptiveLine() {
        val detector = AccelerometerStepDetector()

        walk(detector, swings = 40, fromMillis = 1_000, high = 13.0f, low = 9.0f)

        assertEquals(AccelerometerStepDetector.ADAPTIVE_SWING, detector.currentThreshold, 0.0001f)
        assertEquals(40L, detector.steps)
    }

    @Test
    fun aResetForgetsTheSwingInProgress() {
        val detector = AccelerometerStepDetector()
        walk(detector, swings = 2, fromMillis = 1_000)
        assertEquals(2L, detector.steps)

        detector.reset()

        assertEquals(0L, detector.steps)
        assertEquals(AccelerometerStepDetector.MIN_SWING, detector.currentThreshold, 0f)
        walk(detector, swings = 1, fromMillis = 9_000)
        assertEquals(1L, detector.steps)
    }

    @Test
    fun theMagnitudeIsTheLengthOfTheThreeAxes() {
        assertEquals(9.81f, AccelerometerStepDetector.magnitude(0f, 0f, 9.81f), 0.0001f)
        assertEquals(5f, AccelerometerStepDetector.magnitude(3f, 4f, 0f), 0.0001f)
    }

    /** 走 [swings] 次落脚：慢慢抬到 [high]，再落到 [low]，两次落脚之间隔 [gapMillis]。 */
    private fun walk(
        detector: AccelerometerStepDetector,
        swings: Int,
        fromMillis: Long,
        high: Float = 11.8f,
        low: Float = 9.9f,
        gapMillis: Long = 500L,
    ) {
        var now = fromMillis
        repeat(swings) {
            detector.onMagnitude(9.8f, now)
            detector.onMagnitude(high, now + 100)
            detector.onMagnitude(low, now + 200)
            now += gapMillis
        }
    }
}
