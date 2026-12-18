package gh.shizkmoon.yawworld.data.run.track

import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.runarea.RunCheckpoint
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Pass radius for a checkpoint, in metres — the **only** `25.0` literal for this rule.
 *
 * The server never sends a radius: every live `pointsResModels[]` entry is
 * `{lon,lat,isFixed,pointName,glon,glat}` (`grep -c radius` = 0 over every 2026-10-30
 * probe response; batch map in `.agents/knowledge/api-endpoint-contracts.md`), so the
 * official client's own decision constant *is* the server's standard. It is a closed
 * interval, `<= 25.0`, in all four places that judge it:
 *
 * - `mvi/sport/RunRandomPImpl.java:338-360` (`:349`) — random run, `haversine <= 25.0d` → 2 (fixed) or 1
 * - `mvi/sport/RunSequencePImpl.java:196-215` (`:201`) — sequential run, `> 25.0d` → 0, so a pass is `<=`
 * - `core/sport/OooOO0.java:14` — destination check, `... <= 25.0d`
 * - `core/sport/plugin/FivePointPlugin.java:255-273` (`:262`) — plugin build, `<= 25.0d`
 *
 * (The other `25.0d` in `FivePointPlugin.java:201` is a map-zoom threshold, not a pass test.)
 *
 * See ``.agents/knowledge/run-session-contract.md`` §4.2/§4.3 and
 * ``.agents/knowledge/run-session-contract.md``.
 */
const val CHECKPOINT_RADIUS_METERS = 25.0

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
    /**
     * `pointsResModels[].isFixed`: the round's one mandatory point, the official app's 「必经点」.
     *
     * The official client draws it differently from the rest; nothing judges with it. Core's
     * judgement document has no such column, so [CheckpointTracker] keeps the flag from the
     * server's list and re-attaches it by [id] after every answer.
     */
    val isFixed: Boolean = false,
) {
    init {
        require(point.system == CoordinateSystem.GCJ02) { "checkpoint must be GCJ-02" }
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
 *
 * **The rule itself is core's** (`yaw-world-core/protocol/src/session/checkpoints.rs`, reached through
 * [NativeCheckpointRules]). This class is the holder: it keeps the point list in the shape the
 * screens and the persisted session already use, and asks the rules who passed and who is next.
 * The reason for the split is that the rule had a second copy — `RunSessionState.nextCheckpoint`
 * spelled the "nearest or first unpassed" choice out again — and two copies of a rule with a `<=`
 * in it is one edit away from the live screen and the saved record disagreeing.
 *
 * [rules] is injectable so a JVM test can run without the `.so`, exactly as
 * [gh.shizkmoon.yawworld.data.run.session.RunCollectorEngine] is for the decision engine. The
 * assertions about the rule live in `cargo test`; what stays testable here is the holder.
 */
class CheckpointTracker(
    checkpoints: List<RunCheckpoint>,
    private val defaultRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
    /** `true` when the server said `policy=1`: the points must be reached in array order. */
    val sequential: Boolean = false,
    private val rules: CheckpointRules = CheckpointRules.default,
) {
    private var states: List<CheckpointState> = checkpoints.mapIndexed { index, checkpoint ->
        val radius = checkpoint.radiusMeters.takeIf { it > 0.0 } ?: defaultRadiusMeters
        CheckpointState(
            id = checkpoint.id,
            name = checkpoint.name,
            point = checkpoint.point,
            radiusMeters = radius,
            order = index + 1,
            isFixed = checkpoint.isFixed,
        )
    }

    /**
     * Ids of the points the server marked `isFixed`.
     *
     * Held beside [states] because core answers a judgement with its own point documents and those
     * carry no `isFixed`: the repeated result would turn every 必经 point into a 普通 one mid-run.
     * Keyed by id, the same key [rebuilt] already uses for pass flags.
     */
    private val fixedIds: Set<Int> =
        checkpoints.filter { it.isFixed }.mapTo(mutableSetOf()) { it.id }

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
        val answer = rules.judge(
            states = states,
            fix = gcj,
            sequential = sequential,
            defaultRadiusMeters = defaultRadiusMeters,
        )
        states = answer.states.map { state -> state.copy(isFixed = state.id in fixedIds) }
        return answer.newlyPassed.map { state -> state.copy(isFixed = state.id in fixedIds) }
    }

    /**
     * Sequential: the first unpassed point (the only one that can be passed next).
     * Random/unknown: the nearest unpassed point, which is what "下一个" meant before.
     */
    fun nextCheckpoint(): CheckpointState? = rules.next(states, sequential)
        ?.let { state -> state.copy(isFixed = state.id in fixedIds) }

    fun reset() {
        states = states.map { it.copy(passed = false, distanceMeters = Double.NaN) }
    }

    /**
     * A tracker for the same zone whose pass state was not thrown away.
     *
     * The zone reloads on every page resume (`refreshZone`), and a rebuild that started from zero
     * would silently un-pass points the runner already reached. Pass flags move by
     * [CheckpointState.id]; a point the server no longer sends simply disappears, which is the
     * server's call.
     */
    fun rebuilt(
        checkpoints: List<RunCheckpoint>,
        sequential: Boolean = this.sequential,
    ): CheckpointTracker {
        val passedIds = states.filter { it.passed }.mapTo(mutableSetOf()) { it.id }
        val distances = states.associate { it.id to it.distanceMeters }
        return CheckpointTracker(checkpoints, defaultRadiusMeters, sequential, rules)
            .also { fresh ->
                fresh.states = fresh.states.map { current ->
                    var next = current
                    distances[current.id]?.let { distance ->
                        next = next.copy(distanceMeters = distance)
                    }
                    if (current.id in passedIds) next = next.copy(passed = true)
                    next
                }
            }
    }

    companion object {
        /** A checkpoint list that is empty is not an error: the zone simply has no checkpoints. */
        fun empty(sequential: Boolean = false): CheckpointTracker =
            CheckpointTracker(emptyList(), sequential = sequential)
    }
}

