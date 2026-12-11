package gh.shizkmoon.yawworld.data.run.session

import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.runarea.RunCheckpoint
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.CheckpointRules

/** Where a run session is in its lifecycle. Mirrors `RunStatus`, minus the UI concerns. */
enum class RunSessionStatus {
    IDLE,
    RUNNING,
    PAUSED,
    FINISHED,
    ;

    /** RUNNING or PAUSED: a run the runner can still act on. */
    val live: Boolean get() = this == RUNNING || this == PAUSED
}

/**
 * Everything about one run that the server and the screen need after the process is gone.
 *
 * This is what the foreground service persists. It is deliberately plain data (no Android types)
 * so the whole session state machine runs in JVM tests, and so [RunSessionCodec] can round-trip it
 * with Gson without a schema of duplicate `Stored*` classes.
 *
 * [elapsedMillis] is the published clock (what the notification and screen show); the machine's
 * own arithmetic lives in [accumulatedMillis] + [runningSinceMillis]. The published value is
 * refreshed on every tick, so a restored state shows the right number before the first tick.
 */
data class RunSessionState(
    val schemaVersion: Int = SCHEMA_VERSION,
    val status: RunSessionStatus = RunSessionStatus.IDLE,
    /**
     * Wall clock (`System.currentTimeMillis`) of the run's first moment — the value the run was
     * started with. It is what the 10 秒行 and the 起点 are stamped with (`SportRecord.timestamp`),
     * and it is **not** rewritten when the start is recalibrated: the official client's `flag` is
     * the timestamp written at start (`OooOo.java:417`) and `Oooo0o(long)` only moves
     * `createTime` (`:512-516`).
     */
    val startedAtEpochMillis: Long = 0L,
    /**
     * 服务器钟校准后的开跑时刻（`SportRecord.createTime`，即上传的 `startTime`）。
     *
     * 官方在倒计时结束时异步请求 `gmttime`，成功就 `setCreateTime(j)`（`OutdoorRunViewModel` →
     * `OooOo.Oooo0o(long)`）；没同步过则 `createTime` 就是起跑时的 `ServerDate.OooO0o()`，
     * 也就是手机钟。null = 还没校准过，上传时退回 [startedAtEpochMillis]。
     *
     * 它与 [startedAtEpochMillis]（`SportRecord.timestamp`，每行 `flag`）是两个字段：官方
     * `Oooo0o(long)` 只改 `createTime`，`flag` 保持开跑时的原值，所以两者可以不相等。
     *
     * 必须随会话落盘：校准发生在起跑后几秒，进程重建时若丢掉它，`startTime` 会悄悄退回手机钟。
     */
    val calibratedStartMillis: Long? = null,
    /** Run time accumulated up to the last pause; excludes paused spans. */
    val accumulatedMillis: Long = 0L,
    /** `SystemClock.elapsedRealtime()` when the current RUNNING span began; 0 when paused. */
    val runningSinceMillis: Long = 0L,
    /**
     * `elapsedRealtime` of the last write to disk. Restore counts only up to this instant, so a
     * process death cannot inflate the duration by however long the app stayed closed.
     */
    val savedAtElapsedMillis: Long = 0L,
    /** Published elapsed time, excluding pauses. */
    val elapsedMillis: Long = 0L,
    /**
     * 每跑满 10 个跑步秒写出的一行（`step_freq_json`）。与跑步计时同步、暂停不写；不足 10 秒
     * 的跑步保持空列表。随会话一起落盘，进程重建后由控制器接上，见 `RunSessionController`。
     */
    val stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
    /** `speed_json` 的行，与 [stepsPerTenSec] 逐行同一个 10 秒窗口，距离是窗口增量（米）。 */
    val speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
    val samples: List<TrackSample> = emptyList(),
    val distanceMeters: Double = 0.0,
    /**
     * 行里的屏幕列 `MyLocation.state`（1 亮屏 / 2 息屏 / 3 息屏超 60 秒），一场内单调。
     *
     * 引擎持有这个计数器，这里只是它的副本：最后一行可能比最后一次息屏广播更早，所以列本身
     * 必须随会话落盘，否则进程重建后它会从 2 退回 1。
     */
    val rowState: Int = 1,
    /** Every checkpoint the server issued for the run area, with its pass flag and last distance. */
    val checkpoints: List<CheckpointState> = emptyList(),
    val sequential: Boolean = false,
    val launch: RunLaunch = RunLaunch(),
    val usedMockFix: Boolean = false,
    val lastAccuracyMeters: Float? = null,
    val lastFixMock: Boolean = false,
    /** True while a foreground service is hosting this session (best effort, for diagnostics). */
    val serviceActive: Boolean = false,
) {
    val live: Boolean get() = status.live

    val checkpointsTotal: Int get() = checkpoints.size

    val checkpointsPassed: Int get() = checkpoints.count { it.passed }

    /**
     * The point the runner is working towards; see [CheckpointRules] for the two rules.
     *
     * The answer comes from core, not from a second copy of the rule here: this used to call a
     * local `nextCheckpointOf`, which made the same choice `CheckpointTracker` made, and two
     * copies of a rule with a `<=` in it drift.
     */
    val nextCheckpoint: CheckpointState?
        get() = CheckpointRules.default.next(checkpoints, sequential)

    companion object {
        const val SCHEMA_VERSION = 1

        val IDLE = RunSessionState()
    }
}

