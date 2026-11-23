package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.RunCheckpoint

/**
 * Pass radius for a checkpoint, in metres — the **only** `25.0` literal for this rule.
 *
 * The server never sends a radius: every live `pointsResModels[]` entry is
 * `{lon,lat,isFixed,pointName,glon,glat}` (`grep -c radius` = 0 over every file under
 * `analysis/api/probe-out/20261030-185519/`), so the official client's own decision constant *is*
 * the server's standard. It is a closed interval, `<= 25.0`, in all four places that judge it:
 *
 * - `mvi/sport/RunRandomPImpl.java:338-360` (`:349`) — random run, `haversine <= 25.0d` → 2 (fixed) or 1
 * - `mvi/sport/RunSequencePImpl.java:196-215` (`:201`) — sequential run, `> 25.0d` → 0, so a pass is `<=`
 * - `core/sport/OooOO0.java:14` — destination check, `... <= 25.0d`
 * - `core/sport/plugin/FivePointPlugin.java:255-273` (`:262`) — plugin build, `<= 25.0d`
 *
 * (The other `25.0d` in `FivePointPlugin.java:201` is a map-zoom threshold, not a pass test.)
 *
 * See `docs/25-run-session-contract.md` §4.2/§4.3 and
 * `analysis/findings/2026-10-30-checkpoint-radius-25m.md`.
 */
const val CHECKPOINT_RADIUS_METERS = 25.0

/**
 * Old name for [CHECKPOINT_RADIUS_METERS], kept so the call sites that already read it do not have
 * to move in the same change. It is an alias, not a second value: 25 m, matching the official
 * client. New code should use [CHECKPOINT_RADIUS_METERS].
 */
@Deprecated(
    "Use CHECKPOINT_RADIUS_METERS; the equivalent value is 25 m.",
    ReplaceWith("CHECKPOINT_RADIUS_METERS"),
)
const val DEFAULT_CHECKPOINT_RADIUS_METERS: Double = CHECKPOINT_RADIUS_METERS

data class CheckpointState(
    val id: Int,
    val name: String,
    val point: GeoPoint,
    val radiusMeters: Double,
    val passed: Boolean = false,
    /** Distance to the runner at the last update; NaN before the first fix. */
    val distanceMeters: Double = Double.NaN,
    /**
     * 1-based position in the server's `pointsResModels` array (`index + 1`).
     *
     * It is the only place an ordinal lives: no other model carries one. In a sequential run it is
     * the visiting order; in a random run it merely says which point the server listed where.
     */
    val order: Int = 0,
) {
    init {
        require(point.system == CoordinateSystem.GCJ02) { "checkpoint must be GCJ-02" }
    }
}

/**
 * The point a runner is working towards, out of [checkpoints].
 *
 * Sequential: the first unpassed point — the only one that *can* be passed next, which is what
 * `RunSequencePImpl` asks the server about. Random/unknown: the nearest unpassed point, which is
 * what 「下一个」 means when any point is legal.
 *
 * This lives here, next to [CheckpointState], because it is a property of a checkpoint list and not
 * of either holder: [CheckpointTracker] (live, mutable) and `RunSessionState` (the persisted
 * snapshot) each used to carry a byte-for-byte copy of it, which is one edit away from the live
 * screen and the saved session disagreeing about which point is next.
 */
fun nextCheckpointOf(checkpoints: List<CheckpointState>, sequential: Boolean): CheckpointState? =
    if (sequential) {
        checkpoints.firstOrNull { !it.passed }
    } else {
        checkpoints.filter { !it.passed }.minByOrNull { state ->
            if (state.distanceMeters.isNaN()) Double.MAX_VALUE else state.distanceMeters
        }
    }

/**
 * Marks checkpoints as passed once the runner is within [radiusMeters] of the point.
 *
 * A server-supplied radius on [RunCheckpoint] wins; otherwise [CHECKPOINT_RADIUS_METERS] applies.
 * Checks are cumulative — a checkpoint never un-passes — because the run contract treats arrival as
 * an event, not a state.
 *
 * [sequential] mirrors the server's `RandomConfigBean.policy`: `policy=1` (`RunMode.SEQUENCE`)
 * only accepts the first unpassed point (`RunSequencePImpl`), while `policy=0` (random) accepts
 * any unpassed point within the radius (`RunRandomPImpl.java:338-360`). Both judge with the same
 * `<= 25.0` rule as the official client.
 */
