package gh.shizkmoon.yawworld.data.auth

import android.content.Context
import androidx.core.content.edit
import gh.shizkmoon.yawworld.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Switch for the in-page slider automation.
 *
 * Auto-solving exists to drive the emulator during development. A release build always leaves the
 * slider to the user, so [automationAvailable] is false there and the stored preference cannot
 * turn it on.
 */
class GeeTestSettings(context: Context) {
    private val prefs = context.getSharedPreferences("geetest_settings", Context.MODE_PRIVATE)

    /** Whether this build offers automation at all. */
    val automationAvailable: Boolean = BuildConfig.DEBUG

    private val _autoSolve = MutableStateFlow(
        effectiveAutoSolve(automationAvailable, prefs.getBoolean(KEY_AUTO, true)),
    )
    val autoSolve: StateFlow<Boolean> = _autoSolve.asStateFlow()

    fun setAutoSolve(enabled: Boolean) {
        val value = effectiveAutoSolve(automationAvailable, enabled)
        prefs.edit { putBoolean(KEY_AUTO, value) }
        _autoSolve.value = value
    }

    companion object {
        private const val KEY_AUTO = "auto_solve"

        /** Build type decides whether automation may run; the preference only refines it. */
        internal fun effectiveAutoSolve(automationAvailable: Boolean, stored: Boolean): Boolean =
            automationAvailable && stored
    }
}