/**
 * The facts a session needs that the zone repository knows but the tracker does not: what to call
 * the run, which rule it ran under, and the payloads `save/record` quotes back.
 *
 * [unid] doubles as the run's campus (`selectedUnid`); -1 means unknown.
 */
data class RunLaunch(
    val zoneName: String = "未识别校园区",
    val teacherName: String = "未绑定",
    val unid: Int = -1,
    /** `RunRuleModel.minDistance`: the `{d}` the points were requested with. 0 when unknown. */
    val selDistance: Int = 0,
    /**
     * `RunRuleModel.minRunTime` in seconds: `SportRecord.selMinRunTime`, posted back as
     * `save/record`'s `selRunTime` and compared against the run clock. 0 when the rule had none.
     */
    val selMinRunTimeSeconds: Int = 0,
    /**
     * `RunRuleModel.timeInterval` in seconds: the official analysis-segment length that decides
     * `queueNum`. The official app stores it on the record (`SportRecord.setTimeInterval`) and the
     * packet's rows quote it; 0 means the rule carried none (or was stored before it was read),
     * which is exactly "segmentation not enabled" — never a guessed 10.
     */
    val timeInterval: Int = 0,
    /**
     * `RunRuleModel.unqualifiedRate`：分析分段「未达标」占比的门限，上传时决定
     * `useMobilityTools`。0 = 服务端没给（与 `SportRecord` 的落库默认同值）。
     */
    val unqualifiedRate: Int = 0,
    /** `RunRuleModel.stepBottom`（每 10 秒步数）；上传前改写 `avgStep <= 0` 的分段行。 */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel`；`== 1` 时 `useMobilityTools` 只数 256/131017。 */
    val intervalStepModel: Int = 0,
    /** `RunRuleModel.speedStandard`：分段行的 `speedStandard` 列。 */
    val speedStandard: Int = 0,
    /** `RunRuleModel.speedTop`（min/km）：分段状态位 256（配速过快）的比较基准。 */
    val speedTop: Double = 0.0,
    /** `RunRuleModel.stepTop`：`> 0` 才判步频，否则 131072 位永不置。 */
    val stepTop: Int = 0,
    val policy: Int = -1,
    val runAreaId: Int = -1,
    val freedomElectronicFence: Boolean = false,
    val geoFencesJson: String = "",
    val checkpoints: List<RunCheckpoint> = emptyList(),
    val sequential: Boolean = false,
    /**
     * `SportRecord.address` 的来源：起跑时 mod 的 `meta.address`。与规则字段同一时刻
     * 铸进会话——跑步期间的 mod 事实，重试时引用它而不是重新读今天的 mod。
     */
    val addressCity: String = "",
    /**
     * 起跑时的规则快照（[gh.shizkmoon.yawworld.data.run.ruleSnapshot]）：UploadContext 从
     * 这里整对象引用，不再逐字段搬运。上面 [timeInterval] 等 8 个标量仍是轨迹引擎的输入
     * （分段、打卡、minDistance 请求），两份用途不同。
     */
    val ruleSnapshot: com.google.gson.JsonObject = com.google.gson.JsonObject(),
)

/** What a session change means to the runner. The screen turns these into one-line messages. */
sealed interface RunSessionEvent {
    data class CheckpointPassed(val name: String) : RunSessionEvent

    /** The grant disappeared before the service could start; no run may begin. */
    data object PermissionMissing : RunSessionEvent

    data class LocationLost(val state: LocationState) : RunSessionEvent

    /**
     * 有 fix 没过收点判定（官方 `isValidPoint` 打分制，或不是 GPS 点）。原因不唯一：卫星数、
     * 精度、速度任何一项拖低总分都会被拒，所以对跑者的说法是「信号弱」，不是「精度低」。
     */
    data object WeakSignal : RunSessionEvent

    /** The foreground service could not be started; recording continues only while visible. */
    data class ServiceUnavailable(val reason: String) : RunSessionEvent

    /** The service was destroyed mid-run (swiped away / system kill), so the clock was frozen. */
    data object ServiceStopped : RunSessionEvent

    /**
     * 判定引擎（`.so` 的 collector 入口）没答。最要紧的一处是起跑：引擎是唯一的判定层，
     * 没有它就写不出一行合规的轨迹，所以起跑直接被拒，而不是降级录一段。
     */
    data class EngineUnavailable(val reason: String) : RunSessionEvent
}

/** The result of ending a run: the record (when it could be built) and why saving failed, if it did. */
data class RunSessionFinish(
    val status: RunSessionStatus,
    val run: SavedRun? = null,
    val error: String? = null,
)
