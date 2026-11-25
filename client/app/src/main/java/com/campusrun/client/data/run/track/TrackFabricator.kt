package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The in-process track fabricator: a complete record's samples and its two 10-second row arrays,
 * built in Kotlin without the Rust core.
 *
 * Two callers need a record the phone never ran:
 *  - `RunViewModel.debugInjectAndFinish`, when 结束并保存 is tapped on an empty track and the live
 *    upload chain still has to be exercised end to end;
 *  - `ui/record`, when the bundled `libcampusrun_core` has no `genRunTrack` symbol (an APK built
 *    from a core that predates it) or the core rejects the plan.
 *
 * The shape is the one [com.campusrun.client.data.run.session.RunSessionController] produces for a
 * real run: GCJ-02 fixes at the official 5 s cadence, 10-second step and speed rows keyed by the
 * same window and the same `queueNum`, row types `5 / 0 / 6`. The Rust generator is the better
 * track (arcs, lap drift, pace and altitude structure, and it passes mandatory points); this one
 * walks a closed tour with a lateral wander, which is what the debug record has always been.
 */
object TrackFabricator {
    /** 冲刺窗口的比例与倍数：真机 616 个窗口里 30 步以上的是少数几个。 */
    private const val SPRINT_WINDOW_CHANCE = 0.04f
    private const val SPRINT_WINDOW_GAIN = 1.35

    /** 一个窗口最少几步：真机有 `stepsNum = 0` 的空窗（暂停），本生成器没有暂停，取 6 作下限。 */
    private const val MIN_WINDOW_STEPS = 6

    /**
     * 真机 616 个窗口的 `stepsNum` 上限本来是 33，24 条全量统计把它推到 36（10 秒 36 步 = 216
     * 步/分）。超过就是冲刺过冲，只由 [SPRINT_WINDOW_CHANCE] 那一档产生。
     */
    private const val MAX_WINDOW_STEPS = 36

    /**
     * 走/停的一段：连续三个窗口步数降到 4..8 步，30 秒段平均下来就低于步频下限，段自己带上
     * `131072`、段内 `speed_json` 行的 `state` 变成 2。真机 198 段里有 6 段是这样（3%）。
     */
    private const val SLOW_STRETCH_WINDOWS = 3
    private const val SLOW_STRETCH_CHANCE = 0.011f
    private const val SLOW_WINDOW_STEPS_MIN = 4
    private const val SLOW_WINDOW_STEPS_MAX = 8

    /** `AMapLocation.getLocationType()`：1 = GPS，4 = 网络定位，5 = 离线缓存。 */
    const val LOCATION_TYPE_GPS = 1
    const val LOCATION_TYPE_NETWORK = 4
    const val LOCATION_TYPE_OFFLINE = 5

    /** `AMapLocation.getGpsAccuracyStatus()` 的 `GPS_ACCURACY_GOOD` 一档（真机 GPS 行全是它）。 */
    const val GPS_ACCURACY_GOOD = 1

    /** 网络补点行的 `radius`：真机那 10 行全是 30.0。 */
    private const val RADIUS_NETWORK = 30.0f

    /**
     * `count`（卫星数）的上界：24 条整场是 0..82，同一版本里 1307621556 是 8..82、1302342824
     * 是 11..81。旧上界 71 只到最初三条样本的最大值。
     */
    private const val SATELLITES_MAX = 82

    /**
     * 长尾 `radius`：24 条里有 13 行超过 100 m，最大 260.45193（同一版本 1302342824 的一行）。
     * 13/12480 不到 0.2%，抽到才写。
     */
    private const val RADIUS_LONG_TAIL_CHANCE = 0.002f
    private const val RADIUS_LONG_TAIL_MIN = 100.0
    private const val RADIUS_LONG_TAIL_MAX = 260.45

    /**
     * 被拒行里的 GPS 定点：真机 115 个被拒行里 45 行 `locType = 1`（网络补点 70 行），其中 `count`
     * 只有 2 或 3 的那部分接收机给不出精度档，行 `bdG = 0`（24 条共 8 行，同一版本 7 行）。
     */
    private const val REJECTED_GPS_SHARE = 0.4f
    private const val REJECTED_GPS_WEAK_SHARE = 0.2f
    private const val WEAK_FIX_SATELLITES_MIN = 2
    private const val WEAK_FIX_SATELLITES_MAX = 3
    private const val REJECTED_GPS_SATELLITES_MIN = 4
    private const val REJECTED_GPS_SATELLITES_MAX = 12
    private const val REJECTED_GPS_RADIUS_MIN = 18.0
    private const val REJECTED_GPS_RADIUS_MAX = 36.0

