package com.campusrun.client.data.run.session

import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.CheckpointTracker
import com.campusrun.client.data.run.track.RunTrack
import com.campusrun.client.data.run.track.SampleRejection
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample

/** What one accepted fix did: whether it entered the track, why not, and which points it passed. */
data class SessionIngest(
    val appended: Boolean,
    val rejection: SampleRejection,
    val newlyPassed: List<CheckpointState>,
)

/**
 * The run state machine proper: clock arithmetic, track filtering and checkpoint judgement.
 *
 * Deliberately framework-free and synchronous — every entry point takes "now" as an argument, so
 * pause/continue arithmetic and process-death restore are testable without a device. Not
 * thread-safe: the controller calls it from the main thread only.
 *
 * The track and the checkpoint tracker are the same objects the old view model used
 * ([RunTrack], [CheckpointTracker]); this class owns them for the service's lifetime instead.
 */
class RunSessionMachine(
    private val checkpointRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
) {
    var state: RunSessionState = RunSessionState.IDLE
        private set

    private var track = RunTrack()
    private var tracker = CheckpointTracker.empty()

    /**
     * True between [resume] and the first fix that enters the track as a **valid** row: that fix is
     * stamped [TrackSample.startsNewSegment] so the uploader can put a pace segment boundary where
     * the official client's resume branch (`PluginableLocationManager.java:170-180`) does.
     *
     * 消费判据是「行不是 `-1`」而不是「这一跳计了距离」：官方恢复分支在 `isValidPoint` 之后、
     * 配速门之前，所以 `type = 7` 的行同样是「恢复后的第一个有效点」。
     */
    private var segmentBoundaryPending = false

    /** Begin a run from zero. [nowWallMillis] is the wall clock used for the saved record. */
    fun start(launch: RunLaunch, nowElapsedMillis: Long, nowWallMillis: Long): RunSessionState {
        track = RunTrack()
        segmentBoundaryPending = false
        tracker = CheckpointTracker(launch.checkpoints, checkpointRadiusMeters, launch.sequential)
        state = RunSessionState(
            status = RunSessionStatus.RUNNING,
            startedAtEpochMillis = nowWallMillis,
            accumulatedMillis = 0L,
            runningSinceMillis = nowElapsedMillis,
            savedAtElapsedMillis = nowElapsedMillis,
            elapsedMillis = 0L,
            samples = emptyList(),
            distanceMeters = 0.0,
            checkpoints = tracker.all,
            sequential = launch.sequential,
            launch = launch,
        )
        return state
    }

    /**
     * Rebuild a run from persisted state.
     *
     * The track is replayed through [RunTrack] and the checkpoint tracker through the accepted
     * samples, which reproduces both the distance and the pass flags with the same rules that
     * produced them — no second copy of the 25 m / sequential judgement lives here.
     *
     * A RUNNING session only counts time up to its last write ([RunSessionState.savedAtElapsedMillis]);
     * the span while the process was dead is not run time. The clock restarts at [nowElapsedMillis].
     */
    fun restore(stored: RunSessionState, nowElapsedMillis: Long): RunSessionState {
        track = RunTrack()
        // A paused session that is resumed after the process came back still needs the boundary.
        segmentBoundaryPending = false
        // 行与距离原样放回：若重放一场已存的跑步，`append` 会按当前规则重判 rowType（打分制的
        // 阈值可能已经变过），让磁盘上的行与距离悄悄变形；距离本来就是每次 ingest 抄下来的数，
        // 直接用磁盘上的。
        track.restore(stored.samples, stored.distanceMeters)
        tracker = CheckpointTracker(stored.launch.checkpoints, checkpointRadiusMeters, stored.launch.sequential)
        stored.samples.forEach { sample -> tracker.update(sample.point) }

        val running = stored.status == RunSessionStatus.RUNNING
        val survivedMillis = if (running) {
            (stored.savedAtElapsedMillis - stored.runningSinceMillis).coerceAtLeast(0L)
        } else {
            0L
        }
        val accumulated = (stored.accumulatedMillis + survivedMillis).coerceAtLeast(0L)
        state = stored.copy(
            startedAtEpochMillis = stored.startedAtEpochMillis,
            accumulatedMillis = accumulated,
            runningSinceMillis = if (running) nowElapsedMillis else 0L,
            savedAtElapsedMillis = nowElapsedMillis,
            elapsedMillis = accumulated,
            samples = track.samples.toList(),
            distanceMeters = track.distanceMeters,
            checkpoints = tracker.all,
            sequential = stored.launch.sequential,
            lastAccuracyMeters = null,
            lastFixMock = false,
        )
        return state
    }

    /** Freeze the clock. The caller stops the location subscription and the ticker. */
    fun pause(nowElapsedMillis: Long): RunSessionState {
        if (state.status != RunSessionStatus.RUNNING) return state
        val elapsed = elapsedAt(nowElapsedMillis)
        state = state.copy(
            status = RunSessionStatus.PAUSED,
            accumulatedMillis = elapsed,
            runningSinceMillis = 0L,
            elapsedMillis = elapsed,
            lastAccuracyMeters = null,
        )
        return state
    }

    /**
     * Continue a paused run; the paused span is not counted.
     *
     * The first fix accepted after this is stamped as a segment start, so the uploader never prices
     * the wall-clock gap across the pause as running time — the official client's resume branch
     * does the same by making that point a fresh baseline with no pace (`OooOOO.java:518-522`).
     */
    fun resume(nowElapsedMillis: Long): RunSessionState {
        if (state.status != RunSessionStatus.PAUSED) return state
        state = state.copy(status = RunSessionStatus.RUNNING, runningSinceMillis = nowElapsedMillis)
        segmentBoundaryPending = true
        return state
    }

    /** Republish the derived clock without changing any other fact. */
    fun tick(nowElapsedMillis: Long): RunSessionState {
        if (state.status != RunSessionStatus.RUNNING) return state
        state = state.copy(elapsedMillis = elapsedAt(nowElapsedMillis))
        return state
    }

    /**
     * Judge one fix. Mock fixes are still surfaced (the runner must see the warning), but
     * [RunTrack] refuses to put them in the trajectory — the same rule the in-app path used.
     */
    fun ingest(fix: LocationFix, nowElapsedMillis: Long): SessionIngest? {
        if (state.status != RunSessionStatus.RUNNING) return null
        val sample = TrackSample(
            point = fix.gcj02,
            timestampMillis = fix.timestampMillis,
            accuracyMeters = fix.accuracyMeters,
            altitudeMeters = fix.point.altitudeMeters,
            startsNewSegment = segmentBoundaryPending,
            // 卫星数是平台观测值，原样带进行字段 `count`，同时是收点打分制的 countTier 输入。
            satellites = fix.satellites,
            // 收点打分制还要两个真值：provider（`locationType == 1` 的近似）与速度（speedTier）。
            // 两者都不落盘：分值只在收到 fix 的这一刻判，重放磁盘上的点不做重判。
            provider = fix.provider,
            speedMetersPerSecond = fix.speedMetersPerSecond,
        )
        val result = track.append(sample, isMock = fix.isMock)
        // 官方只在「有效点」上消费恢复标志（`PluginableLocationManager.java:170-180` 的恢复分支
        // 在 `isValidPoint` 之后），**与那一跳算不算距离无关**：行 7（`d2 < 2.0` 不计里程）也是
        // 有效点，照样消耗；只有被拒的 `-1` 行不能烧掉它，否则边界会落在一个轨迹里不存在的点上。
        // 判据因此是行类型而不是 `appended`——恢复行与 7 行都可能是 `appended = false` 的那一侧。
        if (result.rowType != TrackSample.TYPE_REJECTED) segmentBoundaryPending = false
        val newlyPassed = tracker.update(sample.point)
        state = state.copy(
            elapsedMillis = elapsedAt(nowElapsedMillis),
            samples = track.samples.toList(),
            distanceMeters = track.distanceMeters,
            checkpoints = tracker.all,
            usedMockFix = state.usedMockFix || fix.isMock,
            lastAccuracyMeters = if (fix.accuracyMeters.isNaN()) null else fix.accuracyMeters,
            lastFixMock = fix.isMock,
        )
        return SessionIngest(result.appended, result.rejection, newlyPassed)
    }

    /**
     * Record one closed 10-second window. Both series always come from the same sampler call, but
     * the arguments are kept separate so an empty snapshot cannot overwrite rows already written.
     */
    fun applyTenSecondRows(
        steps: List<StepsPerTenSec>,
        speeds: List<SpeedPerTenSec>,
    ) {
        state = state.copy(stepsPerTenSec = steps, speedPerTenSec = speeds)
    }

    /**
     * 收下 `gmttime` 校准后的开跑时刻（官方 `OooOo.Oooo0o(long)` → `createTime`）。
     *
     * 由 controller 在异步回调里调用，不走 [start]：起跑那一瞬已经用当时的钟写进了
     * [RunSessionState.startedAtEpochMillis]（= `timestamp`/每行 `flag`），这个值只改
     * [RunSessionState.calibratedStartMillis]（= `createTime`/行 `startTime`）。
     */
    fun applyCalibratedStart(millis: Long) {
        state = state.copy(calibratedStartMillis = millis)
    }

    /** A fix that is no longer live must not keep advertising its accuracy. */
    fun clearAccuracy(): RunSessionState {
        state = state.copy(lastAccuracyMeters = null)
        return state
    }

    /** End the run; returns the final state, or null when there was no live run. */
    fun finish(nowElapsedMillis: Long): RunSessionState? {
        if (!state.live) return null
        val elapsed = elapsedAt(nowElapsedMillis)
        state = state.copy(
            status = RunSessionStatus.FINISHED,
            accumulatedMillis = elapsed,
            runningSinceMillis = 0L,
            elapsedMillis = elapsed,
            lastAccuracyMeters = null,
        )
        return state
    }

    /** Throw the run away. Only a paused run can be abandoned, matching the screen's own rule. */
    fun abandon(): Boolean {
        if (state.status != RunSessionStatus.PAUSED) return false
        track = RunTrack()
        tracker = CheckpointTracker.empty()
        state = RunSessionState.IDLE
        return true
    }

    /** Clear a finished session without touching the store: the screen's "再来一次". */
    fun reset(): Boolean {
        if (state.status != RunSessionStatus.FINISHED) return false
        state = RunSessionState.IDLE
        return true
    }

    fun elapsedAt(nowElapsedMillis: Long): Long =
        if (state.status == RunSessionStatus.RUNNING) {
            state.accumulatedMillis +
                (nowElapsedMillis - state.runningSinceMillis).coerceAtLeast(0L)
        } else {
            state.accumulatedMillis
        }
}
