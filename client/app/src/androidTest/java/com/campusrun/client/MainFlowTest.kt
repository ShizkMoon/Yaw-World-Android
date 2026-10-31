package com.campusrun.client

import android.Manifest
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * End-to-end flows on a real device: the two-tab shell, teacher binding under 我的, history, and a
 * full start → pause → resume → finish → reset run cycle.
 *
 * The run flow uses the demo checkpoint set, which is bundled as an asset, so it does not depend on
 * the network. The run history is asserted through the local-only history page.
 */
@RunWith(AndroidJUnit4::class)
class MainFlowTest {
    /**
     * The run button is disabled until the location permission state is GRANTED, and the first
     * live run asks for POST_NOTIFICATIONS. Granting all three here, before the compose rule
     * launches MainActivity, keeps the run flow free of system dialogs that would pause the
     * activity (and leave "No compose hierarchies found" behind for the next test).
     */
    @get:Rule(order = 0)
    val grantLocationPermission = object : TestRule {
        override fun apply(base: Statement, description: Description): Statement =
            object : Statement() {
                override fun evaluate() {
                    val instrumentation = InstrumentationRegistry.getInstrumentation()
                    val packageName = instrumentation.targetContext.packageName
                    instrumentation.uiAutomation.grantRuntimePermission(
                        packageName,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    )
                    instrumentation.uiAutomation.grantRuntimePermission(
                        packageName,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        instrumentation.uiAutomation.grantRuntimePermission(
                            packageName,
                            Manifest.permission.POST_NOTIFICATIONS,
                        )
                    }
                    // A live run asks for the step counter and, when present, heart rate. If those
                    // stay denied the system dialog covers the console and every later test sees
                    // no compose hierarchy. Granting them here keeps the run flow dialog-free.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        instrumentation.uiAutomation.grantRuntimePermission(
                            packageName,
                            Manifest.permission.ACTIVITY_RECOGNITION,
                        )
                    }
                    instrumentation.uiAutomation.grantRuntimePermission(
                        packageName,
                        Manifest.permission.BODY_SENSORS,
                    )
                    base.evaluate()
                }
            }
    }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun demoLoginRevealsExactlyTwoTabs() {
        enterDemo()

        composeRule.onNodeWithTag("tab_run").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("tab_profile").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_teacher").assertDoesNotExist()
        composeRule.onNodeWithTag("run_screen").assertIsDisplayed()
        // The hand-drawn map is the whole point of the run tab.
        composeRule.onNodeWithTag("campus_map").assertIsDisplayed()
    }

    @Test
    fun coldStartLandsOnRunAndTeacherIsReachableOnlyThroughProfile() {
        enterDemo()

        composeRule.onNodeWithTag("run_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_run").assertIsSelected()
        composeRule.onNodeWithTag("teacher_screen").assertDoesNotExist()

        openProfile()
        composeRule.onNodeWithTag("teacher_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()

        waitForTag("teacher_screen", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("tab_profile").assertIsSelected()
        composeRule.onNodeWithTag("teacher_back").performClick()
        waitForTag("profile_screen", timeoutMillis = 3_000)

        // System/gesture back must leave the embedded teacher page the same way.
        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()
        waitForTag("teacher_screen", timeoutMillis = 5_000)
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitForTag("profile_screen", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("teacher_screen").assertDoesNotExist()

        // A bottom-bar tap is an explicit request for the tab root, even while a second-level
        // page is open. This also proves 跑步 stays reachable from a nested page.
        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()
        waitForTag("teacher_screen", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("tab_profile").performClick()
        waitForTag("profile_screen", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("teacher_screen").assertDoesNotExist()

        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()
        waitForTag("teacher_screen", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("tab_run").performClick()
        waitForTag("run_screen", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("tab_run").assertIsSelected()
    }

    @Test
    fun teacherCanBeSearchedSelectedBoundAndUnbound() {
        enterDemo()
        openTeacherFromProfile()
        ensureUnbound()

        waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("teacher_item_t-lin-zhixia").performScrollTo().performClick()
        waitForTag("confirm_teacher", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_teacher").performClick()

        waitForTag("bound_teacher", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("unbind_teacher").performScrollTo().performClick()
        waitForText("解绑老师？", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_unbind").performClick()

        waitForTag("no_binding", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("teacher_back").performClick()
        waitForTag("profile_screen", timeoutMillis = 3_000)
    }

    @Test
    fun runCanStartPauseResumeFinishAndReset() {
        bindDemoTeacherOnce()
        composeRule.onNodeWithTag("tab_run").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("run_start") and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        // The run console is deliberately zero-scroll: the control is already on screen.
        composeRule.onNodeWithTag("run_start").performClick()

        waitForTag("run_pause", timeoutMillis = 10_000)
        // The state lives on the map while the run is live: a pill, not a header line.
        waitForTag("run_state_pill", timeoutMillis = 5_000)
        // A healthy live run has no problem to report — no retry, no action. The floating strip may
        // still carry the benign GPS-acquiring spinner (NORMAL + loading) for a moment on the
        // emulator, which has no real fix; an actionable row is what must never be there.
        composeRule.onNodeWithTag("run_status_retry").assertDoesNotExist()

        // A live run owns the screen: the bottom navigation is gone while RUNNING and PAUSED.
        composeRule.onNodeWithTag("tab_profile").assertDoesNotExist()

        Thread.sleep(1_100)
        composeRule.onNodeWithTag("run_pause").performClick()
        waitForTag("map_veil", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("run_resume").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_profile").assertDoesNotExist()

        composeRule.onNodeWithTag("run_resume").performClick()
        // 结束 is a hold on the primary button now; the old 结束 text button must be gone.
        composeRule.onNodeWithTag("run_finish").assertDoesNotExist()
        // Compose's longClick() is a hard-coded 600 ms; the hold floor is 800, so hold for 1.2 s.
        composeRule.onNodeWithTag("run_pause").performTouchInput { down(center); advanceEventTime(1_200) ; up() }
        waitForTag("confirm_finish", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_finish").performClick()

        waitForTag("upload_status", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("run_reset").performClick()
        waitForTag("run_start", timeoutMillis = 3_000)
        // A run that has ended puts the tabs back.
        composeRule.onNodeWithTag("tab_profile").assertIsDisplayed()

        openProfile()
        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_history_row"))
        composeRule.onNodeWithTag("profile_history_row").performClick()
        waitForTag("history_screen", timeoutMillis = 5_000)
        // Per-record pills only carry 已上传/待上传/上传失败, so the page-level summary is the
        // presence signal; the copy itself is pinned by UploadCopyTest and the history worker.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("history_upload_summary"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("history_upload_summary")
            .assert(hasText("未上传", substring = true))
        composeRule.onNodeWithTag("history_back").performClick()
        waitForTag("profile_screen", timeoutMillis = 3_000)
    }

    /**
     * The long press must not arm on a plain tap.
     *
     * 结束 is the destructive part of the primary button; a quick down/up has to stay a pause. The
     * hold is also published as a `stateDescription` + `onLongClick` action, because a pointer
     * hold is not something TalkBack can perform.
     */
    @Test
    fun aQuickTapOnTheLiveButtonPausesWithoutOpeningTheFinishDialog() {
        bindDemoTeacherOnce()
        composeRule.onNodeWithTag("tab_run").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("run_start") and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("run_start").performClick()
        waitForTag("run_pause", timeoutMillis = 10_000)

        // Accessibility: the gesture is announced, and it is also an action TalkBack can invoke.
        composeRule.onNodeWithTag("run_pause").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "暂停，按住可结束本次跑步",
            ),
        )

        composeRule.onNodeWithTag("run_pause").performTouchInput { click() }
        waitForTag("map_veil", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("confirm_finish").assertDoesNotExist()
        composeRule.onNodeWithTag("run_resume").assertIsDisplayed()

        // Leave the console paused-free for the other tests in the class.
        composeRule.onNodeWithTag("run_resume").performClick()
        waitForTag("run_pause", timeoutMillis = 5_000)
        // Compose's longClick() is a hard-coded 600 ms; the hold floor is 800, so hold for 1.2 s.
        composeRule.onNodeWithTag("run_pause").performTouchInput { down(center); advanceEventTime(1_200) ; up() }
        waitForTag("confirm_finish", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_finish").performClick()
        waitForTag("upload_status", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("run_reset").performClick()
        waitForTag("run_start", timeoutMillis = 3_000)
    }

    @Test
    fun searchThatMatchesNothingShowsAnEmptyCandidateList() {
        enterDemo()
        openTeacherFromProfile()
        waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)

        composeRule.onNodeWithTag("teacher_search").performTextInput("zzz-no-such-teacher")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("teacher_item_t-lin-zhixia")).fetchSemanticsNodes()
                .isEmpty()
        }
    }

    private fun openProfile() {
        composeRule.onNodeWithTag("tab_profile").performClick()
        waitForTag("profile_screen", timeoutMillis = 5_000)
    }

    private fun openTeacherFromProfile() {
        openProfile()
        composeRule.onNodeWithTag("profile_screen")
            .performScrollToNode(hasTestTag("profile_teacher_row"))
        composeRule.onNodeWithTag("profile_teacher_row").performClick()
        waitForTag("teacher_screen", timeoutMillis = 5_000)
    }

    private fun ensureUnbound() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            exists("no_binding") || exists("bound_teacher")
        }
        if (exists("bound_teacher")) {
            composeRule.onNodeWithTag("unbind_teacher").performScrollTo().performClick()
            waitForText("解绑老师？", timeoutMillis = 3_000)
            composeRule.onNodeWithTag("confirm_unbind").performClick()
            waitForTag("no_binding", timeoutMillis = 5_000)
        }
    }

    private fun bindDemoTeacherOnce() {
        enterDemo()
        openTeacherFromProfile()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            exists("no_binding") || exists("bound_teacher")
        }
        if (!exists("bound_teacher")) {
            waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)
            composeRule.onNodeWithTag("teacher_item_t-lin-zhixia").performScrollTo().performClick()
            waitForTag("confirm_teacher", timeoutMillis = 3_000)
            composeRule.onNodeWithTag("confirm_teacher").performClick()
            waitForTag("bound_teacher", timeoutMillis = 5_000)
        }
        composeRule.onNodeWithTag("teacher_back").performClick()
        waitForTag("profile_screen", timeoutMillis = 3_000)
    }

    private fun exists(tag: String): Boolean =
        composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun enterDemo() {
        waitForTag("demo_login", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("demo_login").performClick()
        waitForTag("tab_run", timeoutMillis = 5_000)
        Thread.sleep(900)
    }

    private fun waitForTag(tag: String, timeoutMillis: Long) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }
}