    /**
     * `type = 3` 行（`changeInArea(false)`，出了围栏）：同一版本 230/4877 = 4.7%，24 条里每条
     * 都有，1..96 行连成一段。生成器没有逐点围栏状态，所以把一段场内定的行标成 3，几何不动。
     * 占比直接生效，没有概率门：少写一个门，期望占比就是 4.7%；带门的时候只有六成轨迹有这一段，
     * 总体掉到 2.8%，与注释和真机都对不上。
     */
    private const val TYPE_OUT_OF_FENCE_SHARE = 0.047

    /**
     * 锁死的步距：24 条里两条整场锁成一个值（8.97610263824463 / 99.94087409973136），另 22 条全是
     * 0.0。这两个值跟里程、步数都不成比例（不是真步长），所以照观测幅度抽，不按步长算。
     */
    private const val STEP_DISTANCE_CHANCE = 0.08f
    private const val STEP_DISTANCE_MIN = 8.0
    private const val STEP_DISTANCE_MAX = 100.0

    /** 补点行连续出现的行数区间：真机是 1..6 行的整段。 */
    private const val REJECTED_BURST_MIN = 3
    private const val REJECTED_BURST_MAX = 6

    /** 补点行占总行数的目标比例：真机 14/1241 = 1.13%。 */
    private const val REJECTED_ROW_SHARE = 0.011

    /** `type = 2` 行的占比：真机 13/1241 = 1.05%，形态与被接收的行一致。 */
    private const val TYPE_TWO_SHARE = 0.010

    /** Official sampling cadence of the live recorder (``.agents/knowledge/run-session-contract.md``). */
    const val SAMPLE_INTERVAL_MILLIS = 5_000L

    /** Route length below which a lap cannot be walked: 100 m, the upload gate's own floor. */
    private const val MIN_ROUTE_METERS = 100.0

    /**
     * How far the fence ring is pulled toward its centroid, as a fraction of each vertex's distance
     * to it. Large enough that the ±0.9 m lateral wander cannot cross the fence, small enough that
     * the loop is not a dot.
     */
    private const val FENCE_INSET = 0.15

    /** Metres per degree of latitude; good to a few centimetres at campus latitudes. */
    private const val METERS_PER_DEGREE_LATITUDE = 111_320.0

    /** Starting ellipsoidal height of the altitude wander, in metres. */
    private const val ALTITUDE_BASE_METERS = 16.0

    /**
     * Lateral wander: two smooth channels, one per axis, each the sum of a metre-parameterised
     * sinusoid and a per-fix jitter. Amplitude plus jitter stays near 1.2 m so the ±0.9 m band the
     * inset ring was chosen for still holds.
     */
    private const val WANDER_AMPLITUDE_METERS = 0.9
    private const val WANDER_NORTH_WAVELENGTH_METERS = 80.0
    private const val WANDER_EAST_WAVELENGTH_METERS = 97.0
    private const val WANDER_JITTER_METERS = 0.3

    /**
     * Pace structure of the per-fix advance. The signed average is the baseline; a slow swell, a
     * ripple, a shorter shift and a mean-reverting wobble ride on top of it, and the advances are
     * renormalised afterwards so the total stays [Plan.distanceMeters].
     */
    private const val PACE_SWELL_FRACTION = 0.055
    private const val PACE_SWELL_WAVELENGTH_METERS = 1750.0
    private const val PACE_RIPPLE_FRACTION = 0.03
    private const val PACE_RIPPLE_WAVELENGTH_METERS = 540.0
    private const val PACE_SHIFT_FRACTION = 0.02
    private const val PACE_SHIFT_WAVELENGTH_METERS = 155.0
    private const val PACE_WOBBLE_FRACTION = 0.015
    private const val PACE_MIN_FACTOR = 0.88
    private const val PACE_MAX_FACTOR = 1.12

    /** Steps per minute drawn when the caller asks for "whatever a runner does" (`0`). */
    const val MIN_AUTO_STEP_FREQUENCY = 96
    const val MAX_AUTO_STEP_FREQUENCY = 120

