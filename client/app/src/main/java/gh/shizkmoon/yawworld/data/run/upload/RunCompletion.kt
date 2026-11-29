package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.run.track.CHECKPOINT_RADIUS_METERS
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * `save/record`'s `(complete, unCompleteReason)`, as `CreditRunPIml.getSportRecord` signs them.
 *
 * The server reads `complete` to decide whether the run met the rule set it handed out, so the
 * verdict has to come from the run itself — every packet the earlier builds sent claimed
 * `complete=true` and `unCompleteReason=0`, including a 289 m run that never reached a checkpoint.
 */
data class RunOutcome(
    val complete: Boolean,
    /** 0 when [complete]; otherwise the status machine's reason code. */
    val unCompleteReason: Int,
)

/**
 * The verdicts the official client computes at 结束, one per `policy`:
 *
 * - [isUploadable] is `OutdoorRunViewModel.finishRun`'s guard (`mTotalTime <= 30 || mTotalDis <
 *   100.0` → give up, keep it local). A run under those bounds is never sent, so no packet is built
 *   for it at all.
 * - [outcomeOf] is `getTipMsgAndSetStatus` plus `getUnCompleteReason`, which `CreditRunPIml
 *   .getSportRecord` turns into `mStatus != 1 → complete=false`. Which implementation answers
 *   depends on the server's `policy` (`BaseRunPImpl.resolveServiceTypeForBind`: 0 → random,
 *   1 → sequence, 2 → destination):
 *
 *   | policy | status machine |
 *   | --- | --- |
 *   | 0 | `RunRandomPImpl.getTipMsgAndSetStatus` |
 *   | 1 | `RunSequencePImpl.getTipMsgAndSetStatus` (override) |
 *   | 2 | `RunEndPImpl.getTipMsgAndSetStatus` |
 *
 * The live run's booleans map onto the stored record as follows:
 * `mDisEnough` ← distance; `mAssesPass` ← a fixed checkpoint passed; `mPassEnough` ← two non-fixed
 * checkpoints passed (random runs only); `mSequenceFinish` ← the last checkpoint passed; the clock
 * ← elapsed run time (pauses excluded), which is `SavedRun.durationMillis`, not the wall-clock gap
 * between the first and last fix.
 */
object RunCompletion {
    /** `o00OoO0o.OooO0OO.OooO0o0()`. */
    const val MIN_UPLOAD_TIME_SECONDS = 30L

    /** `OutdoorRunViewModel.finishRun`: `mTotalDis < 100.0`. */
    const val MIN_UPLOAD_DISTANCE_METERS = 100.0

    /** `RandomConfigBean.policy = 0`: `RunRandomPImpl`. */
    const val POLICY_RANDOM = 0

    /** `RandomConfigBean.policy = 1`: `RunSequencePImpl`. */
    const val POLICY_SEQUENCE = 1

    /** `RandomConfigBean.policy = 2`: `RunEndPImpl` (终点跑). */
    const val POLICY_DESTINATION = 2


    /** Status 2 (too short) and 4 (assessment point missed / destination far) both map to 2. */
    const val REASON_SHORT = 2

    /** Status 5: not enough of the random checkpoints were collected. */
    const val REASON_PASS = 3

    /** Status 6: distance short of `selDistance`. */
    const val REASON_DISTANCE = 1

    /** Status 9: the sequence did not finish. Sequential runs only. */
    const val REASON_SEQUENCE = 9

    /** Status 10: `minRunTime` not reached. */
    const val REASON_TIME = 10

    /**
     * `Config.RAIN`: the `position` the server gives a checkpoint no run can pass. The sequence
     * machine skips it when looking for the last real point, so completion does too.
     */
    const val SENTINEL_POSITION = 999

    /** `mTotalTime <= 30 || mTotalDis < 100.0` → the official client keeps the run and uploads nothing. */
    fun isUploadable(durationSeconds: Long, distanceMeters: Double): Boolean =
        durationSeconds > MIN_UPLOAD_TIME_SECONDS && distanceMeters >= MIN_UPLOAD_DISTANCE_METERS

