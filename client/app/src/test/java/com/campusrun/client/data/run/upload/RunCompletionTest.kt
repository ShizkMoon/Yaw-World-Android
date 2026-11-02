package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The verdict `save/record` signs as `(complete, unCompleteReason)`.
 *
 * Every expectation is the official client's own branch order, not this class's arithmetic:
 *
 * - the upload guard is `OutdoorRunViewModel.finishRun`'s `mTotalTime <= 30 || mTotalDis < 100.0`
 *   (`OutdoorRunViewModel.java:1880`);
 * - the random status machine is `RunRandomPImpl.getTipMsgAndSetStatus` (`RunRandomPImpl.java:151`):
 *   too short → 2, all four flags → 1, `!mAssesPass` → 4, `!mPassEnough` → 5, clock → 10, else 6;
 * - the sequential override is `RunSequencePImpl.getTipMsgAndSetStatus` (`RunSequencePImpl.java:84`):
 *   too short → 2, `mDisEnough && mSequenceFinish && clock` → 1, `!mSequenceFinish` → 9, clock → 10,
 *   else 6;
 * - the codes are `RunRandomPImpl.getUnCompleteReason` (`RunRandomPImpl.java:215`): 2|4 → 2, 5 → 3,
 *   6 → 1, 9 → 9, 10 → 10;
 * - the distance flag is `mDisEnough = Utils.OooOOOO(distance) >= Utils.OooOOOO(mSelDistance)`
 *   (`BaseRunPImpl.java:1163`).
 *
 * The branch order matters: a missed fixed point is checked before the clock and the distance, so a
 * run that missed it reports 2 even when it was also short on time or distance.
 */
class RunCompletionTest {
    // ---- upload guard -----------------------------------------------------

    @Test
    fun aRunOfThirtySecondsOrNinetyNineMetresIsNeverUploaded() {
        // `mTotalTime <= 30` — exactly 30 s is on the giving-up side even with plenty of distance.
        assertFalse(RunCompletion.isUploadable(durationSeconds = 30, distanceMeters = 1_500.0))
        // `mTotalDis < 100.0` — 99 m is below the line even after a long enough clock.
        assertFalse(RunCompletion.isUploadable(durationSeconds = 600, distanceMeters = 99.0))
        // The other side of both bounds: 31 s and exactly 100 m are accepted.
        assertTrue(RunCompletion.isUploadable(durationSeconds = 31, distanceMeters = 100.0))
    }

    // ---- random mode ------------------------------------------------------

