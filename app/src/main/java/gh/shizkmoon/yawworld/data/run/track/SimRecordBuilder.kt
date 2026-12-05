package gh.shizkmoon.yawworld.data.run.track

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The sim's `RunRecord` → the app's record shape: samples, the two 10-second row arrays and the
 * qualifying facts the record page shows.
 *
 * The sim (sister crate `yaw-world-running-simulator`, reached over `NativeCore.simRun`) returns
 * 5-second fixes whose `t` is **relative seconds** and whose `steps` is the **cumulative** step
 * count — this is the one place those two conventions become the app's wall-clock samples and
 * per-window increments. The 10-second rows are aggregated here from the same fixes (window
 * distance from consecutive sample hops, window steps from the cumulative counter), so a record
 * built by the sim lands in the store and the upload chain in exactly the shape a recorded run
 * does: `beginTime`/`endTime`/`flag`/`id`/`queueNum` computed the way [TrackFabricator.rowsFor]
 * computes them for a walked track, so downstream nothing can tell the two origins apart.
 *
 * The receiver columns ride on every fix (`acc`/`speed`/`sats`/`type`/`bdG`/`locType`/`rowState`/
 * `stepDistance` — the sim's shape pass wrote them), and they are copied verbatim: the packet
 * layer reads those columns off the samples, and inventing a value here would be signed into the
 * record. The serialised keys are the sim's snake_case (`total_m`, `cadence_series`, …).
 */
object SimRecordBuilder {

    /** One parsed record: everything the preview and the saved row need. */
    data class SimRecord(
        val samples: List<TrackSample>,
        val stepsPerTenSec: List<StepsPerTenSec>,
        val speedPerTenSec: List<SpeedPerTenSec>,
        val totalSteps: Int,
        /** The trajectory's own length, metres (the sim's `total_m`). */
        val distanceMeters: Int,
        /** Run clock in seconds (the sim's `total_sec`, pauses already excluded). */
        val durationSeconds: Long,
        /** Effective pace, seconds per kilometre (0 when the record has no distance). */
        val paceSecondsPerKm: Int,
        /** The cadence the model produced, spm, averaged over the moving windows (0 if none). */
        val avgCadenceSpm: Int,
        /** Start fix in GCJ-02: the anchor the next generation plans from. */
        val startPoint: GeoPoint?,
    )

    /**
     * Parses the `simRun` answer, or throws with the sim's own sentence when it answered
     * `{"error":..}`. Every fix is tagged GCJ-02 — the same datum the request was made in.
     * [startWallMillis] is the absolute clock the run's relative seconds are stamped onto.
     */
    fun parse(raw: String, startWallMillis: Long): SimRecord {
        val root = JsonParser.parseString(raw).asJsonObject
        root.get("error")?.let { throw IllegalStateException("这份计划没能生成记录：${it.asString}") }
        val fixes = root.getAsJsonArray("fixes")
            ?: throw IllegalStateException("模拟记录没有返回轨迹数据")
        if (fixes.size() == 0) throw IllegalStateException("模拟记录返回了空轨迹")

        val samples = fixes.map { element ->
            val row = element.asJsonObject
            // Relative seconds → the wall clock the record describes: the caller stamps the
            // absolute clock, per the submission chain's rule (start = submit moment − total).
            // `t` is seconds (the sim's 5-second fix grid); the epoch clock is milliseconds.
            val timestamp = startWallMillis + secondsOf(row, "t") * 1000L
            val altitude = row.optionalDouble("alt") ?: Double.NaN
            val receiver = row.get("receiver")?.takeIf { it.isJsonObject }?.asJsonObject
            TrackSample(
                point = GeoPoint(
                    latitude = required(row, "lat"),
                    longitude = required(row, "lng"),
                    system = CoordinateSystem.GCJ02,
                    altitudeMeters = altitude,
                ),
                timestampMillis = timestamp,
                accuracyMeters = receiver?.optionalFloat("acc") ?: Float.NaN,
                altitudeMeters = altitude,
                satellites = receiver?.optionalInt("sats") ?: 0,
                provider = if ((receiver?.optionalInt("locType") ?: 1) == 1) "gps" else "network",
                speedMetersPerSecond = receiver?.optionalFloat("speed") ?: 0f,
                rowType = receiver?.optionalInt("type") ?: 0,
                locType = receiver?.optionalInt("locType") ?: 1,
                rowState = receiver?.optionalInt("rowState") ?: 1,
                stepDistanceMeters = receiver?.optionalDouble("stepDistance") ?: 0.0,
            )
        }.withIndex().toList().let { indexed ->
            // Pair each sample with its fix's cumulative step count; the counter rides outside
            // TrackSample, which has no step column, and only the aggregate consumes it.
            val cumulative = fixes.mapIndexed { index, element ->
                element.asJsonObject.optionalDouble("steps")?.toInt() ?: 0
            }
            indexed.map { (index, sample) -> SampleWithSteps(sample, cumulative[index]) }
        }

        val rows = aggregateRows(samples)

        val totalMeters = root.optionalDouble("total_m") ?: polylineMeters(samples)
        val totalSeconds = (root.optionalDouble("total_sec") ?: 0.0).roundToLong()
        // Effective pace straight off the sim's own numbers: the number the server reads back.
        val paceSeconds = if (totalMeters > 0.0 && totalSeconds > 0) {
            (totalSeconds * 1000.0 / totalMeters).roundToLong().toInt()
        } else {
            0
        }

        return SimRecord(
            samples = samples.map { it.sample },
            stepsPerTenSec = rows.steps,
            speedPerTenSec = rows.speeds,
            totalSteps = rows.totalSteps,
            distanceMeters = totalMeters.roundToInt(),
            durationSeconds = totalSeconds,
            paceSecondsPerKm = paceSeconds,
            avgCadenceSpm = avgCadence(root),
            startPoint = samples.firstOrNull()?.sample?.point,
        )
    }

    /**
     * The `simRun` request document. Coordinates GCJ-02; `start` is `[lng, lat]`.
     * [params] is the physiological override document (`params.<key>`), or null for the model
     * defaults.
     */
    fun requestJson(
        modJson: String,
        start: GeoPoint,
        checkpoints: List<RunCheckpointLite>,
        gender: String,
        targetMeters: Double,
        seed: Long,
        params: JsonObject? = null,
    ): String = JsonObject().apply {
        add("mod", JsonParser.parseString(modJson).asJsonObject)
        add("start", lngLatOf(start))
        add(
            "points",
            JsonArray().apply {
                checkpoints.forEach { point ->
                    add(
                        JsonObject().apply {
                            addProperty("id", point.id.toLong())
                            addProperty("name", point.name)
                            add("gcj02", lngLatOf(point.point))
                            addProperty("radiusM", point.radiusMeters)
                            addProperty("isFixed", point.isFixed)
                        },
                    )
                }
            },
        )
        addProperty("gender", gender)
        addProperty("targetM", targetMeters)
        addProperty("seed", seed)
        if (params != null) add("params", params)
    }.toString()

    /** GCJ-02 `[lng, lat]` — the sim's own pair order. */
    private fun lngLatOf(point: GeoPoint): JsonArray = JsonArray().apply {
        add(point.longitude)
        add(point.latitude)
    }

    /** The checkpoint fields `simRun` consumes; satisfied by both `RunCheckpoint` and tests. */
    interface RunCheckpointLite {
        val id: Int
        val name: String
        val point: GeoPoint
        val radiusMeters: Double
        val isFixed: Boolean
    }

    /** One sample plus the cumulative step count its fix carried. Internal pairing only. */
    private data class SampleWithSteps(val sample: TrackSample, val cumulativeSteps: Int)

    // ---- 10-second aggregation ---------------------------------------------

    private fun aggregateRows(samples: List<SampleWithSteps>): TenSecondTotals {
        if (samples.size < 2) return TenSecondTotals(TenSecondRows(), 0)
        val startEpochMillis = samples.first().sample.timestampMillis
        val durationMillis = samples.last().sample.timestampMillis - startEpochMillis
        val windowCount = (durationMillis / TEN_SECOND_INTERVAL_MILLIS).toInt()
        if (windowCount <= 0) return TenSecondTotals(TenSecondRows(), 0)

        val windowMeters = DoubleArray(windowCount)
        val cumulativeMeters = DoubleArray(samples.size)
        for (index in 1 until samples.size) {
            val elapsed = samples[index].sample.timestampMillis - startEpochMillis
            val window = ((elapsed - 1) / TEN_SECOND_INTERVAL_MILLIS).toInt().coerceIn(0, windowCount - 1)
            val hop = GeoMath.distanceMeters(samples[index - 1].sample.point, samples[index].sample.point)
            windowMeters[window] += hop
            cumulativeMeters[index] = cumulativeMeters[index - 1] + hop
        }

        // Cumulative steps → per-window increments. The counter is non-decreasing, and several
        // samples can fall in one window, so the increment is computed from the **last** count
        // seen in each window (a diff against the last count of the previous window); a window
        // with no sample inherits the running total, which is where those steps belong.
        val lastCountInWindow = IntArray(windowCount) { -1 }
        for (sample in samples) {
            val elapsed = sample.sample.timestampMillis - startEpochMillis
            val window = ((elapsed - 1) / TEN_SECOND_INTERVAL_MILLIS).toInt().coerceIn(0, windowCount - 1)
            lastCountInWindow[window] = sample.cumulativeSteps
        }
        val increments = IntArray(windowCount)
        var previousCumulative = 0
        for (window in 0 until windowCount) {
            val seen = lastCountInWindow[window]
            val cumulative = if (seen >= 0) seen else previousCumulative
            increments[window] = (cumulative - previousCumulative).coerceAtLeast(0)
            previousCumulative = cumulative
        }

        // The row series the upload builder derives from these same samples, so a 10-second row
        // reads its `queueNum` the way the official writer does. `timeInterval` is 0 for a
        // generated record (the rule snapshot rides the upload context, not the samples), which
        // is also the value the fabricator's rows carried for records without a rule.
        val timeIntervalSeconds = 0
        val clock = SegmentClock(timeIntervalSeconds)
        val pointRows = samples.mapIndexed { index, sample ->
            val runningSeconds = (sample.sample.timestampMillis - startEpochMillis) / 1_000L
            RowPoint(
                index = index,
                timestampMillis = sample.sample.timestampMillis,
                totalTime = runningSeconds,
                totalDis = cumulativeMeters[index],
                queueNum = clock.next(runningSeconds),
                altitudeMeters = sample.sample.altitudeMeters,
            )
        }

        val stepRows = ArrayList<StepsPerTenSec>(windowCount)
        val speedRows = ArrayList<SpeedPerTenSec>(windowCount)
        var totalSteps = 0
        for (window in 0 until windowCount) {
            val windowStart = window * TEN_SECOND_INTERVAL_MILLIS
            val windowEnd = windowStart + TEN_SECOND_INTERVAL_MILLIS
            val stepsNum = increments[window]
            totalSteps += stepsNum
            val queueNum = queueNumAt(pointRows, startEpochMillis + windowEnd, timeIntervalSeconds)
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
     * The sim's `cadence_series` averages to the one number the preview line quotes; windows
     * where the runner stood still (0 spm) are excluded, because they are rests, not gait.
     */
    private fun avgCadence(root: JsonObject): Int {
        val series = root.get("cadence_series")?.takeIf { it.isJsonArray }?.asJsonArray ?: return 0
        val moving = series.mapNotNull { element ->
            element.takeIf { it.isJsonPrimitive }?.asDouble
        }.filter { it > 0.0 }
        if (moving.isEmpty()) return 0
        return (moving.sum() / moving.size).roundToInt()
    }

    private fun polylineMeters(samples: List<SampleWithSteps>): Double =
        samples.zipWithNext { a, b -> GeoMath.distanceMeters(a.sample.point, b.sample.point) }.sum()

    private fun secondsOf(row: JsonObject, key: String): Long =
        (row.optionalDouble(key) ?: 0.0).roundToLong()

    private fun required(row: JsonObject, key: String): Double {
        val element = row.get(key) ?: throw IllegalStateException("模拟轨迹缺少 $key")
        if (!element.isJsonPrimitive) throw IllegalStateException("模拟轨迹的 $key 不是数字")
        return element.asDouble
    }

    private fun JsonObject.optionalDouble(key: String): Double? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asDouble }.getOrNull() }

    private fun JsonObject.optionalFloat(key: String): Float? = optionalDouble(key)?.toFloat()

    private fun JsonObject.optionalInt(key: String): Int = optionalDouble(key)?.toInt() ?: 0
}
