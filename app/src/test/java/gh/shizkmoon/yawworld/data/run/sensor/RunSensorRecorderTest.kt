package gh.shizkmoon.yawworld.data.run.sensor

import android.hardware.SensorManager
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sensor layer's arithmetic: a lifetime step counter becomes a run delta, a reset does not
 * become a negative count, and a missing sensor produces zero rather than a plausible-looking
 * number.
 */
class RunSensorRecorderTest {
    @Test
    fun aDeviceWithNoSensorsReportsZeroAndNoAvailability() {
        val recorder = RunSensorRecorder.NONE

        recorder.start(1_000L)
        val summary = recorder.stop()

        assertFalse(recorder.isActive)
        assertEquals(RunSensorSummary.NONE, summary)
        assertEquals(StepSource.NONE, summary.stepSource)
        assertEquals(0, summary.steps)
        assertTrue(summary.heartSamples.isEmpty())
        assertFalse(summary.stepCounterAvailable)
        assertFalse(summary.heartRateAvailable)
    }

    @Test
    fun theFirstCounterValueIsOnlyABaseline() {
        val counter = StepCounterAccumulator()

        counter.onCounter(12_345.0)

        assertEquals(0L, counter.steps)
        assertTrue(counter.hasBaseline)
    }

    @Test
    fun theRunDeltaIsTheDifferenceFromTheFirstFix() {
        val counter = StepCounterAccumulator()
        counter.onCounter(12_345.0)

        counter.onCounter(12_395.0)

        assertEquals(50L, counter.steps)
        assertEquals("the lifetime value must never be the run total", 50L, counter.steps)
    }

    @Test
    fun aCounterResetCountsTheNewCounterFromZero() {
        val counter = StepCounterAccumulator()
        counter.onCounter(12_345.0)
        counter.onCounter(12_395.0)

        // The phone rebooted: the counter restarted at 3.
        counter.onCounter(3.0)
        counter.onCounter(23.0)

        assertEquals(73L, counter.steps)
        assertEquals(1, counter.resets)
    }

    @Test
    fun aCounterThatNeverArrivesCountsNothing() {
        val counter = StepCounterAccumulator()

        assertEquals(0L, counter.steps)
        assertFalse(counter.hasBaseline)
    }

    @Test
    fun theDetectorCountsOnePerEvent() {
        val detector = StepDetectorCounter()
        repeat(3) { detector.onStep() }

        assertEquals(3, detector.steps)
        detector.reset()
        assertEquals(0, detector.steps)

        // A device with neither sensor reports zero and no source, never a plausible number.
        assertEquals(StepSource.NONE, RunSensorSummary.NONE.stepSource)
        assertEquals(0, RunSensorSummary.NONE.steps)
        assertTrue(RunSensorSummary.NONE.heartSamples.isEmpty())
    }

    @Test
    fun heartRateReadingsAreKeptInArrivalOrderAndNonPositiveValuesAreDropped() {
        val buffer = HeartRateBuffer(capacity = 3)

        buffer.add(HeartRateSample(1_000, 0))
        buffer.add(HeartRateSample(2_000, 88))
        buffer.add(HeartRateSample(3_000, 92))
        buffer.add(HeartRateSample(4_000, 95))
        buffer.add(HeartRateSample(5_000, 97))

        assertEquals(listOf(92, 95, 97), buffer.snapshot().map { it.bpm })
        assertEquals(listOf(3_000L, 4_000L, 5_000L), buffer.snapshot().map { it.timestampMillis })
    }

    @Test
    fun withSensorsCopiesTheSummaryOntoTheStoredRunWithoutInventingValues() {
        val run = SavedRun(
            id = "run-1",
            startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
            endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
            durationMillis = 930_000,
            distanceMeters = 1_600,
            checkpointsPassed = 1,
            checkpointsTotal = 2,
            coachName = "王红娟",
            zoneName = "江城大学",
            samples = listOf(
                TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_000, 5f),
            ),
        )
        val summary = RunSensorSummary(
            steps = 1_742,
            heartSamples = listOf(HeartRateSample(2_000, 130)),
            stepCounterAvailable = true,
            stepDetectorAvailable = false,
            heartRateAvailable = true,
            stepSource = StepSource.COUNTER,
        )

        val updated = run.withSensors(summary)

