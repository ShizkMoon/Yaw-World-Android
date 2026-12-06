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
 *
 * `proxy` — the HTTP proxy every core call goes through, e.g. `"127.0.0.1:3128"` behind an
 * `adb reverse tcp:3128` on an offline test phone. Rust reads no Android proxy setting and no
 * environment variables, so this is the only way to route the core; absent or empty means direct.
 */
class DebugOverrides(private val context: Context) {
    /** The `loginType` field of the login body; 1 (password) when the file says nothing. */
    fun loginType(): Int = runCatching {
        val file = file() ?: return 1
        val root = JsonParser.parseString(file.readText()) as JsonObject
        root.get("loginType")?.takeIf { it.isJsonPrimitive }?.asInt?.takeIf { it > 0 } ?: 1
    }.onFailure { DiagnosticsLog.w(TAG, "overrides ignored", it) }.getOrDefault(1)

    /**
     * The core's proxy URL, pushed through `NativeCore.setHttpProxy` at assembly time; null when
     * the file says nothing (direct connection). A URL ureq cannot parse is reported and dropped
     * rather than failing the launch — the override is a debugging convenience.
     */
    fun proxyUrl(): String? = runCatching {
        val file = file() ?: return null
        val root = JsonParser.parseString(file.readText()) as JsonObject
        root.get("proxy")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
    }.onFailure { DiagnosticsLog.w(TAG, "overrides ignored", it) }.getOrNull()

    private fun file(): File? {
        val file = File(context.getExternalFilesDir(null), "overrides.json")
        if (!file.exists()) return null
        return file
    }

    private companion object {
        const val TAG = "DebugOverrides"
    }
}
