package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CoordinateTransforms
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackMath
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.math.ceil
import kotlin.math.roundToLong

/** One checkpoint as the server sent it (GCJ-02) plus whether this run reached it. */
data class RunFivePoint(
    val id: Int,
    val name: String,
    val gcj02: GeoPoint,
    val isFixed: Boolean,
    val passed: Boolean,
    /** Index in the server's `pointsResModels[]`; `FivePoint.compareTo` orders the run by it. */
    val position: Int,
)

/**
 * Everything `save/record` needs that the client cannot invent: the track, the server-issued run
 * context (unid, policy, selected distance, checkpoint set) and the two epoch timestamps.
 */
data class RunReportInput(
    val uuid: String,
    val uid: Int,
    val unid: Int,
    val startMillis: Long,
    val stopMillis: Long,
    val samples: List<TrackSample>,
    val distanceMeters: Double,
    val totalSteps: Int,
    val fivePoints: List<RunFivePoint> = emptyList(),
    /** `SportRecord.geoFencesJson`: the selected area's fences exactly as the server sent them. */
    val geoFencesJson: String = "",
    val runAreaId: Int = -1,
    val freedomElectronicFence: Boolean = false,
    val selDistance: Int,
    val policy: Int,
    val roomId: Int = 0,
    /** Stored default of `run_themeId` in the official app. */
    val themeId: Int = -1,
    val goalId: Int = 0,
    /** 1 = scored campus run (every live record); 4 = free run; 3 = room. */
    val sportType: Int = RunReportBuilder.SPORT_TYPE_SCORED,
    /** Profile weight, only used for the cosmetic `avgPower`; 0 means "unknown". */
    val weightKg: Double = 0.0,
)

/** The three artifacts of one upload, produced together so they cannot disagree. */
data class RunReport(
    val bodyJson: String,
    val envelopeJson: String,
    val objectKey: String,
    val signFields: Map<String, String>,
    val originalSign: String,
    val signature: String,
    val locJson: String,
    val distanceMeters: Double,
    val durationSeconds: Long,
)

/**
 * Builds the upload packet of `POST api/v70260/runnings/save/record`.
 *
 * Reconstructed from `mvi/sport/helper/RunUploadHelper.java:160-401` (`buildUploadData`),
 * `core/o0OO00O.java:75-175` (the 11-key OBS envelope), `entity/UploadFormatEntity.java`,
 * `entity/database/MyLocation.java` and `entity/LocJsonEntity.java`.
 *
 * Datum contract — settled from the dex, and load-bearing because a wrong tag moves a point ~1 km:
 *
 * - `MyLocation.gLat/gLng` are GCJ-02 (`RunStartViewModel.handleRunData` passes AMap's
 *   coordinates); `lat/lng` are BD-09 and stay at their -1 default, which is why every original
 *   run row carries `"lat":-1`.
 * - `FivePoint.lat/lon` are BD-09 and `glat/glon` GCJ-02: the five points the server hands out
 *   have a `lon/lat` that the standard BD-09→GCJ-02 transform maps back onto the accompanying
 *   `glon/glat` to within 1e-6° (docs/17 §1.3: `SWFixedPoint` passes `(lat, lon, glat, glon)`
 *   as `(gLat, gLon, bLat, bLon)`).
 *
 * Cumulative totals are spread along the polyline so the last row's `totalDis/totalTime` equal the
 * signed values exactly — `buildUploadData` overwrites both from the last row, so they must agree.
 */
object RunReportBuilder {
    /** `sportType=1` is the scored campus run; every live record returns 1. */
    const val SPORT_TYPE_SCORED = 1

    /** The OBS prefix a run packet lives under (`ObsClient.OooOO0o()`). */
    const val OBJECT_PREFIX = "run_data"

    /** `UploadFormatEntity`'s default; the real-time path never overwrites it. */
    private const val ERROR_CODE_UNCHECKED = -999

    /**
     * The dex's lower bound for trusting the rows' accumulated `totalTime` (`RunUploadHelper`
     * line 196). Kept because it is the value that decides "a real run, not a stray fix".
     */
    const val MIN_ROW_DURATION_SECONDS = 30L