class CheckpointTracker(
    checkpoints: List<RunCheckpoint>,
    private val defaultRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
    /** `true` when the server said `policy=1`: the points must be reached in array order. */
    val sequential: Boolean = false,
) {
    private val states: MutableList<CheckpointState> = checkpoints.mapIndexed { index, checkpoint ->
        val radius = checkpoint.radiusMeters.takeIf { it > 0.0 } ?: defaultRadiusMeters
        CheckpointState(
            id = checkpoint.id,
            name = checkpoint.name,
            point = checkpoint.point,
            radiusMeters = radius,
            order = index + 1,
        )
    }.toMutableList()

    val all: List<CheckpointState> get() = states

    val total: Int get() = states.size

    val passedCount: Int get() = states.count { it.passed }

    /**
     * Re-evaluate the checkpoints against [point]; returns the ones that just flipped to passed.
     * Input must be GCJ-02; anything else is re-tagged by the caller, never converted here.
     *
     * In sequential mode only the first unpassed point can pass, even when a later one is inside
     * its radius: `RunSequencePImpl` asks the server about one position at a time.
     * Distances are recorded for every point either way, because the map labels them all.
     */
    fun update(point: GeoPoint): List<CheckpointState> {
        if (states.isEmpty()) return emptyList()
        if (!point.isValid) return emptyList()
        val gcj = point.asSystem(CoordinateSystem.GCJ02)
        val newlyPassed = mutableListOf<CheckpointState>()
        // One fix admits at most one sequential point: this is the state the fix is judged against,
        // so two overlapping points cannot both fall to the same sample.
        val candidate = firstUnpassedIndex()
        states.forEachIndexed { index, state ->
            val distance = GeoMath.distanceMeters(gcj, state.point)
            // Sequential runs admit one point at a time; a random run admits any of them.
            val eligible = !sequential || index == candidate
            // Closed interval on purpose: the official client passes at exactly 25.0 m (`<= 25.0d`).
            val passed = state.passed || (eligible && distance <= state.radiusMeters)
            val updated = state.copy(distanceMeters = distance, passed = passed)
            states[index] = updated
            if (passed && !state.passed) newlyPassed.add(updated)
        }
        return newlyPassed
    }

    /**
     * Sequential: the first unpassed point (the only one that can be passed next).
     * Random/unknown: the nearest unpassed point, which is what "下一个" meant before.
     */
    fun nextCheckpoint(): CheckpointState? = nextCheckpointOf(states, sequential)

    /** Index of the first unpassed point, or -1 when every point is done (no index matches). */
    private fun firstUnpassedIndex(): Int = states.indexOfFirst { !it.passed }

    fun reset() {
        states.indices.forEach { index ->
            states[index] = states[index].copy(passed = false, distanceMeters = Double.NaN)
        }
    }

    /**
     * A tracker for the same zone whose pass state was not thrown away.
     *
     * The zone reloads on every page resume (`refreshZone`), and a rebuild that started from zero
     * would silently un-pass points the runner already reached. Pass flags move by [CheckpointState.id];
     * a point the server no longer sends simply disappears, which is the server's call.
     */
    fun rebuilt(
        checkpoints: List<RunCheckpoint>,
        sequential: Boolean = this.sequential,
    ): CheckpointTracker {
        val passedIds = states.filter { it.passed }.mapTo(mutableSetOf()) { it.id }
        val distances = states.associate { it.id to it.distanceMeters }
        return CheckpointTracker(checkpoints, defaultRadiusMeters, sequential).also { fresh ->
            fresh.states.indices.forEach { index ->
                val current = fresh.states[index]
                distances[current.id]?.let { distance ->
                    fresh.states[index] = current.copy(distanceMeters = distance)
                }
                if (current.id in passedIds) {
                    fresh.states[index] = fresh.states[index].copy(passed = true)
                }
            }
        }
    }

    companion object {
        /** A checkpoint list that is empty is not an error: the zone simply has no checkpoints. */
        fun empty(sequential: Boolean = false): CheckpointTracker =
            CheckpointTracker(emptyList(), sequential = sequential)
    }
}
