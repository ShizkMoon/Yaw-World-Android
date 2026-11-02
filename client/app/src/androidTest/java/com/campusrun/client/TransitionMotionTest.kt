package com.campusrun.client

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "The transition really animates", proved on a controllable clock instead of screenshots.
 *
 * Screen recordings and screenshot bursts are not evidence here: on the AOSP emulator's
 * SwiftShader stack the capture path does not reliably hand back intermediate frames of a 300 ms
 * transition, so a series of full-colour stills can look like a cut whether or not one happened.
 * Compose's test clock removes the guesswork — with `autoAdvance = false` the test advances time
 * itself, frame by frame, and reads the real bounds of the real composables at each step.
 *
 * What is asserted for each direction is only that the motion exists and is ordered:
 *
 * 1. at least [MIN_DISTINCT_FRAMES] distinct intermediate geometries lie between "started" and
 *    "settled" (a cut gives exactly two: the start and the end), and
 * 2. the sequence moves the right way — a push's page approaches the leading edge from the right,
 *    a tab change grows the incoming page from its 0.92 scale, a pop's child leaves to the right.
 *
 * The test is deliberately not timing-exact, so a future change to a slower or faster spring does
 * not have to be re-derived here.
 */
@RunWith(AndroidJUnit4::class)
class TransitionMotionTest {

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val frameMs = 16L
    private val maxFrames = 150

    /**
     * The teacher page, pushed over 我的, slides in from the trailing edge.
     *
     * Push enters with `slideInHorizontally(spring) { it / 10 }`: the page's left edge starts at
     * roughly +W/10 and reaches 0. The clock is frozen *before* the click, so the first samples
     * are the first real frames of the transition.
     */
    @Test
    fun aPushSlidesTheNewPageInFromTheRight() {
        enterDemo()
        openProfile()
        composeRule.onNodeWithTag("profile_screen").performScrollToNode(hasTestTag("profile_teacher_row"))

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("profile_teacher_row").performClick()

        val samples = mutableListOf<Pair<Float, Offset>>()
        for (frame in 0 until maxFrames) {
            composeRule.mainClock.advanceTimeBy(frameMs)
            val node = composeRule.onAllNodes(hasTestTag("teacher_screen")).fetchSemanticsNodes()
                .firstOrNull() ?: continue
            val point = Offset(node.boundsInRoot.left, node.boundsInRoot.top)
            samples += point.x to point
            // Offsets repeat for paint-only frames; stop once the page has been at rest at the
            // leading edge for a few samples.
            if (point.x <= 0.5f && frame > 0) {
                repeat(6) { composeRule.mainClock.advanceTimeBy(frameMs) }
                break
            }
        }
        composeRule.mainClock.autoAdvance = true

        assertTrue("the teacher page never appeared", samples.isNotEmpty())
        val distinct = samples.map { it.second }.distinct()
        assertTrue(
            "the pushed page never started off its resting edge: ${samples.map { it.first }}",
            samples.first().first > 1f,
        )
        assertTrue(
            "fewer than $MIN_DISTINCT_FRAMES intermediate positions — the push is a cut: $distinct",
            distinct.size >= MIN_DISTINCT_FRAMES,
        )
        // Damping 0.8 overshoots slightly past the leading edge before settling; order holds
        // until the minimum, then the spring may come back by a pixel or two.
        val trough = samples.indexOfFirst { it.first == samples.minOf { s -> s.first } }
        assertTrue(
            "the pushed page moved backwards: ${samples.map { it.first }}",
            samples.take(trough + 1).zipWithNext().all { (a, b) -> b.first <= a.first + 0.5f },
        )
        assertTrue(
            "the pushed page rebounded too far: ${samples.map { it.first }}",
            samples.drop(trough).all { it.first <= samples.minOf { s -> s.first } + 2f },
        )
    }