    private const val EMPTY_ARRAY = "[]"

    /**
     * AMap's `getCoordType().toLowerCase()` is `"gcj02"` on this platform; the backend reads this
     * field to know which datum `gLat/gLng` are in.
     */
    private const val COORD_TYPE_GCJ = "gcj02"

    /** Metres per step, used only for the informational cumulative `stepDistance`. */
    private const val STRIDE_METERS = 0.7

    /**
     * `DateUtil` formats with the device zone; the campus is in China, so the zone is pinned and
     * the packet (including the OBS prefix) does not depend on the phone's settings.
     */
    private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")
    private val GAIN_TIME: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(BEIJING)
    private val OBJECT_HOUR: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyyMMddHH")
        .withZone(BEIJING)

    /** The whole packet: body, OBS object, both hashes, and the numbers they were computed from. */
    fun build(input: RunReportInput, rrid: String): RunReport {
        val duration = durationSeconds(input)
        val rows = JsonArray().apply { rowsOf(input, duration).forEach(::add) }
        val locJson = JsonObject().apply {
            addProperty("allLocJson", rows.toString())
            addProperty("useZip", false)
        }.toString()
        val fixedPointJson = fivePointContainer(input)
        val envelope = envelope(input, rrid, locJson, fixedPointJson)

        val distance = distanceOf(input)
        val avgStepFreq = if (duration > 0L) {
            ((input.totalSteps * 60.0) / duration).roundToLong().toInt()
        } else {
            0
        }
        val speedStored = speedMillis(input.distanceMeters, duration)
        val fields = signFields(input, distance, duration, avgStepFreq, speedStored)
        val originalSign = RunUploadSigner.originalSign(fields)
        val signature = RunUploadSigner.signature(fields)
        val body = bodyOf(input, distance, duration, avgStepFreq, speedStored, originalSign, signature)

        return RunReport(
            bodyJson = body.toString(),
            envelopeJson = envelope,
            objectKey = objectKey(input),
            signFields = fields,
            originalSign = originalSign,
            signature = signature,
            locJson = locJson,
            distanceMeters = input.distanceMeters,
            durationSeconds = duration,
        )
    }

    /** The 11-key JSON the PUT body carries. Every value is gzip+Base64 of its plaintext. */
    fun buildEnvelope(input: RunReportInput, rrid: String): String {
        val duration = durationSeconds(input)
        val rows = JsonArray().apply { rowsOf(input, duration).forEach(::add) }
        val locJson = JsonObject().apply {
            addProperty("allLocJson", rows.toString())
            addProperty("useZip", false)
        }.toString()
        return envelope(input, rrid, locJson, fivePointContainer(input))
    }

    /** `run_data/<yyyyMMddHH of startTime>/<uuid>.json` — `DateUtil.OooO0OO("yyyyMMddHH", …)`. */
    fun objectKey(input: RunReportInput): String =
        "$OBJECT_PREFIX/${OBJECT_HOUR.format(Instant.ofEpochMilli(input.startMillis))}/${input.uuid}.json"

    // ---- numbers -------------------------------------------------------------

    /**
     * The run's own clock. `buildUploadData` reads the last row's `totalTime` and only falls back
     * to the caller's value when that is ≤ 30 s — but the original's rows are *accumulated* from
     * the run clock, whereas here the rows are derived from this value, so the clock is the source
     * and the rows are made to agree with it (the server overwrites `totalTime` from the last row).
     */
    fun durationSeconds(input: RunReportInput): Long =
        (input.stopMillis - input.startMillis).coerceAtLeast(0L) / 1000

    /** `AppExtendKt.OooO0o0`: kilometres to a whole centimetre, then two decimals (6.168 → 6.17). */
    fun kilometres(distanceMeters: Double): Double =
        BigDecimal(ceil(distanceMeters / 1000.0 * 100.0) / 100.0)
            .setScale(2, RoundingMode.HALF_UP)
            .toDouble()