    /**
     * The `(complete, unCompleteReason)` pair for a finished run.
     *
     * [policy] selects the status machine; it is the server's `policy`, **not** the
     * `RunLaunch.sequential` flag — those disagree for a destination run (`sequential == false` yet
     * neither random nor sequential rules apply).
     *
     * [destinationDistanceMeters] is only read for [POLICY_DESTINATION]: the distance from the last
     * accepted fix to `checkpoints.first()` (the finish, GCJ-02), or [Double.NaN] when there is no
     * fix to measure from.
     *
     * [checkpoints] for a destination run may be out of `position` order; the finish is list index 0,
     * exactly as `RunEndPImpl` reads `mFivePoints.get(0)`.
     */
    fun outcomeOf(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int,
        selRunTimeSeconds: Int,
        checkpoints: List<RunFivePoint>,
        policy: Int,
        destinationDistanceMeters: Double,
    ): RunOutcome = when {
        // 数值直接对应 `RandomConfigBean.policy`；`POLICY_*` 是同一组数的可读名字（见下面的
        // 「常量即服务端数值」单测）。0 与未知（-1）都落到随机跑：`-1` 表示规则还没读回来，
        // 旧行为就是按随机跑判，不能因为多了一档就把未知规则判成终点跑。
        policy == 2 -> destinationOutcome(
            durationSeconds, distanceMeters, selDistanceMeters, selRunTimeSeconds, checkpoints,
            destinationDistanceMeters,
        )
        policy == 1 -> sequentialOutcome(durationSeconds, distanceMeters, selDistanceMeters, selRunTimeSeconds, checkpoints)
        else -> randomOutcome(durationSeconds, distanceMeters, selDistanceMeters, selRunTimeSeconds, checkpoints)
    }

    /**
     * `RunEndPImpl.getTipMsgAndSetStatus` (`RunEndPImpl.java:144-199`) and `getUnCompleteReason`
     * (`:202-211`).
     *
     * The order is the whole point: `<= 30` wins over everything, then the three-flag success, then
     * `!mDisEnough` (status 6), then the clock (status 10), and only then "not near the finish"
     * (status 4). Status 4 maps to 2 — **not** [REASON_SEQUENCE], which no destination branch
     * produces.
     */
    private fun destinationOutcome(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int,
        selRunTimeSeconds: Int,
        checkpoints: List<RunFivePoint>,
        destinationDistanceMeters: Double,
    ): RunOutcome {
        if (durationSeconds <= MIN_UPLOAD_TIME_SECONDS) return RunOutcome(false, REASON_SHORT)
        val distanceEnough = distanceEnough(distanceMeters, selDistanceMeters)
        // `isAroundEnd()` only overwrites `mIsAroundEnd` when the list is non-empty; an empty list
        // leaves the field at its initial `false`, so a missing finish is never "arrived".
        val aroundEnd = checkpoints.isNotEmpty() &&
            destinationDistanceMeters.isFinite() &&
            destinationDistanceMeters <= CHECKPOINT_RADIUS_METERS
        val timeEnough = durationSeconds >= selRunTimeSeconds
        return when {
            distanceEnough && aroundEnd && timeEnough -> RunOutcome(complete = true, unCompleteReason = 0)
            !distanceEnough -> RunOutcome(false, REASON_DISTANCE)
            !timeEnough -> RunOutcome(false, REASON_TIME)
            else -> RunOutcome(false, REASON_SHORT)
        }
    }

