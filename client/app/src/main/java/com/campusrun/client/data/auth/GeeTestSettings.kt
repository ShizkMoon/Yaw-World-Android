package com.campusrun.client.data.auth

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-facing switch for the in-page slider automation. Defaults to automatic; the manual drag is
 * always available on the same screen and switches the preference off when used.
 */
class GeeTestSettings(context: Context) {
    private val prefs = context.getSharedPreferences("geetest_settings", Context.MODE_PRIVATE)
    private val _autoSolve = MutableStateFlow(prefs.getBoolean(KEY_AUTO, true))
    val autoSolve: StateFlow<Boolean> = _autoSolve.asStateFlow()

    fun setAutoSolve(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO, enabled) }
        _autoSolve.value = enabled
    }

    companion object {
        private const val KEY_AUTO = "auto_solve"
    }
}