    /** What to build. Coordinates are GCJ-02; times are phone-wall-clock epoch milliseconds. */
    data class Plan(
        val distanceMeters: Double,
        val durationMillis: Long,
        /** The run area's ring, **not** inset: [fabricate] pulls it in by [FENCE_INSET]. */
        val fenceRing: List<GeoPoint>,
        val startEpochMillis: Long,
        /**
         * Points the runner picked on the map, in visit order. Empty walks the fence ring; one or
         * more walk those points as a closed loop, which is the "route through the pins" shape the
         * record page asks for. They are used as given: unlike the fence ring they are not inset,
         * because pulling a pin the runner placed would move the route away from it.
         */
        val waypoints: List<GeoPoint> = emptyList(),
        /** Steps per minute; `0` draws one in [MIN_AUTO_STEP_FREQUENCY]..[MAX_AUTO_STEP_FREQUENCY]. */
        val stepFrequency: Int = 0,
        /** `RunRuleModel.timeInterval`: the segmentation length every row's `queueNum` uses. */
        val timeIntervalSeconds: Int = 0,
        /**
         * Seeded by the caller, never by the clock: the same plan must produce the same record, or
         * a test cannot pin the shape and a retry would upload a different track than it saved.
         */
        val random: Random,
    )

    /** One fabricated record: the trajectory, both 10-second arrays and their total. */
    data class FabricatedTrack(
        val samples: List<TrackSample>,
        val stepsPerTenSec: List<StepsPerTenSec>,
        val speedPerTenSec: List<SpeedPerTenSec>,
        /** Sum of the step rows; what `SavedRun.totalSteps` carries. */
        val totalSteps: Int,
        /** Length of the closed route the walk followed, in metres. */
        val routeMeters: Double,
    )

