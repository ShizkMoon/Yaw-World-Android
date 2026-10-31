package com.campusrun.client.data.run.session

import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.CheckpointTracker
import com.campusrun.client.data.run.track.RunTrack
import com.campusrun.client.data.run.track.SampleRejection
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

    /** Begin a run from zero. [nowWallMillis] is the wall clock used for the saved record. */
    fun start(launch: RunLaunch, nowElapsedMillis: Long, nowWallMillis: Long): RunSessionState {
        track = RunTrack()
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
        stored.samples.forEach { sample -> track.append(sample) }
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

    /** Continue a paused run; the paused span is not counted. */
    fun resume(nowElapsedMillis: Long): RunSessionState {
        if (state.status != RunSessionStatus.PAUSED) return state
        state = state.copy(status = RunSessionStatus.RUNNING, runningSinceMillis = nowElapsedMillis)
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
        )
        val result = track.append(sample, isMock = fix.isMock)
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
