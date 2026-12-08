package gh.shizkmoon.yawworld.data.run.sensor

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
import kotlin.math.sqrt

/** One heart-rate reading, stamped with the device wall clock when the event arrived. */
data class HeartRateSample(
    val timestampMillis: Long,
    val bpm: Int,
)

/** Which sensor produced [RunSensorSummary.steps]. */
enum class StepSource {
    /** `TYPE_STEP_COUNTER`: the run's step count is its lifetime delta over the run window. */
    COUNTER,

    /** `TYPE_STEP_DETECTOR`: one event per step. Runs alongside the counter, never instead. */
    DETECTOR,

    /**
     * `TYPE_ACCELEROMETER`: peak detection on the magnitude of the three axes, one step per
     * footfall swing. It needs no permission at all, so it is the lane still producing steps on a
     * phone with no step sensor and on one where `ACTIVITY_RECOGNITION` was refused.
     */
    ACCELEROMETER,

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
     * 读就是结算：调用方每拍（跑步计时 1 秒）读一次，三路来源在这一刻各自交增量、截断、融合、累加，
     * 传感器回调里只累加原始值。所以一秒内连读两次不会多算，第二次增量为 0。没有任何步数来源
     * （无传感器、无权限、未开始）时返回 0，不猜测。
     */
    val currentSteps: Long get() = 0L

    fun start(atMillis: Long)

    fun stop(): RunSensorSummary

    /**
     * 屏幕亮灭。默认什么都不做：测试替身和 [NONE] 不必关心屏幕。
     *
     * 真实现用它把 `TYPE_STEP_COUNTER` 的采样率在息屏时提到最快、亮屏时换回来。理由在硬件那边：
     * 计数器在默认速率下息屏后会被系统压到更低甚至停发，手机在口袋里时步数就断流了。
     */
    fun onScreenState(screenOff: Boolean) = Unit

    /**
     * 丢掉自上次结算以来攒下的增量。暂停→续跑时调一次。
     *
     * 暂停不撤传感器，三路累计值照涨；不丢的话续跑第一拍会把整段暂停的步数当成一拍算进来，
     * 每路截到 8 步之后平均出来仍是 8 步。已经结算进 [currentSteps] 的部分不动：引擎那一侧看的
     * 是累计值，它只能增不能减。
     */
    fun discardPendingSteps() = Unit

