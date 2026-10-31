package com.campusrun.client.data.run.track

import android.content.Context
import androidx.core.content.edit
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.sensor.HeartRateSample
import com.campusrun.client.data.run.sensor.RunSensorSummary
import com.campusrun.client.data.run.upload.RunFivePoint
import com.google.gson.GsonBuilder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A finished run, as the phone remembers it.
 *
 * The trajectory and the derived numbers are what `save/record` needs; [upload] is the record of
 * what happened when the run was sent, and it is the only thing that makes a row "已上传". A run
 * without an [upload] snapshot has never been tried and is shown as 待上传, never as synced.
 */
data class SavedRun(
    val id: String,
    /**
     * When the run began, in the device's local wall clock. The queue does not use this for the
     * record: the exact epoch stamps are on [upload], and they are what `save/record` signs.
     */
    val startedAt: LocalDateTime,
    /** When the run was finished, in the same local wall clock as [startedAt]. */
    val endedAt: LocalDateTime,
    /** Elapsed run time, which excludes pauses and is not equal to `endedAt - startedAt`. */
    val durationMillis: Long,
    /** Track distance the client accumulated from accepted fixes, in metres. */
    val distanceMeters: Int,
    /** Checkpoints this run reached, following the server's policy. */
    val checkpointsPassed: Int,
    /** Checkpoints the server issued for the run area. */
    val checkpointsTotal: Int,
    /** Bound teacher's name at record time; quoted in the upload and kept as a snapshot. */
    val coachName: String,
    /** Campus zone name the runner was in, or the "unidentified" sentence when none was. */
    val zoneName: String,
    /** Accepted GPS samples, GCJ-02 and in time order. This is the uploaded trajectory. */
    val samples: List<TrackSample>,
    /**
     * Steps the platform counted during the run; 0 when the run predates step counting, when
     * there was no step sensor, or when its runtime permission was missing. Never a lifetime
     * `TYPE_STEP_COUNTER` reading — see [com.campusrun.client.data.run.sensor.RunSensorRecorder].
     */
    val totalSteps: Int = 0,
    /**
     * `TYPE_HEART_RATE` readings for the run window, in arrival order. Empty both on a phone
     * without the sensor and on a phone that never delivered a reading; the availability flags
     * below distinguish the two. Used locally only: `save/record` has no heart-rate field.
     */
    val heartSamples: List<HeartRateSample> = emptyList(),
    /** Whether a `TYPE_STEP_COUNTER` listener was actually registered for this run. */
    val stepCounterAvailable: Boolean = false,
    /** Whether a `TYPE_STEP_DETECTOR` listener was actually registered as the step fallback. */
    val stepDetectorAvailable: Boolean = false,
    /** Whether a `TYPE_HEART_RATE` listener was actually registered for this run. */
    val heartRateSensorAvailable: Boolean = false,
    /** Campus (`selectedUnid`) the run belongs to; -1 when unknown. */
    val unid: Int = -1,
    /** Checkpoint rows as the server sent them, for the `fixed_point_json` of a retried upload. */
    val fivePoints: List<RunFivePoint> = emptyList(),
    /** `geoFencesJson` the run's area was drawn from; "" when the chain never reached a fence. */
    val geoFencesJson: String = "",
    /** Server `runAreaId` of the selected run area, or -1 when no area was known. */
    val runAreaId: Int = -1,
    /** `RunRuleModel.freedomElectronicFence` in force for this run; posted back verbatim. */
    val freedomElectronicFence: Boolean = false,
    /** Null for runs recorded before uploads existed: they were never sent. */
    val upload: RunUploadSnapshot? = null,
) {
    /**
     * This run plus what the sensor recorder observed.
     *
     * Kept on the model so the run screen can assemble a [SavedRun] from its own wall clock and
     * track and still fill the sensor fields without the recorder leaking into that layer.
     */
    fun withSensors(summary: RunSensorSummary): SavedRun = copy(
        totalSteps = summary.steps,
        heartSamples = summary.heartSamples,
        stepCounterAvailable = summary.stepCounterAvailable,
        stepDetectorAvailable = summary.stepDetectorAvailable,
        heartRateSensorAvailable = summary.heartRateAvailable,
    )

    /** Seconds per kilometre; 0 when the run is too short to have a pace. */
    val paceSecondsPerKm: Double
        get() = if (distanceMeters <= 0 || durationMillis <= 0) {
            0.0
        } else {
            durationMillis / 1000.0 / (distanceMeters / 1000.0)
        }
}

/** How far a run got with the server. */
enum class UploadState {
    /** Built but not sent yet, or sent and the send failed — safe to retry with the same uuid. */
    PENDING,