    /**
     * `RunSequencePImpl.getTipMsgAndSetStatus` (`RunSequencePImpl.java:84`) and
     * `getUnCompleteReason` (inherited from `RunRandomPImpl.java:215`): the sequence flag is
     * checked before the clock and the distance, and a missing last point is status 9.
     */
    private fun sequentialOutcome(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int,
        selRunTimeSeconds: Int,
        checkpoints: List<RunFivePoint>,
    ): RunOutcome {
        if (durationSeconds <= MIN_UPLOAD_TIME_SECONDS) return RunOutcome(false, REASON_SHORT)
        val distanceEnough = distanceEnough(distanceMeters, selDistanceMeters)
        val timeEnough = durationSeconds >= selRunTimeSeconds
        // `RunSequencePImpl.drawOldLocus` scans from the end and skips `position == 999` (the
        // sentinel the server uses for a point that can never be passed) before fixing
        // `mPointSize = position + 1`; `mSequenceFinish` is that point's `isPass`.
        val last = checkpoints.filter { it.position != SENTINEL_POSITION }.maxByOrNull { it.position }
        return when {
            distanceEnough && last?.passed == true && timeEnough -> RunOutcome(complete = true, unCompleteReason = 0)
            last?.passed != true -> RunOutcome(false, REASON_SEQUENCE)
            !timeEnough -> RunOutcome(false, REASON_TIME)
            else -> RunOutcome(false, REASON_DISTANCE)
        }
    }

    /**
     * `RunRandomPImpl.getTipMsgAndSetStatus` (`RunRandomPImpl.java:151`): too short → 2,
     * `!mAssesPass` → 4 → 2, `!mPassEnough` → 5 → 3, clock → 10, else 6 → 1.
     */
    private fun randomOutcome(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int,
        selRunTimeSeconds: Int,
        checkpoints: List<RunFivePoint>,
    ): RunOutcome {
        if (durationSeconds <= MIN_UPLOAD_TIME_SECONDS) return RunOutcome(false, REASON_SHORT)
        val distanceEnough = distanceEnough(distanceMeters, selDistanceMeters)
        val timeEnough = durationSeconds >= selRunTimeSeconds
        val assessPass = checkpoints.any { it.passed && it.isFixed }
        val passEnough = checkpoints.count { it.passed && !it.isFixed } >= 2
        return when {
            distanceEnough && passEnough && assessPass && timeEnough ->
                RunOutcome(complete = true, unCompleteReason = 0)
            !assessPass -> RunOutcome(false, REASON_SHORT)
            !passEnough -> RunOutcome(false, REASON_PASS)
            !timeEnough -> RunOutcome(false, REASON_TIME)
            else -> RunOutcome(false, REASON_DISTANCE)
        }
    }

    /**
     * `mDisEnough` has two writers in `BaseRunPImpl`, and only one of them can be the final value:
     *
     * - `:1163` inside `distanceChanged(double, boolean)` (`:1155-1172`) — every distance callback
     *   while running, i.e. the one that fires at the end of a normal run;
     * - `:1197` inside `drawOldLocus()` (`:1174` and on) — a one-off backfill when a **restored**
     *   run replays the `MyLocation` list read back from the DB.
     *
     * A finished run takes the first path, so the two-decimal-kilometre comparison is the official
     * verdict: `mDisEnough = Utils.OooOOOO(mTotalDis) >= Utils.OooOOOO((double) mSelDistance)`.
     * The raw-metre comparison at `:1197` is the restore path's, and is not re-applied here.
     *
     * [Utils.OooOOOO]: `BigDecimal(d / 1000 + 1e-7).setScale(2, 1).doubleValue()`
     * (`core/Utils.java:338-340`; the literal `1` is `RoundingMode.UP`). What this function takes
     * from it is the **scale**, not the rounding mode: the comparison must be in kilometres rounded
     * to two decimals, because comparing raw metres would flip a 1499.7 m run against a 1500 m rule
     * that the original accepts. The mode stays [RoundingMode.HALF_UP] as it was before this task —
     * official rounds up, so the two disagree only for a distance inside the 1490..1495 m band
     * against a 1500 m rule (≤ 5 m), and changing it would also move the random/sequential verdicts.
     * Recorded as a known deviation (`.agents/knowledge/run-session-contract.md`).
     */
    private fun distanceEnough(distanceMeters: Double, selDistanceMeters: Int): Boolean =
        round2(distanceMeters / 1000.0 + 1e-7) >= round2(selDistanceMeters / 1000.0 + 1e-7)

    private fun round2(value: Double): Double =
        BigDecimal(value.toString()).setScale(2, RoundingMode.HALF_UP).toDouble()
}