    companion object {
        /** A recorder for callers that know the device has no sensors (tests). */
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

/** Counts `TYPE_STEP_DETECTOR` events; one event is one step. */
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

/**
 * 三路步数来源的融合，照官方 7.2.70 的结算规则。
 *
 * 每次 [settle]（调用方读 [RunSensorRecorder.currentSteps] 的节奏，跑步计时一秒一拍）取每路自上次
 * 结算以来的增量，单路先截到 [MAX_STEPS_PER_SETTLE] 步；三路增量都大于 0 时取三者平均并四舍五入，
 * 否则按 counter > detector > accelerometer 的顺序取第一路非零增量；融合结果再截一次
 * [MAX_STEPS_PER_SETTLE] 才累加进 [steps]。
 *
 * 两道截断不是重复：单路截断防一路在一次结算里爆出几十步（设备补发积压事件、加速度计把一次晃动
 * 判成多步），融合后的截断防平均把三路的长增量叠起来。走路一秒 2～3 步，8 步只在跑起来或结算被
 * 推迟时才碰得上，秒级的正常节奏不会被削。
 *
 * 各路传进来的是自己的**累计**值（[onCounterTotal] 等），最后一次读到的位置记在 consumed 里求差：
 * 传感器回调因此只做转发，差值与截断全在这里，也不会因为一拍里读两次而多算。
 */
class StepFusion {
    private var counterTotal = 0L
    private var detectorTotal = 0L
    private var accelerometerTotal = 0L

    private var consumedCounter = 0L
    private var consumedDetector = 0L
    private var consumedAccelerometer = 0L

    /** 已结算过的步数，也就是 [RunSensorRecorder.currentSteps] 报的数。 */
    var steps: Long = 0L
        private set

    /**
     * 上一次结算采信的来源。一路都没新增步数的那一拍保留上一次的值，不然跑着跑着会话里的来源会
     * 掉回 [StepSource.NONE]。三路都出数时按优先级报 [StepSource.COUNTER]：枚举只有一个位置，
     * 而平均里本来也含它那一分量。
     */
    var lastSource: StepSource = StepSource.NONE
        private set

    fun onCounterTotal(total: Long) {
        counterTotal = total
    }

    fun onDetectorTotal(total: Long) {
        detectorTotal = total
    }

    fun onAccelerometerTotal(total: Long) {
        accelerometerTotal = total
    }

    /** 结算一拍，返回这一拍加进去的步数。没有新增时返回 0，[steps] 不动。 */
    fun settle(): Int {
        val counter = (counterTotal - consumedCounter).coerceIn(0L, MAX_STEPS_PER_SETTLE)
        val detector = (detectorTotal - consumedDetector).coerceIn(0L, MAX_STEPS_PER_SETTLE)
        val accelerometer =
            (accelerometerTotal - consumedAccelerometer).coerceIn(0L, MAX_STEPS_PER_SETTLE)
        // 超出上限的部分丢掉而不是留到下一拍：结算周期固定一秒，攒着只会让下一拍也贴上限。
        consumedCounter = counterTotal
        consumedDetector = detectorTotal
        consumedAccelerometer = accelerometerTotal

        val fused = when {
            counter > 0 && detector > 0 && accelerometer > 0 ->
                ((counter + detector + accelerometer) / 3.0).roundToInt().toLong()
            counter > 0 -> counter
            detector > 0 -> detector
            accelerometer > 0 -> accelerometer
            else -> 0L
        }
        val settled = fused.coerceAtMost(MAX_STEPS_PER_SETTLE).toInt()
        if (settled > 0) {
            steps += settled
            lastSource = when {
                counter > 0 -> StepSource.COUNTER
                detector > 0 -> StepSource.DETECTOR
                else -> StepSource.ACCELEROMETER
            }
        }
        return settled
    }

    /**
     * 把三路的 consumed 拉到各自的最新累计值，丢掉自上次结算以来攒下的增量。
     *
     * 只动「还没结算」的那一段：[steps] 不变，传感器累计值也不动，所以下一拍的增量从这一刻
     * 重新起算。
     */
    fun discardPending() {
        consumedCounter = counterTotal
        consumedDetector = detectorTotal
        consumedAccelerometer = accelerometerTotal
    }

    fun reset() {
        counterTotal = 0L
        detectorTotal = 0L
        accelerometerTotal = 0L
        consumedCounter = 0L
        consumedDetector = 0L
        consumedAccelerometer = 0L
        steps = 0L
        lastSource = StepSource.NONE
    }

    companion object {
        /** 一拍最多算 8 步，官方的单路与融合后两道截断都是这个数。 */
        const val MAX_STEPS_PER_SETTLE = 8L
    }
}

/**
 * 加速度计兜底计步：把三轴模长 `sqrt(x²+y²+z²)` 当一维信号做峰值检测，一次落脚计一步。
 *
 * 只看模长，不看姿态，所以手机怎么拿都能用；这也是它不需要任何权限的原因。三个门槛：
 *
 * - **峰谷差 ≥ 阈值**，默认 [MIN_SWING]（1.0 m/s²）。模长里含重力，手机不动时它在 9.81 附近只抖
 *   零点零几；一步的落脚峰谷差远大于这个数，1.0 卡在抖动与落脚之间。
 * - **峰谷差 ≥ [ADAPTIVE_SWING]（1.3 m/s²）时把阈值抬高 [ADAPT_STEP]，上限 [ADAPTIVE_SWING]**。
 *   跑起来或手机在兜里被颠时峰谷差本来就大，固定阈值会把一次摆动数成两步；阈值再抬高就会开始
 *   漏掉正常步行，所以天花板停在 1.3。每计一步回落 [ADAPT_FALL]，慢下来后自己回到 1.0。
 * - **两次计步间隔 ≥ [MIN_STEP_INTERVAL_MILLIS]（250 ms）**。每秒最多 4 步；摆臂和步频在 1～3 Hz，
 *   250 ms 正好挡掉同一次摆动里的第二个峰。阈值起点与自适应线按官方反编译口径是 1.0 / 1.3，
 *   抬升与回落步长看不出官方怎么写，取 0.05 / 0.01，只影响跟手速度，不影响判定位置。
 */
class AccelerometerStepDetector(
    private val minSwing: Float = MIN_SWING,
    private val adaptiveSwing: Float = ADAPTIVE_SWING,
    private val minStepIntervalMillis: Long = MIN_STEP_INTERVAL_MILLIS,
) {
    private var started = false
    private var peak = 0f
    private var lastStepAtMillis: Long? = null
    private var threshold = minSwing

    var steps: Long = 0L
        private set

    /** 当下的判定阈值；它确实在 [MIN_SWING] 与 [ADAPTIVE_SWING] 之间动，测试与调参都看这个。 */
    val currentThreshold: Float get() = threshold

    fun onMagnitude(magnitude: Float, timestampMillis: Long) {
        if (!started) {
            started = true
            peak = magnitude
            return
        }
        if (magnitude > peak) {
            peak = magnitude
            return
        }
        val swing = peak - magnitude
        if (swing < threshold) return
        val previous = lastStepAtMillis
        if (previous != null && timestampMillis - previous < minStepIntervalMillis) {
            // 时间还不够：把峰留着，等真落到下一个谷时再判。清峰会让这一拍的下落变成新基准，
            // 于是同一次摆动稍后必然又被判成一步。
            return
        }
        steps++
        lastStepAtMillis = timestampMillis
        peak = magnitude
        threshold = if (swing >= adaptiveSwing) {
            (threshold + ADAPT_STEP).coerceAtMost(adaptiveSwing)
        } else {
            (threshold - ADAPT_FALL).coerceAtLeast(minSwing)
        }
    }

    fun reset() {
        started = false
        peak = 0f
        lastStepAtMillis = null
        threshold = minSwing
        steps = 0L
    }

    companion object {
        const val MIN_SWING = 1.0f
        const val ADAPTIVE_SWING = 1.3f
        const val MIN_STEP_INTERVAL_MILLIS = 250L
        private const val ADAPT_STEP = 0.05f
        private const val ADAPT_FALL = 0.01f

        /** `TYPE_ACCELEROMETER` 的三轴模长；含重力，所以静止时约等于 9.81。 */
        fun magnitude(x: Float, y: Float, z: Float): Float = sqrt(x * x + y * y + z * z)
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
        /** About eleven hours at one reading per four seconds; far more than any single run. */
        const val MAX_SAMPLES = 10_000
    }
}

/**
 * 计数器监听器的开关：按给定采样率注册一遍，返回是否注上。
 *
 * 抽成参数是为了让 JVM 测试能看见「息屏换成最快采样率、亮屏换回来」这个动作：[Sensor] 与
 * [SensorManager] 的实例在单元测试里造不出来。真实现是 [AndroidRunSensorRecorder] 里的默认值。
 */
internal fun interface StepCounterRegistrar {
    fun registerCounter(delay: Int): Boolean
}

/**
 * Android implementation over [SensorManager].
 *
 * 三路步数来源同时跑：`TYPE_STEP_COUNTER` 看累计值的差，`TYPE_STEP_DETECTOR` 一个事件一步，
 * `TYPE_ACCELEROMETER` 做峰值检测兜底；三路的增量在 [StepFusion] 里按官方规则合成。加速度计不需要
 * 任何权限，所以它能跑到 `ACTIVITY_RECOGNITION` 被拒、甚至机器没有计步硬件的场合，使步数不会变成 0。
 * 心率按达到即记；没有心率传感器时 [RunSensorSummary.heartRateAvailable] 是 false，心率列表空着。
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
    counterRegistrar: StepCounterRegistrar? = null,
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
    private val accelerometerSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val heartRate = sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)

    private val counterRegistrar: StepCounterRegistrar =
        counterRegistrar ?: StepCounterRegistrar { delay ->
            stepCounter?.let { register(it, delay) } ?: false
        }

    private val lock = Any()
    private var active = false
    private var runStartedAtMillis = 0L
    private var accumulator = StepCounterAccumulator()
    private val detector = StepDetectorCounter()
    private val accelerometer = AccelerometerStepDetector()
    private val fusion = StepFusion()
    private val heartBuffer = HeartRateBuffer()
    private var counterRegistered = false
    private var detectorRegistered = false
    private var heartRegistered = false

    /** 屏幕状态由广播驱动，跨线程读写，所以不靠 [lock] 的内存语义。 */
    @Volatile
    private var screenOff = false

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
            accelerometer.reset()
            fusion.reset()
            heartBuffer.clear()
            counterRegistered = false
            detectorRegistered = false
            heartRegistered = false
        }

