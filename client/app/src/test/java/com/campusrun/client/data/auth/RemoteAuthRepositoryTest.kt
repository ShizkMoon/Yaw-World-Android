package com.campusrun.client.data.auth

import com.campusrun.client.data.api.DeviceProfile
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.AuthCredentials
import com.campusrun.client.data.session.SessionRepository
import com.campusrun.client.data.session.UserSession
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class RemoteAuthRepositoryTest {
    @Test
    fun checkGeeUseRunsBeforeLoginWithOfficialBody() = runTest {
        val api = FakeSportsWorldApi()
        val repository = repository(api)

        assertTrue(repository.signIn(credentials(), solver()).isSuccess)
        assertEquals(listOf("checkGeeUse", "login"), api.calls.map { it.endpoint })

        val payload = api.calls.first().body
        assertEquals("student-01", payload["username"].asString)
        assertEquals(2, payload["type"].asInt)
        assertEquals("", payload["unid"].asString)
        assertEquals(payload["uuid"].asString, UUID.fromString(payload["uuid"].asString).toString())
    }

    @Test
    fun loginBodyReusesUuidAndKeepsDeviceFields() = runTest {
        val api = FakeSportsWorldApi()
        val repository = repository(api)

        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        val check = api.calls[0].body
        val login = api.calls[1].body
        assertEquals(check["uuid"].asString, login["uuid"].asString)
        assertEquals(1, login["loginType"].asInt)
        assertEquals("Test Maker Test Phone", login["device_model"].asString)
        assertEquals("17", login["os_version"].asString)
    }

    @Test
    fun falseCheckRunsGeeValidateWithOfficialFieldsThenLogin() = runTest {
        val api = FakeSportsWorldApi(checkResponse = envelope(data = "false"))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isSuccess)
        assertEquals(
            listOf("checkGeeUse", "geeValidate", "login"),
            api.calls.map { it.endpoint },
        )

        val validate = api.calls[1].body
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
        assertEquals(api.calls[0].body["uuid"].asString, validate["uuid"].asString)
        assertEquals(validate["uuid"].asString, api.calls[2].body["uuid"].asString)
        assertNotNull(sessions.saved)
    }

    @Test
    fun successfulLoginPersistsTokenAndUid() = runTest {
        val api = FakeSportsWorldApi()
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
        val api = FakeSportsWorldApi(
            loginResponse = envelope(
                data = """{"token":"test-token","uid":7,"nickname":"Tester","schoolName":"Test University"}""",
            ),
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
        val api = FakeSportsWorldApi()
        val sessions = FakeSessionRepository()

        repository(api, sessions).signIn(credentials(), solver())

        assertEquals("S01", sessions.saved?.studentNo)
    }

    @Test
    fun geeValidateFailureStopsLoginAndDoesNotSaveSession() = runTest {
        val api = FakeSportsWorldApi(
            checkResponse = envelope(data = "false"),
            validateResponse = """{"error":10003,"message":"验证失败","data":null}""".toResponse(),
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("验证失败"))
        assertEquals(listOf("checkGeeUse", "geeValidate"), api.calls.map { it.endpoint })
        assertNull(sessions.saved)
    }

    @Test
    fun cancelledCaptchaStopsBeforeValidationAndDoesNotSaveSession() = runTest {
        val api = FakeSportsWorldApi(checkResponse = envelope(data = "false"))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(
            credentials(),
            GeeTestSolver { GeeTestOutcome.Cancelled },
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("验证失败"))
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.endpoint })
        assertNull(sessions.saved)
    }

    @Test
    fun missingCaptchaFieldsStopBeforeValidation() = runTest {
        val api = FakeSportsWorldApi(checkResponse = envelope(data = "false"))
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(
            credentials(),
            GeeTestSolver {
                GeeTestOutcome.Completed("""{"lot_number":"lot-1","pass_token":"pass-1"}""")
            },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.endpoint })
        assertNull(sessions.saved)
    }

    @Test
    fun checkGeeUseServerMessageIsPreserved() = runTest {
        val api = FakeSportsWorldApi(
            checkResponse = """{"error":10504,"message":"设备验证已过期","data":null}"""
                .toResponse(),
        )
        val repository = repository(api)

        val result = repository.signIn(credentials(), solver())

        assertEquals("设备验证已过期", result.exceptionOrNull()?.message)
        assertEquals(listOf("checkGeeUse"), api.calls.map { it.endpoint })
    }

    @Test
    fun loginResponseMissingTokenDoesNotSaveSession() = runTest {
        val api = FakeSportsWorldApi(
            loginResponse = envelope(data = """{"uid":7}"""),
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)

        val result = repository.signIn(credentials(), solver())

        assertTrue(result.isFailure)
        assertNull(sessions.saved)
    }

    @Test
    fun signOutTellsTheServerBeforeDroppingTheToken() = runTest {
        val api = FakeSportsWorldApi()
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)
        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        repository.signOut()

        assertEquals(listOf("checkGeeUse", "login", "logout"), api.calls.map { it.endpoint })
        assertNull("the local session is gone either way", sessions.saved)
    }

    @Test
    fun aRefusedLogoutStillClearsTheLocalSession() = runTest {
        val api = FakeSportsWorldApi(
            logoutResponse = """{"error":10101,"message":"未登录"}""".toResponse(),
        )
        val sessions = FakeSessionRepository()
        val repository = repository(api, sessions)
        assertTrue(repository.signIn(credentials(), solver()).isSuccess)

        repository.signOut()

        assertEquals("logout", api.calls.last().endpoint)
        assertNull(sessions.saved)
    }

    private fun repository(
        api: SportsWorldApi,
        sessions: FakeSessionRepository = FakeSessionRepository(),
    ) = RemoteAuthRepository(
        api = api,
        sessionStore = sessions,
        deviceIdentity = FakeDeviceProfile,
        server = "https://run.example.test",
    )

    private fun solver() = GeeTestSolver {
        GeeTestOutcome.Completed(
            """{"lot_number":"lot-1","captcha_output":"captcha-1","pass_token":"pass-1","gen_time":"1700000000"}""",
        )
    }

    private fun credentials() = AuthCredentials(account = "student-01", password = "secret")

    private fun envelope(data: String) = """{"error":10000,"message":"成功","data":$data}""".toResponse()

    private fun String.toResponse(): Response<ResponseBody> = Response.success(
        toResponseBody("application/json".toMediaType()),
    )

    private data class RecordedCall(val endpoint: String, val body: JsonObject)

    private class FakeSportsWorldApi(
        private val checkResponse: Response<ResponseBody> = envelopeResponse("true"),
        private val validateResponse: Response<ResponseBody> = envelopeResponse("\"ok\""),
        private val loginResponse: Response<ResponseBody> = envelopeResponse(
            """{"token":"test-token","uid":7,"nickname":"Tester","schoolName":"Test University","studentNo":"S01"}""",
        ),
        private val logoutResponse: Response<ResponseBody> = envelopeResponse("\"ok\""),
    ) : SportsWorldApi {
        val calls = mutableListOf<RecordedCall>()

        override suspend fun checkGeeUse(body: RequestBody): Response<ResponseBody> {
            calls += RecordedCall("checkGeeUse", body.asJson())
            return checkResponse
        }

        override suspend fun geeValidate(body: RequestBody): Response<ResponseBody> {
            calls += RecordedCall("geeValidate", body.asJson())
            return validateResponse
        }

        override suspend fun login(
            authorization: String,
            body: RequestBody,
        ): Response<ResponseBody> {
            calls += RecordedCall("login", body.asJson())
            return loginResponse
        }

        override suspend fun homePageBaseUserInfo(uid: String): Response<ResponseBody> = unsupported()
        override suspend fun logout(body: RequestBody): Response<ResponseBody> {
            calls += RecordedCall("logout", body.asJson())
            return logoutResponse
        }
        override suspend fun userInfo(): Response<ResponseBody> = unsupported()
        override suspend fun studentClass(): Response<ResponseBody> = unsupported()
        override suspend fun cancelStudentClass(): Response<ResponseBody> = unsupported()
        override suspend fun chooseStudentClass(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runHistory(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runRecord(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun saveRunRecord(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun campusZoneList(unid: String): Response<ResponseBody> = unsupported()
        override suspend fun destinationRunPoints(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runModePolicy(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runDistancePoints(
            distance: Int,
            body: RequestBody,
        ): Response<ResponseBody> = unsupported()
        override suspend fun runGeoFences(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun semesterRunSummary(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun semesterInfo(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun homePage(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun serverTime(): Response<ResponseBody> = unsupported()
        override suspend fun uploadOriginalSign(body: RequestBody): Response<ResponseBody> = unsupported()

        private fun unsupported(): Nothing = error("not used by auth tests")
    }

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

    private object FakeDeviceProfile : DeviceProfile {
        override val deviceName = "Test Maker Test Phone"
        override val osVersion = "17"
    }

    private companion object {
        fun envelopeResponse(data: String) =
            """{"error":10000,"message":"成功","data":$data}"""
                .toResponseBody("application/json".toMediaType())
                .let { Response.success(it) }
    }
}

private fun RequestBody.asJson(): JsonObject {
    val buffer = Buffer()
    writeTo(buffer)
    return JsonParser.parseString(buffer.readUtf8()).asJsonObject
}