    /**
     * `UploadFormatEntity.setSpeed`: `(totalTime / km) * 50 / 3`, rounded to two decimals by the
     * setter and stored as thousandths — **milliseconds per kilometre**, not m/s. The live
     * 7.05 m/s record stores 7047540.
     */
    fun speedMillis(distanceMeters: Double, durationSeconds: Long): Long {
        if (distanceMeters <= 0.0 || durationSeconds <= 0L) return 0L
        val km = kilometres(distanceMeters)
        if (km <= 0.0) return 0L
        val pace = (durationSeconds / km) * 50.0 / 3.0
        val rounded = BigDecimal(pace.toString()).setScale(2, RoundingMode.HALF_UP)
        return (rounded.toDouble() * 1000.0).toLong()
    }

    // ---- envelope ------------------------------------------------------------

    private fun envelope(
        input: RunReportInput,
        rrid: String,
        locJson: String,
        fixedPointJson: String,
    ): String {
        fun put(target: JsonObject, key: String, plaintext: String) {
            target.addProperty(key, gzipBase64(plaintext))
        }
        return JsonObject().apply {
            put(this, "rrid", rrid)
            put(this, "uid", input.uid.toString())
            put(this, "uuid", input.uuid)
            put(this, "run_data", locJson)
            // `RunUploadHelper.java:227` sums `StepsPerTenSec.stepsNum` from a list the original
            // fills during the run, but the dex does not show the sampling window or bucket
            // boundaries. Both arrays therefore stay empty instead of inventing a cadence.
            put(this, "step_freq_json", EMPTY_ARRAY)
            put(this, "speed_json", EMPTY_ARRAY)
            put(this, "segment_json", "")
            put(this, "fixed_point_json", fixedPointJson)
            put(this, "runFaceCheck", "")
            put(this, "extension_json", "")
            put(this, "laps_json", EMPTY_ARRAY)
        }.toString()
    }

