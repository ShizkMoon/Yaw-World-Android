package gh.shizkmoon.yawworld.data.run.track

import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint

/**
 * [CheckpointRules] for JVM tests: the same rules core implements, restated here so a test can run
 * without the `.so`.
 *
 * **This is a test double, not a second implementation of the product.** The assertions about the
 * rule itself — the closed 25 m interval, one point per fix in a sequential run, a checkpoint never
 * un-passing, the nearest-versus-first choice — live in `cargo test`
 * (`yaw-world-core/protocol/src/session/checkpoints.rs`). What the JVM tests need is a judge that answers the same
 * way so that `RunSessionControllerTest`, `RunViewModelTest` and `CheckpointTrackerTest` keep
 * testing *their* subject — the controller's wiring, the screen's state — rather than the rule.
 *
 * It is deliberately small: it covers the shapes those tests feed it. A double that grew into a
 * full second implementation would put back the drift this batch removed.
 */
object ScriptedCheckpointRules : CheckpointRules {
    override fun judge(
        states: List<CheckpointState>,
        fix: GeoPoint,
        sequential: Boolean,
        defaultRadiusMeters: Double,
    ): CheckpointJudgement {
        if (states.isEmpty() || !fix.isValid) {
            return CheckpointJudgement(states = states, newlyPassed = emptyList())
        }
        val candidate = states.indexOfFirst { !it.passed }
        val newlyPassed = mutableListOf<CheckpointState>()
        val updated = states.mapIndexed { index, state ->
            val radius = state.radiusMeters.takeIf { it > 0.0 } ?: defaultRadiusMeters
            val distance = GeoMath.distanceMeters(fix, state.point)
            val eligible = !sequential || index == candidate
            val passed = state.passed || (eligible && distance <= radius)
            val next = state.copy(distanceMeters = distance, passed = passed)
            if (passed && !state.passed) newlyPassed.add(next)
            next
        }
        return CheckpointJudgement(states = updated, newlyPassed = newlyPassed)
    }

    override fun next(states: List<CheckpointState>, sequential: Boolean): CheckpointState? =
        if (sequential) {
            states.firstOrNull { !it.passed }
        } else {
            states.filter { !it.passed }.minByOrNull { state ->
                if (state.distanceMeters.isNaN()) Double.MAX_VALUE else state.distanceMeters
            }
        }
}