        assertEquals(1_742, updated.totalSteps)
        assertEquals(summary.heartSamples, updated.heartSamples)
        assertTrue(updated.stepCounterAvailable)
        assertTrue(updated.heartRateSensorAvailable)
        assertEquals("unrelated fields survive the copy", 1_600, updated.distanceMeters)
    }

    @Test
    fun aRecorderWhoseListenersNeverRegisteredStillStopsWithAnUnavailableSummary() {
        // No SensorManager stands in for a device where permission denied made every
        // registerListener call impossible: start must not throw, and stop must still answer.
        val recorder = AndroidRunSensorRecorder(
            sensorManager = null,
            sdkInt = 33,
            permissionCheck = { true },
            nowMillis = { 0L },
        )

        recorder.start(1_000L)
        assertTrue(recorder.isActive)

        val summary = recorder.stop()

        assertEquals(RunSensorSummary.NONE, summary)
        assertEquals(StepSource.NONE, summary.stepSource)
        assertEquals(0, summary.steps)
        assertTrue(summary.heartSamples.isEmpty())
        assertFalse(summary.stepCounterAvailable)
        assertFalse(summary.heartRateAvailable)
        assertFalse(recorder.isActive)
    }

    @Test
    fun stopWithoutStartIsSafeAndReportsNothingRecorded() {
        val recorder = AndroidRunSensorRecorder(
            sensorManager = null,
            sdkInt = 33,
            permissionCheck = { true },
            nowMillis = { 0L },
        )

        assertEquals(RunSensorSummary.NONE, recorder.stop())
        assertFalse(recorder.isActive)
    }

    @Test
    fun aGrantedCounterStillBecomesTheRunTotal() {
        // The permission predicate admits the listener; the lifetime counter then contributes
        // only the delta since the run began.
        assertTrue(stepSensorPermissionSatisfied(33, activityRecognitionGranted = true))
        val counter = StepCounterAccumulator()
        counter.onCounter(50_000.0)
        counter.onCounter(50_123.0)

        assertEquals(123L, counter.steps)
    }

    @Test
    fun theScreenGoingOffMovesTheCounterToTheFastestRateAndLightsRestoreIt() {
        assertTrue(
            "两个常量必须不同，不然下面的断言会假通过",
            SensorManager.SENSOR_DELAY_FASTEST != SensorManager.SENSOR_DELAY_NORMAL,
        )
        val delays = mutableListOf<Int>()
        val recorder = recorderRecordingCounterDelays(delays)

        recorder.start(1_000L)
        assertEquals(listOf(SensorManager.SENSOR_DELAY_NORMAL), delays)

        recorder.onScreenState(screenOff = true)
        recorder.onScreenState(screenOff = true)
        assertEquals(
            "重复的息屏广播不重新注册",
            listOf(SensorManager.SENSOR_DELAY_NORMAL, SensorManager.SENSOR_DELAY_FASTEST),
            delays,
        )

        recorder.onScreenState(screenOff = false)
        assertEquals(
            listOf(
                SensorManager.SENSOR_DELAY_NORMAL,
                SensorManager.SENSOR_DELAY_FASTEST,
                SensorManager.SENSOR_DELAY_NORMAL,
            ),
            delays,
        )

        recorder.stop()
    }

    @Test
    fun aScreenThatIsAlreadyOffRegistersTheCounterFastWhenTheRunStarts() {
        val delays = mutableListOf<Int>()
        val recorder = recorderRecordingCounterDelays(delays)

        recorder.onScreenState(screenOff = true)
        assertTrue("没在跑就不碰监听", delays.isEmpty())

        recorder.start(1_000L)
        assertEquals(listOf(SensorManager.SENSOR_DELAY_FASTEST), delays)

        recorder.onScreenState(screenOff = false)
        assertEquals(2, delays.size)
        assertEquals(SensorManager.SENSOR_DELAY_NORMAL, delays.last())

        recorder.stop()
    }

    private fun recorderRecordingCounterDelays(delays: MutableList<Int>): AndroidRunSensorRecorder =
        AndroidRunSensorRecorder(
            sensorManager = null,
            sdkInt = 33,
            permissionCheck = { true },
            nowMillis = { 0L },
            counterRegistrar = { delay ->
                delays += delay
                true
            },
        )
}
