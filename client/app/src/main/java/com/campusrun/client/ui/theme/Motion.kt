package com.campusrun.client.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring

/**
 * The theme's motion vocabulary: six named springs, and nothing else.
 *
 * M3 Expressive describes motion with springs, not fixed-length curves: a spring carries the
 * velocity an interrupted animation already had, so a second tap mid-transition accelerates out of
 * the first one instead of stopping dead and re-accelerating. A `tween(300, …)` cannot do that —
 * it starts from rest every time, which is the "顿一下再走" the shell used to show.
 *
 * The two families are not interchangeable, and this is the rule the whole UI is held to:
 *
 * - **spatial** — position, size, scale. May overshoot when the runner's attention should be
 *   pulled (a press rebound), damped below 1.0 on purpose.
 * - **effects** — colour and alpha. Always critically damped (dampingRatio = 1.0), because an
 *   overshooting alpha makes text "flash" and an overshooting colour rings through hues. This is
 *   the single most common M3E misuse; `CampusMotionTest` pins it.
 *
 * The functions are plain (not `@Composable`) so they can be called from `transitionSpec` lambdas,
 * `Animatable.animateTo` and JVM tests without a composition.
 */
object CampusMotion {

    /** Default spatial spec: anything that moves or resizes. */
    fun <T> spatial(): FiniteAnimationSpec<T> = spring(stiffness = SPATIAL, dampingRatio = 0.8f)

    /** Exits and press rebounds: reaches the target sooner than [spatial] and springs slightly. */
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = spring(stiffness = FAST_SPATIAL, dampingRatio = 0.6f)

    /** Large surfaces changing size: the map container, the bottom bar, a page-level expansion. */
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = spring(stiffness = SLOW_SPATIAL, dampingRatio = 0.8f)

    /** Colour and fades. Never overshoots: alpha above 1 clips, alpha below 0 flashes. */
    fun <T> effects(): FiniteAnimationSpec<T> = spring(stiffness = EFFECTS, dampingRatio = 1f)

    /** Immediate feedback: a fade-out that must clear before the next thing arrives. */
    fun <T> fastEffects(): FiniteAnimationSpec<T> = spring(stiffness = FAST_EFFECTS, dampingRatio = 1f)

    /** A large area fading in (the map's state veil, a whole-page scrim). */
    fun <T> slowEffects(): FiniteAnimationSpec<T> = spring(stiffness = SLOW_EFFECTS, dampingRatio = 1f)

    const val SPATIAL = 380f
    const val FAST_SPATIAL = 800f
    const val SLOW_SPATIAL = 200f
    const val EFFECTS = 1600f
    const val FAST_EFFECTS = 3800f
    const val SLOW_EFFECTS = 800f
}

/**
 * The numbers motion still needs that are not springs: thresholds, a linear progress sweep, camera
 * durations and veil alphas. Everything that used to live here as a transition *duration* is gone —
 * page and state timing is now the springs' business.
 */
internal object MotionBudget {
    /**
     * How long the primary run button must be held before it commits to 结束本次.
     *
     * AOSP's long-press is 400 ms; TalkBack's "double tap and hold" is 450. Both are tuned for a
     * 48 dp target, and this button is a 56 dp full-width bar a thumb rests on mid-stride. The two
     * running apps that solved the same problem use a longer floor — FitoTrack's hold-to-stop is
     * 2000 ms, OpenTracks' is 1000 ms — so 800 sits between them and the platform: a firm tap still
     * cannot arm the destructive path, while 结束 stays reachable without a two-second stare.
     */
    const val LONG_PRESS_MIN_MS = 800L

    /** The sweep inside the button starts this long into the hold, not on the first frame. */
    const val LONG_PRESS_SWEEP_DELAY_MS = 150

    /**
     * How long the one-time 按住结束 hint stays in the console's line slot per run.
     *
     * Time, not runs, because it is read once: the sentence appears when the console goes live and
     * leaves on its own. A snackbar carries the same words for the same 4 s and was missed every
     * time it mattered — it lands while the runner is watching the map. The slot has already lost
     * the line by the time this expires, so the cost is zero dp.
     */
    const val HOLD_HINT_MS = 6_000L

    /** First camera follow after a start: the one orchestrated moment. Later follows are 600. */
    const val MAP_FIRST_FOLLOW_MS = 900
    const val MAP_FOLLOW_MS = 600

    /**
     * The map's PAUSED/FINISHED veil — a state echo, never decoration.
     *
     * `onSurface` ink, not `surface`: a pale wash over a pale basemap shifts the pixels by well
     * under one RGB step and is invisible both in a screenshot and on a phone. Dark ink on the
     * light map, light ink on the dark one, at 5%/6% — enough to read as "stopped", not enough to
     * hide the route.
     */
    const val MAP_PAUSED_ALPHA = 0.05f
    const val MAP_FINISHED_ALPHA = 0.06f
}

/**
 * How long a map camera move should take, given the system's animator duration scale.
 *
 * Compose reads `LocalMotionDurationScale` and compresses its own animations to zero, but
 * MapLibre's `easeCamera` is native and knows nothing about it. A runner who turned animations off
 * in system settings must get an instant jump instead of a glide, so the scale is read from
 * `Settings.Global` by the map and applied here by hand.
 *
 * Only a hard zero counts as "animations off": a partial scale (0.5, 2.0) is the user's speed
 * preference, and MapLibre cannot scale its own easing, so the budgeted duration is kept.
 */
fun cameraDurationMs(animatorScale: Float, requestedMs: Int): Int =
    if (animatorScale == 0f) 0 else requestedMs

/**
 * The hold threshold for 长按结束, given the platform's own long-press timeout.
 *
 * `ViewConfiguration` reports 400 ms on AOSP, 500 ms when the user has chosen a longer
 * accessibility timeout, and anything in between on vendor skins. The floor of
 * [MotionBudget.LONG_PRESS_MIN_MS] means a platform that reports something unusually short
 * cannot turn a deliberate pause into a destructive hold; a platform that reports something
 * longer (a slider dragged to "slow", or TalkBack's own timeout) still wins.
 */
fun longPressThresholdMs(platformTimeoutMs: Long): Long =
    maxOf(platformTimeoutMs, MotionBudget.LONG_PRESS_MIN_MS)
