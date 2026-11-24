package com.campusrun.client.data.api

import android.content.Context
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Debug-only login prefill: `Android/data/<pkg>/files/test-account.json`, pushed over adb by
 * `tools/push-test-account.sh` from the workspace-local `.secrets/test-account.json` that lives
 * outside every git repository. The file exists so an emulator sign-in needs no typing and no
 * credential ever passes through the repository or an agent's context.
 *
 * Mirrors [DebugOverrides]: it is constructed only when `BuildConfig.DEBUG` (see `AppContainer`),
 * so a release build has no code path that reads the file at all. A missing or malformed file
 * simply means no prefill; failures are logged without the content, and the prefill only fills
 * the two form fields — the sign-in click stays with the user.
 */
class TestAccount(private val context: Context) {
    fun read(): Pair<String, String>? = runCatching {
        val file = File(context.getExternalFilesDir(null), FILE_NAME)
        if (!file.exists()) return null
        parse(file.readText())
    }.onFailure {
        DiagnosticsLog.w(TAG, "test-account.json ignored: ${it.javaClass.simpleName}", it)
    }.getOrDefault(null)

    companion object {
        const val FILE_NAME = "test-account.json"
        const val TAG = "TestAccount"

        /**
         * Pure so the unit tests can pin the shape without an Android context: both fields must
         * be present JSON primitives; values are used verbatim (no trimming — a password with
         * surrounding spaces is that password).
         */
        fun parse(json: String): Pair<String, String>? = runCatching {
            val root = JsonParser.parseString(json) as JsonObject
            val account = root.get("account")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val password = root.get("password")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (account.isEmpty() || password.isEmpty()) null else account to password
        }.getOrDefault(null)
    }
}