    /**
     * Build the record, or fail with the sentence saying why the plan cannot produce one.
     *
     * Failures are the caller's to word: a debug tap says 「无法注入调试记录」, the record page says
     * whatever the plan is missing. The exception's message is the technical reason, not UI copy.
     */
    fun fabricate(plan: Plan): Result<FabricatedTrack> {
        if (!plan.distanceMeters.isFinite() || plan.distanceMeters <= 0.0) {
            return Result.failure(IllegalArgumentException("distance must be positive"))
        }
        if (plan.durationMillis <= 0L) {
            return Result.failure(IllegalArgumentException("duration must be positive"))
        }
        val ring = plan.fenceRing.filter { it.isValid }
        if (ring.size < 3) {
            return Result.failure(IllegalArgumentException("fence ring needs three vertices"))
        }
        val route = routeOf(ring, plan.waypoints)
        val arcStarts = DoubleArray(route.size)
        var routeMeters = 0.0
        for (index in route.indices) {
            arcStarts[index] = routeMeters
            routeMeters += GeoMath.distanceMeters(route[index], route[(index + 1) % route.size])
        }
        if (routeMeters < MIN_ROUTE_METERS) {
            return Result.failure(
                IllegalArgumentException("route is ${routeMeters.toInt()} m, under $MIN_ROUTE_METERS m"),
            )
        }

        val sampleCount = (plan.durationMillis / SAMPLE_INTERVAL_MILLIS).toInt() + 1
        if (sampleCount < 2) {
            return Result.failure(IllegalArgumentException("duration is shorter than one sample"))
        }
        val random = plan.random
        var altitudeWalk = (random.nextDouble() - 0.5) * 4.0
        // Parameterised by metres along the loop rather than by vertex, so a route shorter than the
        // requested distance simply laps.
        val baseSpeed = plan.distanceMeters / (plan.durationMillis / 1000.0)
        val hops = paceHops(sampleCount, baseSpeed, plan.distanceMeters, random)
        val samples = ArrayList<TrackSample>(sampleCount)
        var travelled = 0.0
        var segment = 0
        for (index in 0 until sampleCount) {
            if (index > 0) travelled += hops[index]
            val arc = travelled % routeMeters
            if (arc < arcStarts[segment]) segment = 0
            while (segment + 1 < route.size && arcStarts[segment + 1] <= arc) segment++
            val from = route[segment]
            val to = route[(segment + 1) % route.size]
            val segmentMeters = GeoMath.distanceMeters(from, to)
            val along = if (segmentMeters <= 0.0) {
                0.0
            } else {
                ((arc - arcStarts[segment]) / segmentMeters).coerceIn(0.0, 1.0)
            }
            val baseLatitude = from.latitude + (to.latitude - from.latitude) * along
            val baseLongitude = from.longitude + (to.longitude - from.longitude) * along

            // Lateral wander: one channel per axis, both functions of the distance run rather than
            // of the fix index, so a long run never replays the same sway on a fixed period and the
            // offset stays continuous through a corner. Wide enough that the trajectory is not a
            // straight line, narrow enough to stay inside the inset ring.
            val north = WANDER_AMPLITUDE_METERS *
                sin(2 * PI * travelled / WANDER_NORTH_WAVELENGTH_METERS) +
                (random.nextDouble() * 2 - 1) * WANDER_JITTER_METERS
            val east = WANDER_AMPLITUDE_METERS *
                sin(2 * PI * travelled / WANDER_EAST_WAVELENGTH_METERS) +
                (random.nextDouble() * 2 - 1) * WANDER_JITTER_METERS
            val latitude = baseLatitude + north / METERS_PER_DEGREE_LATITUDE
            val longitude = baseLongitude +
                east / (METERS_PER_DEGREE_LATITUDE * cos(Math.toRadians(baseLatitude)).coerceAtLeast(0.01))

            // Ellipsoidal height: a slow random walk, not a sinusoid — the barometer holds its
            // last reading and drifts, with a per-fix jitter on top.
            altitudeWalk = 0.93 * altitudeWalk + (random.nextDouble() - 0.5) * 1.4
            val altitude = ALTITUDE_BASE_METERS + altitudeWalk + (random.nextDouble() - 0.5) * 0.5

            val fix = GeoPoint(
                latitude = latitude,
                longitude = longitude,
                system = CoordinateSystem.GCJ02,
                altitudeMeters = altitude,
            )

            // Reported speed is the hop over the sampling interval, measured on the fix just placed,
            // which is the same quantity the row writer derives `bdS` from: a fix's position and its
            // speed cannot disagree. The start fix borrows the first hop: it has no previous fix,
            // and the upload writer zeroes its speed.
            val hopMeters = samples.lastOrNull()?.let { GeoMath.distanceMeters(it.point, fix) }
                ?: hops[1]
            val speed = (hopMeters / (SAMPLE_INTERVAL_MILLIS / 1000.0)).toFloat()

            samples.add(
                TrackSample(
                    point = fix,
                    timestampMillis = plan.startEpochMillis + index * SAMPLE_INTERVAL_MILLIS,
                    accuracyMeters = radiusMeters(random),
                    altitudeMeters = altitude,
                    // 真机 `count` 是 6..71、中位 48 的卫星数（1241 行）。前三个点钉在高位：
                    // 官方评分对「开场像网络定位」的记录直接判不合格。
                    satellites = satellitesFor(index, random),
                    provider = "gps",
                    speedMetersPerSecond = speed,
                    rowType = when (index) {
                        0 -> TrackSample.TYPE_START
                        sampleCount - 1 -> TrackSample.TYPE_FINISH
                        else -> TrackSample.TYPE_VALID
                    },
                ),
            )
        }

        blendOfficialRowShape(samples, random)

        val rows = rowsFor(
            samples = samples,
            stepFrequency = plan.stepFrequency,
            timeIntervalSeconds = plan.timeIntervalSeconds,
            random = random,
        )
        return Result.success(
            FabricatedTrack(
                samples = samples,
                stepsPerTenSec = rows.steps,
                speedPerTenSec = rows.speeds,
                totalSteps = rows.totalSteps,
                routeMeters = routeMeters,
            ),
        )
    }

    /**
     * Per-fix advance in metres, summing to exactly [distanceMeters].
     *
     * A constant hop is the one thing a recording never has, so the baseline is `distanceMeters /
     * (sampleCount - 1)` and four slow bands ride on it: a swell over roughly 1.7 km, a ripple over
     * 540 m, a shorter 155 m shift and an AR(1) wobble, all clamped to the 0.88..1.12 band. The
     * advances are renormalised at the end so the run's total is still the plan's distance.
     */
    private fun paceHops(
        sampleCount: Int,
        baseSpeed: Double,
        distanceMeters: Double,
        random: Random,
    ): DoubleArray {
        val hops = DoubleArray(sampleCount)
        val stepMeters = baseSpeed * (SAMPLE_INTERVAL_MILLIS / 1000.0)
        val phaseSwell = random.nextDouble() * 2 * PI
        val phaseRipple = random.nextDouble() * 2 * PI
        val phaseShift = random.nextDouble() * 2 * PI
        var wobble = 0.0
        var sum = 0.0
        for (index in 1 until sampleCount) {
            val along = index * stepMeters
            wobble = 0.94 * wobble + (random.nextDouble() * 2 - 1) * PACE_WOBBLE_FRACTION
            val factor = 1.0 +
                PACE_SWELL_FRACTION * sin(2 * PI * along / PACE_SWELL_WAVELENGTH_METERS + phaseSwell) +
                PACE_RIPPLE_FRACTION * sin(2 * PI * along / PACE_RIPPLE_WAVELENGTH_METERS + phaseRipple) +
                PACE_SHIFT_FRACTION * sin(2 * PI * along / PACE_SHIFT_WAVELENGTH_METERS + phaseShift) +
                wobble
            hops[index] = stepMeters * factor.coerceIn(PACE_MIN_FACTOR, PACE_MAX_FACTOR)
            sum += hops[index]
        }
        val scale = if (sum > 0.0) distanceMeters / sum else 1.0
        for (index in 1 until sampleCount) {
            hops[index] *= scale
        }
        return hops
    }

