package gh.shizkmoon.yawworld.data.auth

import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.LoginReply
import gh.shizkmoon.yawworld.data.api.LoginSession
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.model.AuthCredentials
import gh.shizkmoon.yawworld.data.model.AuthState
import gh.shizkmoon.yawworld.data.session.SessionRepository
import gh.shizkmoon.yawworld.data.session.UserSession
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The login chain: checkGeeUse, geevalidate, login.
 *
 * The bodies are still built here (they carry the challenge fields, which core does not know), so
 * their member order is asserted as before. The device block that the server binds the token to is
 * core's: `campus_login` builds it from the session document, so this test asserts the values the
 * repository hands over and leaves the block itself to the core tests.
 */
class RemoteAuthRepositoryTest {
    @Test
    fun checkGeeUseRunsBeforeLoginWithOfficialBody() = runTest {
        val api = api()
        val repository = repository(api)

        assertTrue(repository.signIn(credentials(), solver()).isSuccess)
        assertEquals(listOf("checkGeeUse", "login"), api.calls.map { it.method })

        val payload = api.calls.first().body.asJson()
        assertEquals("student-01", payload["username"].asString)
        assertEquals(2, payload["type"].asInt)
        assertEquals("", payload["unid"].asString)
        assertEquals(payload["uuid"].asString, UUID.fromString(payload["uuid"].asString).toString())
    }

    @Test
    fun theLoginCallReusesTheUuidAndHandsTheCredentialsToCore() = runTest {
        val api = api()
        val repository = repository(api)

        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        val check = api.calls[0].body.asJson()
        val login = api.loginCalls.single()
        assertEquals(check["uuid"].asString, login.uuid)
        assertEquals("student-01", login.account)
        assertEquals("secret", login.password)
        assertEquals(1, login.loginType)
    }

    @Test
    fun falseCheckRunsGeeValidateWithOfficialFieldsThenLogin() = runTest {
        val api = api(check = replyOf(envelope(data = "false")))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isSuccess)
        assertEquals(
            listOf("checkGeeUse", "geeValidate", "login"),
            api.calls.map { it.method },
        )