    /** `save/record` accepted it (or answered 10304: already there). */
    UPLOADED,

    /** The server answered and said no. Retrying would be the same request. */
    REFUSED,
}

/**
 * Everything about one upload attempt that must outlive the process.
 *
 * [uuid] is the server's key for the record: reusing it on a retry is what turns a lost response
 * into a duplicate instead of a second record. The two epoch fields are the request's clock, and
 * [selDistance]/[policy] are the rule values in force when the run was made — neither may be
 * re-read from the server later, because the rule may have changed since.
 */
data class RunUploadSnapshot(
    val uuid: String,
    val state: UploadState,
    val startedAtEpochMillis: Long,
    val stoppedAtEpochMillis: Long,
    val selDistance: Int,
    val policy: Int,
    /** Server sentence for a refusal, or the transport message for a pending retry. */
    val message: String? = null,
    /** The bound teacher's name at record time (the server stores the snapshot too). */
    val teacherName: String? = null,
)

/** The slice of local storage the run screen needs; faked in JVM tests. */
interface RunTrackStore {
    /**
     * Bumped after every [append]/[clear]. The 我的 tab holds its view model for the whole
     * Activity, so this is what tells it the mileage on disk changed — no polling needed.
     */
    val changes: StateFlow<Int>

    /**
     * Why the last [read] could not return every row it found, or null when it did.
     *
     * Defaults to null so the in-memory fakes stay as small as they are; only a store that can
     * actually lose data on the way to disk needs to implement it.
     */
    val lastReadError: String? get() = null

    fun read(): List<SavedRun>

    fun append(run: SavedRun): List<SavedRun>

    fun clear()
}

/**
 * The last read's trouble, as a Compose-observable value.
 *
 * The 跑步记录 page needs to distinguish "you have never run" from "your records could not be
 * read", and the read happens inside [TrackStore], behind `RunTrackStore.read()` — which returns
 * a list, not a result. Rather than widen that interface for every in-memory fake, the store
 * publishes the reason here and the page collects it. Null means the last read was complete.
 */
object TrackRecordsHealth {
    private val _lastDecodeError = MutableStateFlow<String?>(null)
    val lastDecodeError: StateFlow<String?> = _lastDecodeError.asStateFlow()

    internal fun publish(error: String?) {
        _lastDecodeError.value = error
    }

    /** Tests only: one test's broken blob must not leak into the next. */
    fun reset() {
        _lastDecodeError.value = null
    }
}

/**
 * The small part of persistence the upload queue needs: read one run, write it back in place.
 *
 * Kept separate from [RunTrackStore] so the run screen's fake store does not have to grow an
 * update method it never calls; [TrackStore] implements both.
 */
interface RunUploadStateStore {
    fun readRun(id: String): SavedRun?

    /** Replaces the row with the same [SavedRun.id], or appends it when it is not stored yet. */
    fun replace(run: SavedRun): SavedRun?
}

/** Local persistence for [SavedRun]s. Kept deliberately plain: one JSON blob in SharedPreferences. */
class TrackStore(context: Context, name: String = PREFS_NAME) : RunTrackStore, RunUploadStateStore {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val _changes = MutableStateFlow(0)

    /**
     * Why the last [read] could not return everything it found, or null when it did.
     *
     * A decode failure used to be silence: one malformed row disappeared, or the whole blob did,
     * and 跑步记录 rendered "还没有跑步记录" as if nothing had ever been saved. The list must
     * still open (a partial answer beats an empty page), but the screen has to be able to say
     * what was lost — this is the channel it reads.
     */
    @Volatile
    override var lastReadError: String? = null
        private set

    override val changes: StateFlow<Int> = _changes.asStateFlow()

