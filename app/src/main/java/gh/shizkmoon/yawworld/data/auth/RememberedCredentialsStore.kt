package gh.shizkmoon.yawworld.data.auth

import android.content.Context
import androidx.core.content.edit
import com.google.gson.Gson

/** The credential pair the login screen may prefill. */
data class RememberedCredentials(
    val account: String,
    val password: String,
)

/**
 * Local storage for the login screen's 记住密码.
 *
 * The pair sits in plain SharedPreferences next to the session token itself (`SessionStore`'s
 * TODO(security) covers both): the login screen prefills it so a signed-out user types nothing,
 * and 退出登录 wipes it together with the session. An empty store reads as "nothing remembered".
 */
class RememberedCredentialsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    fun read(): RememberedCredentials? {
        val json = prefs.getString(KEY_CREDENTIALS, null)?.takeIf(String::isNotBlank) ?: return null
        return runCatching { gson.fromJson(json, RememberedCredentials::class.java) }
            .getOrNull()
            ?.takeIf { it.account.isNotBlank() && it.password.isNotBlank() }
    }

    fun write(credentials: RememberedCredentials) {
        prefs.edit { putString(KEY_CREDENTIALS, gson.toJson(credentials)) }
    }

    fun clear() {
        prefs.edit { remove(KEY_CREDENTIALS) }
    }

    private companion object {
        const val PREFS_NAME = "auth_remember"
        const val KEY_CREDENTIALS = "credentials"
    }
}
