package com.campusrun.client.data.run.sensor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/** One heart-rate reading, stamped with the device wall clock when the event arrived. */
data class HeartRateSample(
    val timestampMillis: Long,
    val bpm: Int,
)

/** Which sensor produced [RunSensorSummary.steps]. */
enum class StepSource {
    /** `TYPE_STEP_COUNTER`: the run's step count is its lifetime delta over the run window. */
    COUNTER,

    /** `TYPE_STEP_DETECTOR`: one event per step, used only when the counter is unusable. */
    DETECTOR,

    /** No step sensor delivered anything; [RunSensorSummary.steps] is 0, not a guess. */
    NONE,
}

/**
 * What the sensor layer observed between [RunSensorRecorder.start] and
 * [RunSensorRecorder.stop].
 *
 * The three `...Available` flags say whether a listener was actually registered, not merely
 * whether the phone advertises the sensor. A sensor that exists but cannot be read (for example
 * when the runtime permission is missing) is reported as unavailable, because no sample arrived.
 */
data class RunSensorSummary(
    val steps: Int = 0,
    val heartSamples: List<HeartRateSample> = emptyList(),
    val stepCounterAvailable: Boolean = false,
    val stepDetectorAvailable: Boolean = false,
    val heartRateAvailable: Boolean = false,
    val stepSource: StepSource = StepSource.NONE,
) {
    companion object {
        /** The honest summary of a device with no step or heart-rate sensor. */
        val NONE = RunSensorSummary()
    }
}

/**
 * Collects steps and heart rate for exactly one run window.
 *
 * [start] begins listening; [stop] unregisters and returns what was observed. Implementations
 * must never read sensors while no run is active, and must tolerate a sensor that vanishes
 * mid-run (the listener is unregistered rather than left to throw).
 */
interface RunSensorRecorder {
    val isActive: Boolean

    /**
     * 自 [start] 以来累计的步数（[RunSensorSummary.steps] 的实时读数）。
     *
     * 给 10 秒采样用的轻量快照：调用方每 10 秒读一次、自己求差，传感器回调里仍然只做累加。
     * 没有任何步数来源（无传感器、无权限、未开始）时返回 0，不猜测。
     */
    val currentSteps: Long get() = 0L

    fun start(atMillis: Long)

    fun stop(): RunSensorSummary

    companion object {
        /** A recorder for callers that know the device has no sensors (demo, tests). */
        val NONE: RunSensorRecorder = object : RunSensorRecorder {
            override val isActive: Boolean = false
            override fun start(atMillis: Long) = Unit
            override fun stop(): RunSensorSummary = RunSensorSummary.NONE
        }
    }
}

/**
 * A sensor runtime permission, named without Android types so the request plan can be tested on
 * the JVM.
 */
enum class SensorPermission {
    ACTIVITY_RECOGNITION,
    BODY_SENSORS,
}

/**
 * Which sensor permissions a live run still has to ask for.
 *
 * `ACTIVITY_RECOGNITION` guards the step sensors from API 29 (Android 10); before that they need
 * no runtime grant. `BODY_SENSORS` is install-time until API 33 and a runtime dialog from 33, and
 * asking for it on a phone without a heart-rate sensor would only produce a pointless prompt.
 */
fun sensorPermissionsToRequest(
    sdkInt: Int,
    heartRateSensorPresent: Boolean,
    activityRecognitionGranted: Boolean,
    bodySensorsGranted: Boolean,
): Set<SensorPermission> = buildSet {
    if (sdkInt >= Build.VERSION_CODES.Q && !activityRecognitionGranted) {
        add(SensorPermission.ACTIVITY_RECOGNITION)
    }
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU && heartRateSensorPresent && !bodySensorsGranted) {
        add(SensorPermission.BODY_SENSORS)
    }
}

/**
 * Whether the step sensors may be registered.
 *
 * A missing runtime grant is not fatal: [AndroidRunSensorRecorder] then registers nothing and
 * reports the sensors unavailable, while the run keeps recording location.
 */
