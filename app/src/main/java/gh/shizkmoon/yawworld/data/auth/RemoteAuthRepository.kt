package gh.shizkmoon.yawworld.data.auth

import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.api.DebugOverrides
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.string
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.model.AuthCredentials
import gh.shizkmoon.yawworld.data.model.AuthState
import gh.shizkmoon.yawworld.data.model.CampusUser
import gh.shizkmoon.yawworld.data.session.SessionRepository
import gh.shizkmoon.yawworld.data.session.UserSession
import com.google.gson.JsonPrimitive
import com.google.gson.JsonObject
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real login flow verified in LoginViewModel.requestGt4() and CommonApiManager$getLogin$1:
 * one UUID is used by checkGeeUse, geevalidate and login. When checkGeeUse returns false the
 * official GeeTest v4 challenge must complete before the same UUID can be validated.
 */
class RemoteAuthRepository(
    private val api: SportsWorldApi,
    private val sessionStore: SessionRepository,
    private val server: String,
    private val overrides: DebugOverrides? = null,
    /** Runs the session-follows-facts watcher; the container owns it like its other scopes. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) : AuthRepository {
    private val restoredSession = sessionStore.session.value?.takeIf { it.server == server }
        ?: run {
            if (sessionStore.session.value != null) sessionStore.clear()
            null
        }
    private val _state = MutableStateFlow<AuthState>(
        restoredSession?.let { AuthState.SignedIn(it.toCampusUser()) } ?: AuthState.SignedOut,
    )
    override val state: StateFlow<AuthState> = _state

    init {
        // SignedIn's CampusUser is a snapshot the login/restore built once; the session flow is
        // the truth and it moves (the account domain follows the server's facts — campus name,
        // nickname). Re-emit the same signed-in state with a fresh user whenever the session's
        // own fields change under the same uid; anything else (sign-out, a different uid, a
        // non-signed-in state) leaves the auth state alone.
        scope.launch {
            sessionStore.session.collect { session ->
                val current = _state.value
                if (current !is AuthState.SignedIn || session == null ||
                    session.uid.toString() != current.user.id
                ) {
                    return@collect
                }
                val follows = session.school != current.user.school ||
                    session.displayName != current.user.displayName
                if (follows) _state.value = AuthState.SignedIn(session.toCampusUser())            }
        }
    }

    override suspend fun signIn(
        credentials: AuthCredentials,
        geeTestSolver: GeeTestSolver?,
    ): Result<CampusUser> {
        if (credentials.account.isBlank() || credentials.password.isBlank()) {
            _state.value = AuthState.SignedOut
            return Result.failure(IllegalArgumentException("请输入账号和密码"))
        }
        _state.value = AuthState.SigningIn
        return try {
            val loginType = overrides?.loginType() ?: 1
            val uuid = UUID.randomUUID().toString()
            val checkBody = JsonObject().apply {
                addProperty("username", credentials.account)
                addProperty("uuid", uuid)
                addProperty("unid", "")
                addProperty("type", 2)
            }.toString()
            val checkEnvelope = ApiEnvelopes.read(api.checkGeeUse(checkBody))
            val geeUse = (checkEnvelope.data as? JsonPrimitive)
                ?.takeIf { it.isBoolean }
                ?.asBoolean
                ?: return fail("checkGeeUse 响应缺少布尔 data")
            if (!geeUse) {
                val solver = geeTestSolver
                    ?: return fail("需要验证：验证码组件未就绪")
                _state.value = AuthState.GeeTestRequired
                when (val outcome = solver.solve()) {
                    is GeeTestOutcome.Cancelled -> {
                        return fail("验证失败：已取消安全验证，请重试")
                    }

                    is GeeTestOutcome.Failed -> {
                        val reason = outcome.message.takeIf(String::isNotBlank)
                            ?: "自动验证失败，请手动拖动滑块"
                        // Every producer already writes a whole sentence; the prefix that used to be
                        // added here made the line start with "验证失败：自动验证失败".
                        return fail(reason)
                    }

                    is GeeTestOutcome.Completed -> {
                        _state.value = AuthState.VerifyingCaptcha
                        val challenge = GeeTestPayload.parse(outcome.rawResult).getOrElse { error ->
                            return fail("验证失败：${error.message ?: "验证码结果格式错误"}")
                        }
                        val geeBody = JsonObject().apply {
                            addProperty("lotNumber", challenge.lotNumber)
                            addProperty("captchaOutput", challenge.captchaOutput)
                            addProperty("passToken", challenge.passToken)
                            addProperty("genTime", challenge.genTime)
                            addProperty("isOffline", false)
                            addProperty("osType", 0)
                            addProperty("businessType", 0)
                            addProperty("uuid", uuid)
                            addProperty("username", credentials.account)
                        }.toString()

                        val validateEnvelope = try {
                            ApiEnvelopes.read(api.geeValidate(geeBody))
                        } catch (error: ApiException) {
                            throw ApiException(
                                message = "验证失败：${error.message ?: "geevalidate 未通过"}",
                                code = error.code,
                                cause = error,
                            )
                        }
                        if (validateEnvelope.data == null) {
                            return fail("验证失败：geevalidate 未返回有效 data")
                        }
                    }
                }
            }

            // The body (`{loginType, device_model, os_version, uuid}`), the `Basic` header and
            // both envelopes are core's; the device fields come from the same session document
            // every other call signs with.
            val answer = api.login(
                account = credentials.account,
                password = credentials.password,
                loginType = loginType,
                uuid = uuid,
            )
            val envelope = ApiEnvelopes.read(answer.reply)
            val data = envelope.data as? JsonObject
                ?: return fail("登录响应缺少 data 对象，接口契约未确认")
            val wire = answer.session ?: run {
                DiagnosticsLog.w(TAG, "login answer carries no session: ${answer.sessionError}")
                return fail("登录响应缺少 token/uid，无法建立会话")
            }
            val token = wire.token
            val uid = wire.uid
            if (token.isBlank() || uid < 0) {
                return fail("登录响应缺少 token/uid，无法建立会话")
            }

            // `studentNo` stays empty when the login response does not carry one. The account is
            // the phone number for this app's students, and `user/info.username` (the 5-digit
            // 学号) is the real source — it arrives with the profile, not with the login.
            val user = CampusUser(
                id = uid.toString(),
                displayName = data.string("nickname", "nickName", "name", "realName")
                    ?: credentials.account,
                school = data.string("schoolName", "campusName", "school")
                    ?: "未提供学校信息",
                studentNo = data.string("studentNo", "stuNo", "studentId") ?: "",
            )
            sessionStore.save(
                UserSession(
                    token = token,
                    uid = uid,
                    account = credentials.account,
                    displayName = user.displayName,
                    school = user.school,
                    studentNo = user.studentNo.takeIf(String::isNotBlank),
                    server = server,
                    // The login response is not guaranteed to carry the school id; empty is fine,
                    // the zone list then simply answers with no zones. Core keeps `unid` for the
                    // same reason, and it is the fallback when the envelope beat it to 0.
                    unid = data.string("unid", "schoolId", "schoolUnid", "campusId")
                        ?: wire.unid.takeIf { it != 0 }?.toString()
                        ?: "",
                ),
            )
            _state.value = AuthState.SignedIn(user)
            Result.success(user)
        } catch (cancelled: CancellationException) {
            _state.value = AuthState.SignedOut
            throw cancelled
        } catch (error: ApiException) {
            _state.value = AuthState.SignedOut
            Result.failure(error)
        } catch (error: IOException) {
            // The class of failure is the message; the resolver detail stays in the cause, where a
            // log can read it and a person cannot be handed a hostname.
            fail(ErrorMessages.NETWORK, error)
        } catch (error: Exception) {
            fail("登录失败：${error.message ?: error.javaClass.simpleName}", error)
        }
    }

    override suspend fun signOut() {
        releaseServerSession()
        sessionStore.clear()
        _state.value = AuthState.SignedOut
    }

    override fun onSessionRejected() {
        // The server refused the session itself (401 / kicked). Unlike signOut there is no point
        // telling the server to log out — its session for this device is already gone or belongs
        // to the other device. Clearing the local session is what sends the UI back to the login
        // screen; the remembered credentials (untouched) prefill it.
        if (sessionStore.session.value == null && _state.value is AuthState.SignedOut) return
        DiagnosticsLog.i(TAG, "session rejected by server; dropping local session")
        sessionStore.clear()
        _state.value = AuthState.SignedOut
    }

    /**
     * Tells `api/v6/user/logout` the session is over before the token is dropped.
     *
     * The account is single-device. Clearing only the local session leaves the server holding
     * this one, and every other device is then refused with error=10121 until it expires —
     * measured 2026-11-19: the emulator's session blocked the operator's phone for the full
     * hour. Best effort: a slow or failing server must not trap the user in a signed-in state,
     * so the call is bounded and its failure only goes to the log.
     *
     * `CommonServer.getLogout` declares no `@Body` (`CommonServer.java:434-436`): the request is
     * the header block alone, so the body handed to the gateway is empty.
     */
    private suspend fun releaseServerSession() {
        if (sessionStore.session.value == null) return
        val attempt = withTimeoutOrNull(LOGOUT_TIMEOUT_MILLIS) {
            runCatching { ApiEnvelopes.read(api.logout("")) }
        }
        when {
            attempt == null ->
                DiagnosticsLog.w(TAG, "server logout timed out; clearing the local session anyway")
            attempt.isSuccess -> DiagnosticsLog.i(
                TAG,
                "server logout error=${attempt.getOrNull()?.code} message=${attempt.getOrNull()?.message}",
            )
            else -> DiagnosticsLog.w(
                TAG,
                "server logout failed; clearing the local session anyway",
                attempt.exceptionOrNull(),
            )
        }
    }

    private fun fail(message: String, cause: Throwable? = null): Result<CampusUser> {
        _state.value = AuthState.SignedOut
        return Result.failure(ApiException(message, cause = cause))
    }

    private companion object {
        const val TAG = "AuthRepo"

        /** Long enough for one round trip, short enough that signing out never feels stuck. */
        const val LOGOUT_TIMEOUT_MILLIS = 5_000L
    }
}
