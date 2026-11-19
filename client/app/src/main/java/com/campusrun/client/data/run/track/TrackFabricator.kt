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
    /** Official sampling cadence of the live recorder (`docs/17`). */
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

    /** Steps per minute drawn when the caller asks for "whatever a runner does" (`0`). */
    const val MIN_AUTO_STEP_FREQUENCY = 170
    const val MAX_AUTO_STEP_FREQUENCY = 190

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
        val strideMeters = plan.distanceMeters / (sampleCount - 1)
        val baseSpeed = plan.distanceMeters / (plan.durationMillis / 1000.0)
        val samples = ArrayList<TrackSample>(sampleCount)
        var segment = 0
        for (index in 0 until sampleCount) {
            var arc = strideMeters * index
            if (arc >= routeMeters) arc %= routeMeters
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

            // Lateral wander: ±0.9 m perpendicular to the direction of travel, a slow sinusoid plus
            // noise. Wide enough that the trajectory is not a straight line, narrow enough to stay
            // inside the inset ring.
            val perpendicularBearing = GeoMath.bearingDegrees(from, to) + 90.0
            val lateralMeters = 0.9 * sin(2 * PI * index / 16.0) + (random.nextDouble() - 0.5) * 0.6
            val latitude = baseLatitude +
                lateralMeters * cos(Math.toRadians(perpendicularBearing)) / METERS_PER_DEGREE_LATITUDE
            val longitude = baseLongitude +
                lateralMeters * sin(Math.toRadians(perpendicularBearing)) /
                (METERS_PER_DEGREE_LATITUDE * cos(Math.toRadians(baseLatitude)).coerceAtLeast(0.01))

            // Reported speed follows the pace with an AR(1) wobble; nothing pauses, so no sample
            // opens a new pace segment.
            val previousSpeed = samples.lastOrNull()?.speedMetersPerSecond?.toDouble() ?: baseSpeed
            val speed = (
                baseSpeed +
                    0.88 * (previousSpeed - baseSpeed) +
                    (random.nextDouble() - 0.5) * 0.24 * baseSpeed
                ).coerceIn(0.5, 4.0).toFloat()

            // Ellipsoidal height: a slow random walk, not a sinusoid — the barometer holds its
            // last reading and drifts, with a per-fix jitter on top.
            altitudeWalk = 0.93 * altitudeWalk + (random.nextDouble() - 0.5) * 1.4
            val altitude = ALTITUDE_BASE_METERS + altitudeWalk + (random.nextDouble() - 0.5) * 0.5

            samples.add(
                TrackSample(
                    point = GeoPoint(
                        latitude = latitude,
                        longitude = longitude,
                        system = CoordinateSystem.GCJ02,
                        altitudeMeters = altitude,
                    ),
                    timestampMillis = plan.startEpochMillis + index * SAMPLE_INTERVAL_MILLIS,
                    accuracyMeters = 4.2f + random.nextFloat() * 13.7f,
                    altitudeMeters = altitude,
                    // The first three fixes are pinned high: the official app's scoring rejects a
                    // run whose early points look like a network fix.
                    satellites = if (index < 3) 16 else 9 + random.nextInt(9),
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
        for (index in 1 until samples.size) {
            val elapsed = samples[index].timestampMillis - startEpochMillis
            val window = ((elapsed - 1) / TEN_SECOND_INTERVAL_MILLIS).toInt()
                .coerceIn(0, windowCount - 1)
            windowMeters[window] += GeoMath.distanceMeters(
                samples[index - 1].point,
                samples[index].point,
            )
        }

        val stepsPerTen = stepsPerWindow(stepFrequency, random)
        val stepRows = ArrayList<StepsPerTenSec>(windowCount)
        val speedRows = ArrayList<SpeedPerTenSec>(windowCount)
        var totalSteps = 0
        // Cadence wanders within ±8 SPM of the base the same way pace wanders in the core: a slow
        // AR(1) walk holds a step band for a minute or two, a fast one adds the per-window fidget.
        var cadenceWalk = 0.0
        for (window in 0 until windowCount) {
            val windowStart = window * TEN_SECOND_INTERVAL_MILLIS
            val windowEnd = windowStart + TEN_SECOND_INTERVAL_MILLIS
            cadenceWalk = 0.90 * cadenceWalk + (random.nextDouble() * 2.0 - 1.0) * 1.2
            val stepsNum = (stepsPerTen + cadenceWalk / 6.0 + random.nextGaussian() * 1.5)
                .toInt()
                .coerceAtLeast(20)
            totalSteps += stepsNum
            val queueNum = analysisQueueNum(windowEnd / 1000L, timeIntervalSeconds)
            stepRows.add(
                StepsPerTenSec(
                    stepsNum = stepsNum,
                    beginTime = startEpochMillis + windowStart,
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
                    queueNum = queueNum,
                ),
            )
            speedRows.add(
                SpeedPerTenSec(
                    distance = windowMeters[window],
                    beginTime = startEpochMillis + windowStart,
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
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