/** What one fix changed, as the rules report it. */
data class CheckpointJudgement(
    val states: List<CheckpointState>,
    val newlyPassed: List<CheckpointState>,
)

/**
 * The two questions the run asks of its checkpoint list.
 *
 * One interface, because they share the input (the list and the rule) and a caller that swaps one
 * almost always wants the other. [NativeCheckpointRules] is the production answer; a JVM test
 * substitutes its own so it does not need the `.so`.
 */
interface CheckpointRules {
    /** Every point re-judged against [fix], and which ones just passed. */
    fun judge(
        states: List<CheckpointState>,
        fix: GeoPoint,
        sequential: Boolean,
        defaultRadiusMeters: Double,
    ): CheckpointJudgement

    /** The point the runner is working towards, or `null` when every point is passed. */
    fun next(states: List<CheckpointState>, sequential: Boolean): CheckpointState?

    companion object {
        /**
         * What a tracker uses when its caller does not name one.
         *
         * A `var` so a JVM test can install its own answer once per class in a `@Before`: there is
         * no `.so` under a test JVM, and a test that had to name the substitute at every one of the
         * two dozen construction sites would be a test about plumbing. The production value is
         * [NativeCheckpointRules] and nothing in `src/main` changes it.
         */
        var default: CheckpointRules = NativeCheckpointRules
    }
}

/**
 * [CheckpointRules] answered by core (`campus_checkpoints`, `yaw-world-core/protocol/src/session/checkpoints.rs`).
 *
 * The whole list goes over on each call, because the rule is stateless from this side's point of
 * view: the flags it needs are in the list it is handed, and the answer carries them back. That is
 * one JSON document per fix, the same order of cost as the decision engine's own call.
 */
object NativeCheckpointRules : CheckpointRules {
    override fun judge(
        states: List<CheckpointState>,
        fix: GeoPoint,
        sequential: Boolean,
        defaultRadiusMeters: Double,
    ): CheckpointJudgement {
        val answer = call(
            JsonObject().apply {
                addProperty("op", "update")
                add("state", statesJson(states))
                addProperty("sequential", sequential)
                addProperty("radius", defaultRadiusMeters)
                add(
                    "fix",
                    JsonObject().apply {
                        addProperty("lat", fix.latitude)
                        addProperty("lng", fix.longitude)
                    },
                )
            },
        )
        return CheckpointJudgement(
            states = statesOf(answer),
            newlyPassed = statesOf(answer, "newlyPassed"),
        )
    }

    override fun next(states: List<CheckpointState>, sequential: Boolean): CheckpointState? {
        val answer = call(
            JsonObject().apply {
                addProperty("op", "next")
                add("state", statesJson(states))
                addProperty("sequential", sequential)
            },
        )
        return answer.get("next")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::stateOf)
    }

    private fun call(request: JsonObject): JsonObject {
        val answer = runCatching { NativeSession.checkpoints(request.toString()) }
            .getOrElse { error ->
                // No `.so` and no test substitute: refuse rather than invent a verdict. A run that
                // silently passed nothing would look like a runner who never reached a checkpoint.
                throw IllegalStateException(
                    "检查点判定不可用：${error.message ?: error.javaClass.simpleName}",
                    error,
                )
            }
        return JsonParser.parseString(answer).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw IllegalStateException("检查点判定没有回答")
    }

    private fun statesJson(states: List<CheckpointState>): JsonArray = JsonArray().apply {
        states.forEach { state ->
            add(
                JsonObject().apply {
                    addProperty("id", state.id)
                    addProperty("name", state.name)
                    addProperty("lat", state.point.latitude)
                    addProperty("lng", state.point.longitude)
                    addProperty("radius", state.radiusMeters)
                    addProperty("passed", state.passed)
                    addProperty("order", state.order)
                    // A point never measured has no distance; core reads a missing one as `NaN`.
                    if (state.distanceMeters.isFinite()) {
                        addProperty("distance", state.distanceMeters)
                    }
                },
            )
        }
    }

    private fun statesOf(answer: JsonObject, key: String = "points"): List<CheckpointState> =
        answer.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { element ->
            element.takeIf { it.isJsonObject }?.asJsonObject?.let(::stateOf)
        }.orEmpty()

    private fun stateOf(obj: JsonObject): CheckpointState? {
        val lat = obj.get("lat")?.takeIf { it.isJsonPrimitive }?.asDouble ?: return null
        val lng = obj.get("lng")?.takeIf { it.isJsonPrimitive }?.asDouble ?: return null
        return CheckpointState(
            id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
            name = obj.textAt("name"),
            point = GeoPoint(lat, lng, CoordinateSystem.GCJ02),
            radiusMeters = obj.get("radius")?.takeIf { it.isJsonPrimitive }?.asDouble
                ?: CHECKPOINT_RADIUS_METERS,
            passed = obj.get("passed")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
            distanceMeters = obj.get("distance")?.takeIf { it.isJsonPrimitive }?.asDouble
                ?: Double.NaN,
            order = obj.get("order")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        )
    }
}