    private fun gzipBase64(text: String): String {
        val bytes = ByteArrayOutputStream().also { buffer ->
            GZIPOutputStream(buffer).use { gzip -> gzip.write(text.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        return Base64.getEncoder().encodeToString(bytes)
    }

    // ---- track rows ----------------------------------------------------------

    /**
     * `List<MyLocation>` in the field-declaration order of `entity/database/MyLocation.java`:
     * Gson writes a class's fields in exactly that order and the server has only ever seen it.
     *
     * `lat/lng` stay at -1 like the original rows (`gLat/gLng` are the coordinates the dex fills);
     * `gainTime` is the sample's own time; the last row lands exactly on the signed totals.
     */
    fun rowsOf(input: RunReportInput, duration: Long): List<JsonObject> {
        val samples = input.samples
        if (samples.isEmpty()) return emptyList()

        val pathLength = GeoMath.pathLengthMeters(samples.map { it.point }, TrackMath.MAX_HOP_METERS)
        val firstTs = samples.first().timestampMillis
        val tsSpan = (samples.last().timestampMillis - firstTs).coerceAtLeast(0L)
        var distanceSoFar = 0.0

        return samples.mapIndexed { index, sample ->
            val previous = samples.getOrNull(index - 1)
            val step = if (previous == null) {
                0.0
            } else {
                GeoMath.distanceMeters(previous.point, sample.point)
                    .takeIf { it <= TrackMath.MAX_HOP_METERS } ?: 0.0
            }
            distanceSoFar += step
            val elapsed = (sample.timestampMillis - firstTs).coerceAtLeast(0L)
            val last = index == samples.lastIndex

            val distanceShare = when {
                last -> 1.0
                pathLength > 0.0 -> (distanceSoFar / pathLength).coerceIn(0.0, 1.0)
                samples.size > 1 -> index.toDouble() / (samples.size - 1)
                else -> 0.0
            }
            val timeShare = when {
                last -> 1.0
                tsSpan > 0L -> elapsed.toDouble() / tsSpan
                samples.size > 1 -> index.toDouble() / (samples.size - 1)
                else -> 0.0
            }
            val totalDis = input.distanceMeters * distanceShare
            val totalTime = (duration * timeShare).roundToLong()
            val stepsSoFar = (input.totalSteps * distanceShare).roundToLong().toInt()
            val averageSpeed = if (totalTime > 0L) totalDis / totalTime else 0.0

            JsonObject().apply {
                addProperty("avgSpeed", round2(averageSpeed))
                addProperty("bdA", 0.0)
                addProperty(
                    "bdD",
                    if (previous == null) 0f else GeoMath.bearingDegrees(previous.point, sample.point).toFloat(),
                )
                addProperty("bdG", if (sample.accuracyMeters.isNaN() || sample.accuracyMeters <= 30f) 1 else 2)
                addProperty("bdS", if (elapsed > 0L) (step * 1000.0 / elapsed).toFloat() else 0f)
                addProperty("coorType", COORD_TYPE_GCJ)
                addProperty("count", 0)
                addProperty("dtr", 0.0)
                addProperty("flag", input.startMillis)
                addProperty("gLat", sample.point.latitude)
                addProperty("gLng", sample.point.longitude)
                addProperty("gainTime", GAIN_TIME.format(Instant.ofEpochMilli(sample.timestampMillis)))
                addProperty("id", index)
                addProperty("im", "")
                addProperty("lat", -1.0)
                addProperty("lng", -1.0)
                addProperty("locType", 0)
                addProperty("locationId", "")
                addProperty("mp", "")
                addProperty("queueNum", index)
                addProperty("ra", "")
                addProperty("radius", if (sample.accuracyMeters.isNaN()) 0f else sample.accuracyMeters)
                // The row's `speed` is the cumulative pace, as `BaseRunPImpl` leaves it.
                addProperty("speed", round2(averageSpeed))
                addProperty("state", 0)
                addProperty("stepDistance", round2(stepsSoFar * STRIDE_METERS))
                addProperty("totalDis", round2(totalDis))
                addProperty("totalTime", totalTime)
                addProperty("type", if (index == 0) 5 else if (last) 6 else 0)
                addProperty("validDis", round2(totalDis))
                addProperty("validTime", totalTime)
            }
        }
    }

    // ---- checkpoint container ------------------------------------------------

    /**
     * `PointJsonEntity` in its field order: `fivePointJson / freedomShowFence / geoFencesJson /
     * runAreaId / useZip`. `fivePointJson` is the Gson text of `List<FivePoint>`; a `FivePoint`
     * is written in `FivePoint.java`'s declaration order.
     */
    private fun fivePointContainer(input: RunReportInput): String = JsonObject().apply {
        addProperty("fivePointJson", fivePointsJson(input))
        addProperty("freedomShowFence", input.freedomElectronicFence)
        addProperty("geoFencesJson", input.geoFencesJson)
        addProperty("runAreaId", input.runAreaId)
        addProperty("useZip", false)
    }.toString()

    private fun fivePointsJson(input: RunReportInput): String =
        input.fivePoints.map { point -> fivePointJson(point, input.startMillis) }
            .joinToString(prefix = "[", postfix = "]")

    private fun fivePointJson(point: RunFivePoint, flag: Long): String {
        val bd09 = CoordinateTransforms.gcj02ToBd09(point.gcj02.asSystem(CoordinateSystem.GCJ02))
        return JsonObject().apply {
            addProperty("id", point.id)
            addProperty("lat", bd09.latitude)
            addProperty("lon", bd09.longitude)
            addProperty("glat", point.gcj02.latitude)
            addProperty("glon", point.gcj02.longitude)
            addProperty("pointName", point.name)
            addProperty("isFixed", if (point.isFixed) 1 else 0)
            addProperty("isPass", point.passed)
            addProperty("flag", flag)
            addProperty("position", point.position)
            addProperty("state", 0)
        }.toString()
    }

    // ---- signed entity -------------------------------------------------------

    /** The 31 non-null fields of `UploadSignEntity`, stringified in declaration order. */
    private fun signFields(
        input: RunReportInput,
        distance: Int,
        duration: Long,
        avgStepFreq: Int,
        speedStored: Long,
    ): Map<String, String> = linkedMapOf(
        "address" to "",
        "avgPower" to avgPower(input, speedStored).toString(),
        "avgStepFreq" to avgStepFreq.toString(),
        "calorie" to "0",
        "complete" to "true",
        "errorCode" to ERROR_CODE_UNCHECKED.toString(),
        "faceCheck" to "0",
        "geeToken" to "",
        "getPrize" to "false",
        "goalId" to input.goalId.toString(),
        "policy" to input.policy.toString(),
        "selDistance" to input.selDistance.toString(),
        "selRunTime" to "0",
        "selectedUnid" to input.unid.toString(),
        "speed" to speedStored.toString(),
        "sportType" to input.sportType.toString(),
        "startTime" to input.startMillis.toString(),
        "status" to "0",
        "stopTime" to input.stopMillis.toString(),
        "themeId" to input.themeId.toString(),
        "totalAscent" to "0",
        "totalDis" to distance.toString(),
        "totalSteps" to input.totalSteps.toString(),
        "totalTime" to duration.toString(),
        "uid" to input.uid.toString(),
        "unCompleteReason" to "0",
        "unauthorized" to "0",
        "useMobilityTools" to "0",
        "uuid" to input.uuid,
        "validDis" to distance.toString(),
        "validTime" to duration.toString(),
    )

    /**
     * `(weight * 1.1 * 60 / pace) / 3.6` with `pace` in seconds per kilometre, truncated exactly
     * as the dex truncates. Cosmetic on the server; unknown weight (0) yields 0.
     */
    private fun avgPower(input: RunReportInput, speedStored: Long): Int {
        if (speedStored <= 0L || input.weightKg <= 0.0) return 0
        val pace = speedStored / 1000.0
        return (((input.weightKg * 1.1 * 60.0) / pace) / 3.6).toInt()
    }

    /**
     * `UploadFormatEntity` in its own field order. Gson drops null fields, and `segmentJson` is
     * never set on the real-time path, so the body carries no `segmentJson` key at all.
     */
    private fun bodyOf(
        input: RunReportInput,
        distance: Int,
        duration: Long,
        avgStepFreq: Int,
        speedStored: Long,
        originalSign: String,
        signature: String,
    ): JsonObject = JsonObject().apply {
        addProperty("address", "")
        addProperty("allLocJson", "")
        addProperty("avgPower", avgPower(input, speedStored))
        addProperty("avgStepFreq", avgStepFreq)
        addProperty("calorie", 0)
        addProperty("complete", true)
        addProperty("errorCode", ERROR_CODE_UNCHECKED)
        addProperty("faceCheck", 0)
        addProperty("fivePointJson", fivePointsJson(input))
        addProperty("geeToken", "")
        addProperty("getPrize", false)
        addProperty("goalId", input.goalId)
        addProperty("isUpload", false)
        addProperty("latitude", 0.0)
        addProperty("longitude", 0.0)
        addProperty("maxRunTime", 0)
        addProperty("minSteps", 0)
        addProperty("more", true)
        addProperty("originalSign", originalSign)
        addProperty("policy", input.policy)
        addProperty("roomId", input.roomId)
        addProperty("selDistance", input.selDistance)
        addProperty("selRunTime", 0)
        addProperty("selectedUnid", input.unid)
        addProperty("signature", signature)
        addProperty("speed", speedStored)
        // The dex proves only that the original clips per-10-second arrays into the body; it does
        // not prove how a bucket is started or closed, so neither series is guessed here.
        add("speedPerTenSec", JsonArray())
        addProperty("sportType", input.sportType)
        addProperty("startTime", input.startMillis)
        addProperty("status", 0)
        add("stepsPerTenSec", JsonArray())
        addProperty("stopTime", input.stopMillis)
        addProperty("themeId", input.themeId)
        addProperty("totalAscent", 0)
        addProperty("totalDis", distance)
        addProperty("totalSteps", input.totalSteps)
        addProperty("totalTime", duration)
        addProperty("uid", input.uid)
        addProperty("unCompleteReason", 0)
        addProperty("unauthorized", 0)
        addProperty("useMobilityTools", 0)
        addProperty("uuid", input.uuid)
        addProperty("validDis", distance)
        addProperty("validTime", duration)
    }

    // ---- misc ----------------------------------------------------------------

    private fun distanceOf(input: RunReportInput): Int = input.distanceMeters.roundToLong().toInt()

    private fun round2(value: Double): Double =
        if (!value.isFinite()) 0.0
        else BigDecimal(value.toString()).setScale(2, RoundingMode.HALF_UP).toDouble()
}
