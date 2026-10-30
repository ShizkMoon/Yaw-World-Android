package com.campusrun.client.data.run.track

import android.content.Context
import androidx.core.content.edit
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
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
 * Tracks stay on the device by design: uploading them would require `UploadFormatEntity`,
 * `signRunRecord2` and the OBS `run_data` path, none of which this client implements. Nothing in
 * this class talks to the network, and no field here is ever presented as "synced".
 */
data class SavedRun(
    val id: String,
    val startedAt: LocalDateTime,
    val endedAt: LocalDateTime,
    val durationMillis: Long,
    val distanceMeters: Int,
    val checkpointsPassed: Int,
    val checkpointsTotal: Int,
    val coachName: String,
    val zoneName: String,
    val samples: List<TrackSample>,
) {
    /** Seconds per kilometre; 0 when the run is too short to have a pace. */
    val paceSecondsPerKm: Double
        get() = if (distanceMeters <= 0 || durationMillis <= 0) {
            0.0
        } else {
            durationMillis / 1000.0 / (distanceMeters / 1000.0)
        }
}

/** The slice of local storage the run screen needs; faked in JVM tests. */
interface RunTrackStore {
    /**
     * Bumped after every [append]/[clear]. The 我的 tab holds its view model for the whole
     * Activity, so this is what tells it the mileage on disk changed — no polling needed.
     */
    val changes: StateFlow<Int>

    fun read(): List<SavedRun>

    fun append(run: SavedRun): List<SavedRun>

    fun clear()
}

/** Local persistence for [SavedRun]s. Kept deliberately plain: one JSON blob in SharedPreferences. */
class TrackStore(context: Context, name: String = PREFS_NAME) : RunTrackStore {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val _changes = MutableStateFlow(0)

    override val changes: StateFlow<Int> = _changes.asStateFlow()

    override fun read(): List<SavedRun> =
        TrackCodec.decode(preferences.getString(KEY_RUNS, null))

    override fun append(run: SavedRun): List<SavedRun> {
        val next = (read() + run).takeLast(MAX_RUNS)
        preferences.edit { putString(KEY_RUNS, TrackCodec.encode(next)) }
        _changes.update { it + 1 }
        return next
    }

    override fun clear() {
        preferences.edit { remove(KEY_RUNS) }
        _changes.update { it + 1 }
    }

    companion object {
        const val PREFS_NAME = "local_run_tracks"
        private const val KEY_RUNS = "runs"
        private const val MAX_RUNS = 100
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

    fun decode(json: String?): List<SavedRun> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            gson.fromJson(json, Array<StoredRun>::class.java).orEmpty().mapNotNull { it.toModel() }
        }.getOrDefault(emptyList())
    }

    private data class StoredPoint(val lat: Double, val lng: Double, val t: Long, val acc: Float)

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
            )
        }
    }
}
