package gh.shizkmoon.yawworld.data.session

import android.content.Context
import androidx.core.content.edit
import gh.shizkmoon.yawworld.data.model.CampusUser
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A saved sign-in. [token], [displayName] and [school] are the only fields a restore requires.
 *
 * [studentNo] stays `String?` rather than a non-null `String` because the login response does
 * not always carry a 学号, and `null` is the honest value there: the account is the phone number,
 * and putting it here made 我的 render a phone number as the student number. The profile fills
 * the real value from `user/info.username` once it loads.
 *
 * [uid] is `Int` because the signing headers send it as a number; the domain models use the
 * string the server actually sends ([gh.shizkmoon.yawworld.data.model.entity.UserInfo.uid]) and
 * convert with `toIntOrNull()` before it lands here.
 */
data class UserSession(
    val token: String,
    val uid: Int,
    val account: String,
    val displayName: String,
    val school: String,
    val studentNo: String? = null,
    val server: String = "",
    /** School id, the `unid` query parameter of `api/v61101/campus/zonelist`. Empty when unknown. */
    val unid: String = "",
) {
    fun toCampusUser() = CampusUser(
        id = uid.toString(),
        displayName = displayName,
        school = school,
        studentNo = studentNo.orEmpty(),
    )
}

interface SessionRepository {
    val session: StateFlow<UserSession?>

    fun save(session: UserSession)

    fun clear()
}

/**
 * Plain SharedPreferences storage for the live session. TODO(security): move token storage to
 * EncryptedSharedPreferences/Keystore before shipping a production build.
 */
class SessionStore(context: Context) : SessionRepository {
    private val prefs = context.getSharedPreferences("session_store", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val _session = MutableStateFlow(readSession())

    override val session: StateFlow<UserSession?> = _session.asStateFlow()

    override fun save(session: UserSession) {
        prefs.edit { putString(KEY_SESSION, gson.toJson(session)) }
        _session.value = session
    }

    override fun clear() {
        prefs.edit { remove(KEY_SESSION) }
        _session.value = null
    }

    @Suppress("UNNECESSARY_SAFE_CALL")
    private fun readSession(): UserSession? {
        val stored = prefs.getString(KEY_SESSION, null) ?: return null
        return runCatching { gson.fromJson(stored, UserSession::class.java) }
            .getOrNull()
            ?.takeIf { session ->
                session.token?.isNotBlank() == true &&
                    session.displayName?.isNotBlank() == true &&
                    session.school?.isNotBlank() == true
            }
    }

    private companion object {
        const val KEY_SESSION = "session"
    }
}
