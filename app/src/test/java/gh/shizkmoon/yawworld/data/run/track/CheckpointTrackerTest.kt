package gh.shizkmoon.yawworld.data.run.track

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.runarea.RunCheckpoint
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointTrackerTest {
    @Before
    fun installCheckpointRules() {
        // No `.so` under a test JVM: the checkpoint rule is core's, so a test installs the double
        // that answers the same way. `cargo test` has the assertions about the rule itself.
        CheckpointRules.default = ScriptedCheckpointRules
    }

    @After
    fun restoreCheckpointRules() {
        CheckpointRules.default = NativeCheckpointRules
    }

    /** One metre of latitude at the test latitude, in degrees. */
    private val degPerMeterLat = 1.0 / 111_320.0

    private val origin = GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02)

    private fun pointAt(metersNorth: Double) = GeoPoint(
        30.0 + metersNorth * degPerMeterLat,
        120.0,
        CoordinateSystem.GCJ02,
    )

    private fun checkpoint(
        id: Int,
        metersNorth: Double,
        radius: Double = 0.0,
        fixed: Boolean = false,
    ) = RunCheckpoint(
        id = id,
        name = "P$id",
        gcj02 = pointAt(metersNorth),
        radiusMeters = radius,
        isFixed = fixed,
    )

    @Test
    fun defaultRadiusIsTheOfficialTwentyFiveMetres() {
        // Pinned literal: all four official judgement sites compare with `<= 25.0d`.
        assertEquals(25.0, CHECKPOINT_RADIUS_METERS, 0.0)

        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))

        // 24 m north: inside the default 25 m radius.
        assertEquals(1, tracker.update(pointAt(24.0)).size)
        assertEquals(1, tracker.passedCount)
        assertTrue(tracker.all.single().passed)
    }

    /** 半径管道：服务端给的 `radiusMeters` 覆盖默认 25 m 并传到 rules（规则本身在 cargo test）。 */
    @Test
    fun serverRadiusOverridesTheDefault() {
        val tight = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0, radius = 5.0)))
        assertEquals(0, tight.update(pointAt(20.0)).size)

        val loose = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0, radius = 120.0)))
        assertEquals(1, loose.update(pointAt(100.0)).size)
    }

    @Test
    fun passingIsCumulativeAndReportedOnlyOnce() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0),
                checkpoint(2, metersNorth = 1_000.0),
            ),
        )

        assertEquals(1, tracker.update(pointAt(2.0)).size)
        // Walking away must not un-pass the first checkpoint.
        assertEquals(0, tracker.update(pointAt(500.0)).size)
        assertEquals(1, tracker.passedCount)

        val second = tracker.update(pointAt(1_002.0))
        assertEquals(listOf(2), second.map { it.id })
        assertEquals(2, tracker.passedCount)
        assertNull(tracker.nextCheckpoint())
    }

    @Test
    fun nextCheckpointIsTheNearestUnpassedOne() {
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 300.0),
                checkpoint(2, metersNorth = 100.0),
                checkpoint(3, metersNorth = 200.0),
            ),
        )
        // With no fix every distance is unknown, so the tracker cannot rank the points yet.
        val beforeFix = tracker.nextCheckpoint()
        assertTrue("expected an unranked checkpoint", beforeFix != null && beforeFix.distanceMeters.isNaN())

        tracker.update(pointAt(0.0))
        assertEquals(2, tracker.nextCheckpoint()?.id)

        tracker.update(pointAt(100.0))
        assertEquals(3, tracker.nextCheckpoint()?.id)
    }

    @Test
    fun resetClearsEveryPassButKeepsTheList() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))
        tracker.update(pointAt(1.0))
        assertEquals(1, tracker.passedCount)

        tracker.reset()
        assertEquals(0, tracker.passedCount)
        assertEquals(1, tracker.total)
        assertFalse(tracker.all.single().passed)
        assertTrue(tracker.all.single().distanceMeters.isNaN())
    }

    @Test
    fun emptyTrackerIsNotAnError() {
        val tracker = CheckpointTracker.empty()
        assertEquals(0, tracker.total)
        assertEquals(0, tracker.update(pointAt(0.0)).size)
        assertNull(tracker.nextCheckpoint())
    }

    @Test
    fun invalidFixIsIgnored() {
        val tracker = CheckpointTracker(listOf(checkpoint(1, metersNorth = 0.0)))
        val invalid = GeoPoint(0.0, 0.0, CoordinateSystem.GCJ02)

        assertEquals(0, tracker.update(invalid).size)
        assertEquals(0, tracker.passedCount)
    }

    // ---- policy: sequential (policy=1) vs random (policy=0) --------------------------------
    // 顺序/乱序策略本身的判定（跳点不算、先过第一个、next 的取法）在 core 的
    // `session/checkpoints.rs` 逐条钉住；这里只留 holder 层的接线用例。

    @Test
    fun orderIsTheOneBasedServerArrayIndex() {
        val tracker = CheckpointTracker(
            (1..5).map { checkpoint(it, metersNorth = it * 100.0) },
            sequential = true,
        )

        assertEquals(listOf(1, 2, 3, 4, 5), tracker.all.map { it.order })
        assertEquals(1, tracker.all.first().order)
        assertEquals(5, tracker.all.last().order)
    }

    @Test
    fun rebuildingKeepsPassesByIDAndCanSwitchMode() {
        val checkpoints = listOf(checkpoint(1, 0.0), checkpoint(2, 1_000.0))
        val tracker = CheckpointTracker(checkpoints, sequential = true)
        tracker.update(pointAt(1.0))
        assertEquals(1, tracker.passedCount)

        val rebuilt = tracker.rebuilt(checkpoints, sequential = false)
        assertEquals(1, rebuilt.passedCount)
        assertEquals(listOf(true, false), rebuilt.all.map { it.passed })
        assertEquals(listOf(1, 2), rebuilt.all.map { it.order })
        assertFalse(rebuilt.sequential)
    }

    // ---- isFixed（必经点）------------------------------------------------------------------
    // 判定用不到 `isFixed`（core 的判定文档里压根没这一列），这里钉的是它跟着点走：建、重建、
    // 复位之后都还在，地图才有东西可画。

    @Test
    fun isFixedTravelsWithThePointThroughResetAndRebuild() {
        val checkpoints = listOf(
            checkpoint(1, metersNorth = 0.0, fixed = true),
            checkpoint(2, metersNorth = 1_000.0),
        )
        val tracker = CheckpointTracker(checkpoints)

        assertEquals(listOf(true, false), tracker.all.map { it.isFixed })
        assertEquals(true, tracker.nextCheckpoint()?.isFixed)

        tracker.reset()
        assertEquals(listOf(true, false), tracker.all.map { it.isFixed })

        assertEquals(listOf(true, false), tracker.rebuilt(checkpoints).all.map { it.isFixed })
    }

    @Test
    fun isFixedComesBackAfterAnAnswerThatHasNoColumnForIt() {
        // core 拿自己的点文档判定，答回来的每个点都不带 `isFixed`。把它记住的是 tracker，
        // 否则跑过第一个 fix 之后必经点就变成了普通点。
        CheckpointRules.default = object : CheckpointRules {
            override fun judge(
                states: List<CheckpointState>,
                fix: GeoPoint,
                sequential: Boolean,
                defaultRadiusMeters: Double,
            ): CheckpointJudgement =
                ScriptedCheckpointRules.judge(states, fix, sequential, defaultRadiusMeters)
                    .let { answer ->
                        CheckpointJudgement(
                            states = answer.states.map { it.copy(isFixed = false) },
                            newlyPassed = answer.newlyPassed.map { it.copy(isFixed = false) },
                        )
                    }

            override fun next(states: List<CheckpointState>, sequential: Boolean) =
                ScriptedCheckpointRules.next(states, sequential)?.copy(isFixed = false)
        }
        val tracker = CheckpointTracker(
            listOf(
                checkpoint(1, metersNorth = 0.0, fixed = true),
                checkpoint(2, metersNorth = 1_000.0),
            ),
        )

        assertEquals(true, tracker.nextCheckpoint()?.isFixed)
        val passedNow = tracker.update(pointAt(1.0))
        assertTrue(tracker.all.first().passed)
        assertEquals(listOf(true), passedNow.map { it.isFixed })
        assertEquals(listOf(true, false), tracker.all.map { it.isFixed })
    }
}