    /**
     * The two 10-second row arrays for [samples], plus their step total.
     *
     * One step row and one speed row per window, keyed by the same window and the same `queueNum`:
     * that is what keeps the two arrays row-aligned on the server. The window's distance is the sum
     * of the hops that land inside it, measured on the samples themselves, so a trajectory that came
     * from the Rust core produces the same rows a Kotlin-generated one does.
     *
     * [stepFrequency] is steps per minute; `0` draws one per window from the auto range, so a
     * generated record does not carry the same cadence every time.
     */
    fun rowsFor(
        samples: List<TrackSample>,
        stepFrequency: Int,
        timeIntervalSeconds: Int,
        random: Random,
    ): TenSecondTotals {
        if (samples.size < 2) return TenSecondTotals(TenSecondRows(), 0)
        val startEpochMillis = samples.first().timestampMillis
        val durationMillis = samples.last().timestampMillis - startEpochMillis
        val windowCount = (durationMillis / TEN_SECOND_INTERVAL_MILLIS).toInt()
        if (windowCount <= 0) return TenSecondTotals(TenSecondRows(), 0)

        val windowMeters = DoubleArray(windowCount)
        val cumulativeMeters = DoubleArray(samples.size)
        for (index in 1 until samples.size) {
            val elapsed = samples[index].timestampMillis - startEpochMillis
            val window = ((elapsed - 1) / TEN_SECOND_INTERVAL_MILLIS).toInt()
                .coerceIn(0, windowCount - 1)
            val hop = GeoMath.distanceMeters(
                samples[index - 1].point,
                samples[index].point,
            )
            windowMeters[window] += hop
            cumulativeMeters[index] = cumulativeMeters[index - 1] + hop
        }

        // The row series the upload builder derives from these same samples, so a 10-second row can
        // read its `queueNum` the way the official writer does: the counter at the moment the row is
        // written, which is the number the *next* location row carries (`queueNumAt`).
        val clock = SegmentClock(timeIntervalSeconds)
        val pointRows = samples.mapIndexed { index, sample ->
            val runningSeconds = (sample.timestampMillis - startEpochMillis) / 1_000L
            RowPoint(
                index = index,
                timestampMillis = sample.timestampMillis,
                totalTime = runningSeconds,
                totalDis = cumulativeMeters[index],
                queueNum = clock.next(runningSeconds),
                altitudeMeters = sample.altitudeMeters,
            )
        }

        val stepsPerTen = stepsPerWindow(stepFrequency, random)
        val stepRows = ArrayList<StepsPerTenSec>(windowCount)
        val speedRows = ArrayList<SpeedPerTenSec>(windowCount)
        var totalSteps = 0
        // Cadence wanders within ±8 SPM of the base the same way pace wanders in the core: a slow
        // AR(1) walk holds a step band for a minute or two, a fast one adds the per-window fidget.
        var cadenceWalk = 0.0
        var slowWindows = 0
        for (window in 0 until windowCount) {
            val windowStart = window * TEN_SECOND_INTERVAL_MILLIS
            val windowEnd = windowStart + TEN_SECOND_INTERVAL_MILLIS
            cadenceWalk = 0.90 * cadenceWalk + (random.nextDouble() * 2.0 - 1.0) * 1.2
            // 每窗口步数就是官方 `stepsNum`：真机 616 个窗口是 0..33、均值 20.1（≈ 120 步/分），
            // 这里按 96..120 步/分的带上加慢走游走与逐窗抖动，偶尔一窗冲刺（真机有 30 以上的窗口）。
            if (slowWindows == 0 && random.nextFloat() < SLOW_STRETCH_CHANCE) {
                slowWindows = SLOW_STRETCH_WINDOWS
            }
            val sprint = if (random.nextFloat() < SPRINT_WINDOW_CHANCE) SPRINT_WINDOW_GAIN else 1.0
            val stepsNum = if (slowWindows > 0) {
                slowWindows -= 1
                SLOW_WINDOW_STEPS_MIN +
                    random.nextInt(SLOW_WINDOW_STEPS_MAX - SLOW_WINDOW_STEPS_MIN + 1)
            } else {
                ((stepsPerTen + cadenceWalk / 6.0 + random.nextGaussian() * 2.5) * sprint)
                    .toInt()
                    .coerceIn(MIN_WINDOW_STEPS, MAX_WINDOW_STEPS)
            }
            totalSteps += stepsNum
            val queueNum = queueNumAt(pointRows, startEpochMillis + windowEnd, timeIntervalSeconds)
            // 三值列走常量（官方真机 0/0/1000），不再从窗口步数反推间隔。
            stepRows.add(
                StepsPerTenSec(
                    beginTime = startEpochMillis + windowStart,
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
                    id = window + 1,
                    queueNum = queueNum,
                    stepsNum = stepsNum,
                ),
            )
            speedRows.add(
                SpeedPerTenSec(
                    beginTime = startEpochMillis + windowStart,
                    distance = windowMeters[window],
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
                    id = window + 1,
                    queueNum = queueNum,
                ),
            )
        }
        return TenSecondTotals(TenSecondRows(stepRows, speedRows), totalSteps)
    }