fun stepSensorPermissionSatisfied(sdkInt: Int, activityRecognitionGranted: Boolean): Boolean =
    sdkInt < Build.VERSION_CODES.Q || activityRecognitionGranted

/**
 * Turns the raw `TYPE_STEP_COUNTER` value into steps taken since the run started.
 *
 * `TYPE_STEP_COUNTER` reports steps since boot, so the first event after [start] is a baseline,
 * never a run count. A value that goes backwards means the counter was reset (or wrapped); the
 * new value is then the steps taken since the reset, so it is added as-is instead of producing a
 * negative delta. The arithmetic lives here, away from Android, so the reset path is testable.
 */
class StepCounterAccumulator {
    private var lastRaw: Double? = null
    private var total: Long = 0

    /** True once the baseline event has arrived. */
    val hasBaseline: Boolean get() = lastRaw != null

    var resets: Int = 0
        private set

    val steps: Long get() = total

    fun onCounter(raw: Double) {
        val previous = lastRaw
        if (previous == null) {
            lastRaw = raw
            return
        }
        if (raw >= previous) {
            total += (raw - previous).roundToInt().toLong().coerceAtLeast(0L)
        } else {
            resets++
            total += raw.roundToInt().toLong().coerceAtLeast(0L)
        }
        lastRaw = raw
    }

    fun reset() {
        lastRaw = null
        total = 0
        resets = 0
    }
}

/** Counts `TYPE_STEP_DETECTOR` events; one event is one step on devices with no counter. */
class StepDetectorCounter {
    private var total = 0

    val steps: Int get() = total

    fun onStep() {
        total++
    }

    fun reset() {
        total = 0
    }
}

/** A bounded, append-only buffer for heart-rate readings. */
class HeartRateBuffer(private val capacity: Int = MAX_SAMPLES) {
    private val samples = ArrayList<HeartRateSample>(capacity.coerceAtMost(256))

    fun add(sample: HeartRateSample) {
        if (sample.bpm <= 0) return
        if (samples.size == capacity) samples.removeAt(0)
        samples += sample
    }

    fun snapshot(): List<HeartRateSample> = samples.toList()

    fun clear() = samples.clear()

    companion object {
        /** About eleven hours at one reading per four seconds; far more than a campus run. */
        const val MAX_SAMPLES = 10_000
    }
}

/**
 * Android implementation over [SensorManager].
 *
 * Step counting prefers `TYPE_STEP_COUNTER` and falls back to `TYPE_STEP_DETECTOR` only when the
 * counter is missing or cannot be registered. Heart rate is recorded as it arrives; when the
 * device has no heart-rate sensor, [RunSensorSummary.heartRateAvailable] is false and
 * [RunSensorSummary.heartSamples] stays empty rather than being filled with a made-up rate.
 *
 * Registration can fail for a permission the manifest does not grant: Android 10+ requires
 * `ACTIVITY_RECOGNITION` for the step sensors and `BODY_SENSORS` for heart rate. Those failures
 * are reported as "unavailable" instead of crashing the run.
 */