    /**
     * A tab change is a fade-through with `scaleIn(0.92)`: the new page's bounds grow from 92% of
     * the screen to 100% while both pages are composed.
     */
    @Test
    fun aTabSwitchGrowsTheIncomingPageFromTheFadeThroughScale() {
        enterDemo()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("tab_profile").performClick()

        val widths = mutableListOf<Float>()
        for (frame in 0 until maxFrames) {
            composeRule.mainClock.advanceTimeBy(frameMs)
            val node = composeRule.onAllNodes(hasTestTag("profile_screen")).fetchSemanticsNodes()
                .firstOrNull() ?: continue
            val width = node.boundsInRoot.width
            widths += width
            if (!stillMoving(widths)) break
        }
        composeRule.mainClock.autoAdvance = true

        assertTrue("the profile page never appeared", widths.isNotEmpty())
        assertTrue(
            "fewer than $MIN_DISTINCT_FRAMES widths — the tab switch is a cut: ${widths.distinct()}",
            widths.distinct().size >= MIN_DISTINCT_FRAMES,
        )
        assertTrue(
            "the incoming page did not grow monotonically: $widths",
            widths.zipWithNext().all { (a, b) -> b >= a - 0.5f },
        )
    }

    /**
     * Pop is the mirror of push: the child leaves towards the trailing edge, so its left edge
     * increases from 0.
     */
    @Test
    fun aPopSendsTheChildOutToTheRight() {
        enterDemo()
        openProfile()
        composeRule.onNodeWithTag("profile_screen").performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("teacher_back")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("teacher_back").performClick()

        val lefts = mutableListOf<Float>()
        for (frame in 0 until maxFrames) {
            composeRule.mainClock.advanceTimeBy(frameMs)
            val nodes = composeRule.onAllNodes(hasTestTag("teacher_screen")).fetchSemanticsNodes()
            // The child is still composed while it leaves; once it is gone, the pop has finished.
            val node = nodes.firstOrNull() ?: break
            lefts += node.boundsInRoot.left
        }
        composeRule.mainClock.autoAdvance = true

        assertTrue(
            "the teacher page was never composed during the pop: $lefts",
            lefts.isNotEmpty(),
        )
        assertTrue("the exiting child never moved right: $lefts", lefts.any { it > 1f })
        assertTrue(
            "fewer than $MIN_DISTINCT_FRAMES intermediate positions — the pop is a cut: ${lefts.distinct()}",
            lefts.distinct().size >= MIN_DISTINCT_FRAMES,
        )
        // The spatial spring has damping 0.8, so it settles from above and dips back a pixel or
        // two at the end. Order is asserted up to the peak; the settle is allowed to come back.
        val peak = lefts.indexOf(lefts.max())
        assertTrue(
            "the exiting child moved left before reaching the edge: $lefts",
            lefts.take(peak + 1).zipWithNext().all { (a, b) -> b >= a - 0.5f },
        )
        assertTrue(
            "the exiting child rebounded too far after the peak: $lefts",
            lefts.drop(peak).all { it >= lefts.max() - 2f },
        )
    }

    /**
     * True while the sampled widths are still changing, i.e. the spring has not settled yet.
     *
     * The first frames can repeat the same width before the incoming page has composed, so three
     * equal samples only end the loop once the width has actually moved at least once.
     */
    private fun stillMoving(widths: List<Float>): Boolean {
        val settled = widths.size >= 3 &&
            widths.takeLast(3).zipWithNext().all { (a, b) -> kotlin.math.abs(b - a) <= 0.5f }
        val moved = widths.distinct().size > 1
        return !(settled && moved)
    }

    private fun openProfile() {
        composeRule.onNodeWithTag("tab_profile").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("profile_screen")).fetchSemanticsNodes().isNotEmpty()
        }
        // Let the fade-through finish before measuring the next one.
        Thread.sleep(700)
    }

    /**
     * Land on the run tab, whatever the process happened to be showing.
     *
     * The activity can be relaunched between tests of the same class, and the session is then
     * already signed in — the login screen never appears. Treating "demo_login is on screen" as a
     * precondition made every test after the first one fail on a timeout, so this waits for the
     * goal (tab_run) and taps the demo button only when she is actually there.
     */
    private fun enterDemo() {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline && !showing("tab_run")) {
            if (showing("demo_login")) {
                runCatching { composeRule.onNodeWithTag("demo_login").performClick() }
            }
            Thread.sleep(250)
        }
        composeRule.waitUntil(timeoutMillis = 20_000) { showing("tab_run") }
        Thread.sleep(900)
    }

    private fun showing(tag: String): Boolean =
        composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        /** Start, at least one intermediate, settle. A cut gives two values, a transition more. */
        const val MIN_DISTINCT_FRAMES = 3
    }
}