    /**
     * The fence ring pulled [fraction] of each vertex's distance toward the centroid.
     *
     * Exposed because the Rust core takes a polygon it must keep every fix inside of, and it has no
     * idea where the fence actually is: the caller insets.
     */
    fun insetFence(ring: List<GeoPoint>, fraction: Double = FENCE_INSET): List<GeoPoint> {
        val valid = ring.filter { it.isValid }
        if (valid.size < 3) return valid
        val centroid = GeoMath.centroid(valid)
        return valid.map { vertex ->
            GeoPoint(
                latitude = vertex.latitude + (centroid.latitude - vertex.latitude) * fraction,
                longitude = vertex.longitude + (centroid.longitude - vertex.longitude) * fraction,
                system = CoordinateSystem.GCJ02,
            )
        }
    }

    /**
     * The closed walking tour: the picked points when there is at least one, else the ring.
     *
     * A single point is a dot rather than a loop, so the route-length guard in [fabricate] is what
     * refuses a plan that picked one point and nothing else.
     */
    private fun routeOf(ring: List<GeoPoint>, waypoints: List<GeoPoint>): List<GeoPoint> {
        val picked = waypoints.filter { it.isValid }
        return if (picked.size >= 1) picked else insetFence(ring)
    }

    /** 真机 `radius` 的高德常数：最小值与中位数都是它。 */
    private const val GPS_RADIUS_FLOOR = 3.79f

    /**
     * 行 `radius`（`AMapLocation.getAccuracy()`）：真机 70% 的行是 3.79，其余落在 3.8..10.2。
     * 网络补点行的 30.0 由 [blendOfficialRowShape] 单独写。
     */
    private fun radiusMeters(random: Random): Float {
        if (random.nextFloat() < RADIUS_LONG_TAIL_CHANCE) {
            val tail = RADIUS_LONG_TAIL_MIN +
                random.nextDouble() * (RADIUS_LONG_TAIL_MAX - RADIUS_LONG_TAIL_MIN)
            return (Math.round(tail * 100.0) / 100.0).toFloat()
        }
        if (random.nextFloat() < 0.7f) return GPS_RADIUS_FLOOR
        val drawn = 3.8 + random.nextDouble() * 6.4
        return (Math.round(drawn * 100.0) / 100.0).toFloat()
    }

