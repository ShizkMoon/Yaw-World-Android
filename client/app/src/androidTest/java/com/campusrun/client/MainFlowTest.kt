package com.campusrun.client

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Three end-to-end flows on a real device: the three-tab shell, teacher binding, and a full
 * start → pause → resume → finish → reset cycle.
 *
 * The run flow uses the demo checkpoint set, which is bundled as an asset, so it does not depend on
 * the network; the finished run is asserted through the 仅本机 record list.
 */
@RunWith(AndroidJUnit4::class)
class MainFlowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun demoLoginRevealsExactlyThreeTabs() {
        enterDemo()

        composeRule.onNodeWithTag("tab_run").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_teacher").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_profile").assertIsDisplayed()
        composeRule.onNodeWithTag("run_screen").assertIsDisplayed()
        // The hand-drawn map is the whole point of the run tab.
        composeRule.onNodeWithTag("campus_map").assertIsDisplayed()
    }

    @Test
    fun teacherCanBeSearchedSelectedBoundAndUnbound() {
        enterDemo()
        composeRule.onNodeWithTag("tab_teacher").performClick()

        waitForTag("no_binding", timeoutMillis = 5_000)
        waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)

        composeRule.onNodeWithTag("teacher_item_t-lin-zhixia").performScrollTo().performClick()
        waitForTag("confirm_teacher", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_teacher").performClick()

        waitForTag("bound_teacher", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("unbind_teacher").performScrollTo().performClick()
        waitForText("解绑老师？", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_unbind").performClick()

        waitForTag("no_binding", timeoutMillis = 5_000)
    }

    @Test
    fun runCanStartPauseResumeFinishAndReset() {
        bindDemoTeacherOnce()
        composeRule.onNodeWithTag("tab_run").performClick()

        waitForTag("run_start", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("run_start").performScrollTo().performClick()

        waitForTag("run_pause", timeoutMillis = 3_000)
        waitForText("进行中", timeoutMillis = 3_000)
        Thread.sleep(1_100)
        composeRule.onNodeWithTag("run_pause").performScrollTo().performClick()
        waitForText("已暂停", timeoutMillis = 3_000)

        composeRule.onNodeWithTag("run_resume").performScrollTo().performClick()
        waitForTag("run_finish", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("run_finish").performScrollTo().performClick()
        waitForTag("confirm_finish", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_finish").performClick()

        waitForText("已完成", timeoutMillis = 5_000)
        waitForText("本机记录", timeoutMillis = 5_000)

        composeRule.onNodeWithTag("run_reset").performScrollTo().performClick()
        waitForTag("run_start", timeoutMillis = 3_000)
    }

    @Test
    fun searchThatMatchesNothingShowsAnEmptyCandidateList() {
        enterDemo()
        composeRule.onNodeWithTag("tab_teacher").performClick()
        waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)

        composeRule.onNodeWithTag("teacher_search").performTextInput("zzz-no-such-teacher")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("teacher_item_t-lin-zhixia")).fetchSemanticsNodes()
                .isEmpty()
        }
    }

    private fun bindDemoTeacherOnce() {
        composeRule.onNodeWithTag("tab_teacher").performClick()
        waitForTag("teacher_item_t-lin-zhixia", timeoutMillis = 5_000)
        composeRule.onNodeWithTag("teacher_item_t-lin-zhixia").performScrollTo().performClick()
        waitForTag("confirm_teacher", timeoutMillis = 3_000)
        composeRule.onNodeWithTag("confirm_teacher").performClick()
        waitForTag("bound_teacher", timeoutMillis = 5_000)
    }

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
            composeRule.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}
