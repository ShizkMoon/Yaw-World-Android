package gh.shizkmoon.yawworld.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * N2 (smoke round 2): the snackbar was drawn at y≈1960–2130, on top of `run_panel`, hiding
 * "开始定点跑" / "完成" for the ~4 s it is visible.
 *
 * `Scaffold` already lifts the snackbar by the bottom-bar slot, so the plain case needs no number:
 * while the tabs are showing, the `NavigationBar` is the bottom bar and the snackbar sits on it.
 * Only while a run is live, when the tabs are hidden and the shell reserves the gesture inset
 * instead, does the snackbar have something to clear — the run panel — and [RUN_SNACKBAR_LIFT] is
 * that distance.
 */
class SnackbarInsetTest {
    @Test
    fun snackbarIsLiftedAboveTheRunPanelWhileTheRunIsLive() {
        assertEquals(96, RUN_SNACKBAR_LIFT.value.toInt())
    }

    @Test
    fun theLiftClearsTheM3NavigationBarItStandsInFor() {
        // A docked M3 NavigationBar is 80 dp tall; the lift has to beat it to be worth a modifier.
        assertTrue(
            "lift $RUN_SNACKBAR_LIFT must clear the 80 dp navigation bar",
            RUN_SNACKBAR_LIFT > 80.dp,
        )
    }
}