    /**
     * 官方行形态的掺入：`type = -1` 的被拒行、`type = 2` 的零星行、`type = 3` 的连续段、屏幕状态
     * 1→2→3，以及偶尔锁死的 `stepDistance`。
     *
     * 24 条真机记录 12480 行的占比：`type` 0 = 95.33%、3 = 2.38%、-1 = 0.92%、2 = 0.87%（剩下是
     * 首末 5/6、7/8）；`locType` 1 = 99.44%、4 = 0.51%、5 = 0.05%；`state` 1 = 57.56%、
     * 2 = 25.67%、3 = 16.77%。
     *
     * 被拒行不是新插的行，而是把一个已有时定点改成被拒：网络补点行（`locType` 4/5）的坐标钉在
     * 上一个点上（里程因此不涨，`totalDis` 跟着冻结）、`count = 0`、`radius = 30.0`；GPS 被拒行
     * （`locType` 1，真机 115 个被拒行里 45 个是这种）坐标是自己的、`radius` 18..36，卫星只有
     * 2、3 个的那些行接收机给不出精度档，上传行 `bdG` 就是 0。两种都连着来 3..6 行。改而不插，
     * 是因为轨迹几何与 10 秒窗口都按时间轴算，插行会把窗口相位推歪。
     *
     * `state` 是屏幕状态码（`plugin/OooO0O0.java` 的广播接收），官方一次跑步里单调
     * 1（亮屏）→2（息屏）→3（解锁），从不回退：1312394412 全程亮屏，1348067741 在第 265 行
     * 息屏、516 行解锁。
     */
    private fun blendOfficialRowShape(samples: MutableList<TrackSample>, random: Random) {
        if (samples.size < 12) return

        if (random.nextBoolean()) {
            val interior = samples.size - 2
            val offAt = 1 + random.nextInt((interior * 4) / 5)
            val unlockAt = offAt + 2 + random.nextInt(40)
            for (index in samples.indices) {
                samples[index] = samples[index].copy(
                    rowState = when {
                        index < offAt -> 1
                        index < unlockAt -> 2
                        else -> 3
                    },
                )
            }
        }

        val target = Math.round(samples.size * REJECTED_ROW_SHARE).toInt().coerceAtLeast(1)
        var covered = 0
        var cursor = 1
        while (covered < target && cursor < samples.size - 1) {
            val span = REJECTED_BURST_MIN + random.nextInt(REJECTED_BURST_MAX - REJECTED_BURST_MIN + 1)
            val end = (cursor + span).coerceAtMost(samples.size - 1)
            if (end <= cursor) break
            var pinned = samples[cursor - 1]
            for (index in cursor until end) {
                samples[index] = if (random.nextFloat() < REJECTED_GPS_SHARE) {
                    // 被拒的 GPS 定点：坐标是自己的（不钉在上一针），雷达 18..36 m，速度 0。
                    // 卫星只有 2、3 个的那些行接收机给不出精度档，上传行 `bdG` 就是 0。
                    val weak = random.nextFloat() < REJECTED_GPS_WEAK_SHARE
                    samples[index].copy(
                        accuracyMeters = (REJECTED_GPS_RADIUS_MIN +
                            random.nextDouble() *
                            (REJECTED_GPS_RADIUS_MAX - REJECTED_GPS_RADIUS_MIN)).toFloat(),
                        satellites = if (weak) {
                            WEAK_FIX_SATELLITES_MIN +
                                random.nextInt(WEAK_FIX_SATELLITES_MAX - WEAK_FIX_SATELLITES_MIN + 1)
                        } else {
                            REJECTED_GPS_SATELLITES_MIN +
                                random.nextInt(
                                    REJECTED_GPS_SATELLITES_MAX - REJECTED_GPS_SATELLITES_MIN + 1,
                                )
                        },
                        speedMetersPerSecond = 0f,
                        provider = "gps",
                        rowType = TrackSample.TYPE_REJECTED,
                        locType = LOCATION_TYPE_GPS,
                    )
                } else {
                    samples[index].copy(
                        point = pinned.point,
                        accuracyMeters = RADIUS_NETWORK,
                        satellites = 0,
                        // 网络定位不报速度：真机这些行的 `speed`/`avgSpeed` 都是 0。
                        speedMetersPerSecond = 0f,
                        provider = "network",
                        rowType = TrackSample.TYPE_REJECTED,
                        locType = if (random.nextInt(4) == 0) LOCATION_TYPE_OFFLINE else LOCATION_TYPE_NETWORK,
                    )
                }
                pinned = samples[index]
                covered++
            }
            // 两段之间至少隔一段正常点，免得整场都被补点吃掉。
            cursor = end + 1 + random.nextInt(8)
        }

        // 补点把坐标挪上去了，行里存的 `bdS` 必须跟着重算：速度是相邻两点之间的位移，
        // 位置改了而速度不改，那一行就会自相矛盾（官方这一列也是按存储位置算的）。
        val intervalSeconds = SAMPLE_INTERVAL_MILLIS / 1000.0
        for (index in 1 until samples.size) {
            val row = samples[index]
            if (row.locType != LOCATION_TYPE_GPS) continue
            val hop = GeoMath.distanceMeters(samples[index - 1].point, row.point)
            samples[index] = row.copy(speedMetersPerSecond = (hop / intervalSeconds).toFloat())
        }

        val typeTwoTarget = Math.round(samples.size * TYPE_TWO_SHARE).toInt().coerceAtLeast(1)
        var marked = 0
        var index = 1
        while (marked < typeTwoTarget && index < samples.size - 1) {
            if (samples[index].rowType == TrackSample.TYPE_VALID) {
                samples[index] = samples[index].copy(rowType = TrackSample.TYPE_TWO)
                marked++
                index += 7 + random.nextInt(20)
            } else {
                index++
            }
        }

        // `type = 3`：真机那些行确实在围栏外，我们的轨迹恒在场内（围栏内缩是硬约束），所以
        // 这里只标列值不动几何。只标还没被其他规则占用的行，段长按 4.7% 算；起点落在 `type = 0`
        // 的行上，段内其他规则占用的行保持原类型，所以每条轨迹至少有这一行 `3`。
        val span = Math.round(samples.size * TYPE_OUT_OF_FENCE_SHARE).toInt().coerceAtLeast(1)
        val from = 1 + random.nextInt((samples.size - span - 2).coerceAtLeast(1))
        val end = (from + span).coerceAtMost(samples.size - 1)
        var markedOut = 0
        for (at in from until end) {
            if (samples[at].rowType == TrackSample.TYPE_VALID) {
                samples[at] = samples[at].copy(rowType = TrackSample.TYPE_OUT_OF_FENCE)
                markedOut++
            }
        }
        if (markedOut == 0) {
            // 这段落在了别的规则占用的行上（被拒行占 1.1%、type 2 占 1%）；真机的 3 段也得有行。
            val fallback = (from until samples.size - 1)
                .firstOrNull { samples[it].rowType == TrackSample.TYPE_VALID }
                ?: (from - 1 downTo 1).firstOrNull { samples[it].rowType == TrackSample.TYPE_VALID }
            if (fallback != null) {
                samples[fallback] = samples[fallback].copy(rowType = TrackSample.TYPE_OUT_OF_FENCE)
            }
        }

        // 锁死的步距：真机两条从某一行起整段锁成一个值，另 22 条整场 0.0。
        if (random.nextFloat() < STEP_DISTANCE_CHANCE) {
            val value = STEP_DISTANCE_MIN +
                (Math.round(random.nextDouble() * (STEP_DISTANCE_MAX - STEP_DISTANCE_MIN) * 100.0) / 100.0)
            val from = 2 + random.nextInt(samples.size / 8 + 1)
            for (at in from until samples.size) {
                samples[at] = samples[at].copy(stepDistanceMeters = value)
            }
        }
    }