    @Synchronized
    override fun read(): List<SavedRun> {
        val decoded = decodeRuns()
        lastReadError = decoded.error
        TrackRecordsHealth.publish(decoded.error)
        decoded.error?.let { DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, TRACK_TAG, it) }
        return decoded.runs
    }

    /** The blob without touching [lastReadError]: writes must not overwrite what the UI reads. */
    private fun decodeRuns(): TrackCodec.DecodedRuns =
        TrackCodec.decodeReport(preferences.getString(KEY_RUNS, null))

    @Synchronized
    override fun append(run: SavedRun): List<SavedRun> {
        val next = (decodeRuns().runs + run).takeLast(MAX_RUNS)
        preferences.edit { putString(KEY_RUNS, TrackCodec.encode(next)) }
        _changes.update { it + 1 }
        return next
    }

    @Synchronized
    override fun clear() {
        preferences.edit { remove(KEY_RUNS) }
        _changes.update { it + 1 }
    }

    @Synchronized
    override fun readRun(id: String): SavedRun? = decodeRuns().runs.firstOrNull { it.id == id }

    @Synchronized
    override fun replace(run: SavedRun): SavedRun? {
        val runs = decodeRuns().runs.toMutableList()
        val index = runs.indexOfFirst { it.id == run.id }
        if (index >= 0) {
            runs[index] = run
        } else {
            runs += run
            while (runs.size > MAX_RUNS) runs.removeAt(0)
        }
        preferences.edit { putString(KEY_RUNS, TrackCodec.encode(runs)) }
        _changes.update { it + 1 }
        return run
    }

    companion object {
        const val PREFS_NAME = "local_run_tracks"
        private const val KEY_RUNS = "runs"
        private const val MAX_RUNS = 100

        /** Prefix of every TrackStore line in DiagnosticsStore, so one grep finds them all. */
        const val TRACK_TAG = "TrackStore"
    }
}

/**
 * JSON (de)serialisation for [SavedRun], split out from [TrackStore] so the round trip can be
 * unit-tested without an Android Context.
 */
internal object TrackCodec {
    /**
     * `serializeSpecialFloatingPointValues` is required: a fix without a reported accuracy is
     * stored as NaN, and Gson refuses to write that by default.
     */
    private val gson = GsonBuilder().serializeSpecialFloatingPointValues().create()
    private val FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

    /** NaN survives the round trip because Gson then writes the `NaN` literal and reads it back. */
    fun encode(runs: List<SavedRun>): String = gson.toJson(runs.map(StoredRun::fromModel))

    /**
     * Rows that survived, plus the reason some did not.
     *
     * [error] is the honest half of the old silent `mapNotNull` + `getOrDefault(emptyList())`: a
     * single malformed row used to vanish without a trace, and a blob Gson could not read at all
     * became "no runs", which the 跑步记录 page rendered as 「还没有跑步记录」. The rows still
     * have to come back — a bad row must not hide the good ones — but the caller now knows the
     * answer was partial, and [TrackStore] records the reason in `DiagnosticsStore`.
     */
    data class DecodedRuns(val runs: List<SavedRun>, val error: String? = null)

    /** Rows only. The error, when there is one, is reported by [decodeReport]. */
    fun decode(json: String?): List<SavedRun> = decodeReport(json).runs

    fun decodeReport(json: String?): DecodedRuns {
        if (json.isNullOrBlank()) return DecodedRuns(emptyList())
        val stored = runCatching { gson.fromJson(json, Array<StoredRun>::class.java) }
            .getOrElse { failure ->
                return DecodedRuns(
                    runs = emptyList(),
                    error = "跑步记录无法解析，本次列表可能不完整：${failure.javaClass.simpleName}: " +
                        (failure.message ?: "").take(120),
                )
            }
            ?: return DecodedRuns(emptyList(), "跑步记录的存储内容为空，读取结果不可用")
        val runs = ArrayList<SavedRun>(stored.size)
        var skipped = 0
        var firstId: String? = null
        stored.forEach { row ->
            val model = row.toModel()
            if (model == null) {
                skipped++
                if (firstId == null) firstId = row.id
            } else {
                runs += model
            }
        }
        return DecodedRuns(
            runs = runs,
            error = if (skipped == 0) {
                null
            } else {
                "有 $skipped 条跑步记录格式不正确，已跳过（首条 id=${firstId ?: "?"}）"
            },
        )
    }

    private data class StoredPoint(val lat: Double, val lng: Double, val t: Long, val acc: Float)

    private data class StoredHeartSample(val t: Long, val bpm: Int)

    private data class StoredFivePoint(
        val id: Int,
        val name: String,
        val lat: Double,
        val lng: Double,
        val isFixed: Boolean,
        val passed: Boolean,
        val position: Int,
    )

    private data class StoredUpload(
        val uuid: String,
        val state: String,
        val startedAt: Long,
        val stoppedAt: Long,
        val selDistance: Int,
        val policy: Int,
        val message: String? = null,
        val teacherName: String? = null,
    )

