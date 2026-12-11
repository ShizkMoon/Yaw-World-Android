package gh.shizkmoon.yawworld.data.run.track

import android.content.Context
import androidx.core.content.edit
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.sensor.HeartRateSample
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorSummary
import gh.shizkmoon.yawworld.data.run.upload.RunCompletion
import gh.shizkmoon.yawworld.data.run.upload.RunFivePoint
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
    /**
     * `SportRecord.timestamp`：**开跑那一刻**的手机墙钟毫秒，整场不变。每行 `flag`、
     * `fivePointJson.flag` 与 `getLocList` 的 `where flag = timestamp` 都用它。
     *
     * 0 = 未记录（0.3.0 之前的行）：上传端退回 `upload.startedAtEpochMillis` 或首条样本时间。
     */
    val startedAtEpochMillis: Long = 0L,
    /**
     * `SportRecord.createTime`：服务器钟校准后的开跑时刻，上传的 `startTime`。
     * 官方开跑时先写 `ServerDate.OooO0o()`，`gmttime` 回来后用 `Oooo0o(long)` 改写；
     * **`flag` 不受影响**，所以这里与 [startedAtEpochMillis] 可以不相等。
     *
     * 0 = 未校准（或旧行）：上传端退回 [startedAtEpochMillis]。
     */
    val calibratedStartEpochMillis: Long = 0L,
    /**
     * `SportRecord.stopTime`: 手机墙钟、毫秒、**结束那一瞬**（官方 `OooOo.java:537`
     * `setStopTime(System.currentTimeMillis())`）。上传的 `stopTime` 原样用它，不经 [endedAt]
     * 的 `ISO_LOCAL_DATE_TIME` 往返（那条路径没有毫秒）。
     *
     * 0 = 未记录：0.3.0 之前的行没有这个字段，上传时退回 [endedAt] 的兼容路径，见
     * `RunUploadPacket.stopWallClockMillis`。
     */
    val stoppedAtEpochMillis: Long = 0L,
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
     * `step_freq_json` 的行：每跑满 10 个跑步秒一行，步数是窗口增量。不足 10 秒的跑步、以及
     * 本字段出现之前保存的旧记录都是空列表——官方对短跑也返回空数组。
     */
    val stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
    /** `speed_json` 的行，与 [stepsPerTenSec] 逐行对应同一个 10 秒窗口，距离是窗口增量（米）。 */
    val speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
    /**
     * Steps the platform counted during the run; 0 when the run predates step counting, when
     * there was no step sensor, or when its runtime permission was missing. Never a lifetime
     * `TYPE_STEP_COUNTER` reading — see [gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder].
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
    /**
     * The uid the run was made under, stamped at record time. Upload paths quote the row's own
     * owner, never the signed-in session: an account switch between record and retry must not
     * send the previous account's run under the new one (2026-12-06 账号域整改).
     *
     * -1 = a row written before the field existed; those keep the old behaviour — the retry goes
     * out under the currently signed-in uid.
     */
    val ownerUid: Int = -1,
    /** Checkpoint rows as the server sent them, for the `fixed_point_json` of a retried upload. */
    val fivePoints: List<RunFivePoint> = emptyList(),
    /** `geoFencesJson` the run's area was drawn from; "" when the chain never reached a fence. */
    val geoFencesJson: String = "",
    /** Server `runAreaId` of the selected run area, or -1 when no area was known. */
    val runAreaId: Int = -1,
    /** `RunRuleModel.freedomElectronicFence` in force for this run; posted back verbatim. */
    val freedomElectronicFence: Boolean = false,
    /** Whether the run used the area's sequential checkpoint list (`RunLaunch.sequential`). */
    val sequential: Boolean = false,
    /** `SportRecord.complete`: the verdict `CreditRunPIml.getSportRecord` would sign. */
    val complete: Boolean = true,
    /** `SportRecord.unCompleteReason`; 0 when [complete] is true. */
    val unCompleteReason: Int = 0,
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
    /**
     * `SportRecord.selMinRunTime` in seconds: the rule's `minRunTime` the run was made under.
     * Absent on rows stored before it was read, which decode as 0 — the same value the official
     * packet carries when the rule had no minimum.
     */
    val selRunTime: Int = 0,
    /**
     * `RunRuleModel.timeInterval` in seconds: the official analysis-segment length the run's rows'
     * `queueNum` was computed from. Re-read at packet-build time so a retry after a process
     * restart signs the same numbers. Absent on rows stored before it was read, which decode as 0
     * — the same value the official record carries when the rule had no interval (segmentation
     * off, `queueNum` 0 for every row).
     */
    val timeInterval: Int = 0,
    /**
     * `RunRuleModel.unqualifiedRate` at run time. It decides `useMobilityTools` at packet-build
     * time (`UploadFormatEntity.java:488`), so it must come from the run's own rule snapshot, not
     * from today's rule. 0 = the rule carried none (or the row predates this field).
     */
    val unqualifiedRate: Int = 0,
    /** `RunRuleModel.stepBottom` at run time: the `avgStep <= 0` rewrite trigger. */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel` at run time; `== 1` narrows the `useMobilityTools` count. */
    val intervalStepModel: Int = 0,
    /** `RunRuleModel.speedStandard` at run time; written to every segment row. */
    val speedStandard: Int = 0,
    /** `RunRuleModel.speedTop` at run time: the pace ceiling the `state` bit 256 compares against. */
    val speedTop: Double = 0.0,
    /** `RunRuleModel.stepTop` at run time: `> 0` is the switch that enables the cadence check. */
    val stepTop: Int = 0,
    /** Server sentence for a refusal, or the transport message for a pending retry. */
    val message: String? = null,
    /** The bound teacher's name at record time (the server stores the snapshot too). */
    val teacherName: String? = null,
    /**
     * `SportRecord.address` 的来源：开跑时 mod 的 `meta.address`，随快照落盘——重试引用
     * 跑步当时的 mod 事实，与 [timeInterval] 同一理由。空串 = 旧记录或 mod 没带 `meta.address`，
     * 即官方的空地址失败态。
     */
    val addressCity: String = "",
)

/**
 * The snapshot as one door-quote object（`RunContext.rules`），键名与门内 `RunRuleSnapshot`
 * 一致（`selRunTime`→`selMinRunTimeSeconds` 在此对齐）。手动重试的 [gh.shizkmoon.yawworld.data.run.upload.UploadContext]
 * 用它组快照，不再逐字段搬运。
 */
fun RunUploadSnapshot.ruleSnapshot(): com.google.gson.JsonObject = com.google.gson.JsonObject().apply {
    addProperty("selDistance", selDistance)
    addProperty("policy", policy)
    addProperty("selMinRunTimeSeconds", selRunTime)
    addProperty("timeInterval", timeInterval)
    addProperty("unqualifiedRate", unqualifiedRate)
    addProperty("stepBottom", stepBottom)
    addProperty("intervalStepModel", intervalStepModel)
    addProperty("speedStandard", speedStandard)
    addProperty("speedTop", speedTop)
    addProperty("stepTop", stepTop)
}

/** The slice of local storage the run screen needs; faked in JVM tests. */
interface RunTrackStore {
    /**
     * Bumped after every [append]/[clear], and after a [replace] that actually changes a stored
     * row — an upload attempt that only flips the snapshot's state or message is not a change to
     * the run. The 我的 tab holds its view model for the whole Activity, so this is what tells it
     * the mileage on disk changed — no polling needed, and now no reload storm during a backoff.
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
            // The upload queue rewrites the row on every attempt (state, message, attempt count).
            // Those are not the run: bumping [changes] for them made the 我的 tab reload
            // `user/info` + `home/page` + `recordssummary/semester` once per backoff step, which is
            // exactly the per-second traffic the 2026-11-01 export showed.
            if (runs[index] == run) return run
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

    /** 单条存档的落盘文档原样（`StoredRun` 形状）——上传包体门（`SavedRunPackets`）的输入。 */
    fun encodeRun(run: SavedRun): String = gson.toJson(StoredRun.fromModel(run))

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

    /**
     * [alt] is null in blobs written before altitude was captured, and also when the fix never had
     * one; both read back as [Double.NaN], which is exactly "the provider did not say".
     */
    private data class StoredPoint(
        val lat: Double,
        val lng: Double,
        val t: Long,
        val acc: Float,
        val alt: Double? = null,
        /**
         * Resume boundary ([TrackSample.startsNewSegment]). Null in blobs written before the
         * flag existed; both read back as `false`, which is the pre-segment behaviour.
         */
        val seg: Boolean? = null,
        /**
         * 上传行类型 ([TrackSample.rowType])。旧 blob 没有这个键，读回 `0`——正是当时那些行
         * 实际带的值，所以升级前后同一场跑步的包体不变（起跑/收尾由上传端照旧覆盖）。
         */
        val rt: Int? = null,
        /**
         * 上传行 `locType`（[TrackSample.locType]）。1 是缺省，所以只有非 GPS 行才落盘；旧 blob
         * 没有这个键，读回 `1`——正是它们实际带的值。不存这一列的话，进程重启后网络补点行会从
         * 4/5 变回 1，`bdG` 跟着从 -1 变 1，同一场跑步重发的包体就和第一次不一样。
         */
        val lt: Int? = null,
        /**
         * 上传行 `state`（[TrackSample.rowState]）：屏幕状态 1/2/3。1 是缺省，所以只有息屏后的
         * 行才落盘；旧 blob 没有这个键，读回 `1`。
         */
        val rs: Int? = null,
        /**
         * 上传行 `count` 用的卫星数（[TrackSample.satellites]）。旧 blob 没有这个键，读回 `0`
         * ——与「平台没报卫星数」同形，不会让旧记录解析失败。
         */
        val sat: Int? = null,
        /**
         * 上传行 `stepDistance`（[TrackSample.stepDistanceMeters]）。非 0 才落盘：旧 blob 没有
         * 这个键，读回 `0.0`——正是它们实际带的值。
         */
        val sd: Double? = null,
    )

    private data class StoredHeartSample(val t: Long, val bpm: Int)

    /**
     * [StepsPerTenSec] 的落盘形状：字段与上传信封的 JSON 键同名同类型，读回来即可直接序列化，
     * 不再做一次映射。旧 blob 没有这个键，反序列化为空列表。
     */
    private data class StoredTenSecStep(
        val stepsNum: Int? = null,
        val beginTime: Long? = null,
        val endTime: Long? = null,
        val flag: Long? = null,
        val maxDiff: Float? = null,
        val minDiff: Float? = null,
        val avgDiff: Float? = null,
        val state: Int? = null,
        val queueNum: Int? = null,
        val id: Int? = null,
    )

    private data class StoredTenSecSpeed(
        val distance: Double? = null,
        val beginTime: Long? = null,
        val endTime: Long? = null,
        val flag: Long? = null,
        val state: Int? = null,
        val queueNum: Int? = null,
        val id: Int? = null,
    )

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
        val selRunTime: Int? = null,
        /** `RunRuleModel.timeInterval` at run time. Absent in blobs written before it was read. */
        val timeInterval: Int? = null,
        /** 分析分段规则，同 [RunUploadSnapshot.unqualifiedRate] 等的来历；旧 blob 读回 null。 */
        val unqualifiedRate: Int? = null,
        val stepBottom: Double? = null,
        val intervalStepModel: Int? = null,
        val speedStandard: Int? = null,
        val speedTop: Double? = null,
        val stepTop: Int? = null,
        val message: String? = null,
        val teacherName: String? = null,
        /** 旧 blob 没有这个键，读回 null → 模型里是空串（官方的空地址失败态）。 */
        val addressCity: String? = null,
    )

    private data class StoredRun(
        val id: String,
        val startedAt: String,
        val endedAt: String,
        /** 下面两个 epoch 字段与 [stoppedAtEpochMillis] 都是后加的；旧 blob 没有键，读回 0。 */
        val startedAtEpochMillis: Long? = null,
        val calibratedStartEpochMillis: Long? = null,
        /** `SavedRun.stoppedAtEpochMillis`；旧 blob 没有这个键，读回 0 = 未记录。 */
        val stoppedAtEpochMillis: Long? = null,
        val durationMillis: Long,
        val distanceMeters: Int,
        val checkpointsPassed: Int,
        val checkpointsTotal: Int,
        val coachName: String,
        val zoneName: String,
        val points: List<StoredPoint>? = null,
        /** Everything below was added after the first release; absent in older blobs. */
        val stepsPerTenSec: List<StoredTenSecStep>? = null,
        val speedPerTenSec: List<StoredTenSecSpeed>? = null,
        val totalSteps: Int? = null,
        val heartSamples: List<StoredHeartSample>? = null,
        val stepCounterAvailable: Boolean? = null,
        val stepDetectorAvailable: Boolean? = null,
        val heartRateSensorAvailable: Boolean? = null,
        val unid: Int? = null,
        /** `SavedRun.ownerUid`; -1 on rows written before the field (upload falls back to the session). */
        val ownerUid: Int? = null,
        val fivePoints: List<StoredFivePoint>? = null,
        val geoFencesJson: String? = null,
        val runAreaId: Int? = null,
        val freedomElectronicFence: Boolean? = null,
        val sequential: Boolean? = null,
        val complete: Boolean? = null,
        val unCompleteReason: Int? = null,
        val upload: StoredUpload? = null,
    ) {
        fun toModel(): SavedRun? = runCatching {
            SavedRun(
                id = id,
                startedAt = LocalDateTime.parse(startedAt),
                endedAt = LocalDateTime.parse(endedAt),
                // 缺键 = 0（升级前的行）：`RunUploadPacket` 会退回各自的兼容路径。
                startedAtEpochMillis = startedAtEpochMillis ?: 0L,
                calibratedStartEpochMillis = calibratedStartEpochMillis ?: 0L,
                stoppedAtEpochMillis = stoppedAtEpochMillis ?: 0L,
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
                        altitudeMeters = point.alt ?: Double.NaN,
                        startsNewSegment = point.seg ?: false,
                        // 缺键 = 0（升级前的行），不能读成 -1：-1 在线上是「被拒点」语义。
                        rowType = point.rt ?: 0,
                        // 缺键 = 1（升级前的行）：那时每一行都是 GPS 定位、亮屏。
                        locType = point.lt ?: 1,
                        rowState = point.rs ?: 1,
                        // 缺键 = 0（升级前的行）：与「平台没报卫星数」同形，不报错。
                        satellites = point.sat ?: 0,
                        stepDistanceMeters = point.sd ?: 0.0,
                    )
                },
                stepsPerTenSec = stepsPerTenSec.orEmpty().map { row ->
                    StepsPerTenSec(
                        stepsNum = row.stepsNum ?: 0,
                        beginTime = row.beginTime ?: 0L,
                        endTime = row.endTime ?: 0L,
                        flag = row.flag ?: 0L,
                        maxDiff = row.maxDiff ?: 0f,
                        minDiff = row.minDiff ?: 1_000f,
                        avgDiff = row.avgDiff ?: 0f,
                        state = row.state ?: 0,
                        queueNum = row.queueNum ?: 0,
                        id = row.id ?: 0,
                    )
                },
                speedPerTenSec = speedPerTenSec.orEmpty().map { row ->
                    SpeedPerTenSec(
                        distance = row.distance ?: 0.0,
                        beginTime = row.beginTime ?: 0L,
                        endTime = row.endTime ?: 0L,
                        flag = row.flag ?: 0L,
                        state = row.state ?: 0,
                        queueNum = row.queueNum ?: 0,
                        id = row.id ?: 0,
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
                ownerUid = ownerUid ?: -1,
                fivePoints = normaliseStoredPositions(
                    fivePoints.orEmpty().map { point ->
                        RunFivePoint(
                            id = point.id,
                            pointName = point.name,
                            gcj02 = GeoPoint(point.lat, point.lng, CoordinateSystem.GCJ02),
                            isFixed = point.isFixed,
                            isPass = point.passed,
                            position = point.position,
                        )
                    },
                ),
                geoFencesJson = geoFencesJson.orEmpty(),
                runAreaId = runAreaId ?: -1,
                freedomElectronicFence = freedomElectronicFence ?: false,
                sequential = sequential ?: false,
                // Rows written before the verdict existed were sent complete=true; reading them
                // back that way keeps a stored row's packet identical to what was already signed.
                complete = complete ?: true,
                unCompleteReason = unCompleteReason ?: 0,
                upload = upload?.toModel(),
            )
        }.getOrNull()

        companion object {
            fun fromModel(run: SavedRun) = StoredRun(
                id = run.id,
                startedAt = run.startedAt.format(FORMAT),
                endedAt = run.endedAt.format(FORMAT),
                // 写 null 而不是 0，旧版本读回仍是 0（= 未记录），新版本读回同一个值。
                startedAtEpochMillis = run.startedAtEpochMillis.takeIf { it > 0L },
                calibratedStartEpochMillis = run.calibratedStartEpochMillis.takeIf { it > 0L },
                stoppedAtEpochMillis = run.stoppedAtEpochMillis.takeIf { it > 0L },
                durationMillis = run.durationMillis,
                distanceMeters = run.distanceMeters,
                checkpointsPassed = run.checkpointsPassed,
                checkpointsTotal = run.checkpointsTotal,
                coachName = run.coachName,
                zoneName = run.zoneName,
                points = run.samples.map { sample ->
                    StoredPoint(
                        lat = sample.point.latitude,
                        lng = sample.point.longitude,
                        t = sample.timestampMillis,
                        acc = sample.accuracyMeters,
                        // Written as null for NaN so the blob stays valid JSON; the reader maps it
                        // back to NaN, and the codec's own round trip is therefore lossless.
                        alt = if (sample.altitudeMeters.isNaN()) null else sample.altitudeMeters,
                        seg = if (sample.startsNewSegment) true else null,
                        rt = if (sample.rowType != 0) sample.rowType else null,
                        // 缺省值（locType 1、state 1）写 null：旧版本读回就是这两个值。
                        lt = if (sample.locType != 1) sample.locType else null,
                        rs = if (sample.rowState != 1) sample.rowState else null,
                        sat = if (sample.satellites != 0) sample.satellites else null,
                        sd = if (sample.stepDistanceMeters != 0.0) sample.stepDistanceMeters else null,
                    )
                },
                stepsPerTenSec = run.stepsPerTenSec.map { row ->
                    StoredTenSecStep(
                        stepsNum = row.stepsNum,
                        beginTime = row.beginTime,
                        endTime = row.endTime,
                        flag = row.flag,
                        maxDiff = row.maxDiff,
                        minDiff = row.minDiff,
                        avgDiff = row.avgDiff,
                        state = row.state,
                        queueNum = row.queueNum,
                        id = row.id,
                    )
                },
                speedPerTenSec = run.speedPerTenSec.map { row ->
                    StoredTenSecSpeed(
                        distance = row.distance,
                        beginTime = row.beginTime,
                        endTime = row.endTime,
                        flag = row.flag,
                        state = row.state,
                        queueNum = row.queueNum,
                        id = row.id,
                    )
                },
                totalSteps = run.totalSteps,
                heartSamples = run.heartSamples.map { sample ->
                    StoredHeartSample(t = sample.timestampMillis, bpm = sample.bpm)
                },
                stepCounterAvailable = run.stepCounterAvailable,
                stepDetectorAvailable = run.stepDetectorAvailable,
                heartRateSensorAvailable = run.heartRateSensorAvailable,
                unid = run.unid,
                ownerUid = run.ownerUid,
                fivePoints = run.fivePoints.map { point ->
                    StoredFivePoint(
                        id = point.id,
                        name = point.pointName,
                        lat = point.gcj02.latitude,
                        lng = point.gcj02.longitude,
                        isFixed = point.isFixed,
                        passed = point.isPass,
                        position = point.position,
                    )
                },
                geoFencesJson = run.geoFencesJson,
                runAreaId = run.runAreaId,
                freedomElectronicFence = run.freedomElectronicFence,
                sequential = run.sequential,
                complete = run.complete,
                unCompleteReason = run.unCompleteReason,
                upload = run.upload?.let { snapshot ->
                    StoredUpload(
                        uuid = snapshot.uuid,
                        state = snapshot.state.name,
                        startedAt = snapshot.startedAtEpochMillis,
                        stoppedAt = snapshot.stoppedAtEpochMillis,
                        selDistance = snapshot.selDistance,
                        policy = snapshot.policy,
                        selRunTime = snapshot.selRunTime,
                        timeInterval = snapshot.timeInterval,
                        unqualifiedRate = snapshot.unqualifiedRate,
                        stepBottom = snapshot.stepBottom,
                        intervalStepModel = snapshot.intervalStepModel,
                        speedStandard = snapshot.speedStandard,
                        speedTop = snapshot.speedTop,
                        stepTop = snapshot.stepTop,
                        message = snapshot.message,
                        teacherName = snapshot.teacherName,
                        addressCity = snapshot.addressCity,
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
        selRunTime = selRunTime ?: 0,
        timeInterval = timeInterval ?: 0,
        unqualifiedRate = unqualifiedRate ?: 0,
        stepBottom = stepBottom ?: 0.0,
        intervalStepModel = intervalStepModel ?: 0,
        speedStandard = speedStandard ?: 0,
        speedTop = speedTop ?: 0.0,
        stepTop = stepTop ?: 0,
        message = message,
        teacherName = teacherName,
        addressCity = addressCity ?: "",
    )
}

/**
 * Reads the 1-based [RunFivePoint.position]s written by builds before `buildSavedRun` switched to
 * the official 0-based index (`RunSessionController.kt`, `position = index`).
 *
 * New rows are always `0..n-1`, so a set that is exactly `1..n` — contiguous, no repeats, no gaps,
 * minimum 1 — cannot have been written by the current build and can only be an old row. Only that
 * shape is shifted down by one; anything else is returned untouched.
 *
 * Runs that contain the 999 "no fence" sentinel are left alone: the sentinel is not an ordinal, so
 * the run is not a plain `1..n` and the points among it must not be renumbered.
 *
 * The rows themselves are not rewritten on disk — [TrackCodec.encode] still persists whatever the
 * in-memory model holds, so a queue retry reuses the normalised value and the next save stores it.
 */
internal fun normaliseStoredPositions(points: List<RunFivePoint>): List<RunFivePoint> {
    if (points.size < 1) return points
    if (points.any { it.position == RunCompletion.SENTINEL_POSITION }) return points
    val sorted = points.map { it.position }.sorted()
    if (sorted.first() != 1 || sorted.last() != points.size) return points
    if (sorted != (1..points.size).toList()) return points
    return points.map { point -> point.copy(position = point.position - 1) }
}