        // 权限只看 ACTIVITY_RECOGNITION；传感器与管理器缺不缺由注册那一步回答（注册失败就是不可用）。
        val canStep = hasActivityRecognition()
        val canHeart = hasBodySensors()

        // 三路同时跑：官方的结算规则就是拿三路的增量做平均，只有某一路缺席时才退回按优先级取
        // 一路，所以不再「有 counter 就不开 detector」。重复计步由 StepFusion 的截断与平均按住。
        if (canStep) {
            counterRegistered = counterRegistrar.registerCounter(counterDelay())
        }
        if (canStep && stepDetector != null) {
            detectorRegistered = register(stepDetector, SensorManager.SENSOR_DELAY_NORMAL)
        }
        // 加速度计不看 ACTIVITY_RECOGNITION：它不需要权限，是权限被拒或没有计步硬件时唯一还在出数的
        // 来源。GAME（20 ms）能把落脚的峰谷采出来，UI（60 ms）太稀，FASTEST 白耗电。注册失败不进摘要：
        // 万一注不上，三路里永远不会出现 ACCELEROMETER 这个来源，报不出假来源。
        if (accelerometerSensor != null) {
            register(accelerometerSensor, SensorManager.SENSOR_DELAY_GAME)
        }
        if (canHeart && heartRate != null) {
            heartRegistered = register(heartRate, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    override fun stop(): RunSensorSummary {
        val summary = synchronized(lock) {
            if (!active) return RunSensorSummary.NONE
            val steps = countedSteps()
            RunSensorSummary(
                steps = steps.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                heartSamples = heartBuffer.snapshot(),
                stepCounterAvailable = counterRegistered,
                stepDetectorAvailable = detectorRegistered,
                heartRateAvailable = heartRegistered,
                stepSource = fusion.lastSource,
            )
        }
        unregisterAll()
        synchronized(lock) {
            active = false
        }
        return summary
    }

    /**
     * 息屏时把计数器的采样率提到最快，亮屏换回来。
     *
     * 重注册不会丢步：`TYPE_STEP_COUNTER` 是硬件自己的累计值，重注册后的第一帧仍是一个累计值，
     * [StepCounterAccumulator] 接着上一次的 raw 算差，不会把重注册当成一次计数器归零。只在
     * 真的变了才动手里那个监听，免得广播重复发时就反复注册。
     */
    override fun onScreenState(screenOff: Boolean) {
        synchronized(lock) {
            if (this.screenOff == screenOff) return
            this.screenOff = screenOff
            if (!active || !counterRegistered) return
        }
        // 只撤计数器这一路，detector 与心率继续在收；计数器自己记着步数，重注册只换采样率。
        val counter = stepCounter
        if (counter != null) runCatching { sensorManager?.unregisterListener(this, counter) }
        val registered = counterRegistrar.registerCounter(counterDelay())
        synchronized(lock) { counterRegistered = registered }
    }

    override fun discardPendingSteps() {
        synchronized(lock) { fusion.discardPending() }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val event = event ?: return
        synchronized(lock) {
            if (!active) return
            when (event.sensor.type) {
                Sensor.TYPE_STEP_COUNTER -> {
                    if (event.values.isNotEmpty()) {
                        accumulator.onCounter(event.values[0].toDouble())
                        fusion.onCounterTotal(accumulator.steps)
                    }
                }
                Sensor.TYPE_STEP_DETECTOR -> {
                    if (event.values.isNotEmpty() && event.values[0] > 0f) {
                        detector.onStep()
                        fusion.onDetectorTotal(detector.steps.toLong())
                    }
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    if (event.values.size >= 3) {
                        accelerometer.onMagnitude(
                            magnitude = AccelerometerStepDetector.magnitude(
                                event.values[0],
                                event.values[1],
                                event.values[2],
                            ),
                            // event.timestamp 是开机以来的纳秒数，算间隔用它，不用墙钟。
                            timestampMillis = event.timestamp / NANOS_PER_MILLI,
                        )
                        fusion.onAccelerometerTotal(accelerometer.steps)
                    }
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

    /**
     * 结算一拍并返回累计步数；调用方必须已持有 [lock]。
     *
     * 结算只发生在这里：[currentSteps] 和 [stop] 读一次算一拍，传感器回调里只累加各路原始值。
     * 同一拍里连读两次不会多算，因为第二拍的三路增量都已经归零。
     */
    private fun countedSteps(): Long {
        fusion.settle()
        return fusion.steps
    }

    /** A sensor can disappear at any time; losing it ends that stream, not the run. */
    private fun unregisterAll() {
        val manager = sensorManager ?: return
        runCatching { manager.unregisterListener(this) }
        counterRegistered = false
        detectorRegistered = false
        heartRegistered = false
    }

    /** 计数器在息屏时用最快速率，口袋里的步数才不断流；亮屏回默认，省电。 */
    private fun counterDelay(): Int =
        if (screenOff) SensorManager.SENSOR_DELAY_FASTEST else SensorManager.SENSOR_DELAY_NORMAL

    private fun register(sensor: Sensor, delay: Int): Boolean {
        val manager = sensorManager ?: return false
        return try {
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

/** `SensorEvent.timestamp` 的纳秒到毫秒换算。 */
private const val NANOS_PER_MILLI = 1_000_000L
