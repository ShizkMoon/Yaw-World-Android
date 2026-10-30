package com.campusrun.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * N2 (smoke round 2): the snackbar was drawn at y≈1960–2130, on top of `run_panel`, hiding
 * "开始定点跑" / "完成" for the ~4 s it is visible. The host is lifted by [SNACKBAR_BOTTOM_INSET]
 * instead of floating over the bottom of the content area; these pin the number and its rationale.
 */
class SnackbarInsetTest {
    @Test
    fun snackbarIsLiftedAboveTheRunPanel() {
        assertEquals(96, SNACKBAR_BOTTOM_INSET.value.toInt())
    }

    @Test
    fun theInsetClearsTheNavigationBarItFloatsOver() {
        // M3 NavigationBar is 80 dp tall; anything less would merely move the overlap.
        assertTrue(
            "inset ${SNACKBAR_BOTTOM_INSET} must clear the 80 dp navigation bar",
            SNACKBAR_BOTTOM_INSET.value > 80,
        )
    }
}