        val validate = api.calls[1].body.asJson()
        assertEquals(
            listOf(
                "lotNumber",
                "captchaOutput",
                "passToken",
                "genTime",
                "isOffline",
                "osType",
                "businessType",
                "uuid",
                "username",
            ),
            validate.keySet().toList(),
        )
        assertEquals("lot-1", validate["lotNumber"].asString)
        assertEquals("captcha-1", validate["captchaOutput"].asString)
        assertEquals("pass-1", validate["passToken"].asString)
        assertEquals("1700000000", validate["genTime"].asString)
        assertFalse(validate["isOffline"].asBoolean)
        assertEquals(0, validate["osType"].asInt)
        assertEquals(0, validate["businessType"].asInt)
        assertEquals("student-01", validate["username"].asString)
        assertEquals(api.calls[0].body.asJson()["uuid"].asString, validate["uuid"].asString)
        assertEquals(validate["uuid"].asString, api.loginCalls.single().uuid)
        assertNotNull(sessions.saved)
    }

    @Test
    fun successfulLoginPersistsTokenAndUid() = runTest {
        val api = api()
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isSuccess)
        assertEquals("test-token", sessions.saved?.token)
        assertEquals(7, sessions.saved?.uid)
    }

    /**
     * The account is the phone number in this app. A login response without a 学号 used to leave
     * the account in `studentNo`, so 我的 rendered "2025 · 13*********". The 学号 is
     * `user/info.username` and arrives with the profile, not with the login.
     */
    @Test
    fun loginWithoutAStudentNumberLeavesItEmptyInsteadOfTheAccount() = runTest {
        val api = api(
            data = """{"token":"test-token","uid":7,"nickname":"Tester","schoolName":"Test University"}""",
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isSuccess)
        assertEquals("", result.getOrThrow().studentNo)
        assertNull("an absent 学号 must be null, not the phone number", sessions.saved?.studentNo)
    }

    @Test
    fun aStudentNumberInTheLoginResponseIsStillKept() = runTest {
        val api = api(
            data = """{"token":"test-token","uid":7,"studentNo":"S01"}""",
        )
        val sessions = FakeSessionRepository()

        repository(api, sessions).signIn(credentials(), solver())

        assertEquals("S01", sessions.saved?.studentNo)
    }

    @Test
    fun geeValidateFailureStopsLoginAndDoesNotSaveSession() = runTest {
        val api = api(
            check = replyOf(envelope(data = "false")),
            validate = replyOf("""{"error":10003,"message":"验证失败","data":null}"""),
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("验证失败"))
        assertEquals(listOf("checkGeeUse", "geeValidate"), api.calls.map { it.method })
        assertNull(sessions.saved)
    }

    @Test
    fun cancelledCaptchaStopsBeforeValidationAndDoesNotSaveSession() = runTest {
        val api = api(check = replyOf(envelope(data = "false")))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(
            credentials(),
            GeeTestSolver { GeeTestOutcome.Cancelled },
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("验证失败"))
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.method })
        assertNull(sessions.saved)
    }

    @Test
    fun missingCaptchaFieldsStopBeforeValidation() = runTest {
        val api = api(check = replyOf(envelope(data = "false")))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(
            credentials(),
            GeeTestSolver {
                GeeTestOutcome.Completed("""{"lot_number":"lot-1","pass_token":"pass-1"}""")
            },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.method })
        assertNull(sessions.saved)
    }

    @Test
    fun checkGeeUseServerMessageIsPreserved() = runTest {
        val api = api(
            check = replyOf("""{"error":10504,"message":"设备验证已过期","data":null}"""),
        )
        val repository = repository(api)

        val result = repository.signIn(credentials(), solver())

        assertEquals("设备验证已过期", result.exceptionOrNull()?.message)
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.method })
    }

    @Test
    fun loginResponseMissingTokenDoesNotSaveSession() = runTest {
        val api = api(loginSession = null)
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isFailure)
        assertNull(sessions.saved)
    }

    @Test
    fun signOutTellsTheServerBeforeDroppingTheToken() = runTest {
        val api = api(logout = replyOf(envelope(data = "\"ok\"")))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)
        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        repository.signOut()

        assertEquals(listOf("checkGeeUse", "login", "logout"), api.calls.map { it.method })
        // `getLogout` has no `@Body`, so the gateway is handed an empty body, not `{}`.
        assertEquals("", api.calls.last().body)
        assertNull("the local session is gone either way", sessions.saved)
    }

    @Test
    fun aRefusedLogoutStillClearsTheLocalSession() = runTest {
        val api = api(
            logout = replyOf("""{"error":10101,"message":"未登录"}"""),
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)
        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        repository.signOut()

        assertEquals("logout", api.calls.last().method)
        assertNull(sessions.saved)
    }

    @Test
    fun theSignedInUserFollowsTheSessionFacts() = runTest {
        val api = api()
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)
        assertTrue(repository.signIn(credentials(), solver()).isSuccess)
        val signedIn = repository.state.value as AuthState.SignedIn
        assertEquals("Test University", signedIn.user.school)

        // The account domain writes the server's current campus name (and nickname) into the
        // session under the same uid; the signed-in state re-emits with a fresh user snapshot.
        sessions.save(sessions.saved!!.copy(school = "Renamed Campus", displayName = "New Nick"))
        val followed = repository.state.value as AuthState.SignedIn
        assertEquals("the campus name follows the session", "Renamed Campus", followed.user.school)
        assertEquals("the nickname follows too", "New Nick", followed.user.displayName)

        // A different uid (or a cleared session) must not touch the signed-in state.
        sessions.save(sessions.saved!!.copy(uid = 9, school = "Other Campus"))
        assertEquals("the original user stays", "Renamed Campus", followed.user.school)
    }

    private fun repository(
        api: FakeGateway,
        sessions: FakeSessionRepository = FakeSessionRepository(),
    ) = RemoteAuthRepository(
        api = api,
        sessionStore = sessions,
        server = "https://run.example.test",
        // Unconfined: the session watcher runs synchronously on save, so a test asserts right
        // after saving; Main (the production default) has no dispatcher in a JVM test.
        scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined,
        ),
    )

    private fun solver() = GeeTestSolver {
        GeeTestOutcome.Completed(
            """{"lot_number":"lot-1","captcha_output":"captcha-1","pass_token":"pass-1","gen_time":"1700000000"}""",
        )
    }

    private fun credentials() = AuthCredentials(account = "student-01", password = "secret")

    private fun envelope(data: String) = """{"error":10000,"message":"成功","data":$data}"""

    private fun String.asJson(): JsonObject = JsonParser.parseString(this).asJsonObject

    /** A gateway that answers the login chain and records what the repository asked for. */
    private class LoginGateway(
        private val check: ApiReply,
        private val validate: ApiReply,
        private val session: LoginSession?,
        private val logout: ApiReply,
        private val data: String,
    ) : FakeGateway() {
        data class LoginCall(
            val account: String,
            val password: String,
            val loginType: Int,
            val uuid: String,
        )

        val loginCalls = mutableListOf<LoginCall>()

        override suspend fun checkGeeUse(body: String): ApiReply {
            record("checkGeeUse", body)
            return check
        }

        override suspend fun geeValidate(body: String): ApiReply {
            record("geeValidate", body)
            return validate
        }

        override suspend fun login(
            account: String,
            password: String,
            loginType: Int,
            uuid: String,
        ): LoginReply {
            loginCalls += LoginCall(account, password, loginType, uuid)
            record("login")
            return LoginReply(replyOf(envelope(data)), session, if (session == null) "no token" else "")
        }

        override suspend fun logout(body: String): ApiReply {
            record("logout", body)
            return logout
        }

        private fun envelope(data: String) = """{"error":10000,"message":"成功","data":$data}"""
    }

    private fun api(
        check: ApiReply = replyOf(envelope(data = "true")),
        validate: ApiReply = replyOf(envelope(data = "\"ok\"")),
        data: String =
            """{"token":"test-token","uid":7,"nickname":"Tester","schoolName":"Test University","studentNo":"S01"}""",
        loginSession: LoginSession? = LoginSession(uid = 7, token = "test-token", unid = 0),
        logout: ApiReply = replyOf(envelope(data = "\"ok\"")),
    ): LoginGateway = LoginGateway(check, validate, loginSession, logout, data)

    private class FakeSessionRepository : SessionRepository {
        private val state = MutableStateFlow<UserSession?>(null)
        var saved: UserSession? = null

        override val session: StateFlow<UserSession?> = state

        override fun save(session: UserSession) {
            saved = session
            state.value = session
        }

        override fun clear() {
            saved = null
            state.value = null
        }
    }
}
