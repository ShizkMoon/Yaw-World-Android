package gh.shizkmoon.yawworld.data.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeeTestSettingsTest {
    @Test
    fun `release build never auto-solves even with the preference stored on`() {
        assertFalse(GeeTestSettings.effectiveAutoSolve(automationAvailable = false, stored = true))
    }

    @Test
    fun `debug build follows the stored preference`() {
        assertTrue(GeeTestSettings.effectiveAutoSolve(automationAvailable = true, stored = true))
        assertFalse(GeeTestSettings.effectiveAutoSolve(automationAvailable = true, stored = false))
    }
}