    /**
     * `count` 是卫星数：真机 24 条的分布是 min 0、中位 48、max 82（同一版本 1307621556 是 8..82、
     * 1302342824 是 11..81），所以按 48 附近的正态抽、夹到 6..82，而不是均匀撒满区间。
     */
    private fun satellitesFor(index: Int, random: Random): Int {
        if (index < 3) return 48 + random.nextInt(13)
        return (48 + random.nextGaussian() * 9).toInt().coerceIn(6, SATELLITES_MAX)
    }

    private fun stepsPerWindow(stepFrequency: Int, random: Random): Double {
        val perMinute = if (stepFrequency > 0) {
            stepFrequency
        } else {
            MIN_AUTO_STEP_FREQUENCY + random.nextInt(MAX_AUTO_STEP_FREQUENCY - MIN_AUTO_STEP_FREQUENCY + 1)
        }
        // A 10-second window is a sixth of a minute; the Gaussian jitter is applied per window.
        return perMinute / 6.0
    }
}

/** [TenSecondRows] plus the step total the run row carries. */
data class TenSecondTotals(
    val rows: TenSecondRows,
    val totalSteps: Int,
) {
    val steps: List<StepsPerTenSec> get() = rows.steps
    val speeds: List<SpeedPerTenSec> get() = rows.speeds
}