    private data class StoredRun(
        val id: String,
        val startedAt: String,
        val endedAt: String,
        val durationMillis: Long,
        val distanceMeters: Int,
        val checkpointsPassed: Int,
        val checkpointsTotal: Int,
        val coachName: String,
        val zoneName: String,
        val points: List<StoredPoint>? = null,
        /** Everything below was added after the first release; absent in older blobs. */
        val totalSteps: Int? = null,
        val heartSamples: List<StoredHeartSample>? = null,
        val stepCounterAvailable: Boolean? = null,
        val stepDetectorAvailable: Boolean? = null,
        val heartRateSensorAvailable: Boolean? = null,
        val unid: Int? = null,
        val fivePoints: List<StoredFivePoint>? = null,
        val geoFencesJson: String? = null,
        val runAreaId: Int? = null,
        val freedomElectronicFence: Boolean? = null,
        val upload: StoredUpload? = null,
    ) {
        fun toModel(): SavedRun? = runCatching {
            SavedRun(
                id = id,
                startedAt = LocalDateTime.parse(startedAt),
                endedAt = LocalDateTime.parse(endedAt),
                durationMillis = durationMillis,
                distanceMeters = distanceMeters,
                checkpointsPassed = checkpointsPassed,
                checkpointsTotal = checkpointsTotal,
                coachName = coachName,
                zoneName = zoneName,
                samples = points.orEmpty().map { point ->
                    TrackSample(
                        point = GeoPoint(point.lat, point.lng, CoordinateSystem.GCJ02),
                        timestampMillis = point.t,
                        accuracyMeters = point.acc,
                    )
                },
                totalSteps = totalSteps ?: 0,
                heartSamples = heartSamples.orEmpty().map { sample ->
                    HeartRateSample(timestampMillis = sample.t, bpm = sample.bpm)
                },
                stepCounterAvailable = stepCounterAvailable ?: false,
                stepDetectorAvailable = stepDetectorAvailable ?: false,
                heartRateSensorAvailable = heartRateSensorAvailable ?: false,
                unid = unid ?: -1,
                fivePoints = fivePoints.orEmpty().map { point ->
                    RunFivePoint(
                        id = point.id,
                        name = point.name,
                        gcj02 = GeoPoint(point.lat, point.lng, CoordinateSystem.GCJ02),
                        isFixed = point.isFixed,
                        passed = point.passed,
                        position = point.position,
                    )
                },
                geoFencesJson = geoFencesJson.orEmpty(),
                runAreaId = runAreaId ?: -1,
                freedomElectronicFence = freedomElectronicFence ?: false,
                upload = upload?.toModel(),
            )
        }.getOrNull()

        companion object {
            fun fromModel(run: SavedRun) = StoredRun(
                id = run.id,
                startedAt = run.startedAt.format(FORMAT),
                endedAt = run.endedAt.format(FORMAT),
                durationMillis = run.durationMillis,
                distanceMeters = run.distanceMeters,
                checkpointsPassed = run.checkpointsPassed,
                checkpointsTotal = run.checkpointsTotal,
                coachName = run.coachName,
                zoneName = run.zoneName,
                points = run.samples.map { StoredPoint(it.point.latitude, it.point.longitude, it.timestampMillis, it.accuracyMeters) },
                totalSteps = run.totalSteps,
                heartSamples = run.heartSamples.map { sample ->
                    StoredHeartSample(t = sample.timestampMillis, bpm = sample.bpm)
                },
                stepCounterAvailable = run.stepCounterAvailable,
                stepDetectorAvailable = run.stepDetectorAvailable,
                heartRateSensorAvailable = run.heartRateSensorAvailable,
                unid = run.unid,
                fivePoints = run.fivePoints.map { point ->
                    StoredFivePoint(
                        id = point.id,
                        name = point.name,
                        lat = point.gcj02.latitude,
                        lng = point.gcj02.longitude,
                        isFixed = point.isFixed,
                        passed = point.passed,
                        position = point.position,
                    )
                },
                geoFencesJson = run.geoFencesJson,
                runAreaId = run.runAreaId,
                freedomElectronicFence = run.freedomElectronicFence,
                upload = run.upload?.let { snapshot ->
                    StoredUpload(
                        uuid = snapshot.uuid,
                        state = snapshot.state.name,
                        startedAt = snapshot.startedAtEpochMillis,
                        stoppedAt = snapshot.stoppedAtEpochMillis,
                        selDistance = snapshot.selDistance,
                        policy = snapshot.policy,
                        message = snapshot.message,
                        teacherName = snapshot.teacherName,
                    )
                },
            )
        }
    }

    /**
     * An unknown state string is read as [UploadState.PENDING]: a row we cannot account for is one
     * to retry, never one to call uploaded.
     */
    private fun StoredUpload.toModel() = RunUploadSnapshot(
        uuid = uuid,
        state = UploadState.entries.firstOrNull { it.name == state } ?: UploadState.PENDING,
        startedAtEpochMillis = startedAt,
        stoppedAtEpochMillis = stoppedAt,
        selDistance = selDistance,
        policy = policy,
        message = message,
        teacherName = teacherName,
    )
}
