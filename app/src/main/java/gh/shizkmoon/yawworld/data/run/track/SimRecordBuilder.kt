package gh.shizkmoon.yawworld.data.run.track

import gh.shizkmoon.yawworld.data.api.NativeSimulator
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * The sim's `RunRecord` → the app's record shape: samples, the two 10-second row arrays and the
 * qualifying facts the record page shows.
 *
 * The sim (crate `simulator`, a sibling crate in the yaw-world-core workspace, reached over
 * `NativeSimulator.simRun`) returns
 * 5-second fixes whose `t` is **relative seconds** and whose `steps` is the **cumulative** step
 * count — those two conventions become the app's wall-clock samples and per-window increments in
 * the simulator's own shape door（[NativeSimulator.simRecord] → `yaw-world-core/simulator/src/run/record.rs`，
 * 口径与 `TrackFabricator.rowsFor` 同一份契约）。This side is the read-back: the door's answer
 * becomes the structures the store and the upload chain speak, so a record built by the sim lands
 * in exactly the shape a recorded run does.
 *
 * The receiver columns ride on every fix and the door copies them verbatim — inventing a value
 * would be signed into the record. A `null` accuracy/altitude in the answer is the "platform did
 * not say" reading (the Kotlin `NaN`).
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
     * 记录形状门，注入以便 JVM 单测喂 canned 应答（与 [NativeSimulator.simRecord] 同一契约）。
     */
    internal var recordDoor: (String) -> String = { input -> NativeSimulator.simRecord(input) }

    /**
     * Parses the `simRun` answer through the shape door, or throws with the sim's own sentence
     * when it answered `{"error":..}`. Every fix is tagged GCJ-02 — the same datum the request was
     * made in. [startWallMillis] is the absolute clock the run's relative seconds are stamped onto.
     */
    fun parse(raw: String, startWallMillis: Long): SimRecord {
        val answer = coreAnswer(
            recordDoor(
                coreRequest {
                    addProperty("raw", raw)
                    addProperty("startEpochMillis", startWallMillis)
                },
            ),
        )
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            throw IllegalStateException("这份计划没能生成记录：${error.asString}")
        }
        val samplesJson = answer.getAsJsonArray("samples")
            ?: throw IllegalStateException("模拟记录没有返回轨迹数据")
        if (samplesJson.size() == 0) throw IllegalStateException("模拟记录返回了空轨迹")
        val samples = samplesJson.map { element ->
            val row = element.asJsonObject
            TrackSample(
                point = GeoPoint(
                    latitude = row.get("latitude").asDouble,
                    longitude = row.get("longitude").asDouble,
                    system = CoordinateSystem.GCJ02,
                    altitudeMeters = optional(row, "altitudeMeters") ?: Double.NaN,
                ),
                timestampMillis = row.get("timestampMillis").asLong,
                accuracyMeters = optional(row, "accuracyMeters")?.toFloat() ?: Float.NaN,
                altitudeMeters = optional(row, "altitudeMeters") ?: Double.NaN,
                satellites = row.get("satellites")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                provider = row.get("provider")?.takeIf { !it.isJsonNull }?.asString ?: "unknown",
                speedMetersPerSecond = optional(row, "speedMetersPerSecond")?.toFloat() ?: 0f,
                rowType = row.get("rowType")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                locType = row.get("locType")?.takeIf { !it.isJsonNull }?.asInt ?: 1,
                rowState = row.get("rowState")?.takeIf { !it.isJsonNull }?.asInt ?: 1,
                stepDistanceMeters = optional(row, "stepDistanceMeters") ?: 0.0,
            )
        }
        val steps = com.google.gson.JsonArray().apply { answer.getAsJsonArray("stepsPerTenSec")?.forEach { add(it) } }.map { row ->
            val obj = row.asJsonObject
            StepsPerTenSec(
                beginTime = obj.get("beginTime").asLong,
                endTime = obj.get("endTime").asLong,
                flag = obj.get("flag").asLong,
                id = obj.get("id").asInt,
                queueNum = obj.get("queueNum")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                stepsNum = obj.get("stepsNum").asInt,
            )
        }
        val speeds = com.google.gson.JsonArray().apply { answer.getAsJsonArray("speedPerTenSec")?.forEach { add(it) } }.map { row ->
            val obj = row.asJsonObject
            SpeedPerTenSec(
                beginTime = obj.get("beginTime").asLong,
                distance = obj.get("distance").asDouble,
                endTime = obj.get("endTime").asLong,
                flag = obj.get("flag").asLong,
                id = obj.get("id").asInt,
                queueNum = obj.get("queueNum")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
            )
        }
        val startPoint = answer.get("startPoint")?.takeIf { it.isJsonObject }?.asJsonObject
        return SimRecord(
            samples = samples,
            stepsPerTenSec = steps,
            speedPerTenSec = speeds,
            totalSteps = answer.get("totalSteps")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
            distanceMeters = answer.get("distanceMeters")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
            durationSeconds = answer.get("durationSeconds")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
            paceSecondsPerKm = answer.get("paceSecondsPerKm")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
            avgCadenceSpm = answer.get("avgCadenceSpm")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
            startPoint = startPoint?.let {
                GeoPoint(it.get("latitude").asDouble, it.get("longitude").asDouble, CoordinateSystem.GCJ02)
            },
        )
    }

    private fun optional(row: JsonObject, key: String): Double? =
        row.get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { runCatching { it.asDouble }.getOrNull() }

    /**
     * The `simRun` request document. Coordinates GCJ-02; `start` is `[lng, lat]`.
     * [params] is the physiological override document (`params.<key>`), or null for the model
     * defaults.
     */
    fun requestJson(
        modJson: String,
        start: GeoPoint,
        checkpoints: List<RunCheckpointLite>,
        sex: Int,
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
        addProperty("sex", sex)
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
}
