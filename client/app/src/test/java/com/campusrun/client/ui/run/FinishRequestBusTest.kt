package com.campusrun.client.ui.run

import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结束 has one shape: ask, then confirm. The notification used to be the exception — a single tap
 * on a lock-screen action went straight to `controller.finish()` — and this is the wire that fixed
 * it. Two properties matter: a request reaches the console exactly once, and the intent that
 * carries it cannot end a run by itself.
 */
class FinishRequestBusTest {

    @Test
    fun aRequestReachesTheConsoleOnce() = runTest {
        val bus = FinishRequestBus()
        bus.request()
        assertNotNull("the request must be delivered", bus.requests.first())
        assertNull("and not replayed", withTimeoutOrNull(10) { bus.requests.first() })
    }

    @Test
    fun twoTapsCollapseIntoOneDialog() = runTest {
        val bus = FinishRequestBus()
        bus.request()
        bus.request()
        assertNotNull(bus.requests.first())
        assertNull(
            "a conflated channel keeps one pending request, not two dialogs",
            withTimeoutOrNull(10) { bus.requests.first() },
        )
    }

    @Test
    fun noRequestMeansNoDialog() = runTest {
        val bus = FinishRequestBus()
        assertNull(withTimeoutOrNull(10) { bus.requests.first() })
    }

    // ---- the notification's half ------------------------------------------------------------

    /**
     * The notification's 结束 action must not be the service's finish action. It is the thing that
     * ended a 35-minute run on one lock-screen tap (`.agents/design/tasks/15` §B).
     */
    @Test
    fun theNotificationAsksInsteadOfFinishing() {
        val notification = source("data/run/session/RunNotification.kt")
        assertFalse(
            "a single notification tap may not end the run",
            notification.contains("RunSessionCommands.ACTION_FINISH"),
        )
        assertTrue(
            "the action opens the app's confirmation",
            notification.contains("MainActivity.ACTION_REQUEST_FINISH"),
        )
        assertTrue("and says so with an ellipsis", notification.contains("\"结束…\""))
    }

    @Test
    fun theActivityForwardsTheRequestAndClearsIt() {
        val activity = source("MainActivity.kt")
        assertTrue("cold start", activity.contains("consumeFinishRequest(intent)"))
        assertTrue("and a tap on a live activity", activity.contains("override fun onNewIntent"))
        assertTrue(
            "the action is cleared so a recreation is not a second request",
            activity.contains("intent.action = null"),
        )
        assertTrue(
            "the console reads the bus through a composition local",
            activity.contains("CompositionLocalProvider(LocalFinishRequest provides finishRequest)"),
        )
    }

    /**
     * `FLAG_ACTIVITY_SINGLE_TOP` only helps if the activity is declared single-top. Without the
     * manifest flag the first version of this feature stacked a second `MainActivity` whose console
     * never reached a live run — the intent was delivered, `onNewIntent` ran nowhere, and a run kept
     * recording behind a screen that looked like a fresh launch.
     */
    @Test
    fun theActivityIsSingleTop() {
        val manifest = source("../../../../AndroidManifest.xml")
        val mainActivity = manifest
            .substringAfter("android:name=\".MainActivity\"")
            .substringBefore("<activity")
        assertTrue(
            "MainActivity must reuse its instance, or 结束… stacks a second console",
            mainActivity.contains("android:launchMode=\"singleTop\""),
        )
    }

    @Test
    fun theConsoleOnlyFinishesALiveRun() {
        val screen = source("ui/run/RunScreen.kt")
        assertTrue("the console consumes the request", screen.contains("finishRequests.requests.collect"))
        assertTrue(
            "an idle console drops a stale request",
            screen.contains("RunStatus.RUNNING ||") && screen.contains("RunStatus.PAUSED"),
        )
    }

    private fun source(relative: String): String {
        val roots = listOf(
            File("src/main/java/com/campusrun/client"),
            File("app/src/main/java/com/campusrun/client"),
            File("../app/src/main/java/com/campusrun/client"),
        )
        val root = roots.firstOrNull { it.isDirectory }
            ?: error("cannot locate app sources from ${File(".").absoluteFile}")
        return File(root, relative).readText()
    }
}
