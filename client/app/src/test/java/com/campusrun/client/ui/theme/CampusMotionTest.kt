package com.campusrun.client.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The motion contract, pinned without a device.
 *
 * Two things matter and both are checkable on the JVM:
 *
 * 1. every spec the UI can reach is a spring (the M3E vocabulary; a `tween` cannot carry velocity
 *    through an interruption), and
 * 2. only the spatial family may be under-damped. Colour and alpha springs that overshoot make text
 *    flash and ring through hues — the single most common M3E misuse.
 */
class CampusMotionTest {

    private val spatial = listOf("spatial", "fastSpatial", "slowSpatial")
    private val effects = listOf("effects", "fastEffects", "slowEffects")

    private fun spec(name: String): FiniteAnimationSpec<Float> = when (name) {
        "spatial" -> CampusMotion.spatial()
        "fastSpatial" -> CampusMotion.fastSpatial()
        "slowSpatial" -> CampusMotion.slowSpatial()
        "effects" -> CampusMotion.effects()
        "fastEffects" -> CampusMotion.fastEffects()
        "slowEffects" -> CampusMotion.slowEffects()
        else -> error("unknown spec $name")
    }

    @Test
    fun everySpecIsASpring() {
        (spatial + effects).forEach { name ->
            assertTrue("$name must be a spring, not a fixed-length curve", spec(name) is SpringSpec)
        }
    }

    /**
     * The hard rule from the brief: critically damped (dampingRatio >= 1.0) is exactly the three
     * effects specs. A spatial spring may bounce; an alpha spring may not.
     */
    @Test
    fun onlyTheEffectsFamilyIsCriticallyDamped() {
        val damped = (spatial + effects).filter {
            (spec(it) as SpringSpec).dampingRatio >= 1f
        }
        assertEquals(effects.toSet(), damped.toSet())
        effects.forEach { name ->
            assertEquals("$name must not overshoot", 1f, (spec(name) as SpringSpec).dampingRatio, 0f)
        }
        spatial.forEach { name ->
            assertTrue(
                "$name is spatial; it must be under-damped (0 < ζ < 1) so it can carry a bounce",
                (spec(name) as SpringSpec).dampingRatio in 0.1f..0.99f,
            )
        }
    }

    /** Stiffness ordering is what gives the six names their meaning. */
    @Test
    fun theSpringsKeepTheirRelativeSpeeds() {
        fun stiffness(name: String) = (spec(name) as SpringSpec).stiffness
        assertTrue(stiffness("fastSpatial") > stiffness("spatial"))
        assertTrue(stiffness("spatial") > stiffness("slowSpatial"))
        assertTrue(stiffness("fastEffects") > stiffness("effects"))
        assertTrue(stiffness("effects") > stiffness("slowEffects"))
        assertEquals(380f, stiffness("spatial"), 0f)
        assertEquals(1600f, stiffness("effects"), 0f)
    }

    /**
     * The budget kept its numbers and lost its transitions: a page's timing is the spring's, so no
     * duration constant for a page or a state crossfade may exist to be reached for again.
     */
    @Test
    fun theMotionBudgetHasNoTransitionDurationsLeft() {
        val constants = MotionBudget::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
        listOf(
            "FEEDBACK_MAX_MS",
            "PAGE_ENTER_MS",
            "PAGE_EXIT_MS",
            "PAGE_SLIDE_DIVISOR",
            "PAGE_EXIT_SLIDE_DIVISOR",
            "FADE_THROUGH_HOLD_MS",
            "METRIC_ARRIVAL_MS",
            "STATUS_PULSE_MS",
            "SECONDARY_IN_MS",
            "SECONDARY_OUT_MS",
            "PRIMARY_OUT_MS",
            "STATUS_STRIP_MS",
            "MAP_VEIL_MS",
            "LONG_PRESS_RETRACT_MS",
        ).forEach { gone ->
            assertFalse("$gone is a duration; timing belongs to the springs now", constants.contains(gone))
        }
        assertTrue(constants.contains("LONG_PRESS_MIN_MS"))
        assertTrue(constants.contains("LONG_PRESS_SWEEP_DELAY_MS"))
        assertTrue(constants.contains("MAP_FOLLOW_MS"))
        assertTrue(constants.contains("MAP_FIRST_FOLLOW_MS"))
        assertTrue(constants.contains("MAP_PAUSED_ALPHA"))
        assertTrue(constants.contains("MAP_FINISHED_ALPHA"))
    }

    @Test
    fun cameraDurationIsZeroOnlyWhenAnimationsAreRemoved() {
        assertEquals(0, cameraDurationMs(animatorScale = 0f, requestedMs = 600))
        assertEquals(600, cameraDurationMs(animatorScale = 1f, requestedMs = 600))
        // A partial scale is a speed preference, not "off": MapLibre cannot scale its own easing,
        // so the requested duration survives intact.
        assertEquals(600, cameraDurationMs(animatorScale = 0.5f, requestedMs = 600))
        assertEquals(900, cameraDurationMs(animatorScale = 2f, requestedMs = 900))
        assertEquals(
            0,
            cameraDurationMs(animatorScale = 0f, requestedMs = MotionBudget.MAP_FIRST_FOLLOW_MS),
        )
    }

    @Test
    fun theFirstCameraFollowIsTheSlowOneAndLaterFollowsAreNot() {
        assertTrue(MotionBudget.MAP_FIRST_FOLLOW_MS > MotionBudget.MAP_FOLLOW_MS)
        assertEquals(600, MotionBudget.MAP_FOLLOW_MS)
        assertEquals(900, MotionBudget.MAP_FIRST_FOLLOW_MS)
    }

    @Test
    fun theMapVeilIsAStateEchoNotAScrim() {
        assertTrue(MotionBudget.MAP_PAUSED_ALPHA >= 0.04f)
        assertTrue(MotionBudget.MAP_PAUSED_ALPHA < MotionBudget.MAP_FINISHED_ALPHA)
        assertTrue("the finished veil must still let the map through", MotionBudget.MAP_FINISHED_ALPHA <= 0.08f)
    }

    /**
     * Long-press is the destructive path of the primary button, and a 56 dp bar under a running
     * thumb gets more accidental contact than a 48 dp target. 800 ms sits between the two open
     * implementations that ship this gesture (FitoTrack 2000, OpenTracks 1000) and the platform's
     * own 400/450: long enough that a firm tap cannot arm 结束, short enough not to feel stuck.
     */
    @Test
    fun theLongPressFloorIsLongerThanThePlatformAndTheSweepFitsInsideIt() {
        assertEquals(800L, MotionBudget.LONG_PRESS_MIN_MS)
        // A platform reporting the stock 400 wins nothing: the floor is the longer of the two.
        assertEquals(800L, longPressThresholdMs(platformTimeoutMs = 400))
        // A platform the user has slowed down deliberately still wins.
        assertEquals(1_200L, longPressThresholdMs(platformTimeoutMs = 1_200))
        // FitoTrack (2000) and OpenTracks (1000) are the known implementations; ours is under both.
        assertTrue(MotionBudget.LONG_PRESS_MIN_MS < 1_000L)
        assertTrue(MotionBudget.LONG_PRESS_SWEEP_DELAY_MS < MotionBudget.LONG_PRESS_MIN_MS)
    }
}