class AndroidRunSensorRecorder internal constructor(
    private val sensorManager: SensorManager?,
    private val sdkInt: Int,
    private val permissionCheck: (String) -> Boolean,
    private val nowMillis: () -> Long,
) : RunSensorRecorder, SensorEventListener {
    constructor(
        context: Context,
        nowMillis: () -> Long = System::currentTimeMillis,
    ) : this(
        sensorManager = context.applicationContext
            .getSystemService(Context.SENSOR_SERVICE) as? SensorManager,
        sdkInt = Build.VERSION.SDK_INT,
        permissionCheck = { permission ->
            ContextCompat.checkSelfPermission(
                context.applicationContext,
                permission,
            ) == PackageManager.PERMISSION_GRANTED
        },
        nowMillis = nowMillis,
    )

    private val stepCounter = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    private val stepDetector = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val heartRate = sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)

    private val lock = Any()
    private var active = false
    private var runStartedAtMillis = 0L
    private var accumulator = StepCounterAccumulator()
    private val detector = StepDetectorCounter()
    private val heartBuffer = HeartRateBuffer()
    private var counterRegistered = false
    private var detectorRegistered = false
    private var heartRegistered = false
    private var stepSource = StepSource.NONE

    override val isActive: Boolean get() = synchronized(lock) { active }

    override val currentSteps: Long
        get() = synchronized(lock) { if (active) countedSteps() else 0L }

    override fun start(atMillis: Long) {
        synchronized(lock) {
            if (active) return
            active = true
            runStartedAtMillis = atMillis
            accumulator.reset()
            detector.reset()
            heartBuffer.clear()
            counterRegistered = false
            detectorRegistered = false
            heartRegistered = false
            stepSource = StepSource.NONE
        }

        val canStep = hasActivityRecognition() && sensorManager != null
        val canHeart = hasBodySensors() && sensorManager != null

        if (canStep && stepCounter != null) {
            counterRegistered = register(stepCounter)
        }
        // The detector only fills the gap the counter leaves; running both would double-count.
        if (canStep && !counterRegistered && stepDetector != null) {
            detectorRegistered = register(stepDetector)
        }
        if (canHeart && heartRate != null) {
            heartRegistered = register(heartRate)
        }

        synchronized(lock) {
            stepSource = when {
                counterRegistered -> StepSource.COUNTER
                detectorRegistered -> StepSource.DETECTOR
                else -> StepSource.NONE
            }
        }
    }

    override fun stop(): RunSensorSummary {
        val summary = synchronized(lock) {
            if (!active) return RunSensorSummary.NONE
            RunSensorSummary(
                steps = countedSteps().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                heartSamples = heartBuffer.snapshot(),
                stepCounterAvailable = counterRegistered,
                stepDetectorAvailable = detectorRegistered,
                heartRateAvailable = heartRegistered,
                stepSource = stepSource,
            )
        }
        unregisterAll()
        synchronized(lock) {
            active = false
        }
        return summary
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val event = event ?: return
        synchronized(lock) {
            if (!active) return
            when (event.sensor.type) {
                Sensor.TYPE_STEP_COUNTER -> {
                    if (event.values.isNotEmpty()) accumulator.onCounter(event.values[0].toDouble())
                }
                Sensor.TYPE_STEP_DETECTOR -> {
                    if (event.values.isNotEmpty() && event.values[0] > 0f) detector.onStep()
                }
                Sensor.TYPE_HEART_RATE -> {
                    if (event.values.isNotEmpty()) {
                        heartBuffer.add(
                            HeartRateSample(
                                // A reading can never predate the run it belongs to.
                                timestampMillis = nowMillis().coerceAtLeast(runStartedAtMillis),
                                bpm = event.values[0].roundToInt(),
                            ),
                        )
                    }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** 当前步数来源的累计值；调用方必须已持有 [lock]。 */
    private fun countedSteps(): Long = when (stepSource) {
        StepSource.COUNTER -> accumulator.steps
        StepSource.DETECTOR -> detector.steps.toLong()
        StepSource.NONE -> 0L
    }

    /** A sensor can disappear at any time; losing it ends that stream, not the run. */
    private fun unregisterAll() {
        val manager = sensorManager ?: return
        runCatching { manager.unregisterListener(this) }
        counterRegistered = false
        detectorRegistered = false
        heartRegistered = false
    }

    private fun register(sensor: Sensor): Boolean {
        val manager = sensorManager ?: return false
        return try {
            // The counter and detector are event-driven and heart rate updates on change; NORMAL
            // is the platform's own cadence for all three.
            val delay = SensorManager.SENSOR_DELAY_NORMAL
            manager.registerListener(this, sensor, delay)
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            // Some OEM sensor HALs throw when the sensor is present but not usable.
            false
        }
    }

    private fun hasActivityRecognition(): Boolean =
        stepSensorPermissionSatisfied(
            sdkInt = sdkInt,
            activityRecognitionGranted =
            permissionCheck(Manifest.permission.ACTIVITY_RECOGNITION),
        )

    private fun hasBodySensors(): Boolean =
        permissionCheck(Manifest.permission.BODY_SENSORS)
}