    @Test
    fun aRunUnderThirtySecondsIsShortWhateverElseItCarries() {
        // A perfect run on every other axis; status 2 is taken before any checkpoint is inspected.
        val outcome = outcome(
            durationSeconds = 27,
            distanceMeters = 5_000.0,
            checkpoints = randomPoints(passedNonFixed = 4, fixedPassed = true),
            sequential = false,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT), outcome)
    }

    @Test
    fun aRandomRunThatMissedTheFixedPointIsReasonTwoEvenWhenTheDistanceIsShort() {
        // `!mAssesPass` → status 4 → 2. The status machine checks it before the distance and the
        // clock, so the 289 m / 1500 m shortfall must not turn this into status 6 (reason 1).
        val fivePoints = listOf(point(0, isFixed = true, passed = false, position = 0)) +
            (1..4).map { point(it, isFixed = false, passed = false, position = it) }

        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 289.0,
            checkpoints = fivePoints,
            sequential = false,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT), outcome)
    }

    @Test
    fun aRandomRunWithOnlyOneOrdinaryPointIsReasonThree() {
        // Fixed passed, one non-fixed passed → `!mPassEnough` → status 5 → 3. Distance and clock are
        // both satisfied, which is what makes the checkpoint count the deciding flag.
        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            checkpoints = randomPoints(passedNonFixed = 1, fixedPassed = true),
            sequential = false,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_PASS), outcome)
    }

    @Test
    fun aRandomRunMeetingEveryRequirementIsComplete() {
        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            sequential = false,
        )

        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), outcome)
    }

    @Test
    fun aRandomRunUnderTheRulesMinimumClockIsReasonTen() {
        // Everything but the clock: 300 s against `mSelMinRunTime` 600 s → status 10.
        val outcome = outcome(
            durationSeconds = 300,
            distanceMeters = 2_000.0,
            selRunTimeSeconds = 600,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            sequential = false,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_TIME), outcome)
    }

    @Test
    fun aRandomRunShortOfTheSelectedDistanceIsReasonOne() {
        // 1.40 km against a 1.50 km rule, every other flag satisfied → status 6 → 1.
        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 1_400.0,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            sequential = false,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_DISTANCE), outcome)
    }

    // ---- sequential mode --------------------------------------------------

    @Test
    fun aSequentialRunThatNeverReachedTheLastPointIsReasonNineEvenWhenShort() {
        // `mSequenceFinish = i == mPointSize - 1`; the highest `position` is the last point, even
        // when it is first in the list. Distance is also short, which must not win over status 9.
        val checkpoints = listOf(
            point(2, isFixed = true, passed = false, position = 2),
            point(0, isFixed = false, passed = true, position = 0),
            point(1, isFixed = false, passed = true, position = 1),
        )

        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 300.0,
            checkpoints = checkpoints,
            sequential = true,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SEQUENCE), outcome)
    }

    @Test
    fun aSequentialRunWithTheLastPointPassedButAShortDistanceIsReasonOne() {
        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 1_400.0,
            checkpoints = sequentialPoints(lastPassed = true),
            sequential = true,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_DISTANCE), outcome)
    }

    @Test
    fun aSequentialRunWithEnoughDistanceButAShortClockIsReasonTen() {
        val outcome = outcome(
            durationSeconds = 300,
            distanceMeters = 2_000.0,
            selRunTimeSeconds = 600,
            checkpoints = sequentialPoints(lastPassed = true),
            sequential = true,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_TIME), outcome)
    }

    @Test
    fun aSequentialRunMeetingEveryRequirementIsComplete() {
        val outcome = outcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            checkpoints = sequentialPoints(lastPassed = true),
            sequential = true,
        )

        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), outcome)
    }

    // ---- distance rounding ------------------------------------------------

    /**
     * `Utils.OooOOOO(d) = BigDecimal(d/1000 + 1e-7).setScale(2, HALF_UP)` (`core/Utils.java:338`),
     * applied to both sides by `mDisEnough`. 1499.7 m therefore rounds to 1.50 km and satisfies a
     * 1500 m rule, while 1490 m rounds to 1.49 and does not.
     */
    @Test
    fun theDistanceVerdictComparesBothSidesRoundedToTwoDecimalKilometres() {
        val completeAt1499Point7 = outcome(
            durationSeconds = 600,
            distanceMeters = 1_499.7,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            sequential = false,
        )
        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), completeAt1499Point7)

        val shortAt1490 = outcome(
            durationSeconds = 600,
            distanceMeters = 1_490.0,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            sequential = false,
        )
        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_DISTANCE), shortAt1490)
    }

    // ---- destination mode (`policy = 2`) ----------------------------------

    /**
     * `RunEndPImpl.getTipMsgAndSetStatus` (`RunEndPImpl.java:144-199`) is a different status machine
     * from the random/sequential ones:
     *
     * - `mTotalTime <= 30` → 2 (checked before anything else);
     * - `mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime` → 1;
     * - `!mDisEnough` → 6; `mTotalTime < mSelMinRunTime` → 10; else 4 (far from the finish).
     *
     * `getUnCompleteReason` (`RunEndPImpl.java:202-213`) maps 2|4 → 2, 6 → 1, 10 → 10, and status 1
     * → 0. Note that 4 (the finish was too far) becomes **2**, not the sequence code 9.
     */
    @Test
    fun aDestinationRunThatReachedTheFinishInsideTheRadiusIsComplete() {
        val outcome = destinationOutcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            destinationDistanceMeters = 10.0,
        )

        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), outcome)
    }

    @Test
    fun aDestinationRunThatStoppedFortyMetresFromTheFinishIsReasonTwoNotNine() {
        // Status 4 (`msg_not_around_end`) → 2. Reusing the sequential code 9 here would tell the
        // server the sequence broke, which is not a status this machine can produce.
        val outcome = destinationOutcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            destinationDistanceMeters = 40.0,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT), outcome)
    }

    @Test
    fun aDestinationRunShortOfTheDistanceIsReasonOneEvenAtTheFinish() {
        // 1.40 km against the 1.50 km rule → status 6 → 1. The finish being reached does not rescue it.
        val outcome = destinationOutcome(
            durationSeconds = 600,
            distanceMeters = 1_400.0,
            destinationDistanceMeters = 10.0,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_DISTANCE), outcome)
    }

    @Test
    fun aDestinationRunUnderTheRulesMinimumClockIsReasonTen() {
        val outcome = destinationOutcome(
            durationSeconds = 300,
            distanceMeters = 2_000.0,
            selRunTimeSeconds = 600,
            destinationDistanceMeters = 10.0,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_TIME), outcome)
    }

    @Test
    fun exactlyThirtySecondsIsShortBeforeAnyOtherFlagIsLookedAt() {
        // `<= 30` is the first branch (`RunEndPImpl.java:152-154`), even with distance met and the
        // runner standing on the finish.
        val outcome = destinationOutcome(
            durationSeconds = 30,
            distanceMeters = 2_000.0,
            destinationDistanceMeters = 10.0,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT), outcome)
    }

    @Test
    fun aDestinationRunWithNoCheckpointsIsNeverComplete() {
        // `isAroundEnd()` returns the cached `mIsAroundEnd` when the list is empty, and that field
        // starts `false` (`RunEndPImpl.java:219-235`); with no point there is no finish to stand on.
        // A fabricated 0 m distance must not be read as "at the finish".
        val outcome = destinationOutcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            checkpoints = emptyList(),
            destinationDistanceMeters = 0.0,
        )

        assertEquals(RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT), outcome)
    }

    @Test
    fun destinationTheFinishRadiusIsAClosedTwentyFiveMetreInterval() {
        // `core/sport/OooOO0.java:13-15`: `... <= 25.0d`. 25.0 m is on the finish, 25.1 m is not.
        assertEquals(
            RunOutcome(complete = true, unCompleteReason = 0),
            destinationOutcome(durationSeconds = 600, distanceMeters = 2_000.0, destinationDistanceMeters = 25.0),
        )
        assertEquals(
            RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT),
            destinationOutcome(durationSeconds = 600, distanceMeters = 2_000.0, destinationDistanceMeters = 25.1),
        )
    }

    @Test
    fun aRunWithoutAFinalFixCannotBeAtTheFinish() {
        // `Double.NaN` = no last sample; the official `isAroundEnd()` would also leave the flag false.
        assertEquals(
            RunOutcome(complete = false, unCompleteReason = RunCompletion.REASON_SHORT),
            destinationOutcome(
                durationSeconds = 600,
                distanceMeters = 2_000.0,
                destinationDistanceMeters = Double.NaN,
            ),
        )
    }

    /** The finish is `mFivePoints.get(0)` — the first point, not the last one (`RunEndPImpl.java:78`). */
    @Test
    fun destinationCompletionIgnoresEveryOtherPointAndFollowsOnlyTheFinish() {
        // The other points were never reached: the destination machine judges `mDisEnough`,
        // `mIsAroundEnd` and the clock — no `mPassEnough` / `mAssesPass` equivalent exists.
        val outcome = destinationOutcome(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            checkpoints = destinationPoints(passed = false),
            destinationDistanceMeters = 9.0,
        )

        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), outcome)
    }

    @Test
    fun thePolicyConstantsAreTheServersOwnNumbers() {
        // `BaseRunPImpl.resolveServiceTypeForBind`: `0 → 1`（随机）、`1 → 4`（顺序）、`2 → 5`（终点）。
        // 这三个数就是服务端 `RandomConfigBean.policy` 的原值，不是本地自造的枚举。
        assertEquals(0, RunCompletion.POLICY_RANDOM)
        assertEquals(1, RunCompletion.POLICY_SEQUENCE)
        assertEquals(2, RunCompletion.POLICY_DESTINATION)
    }

    @Test
    fun anUnknownPolicyStillFallsBackToTheRandomMachine() {
        // `policy = -1` = 规则还没读回来。旧行为按随机跑判，不能因为多了一档就变成终点跑：
        // 这里随机规则全满足、终点却在 40 m 外，两支会给出相反的答案（true / reason 2）。
        val outcome = RunCompletion.outcomeOf(
            durationSeconds = 600,
            distanceMeters = 2_000.0,
            selDistanceMeters = 1_500,
            selRunTimeSeconds = 0,
            checkpoints = randomPoints(passedNonFixed = 2, fixedPassed = true),
            policy = -1,
            destinationDistanceMeters = 40.0,
        )

        assertEquals(RunOutcome(complete = true, unCompleteReason = 0), outcome)
    }

    // ---- helpers ----------------------------------------------------------

    /** A finish at index 0 plus four ordinals; the destination machine never reads `passed`. */
    private fun destinationPoints(passed: Boolean = false): List<RunFivePoint> =
        (0..4).map { point(it, isFixed = it == 0, passed = passed, position = it) }


    private fun outcome(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int = 1_500,
        selRunTimeSeconds: Int = 0,
        checkpoints: List<RunFivePoint>,
        sequential: Boolean,
    ): RunOutcome = RunCompletion.outcomeOf(
        durationSeconds = durationSeconds,
        distanceMeters = distanceMeters,
        selDistanceMeters = selDistanceMeters,
        selRunTimeSeconds = selRunTimeSeconds,
        checkpoints = checkpoints,
        policy = if (sequential) RunCompletion.POLICY_SEQUENCE else RunCompletion.POLICY_RANDOM,
        destinationDistanceMeters = Double.NaN,
    )

    private fun destinationOutcome(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int = 1_500,
        selRunTimeSeconds: Int = 0,
        checkpoints: List<RunFivePoint> = destinationPoints(),
        destinationDistanceMeters: Double = 10.0,
    ): RunOutcome = RunCompletion.outcomeOf(
        durationSeconds = durationSeconds,
        distanceMeters = distanceMeters,
        selDistanceMeters = selDistanceMeters,
        selRunTimeSeconds = selRunTimeSeconds,
        checkpoints = checkpoints,
        policy = RunCompletion.POLICY_DESTINATION,
        destinationDistanceMeters = destinationDistanceMeters,
    )

    private fun point(id: Int, isFixed: Boolean, passed: Boolean, position: Int) = RunFivePoint(
        id = id,
        name = "p$id",
        gcj02 = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
        isFixed = isFixed,
        passed = passed,
        position = position,
    )

    /** One fixed assessment point at position 0 plus four ordinary ones at positions 1..4. */
    private fun randomPoints(passedNonFixed: Int, fixedPassed: Boolean): List<RunFivePoint> =
        listOf(point(0, isFixed = true, passed = fixedPassed, position = 0)) +
            (1..4).map { point(it, isFixed = false, passed = it <= passedNonFixed, position = it) }

    /** Three points in the server's sequential order; only the last one's flag is the variable. */
    private fun sequentialPoints(lastPassed: Boolean): List<RunFivePoint> = listOf(
        point(0, isFixed = true, passed = true, position = 0),
        point(1, isFixed = false, passed = true, position = 1),
        point(2, isFixed = false, passed = lastPassed, position = 2),
    )
}
