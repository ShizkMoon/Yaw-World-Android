package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Debug-only switchboard: `Android/data/<pkg>/files/overrides.json` is read before every
 * request so header/body variants can be tried on a real device without rebuilding.
 *
 * Keys are header names; `loginType` overrides the login body field. `tokenSalt` accepts
 * `native`, `fallback`, or a literal salt and only changes the debug tokenSign. Never
 * consulted in release builds.
 */
class DebugOverrides(private val context: Context) {
    fun current(): Map<String, String> = runCatching {
        val file = File(context.getExternalFilesDir(null), "overrides.json")
        if (!file.exists()) return emptyMap()
        val root = JsonParser.parseString(file.readText()) as JsonObject
        root.entrySet().associate { (key, value) -> key to value.asString }
    }.onFailure { DiagnosticsLog.w(TAG, "overrides ignored", it) }.getOrDefault(emptyMap())

    private companion object {
        const val TAG = "DebugOverrides"
    }
}
