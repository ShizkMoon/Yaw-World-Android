package gh.shizkmoon.yawworld.data.api

import android.content.Context
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Debug-only switchboard: `Android/data/<pkg>/files/overrides.json`, read before a sign-in so a
 * body variant can be tried on a real device without rebuilding.
 *
 * Only `loginType` survives: the header, salt and body overrides belonged to the Retrofit stack,
 * where the app built the request. Core builds it now, from the row and the session document.
 */
class DebugOverrides(private val context: Context) {
    /** The `loginType` field of the login body; 1 (password) when the file says nothing. */
    fun loginType(): Int = runCatching {
        val file = File(context.getExternalFilesDir(null), "overrides.json")
        if (!file.exists()) return 1
        val root = JsonParser.parseString(file.readText()) as JsonObject
        root.get("loginType")?.takeIf { it.isJsonPrimitive }?.asInt?.takeIf { it > 0 } ?: 1
    }.onFailure { DiagnosticsLog.w(TAG, "overrides ignored", it) }.getOrDefault(1)

    private companion object {
        const val TAG = "DebugOverrides"
    }
}
