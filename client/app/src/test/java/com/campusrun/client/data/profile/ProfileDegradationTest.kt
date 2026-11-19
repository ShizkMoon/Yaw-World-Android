package com.campusrun.client.data.profile

import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * "每个端点失败时页面要能说清哪个接口失败、可重试" — the 我的 tab reads three things (user info,
 * the semester chain, the class list) and any one of them can fail on its own.
 *
 * What these pin:
 *  - a failure names the **endpoint** and never a distance / count it did not receive;
 *  - the other cards survive (one failed read is not an error screen);
 *  - an HTTP error is quoted as its status, never as its body (an error body can echo account
 *    fields, and this tab's output goes straight to the screen);
 *  - the teacher count comes from the same cached `student/get/class` read the 老师 page shows,
 *    and a failed one says so instead of printing "0 位".
 */
class ProfileDegradationTest {
    private val fallback = ProfileSnapshot(
        user = ProfileUser(displayName = "登录名", school = "登录校区", studentNo = ""),
    )

    private fun repository(
        api: SportsWorldApi,
        teacherCount: (suspend () -> Result<TeacherCount>)? = null,
    ) = RemoteProfileRepository(
        api = api,
        uid = { "14865409" },
        fallback = fallback,
        teacherCount = teacherCount,
    )

    @Test
    fun bothSemesterSourcesFailingNameEveryEndpointAndKeepTheUserCard() = runTest {
        val api = ScriptedApi(
            homePage = Response.error(500, accountEcho()),
            personal = Response.error(503, accountEcho()),
        )

        val snapshot = repository(api).load().getOrThrow()

        val message = snapshot.semesterError!!
        assertTrue(message, message.contains(SemesterMessages.HOME_PAGE))
        assertTrue(message, message.contains("HTTP 500"))
        assertTrue(message, message.contains(SemesterMessages.SEMESTER_INFO))
        assertTrue(message, message.contains("HTTP 503"))
        assertTrue("the card says what to do next", message.contains("刷新"))
        // The user card is unaffected by a semester-chain failure.
        assertEquals("阿七", snapshot.user.displayName)
        assertEquals("20231234", snapshot.user.studentNo)
        assertNull(snapshot.userError)
        // And no mileage was invented.
        assertNull(snapshot.semester)
    }

    @Test
    fun aFailingSummaryEndpointIsNamedAndNoDistanceIsFaked() = runTest {
        val api = ScriptedApi(
            summary = Response.error(502, accountEcho()),
        )

        val snapshot = repository(api).load().getOrThrow()

        assertNull(snapshot.semester)
        val message = snapshot.semesterError!!
        assertTrue(message, message.contains(SemesterMessages.RUN_SUMMARY))
        assertTrue(message, message.contains("HTTP 502"))
        assertTrue(message, message.contains("刷新"))
        assertFalse("the body never reaches the screen", message.contains(ACCOUNT_ECHO))
    }

    @Test
    fun theHttpStatusIsQuotedInsteadOfTheErrorBody() = runTest {
        val api = ScriptedApi(
            summary = Response.error(500, accountEcho()),
        )

        val message = repository(api).load().getOrThrow().semesterError!!

        assertTrue(message, message.contains("HTTP 500"))
        assertFalse("no account field from the failed body", message.contains(ACCOUNT_ECHO))
        assertFalse("no phone number from the failed body", message.contains("13900000000"))
    }

    @Test
    fun aFailedUserReadKeepsTheSessionIdentityAndExplainsTheFallback() = runTest {
        val api = ScriptedApi(
            userInfo = Response.error(401, accountEcho()),
            baseUserInfo = Response.error(404, accountEcho()),
        )

        val snapshot = repository(api).load().getOrThrow()

        assertEquals("登录名", snapshot.user.displayName)
        // The session's uid still reaches the tab, masked by the UI.
        assertEquals("14865409", snapshot.user.uid)
        val message = snapshot.userError!!
        assertTrue(message, message.contains("v70390") || message.contains("HTTP 401"))
        assertTrue(message, message.contains("homePageBaseUserInfo") || message.contains("HTTP 404"))
    }

    @Test
    fun theTeacherCountComesFromTheSharedClassRead() = runTest {
        val api = ScriptedApi()
        var reads = 0

        val snapshot = repository(
            api,
            teacherCount = {
                reads++
                Result.success(TeacherCount(total = 36, bound = 0))
            },
        ).load().getOrThrow()

        assertEquals(1, reads)
        assertEquals(36, snapshot.teacherCount!!.total)
        assertEquals(0, snapshot.teacherCount!!.bound)
        assertNull(snapshot.teacherError)
    }

    @Test
    fun aFailedTeacherReadIsReportedSeparatelyAndDoesNotFakeAZero() = runTest {
        val api = ScriptedApi()

        val snapshot = repository(
            api,
            teacherCount = {
                Result.failure(ApiException("HTTP 500: body", code = 500))
            },
        ).load().getOrThrow()

        assertNull("no count when the read failed", snapshot.teacherCount)
        val message = snapshot.teacherError!!
        assertTrue(message, message.contains("v69/student/get/class"))
        assertTrue(message, message.contains("HTTP 500"))
        // The rest of the tab still works.
        assertEquals("阿七", snapshot.user.displayName)
        assertEquals(6.168, snapshot.semester!!.distanceKm, 1e-9)
    }

    @Test
    fun withoutATeacherSourceTheCountIsAbsentAndNotAnError() = runTest {
        val snapshot = repository(ScriptedApi()).load().getOrThrow()

        assertNull(snapshot.teacherCount)
        assertNull(snapshot.teacherError)
    }

    /** The wire, scripted with live-shaped bodies (2026-10-30 probe outputs, identities masked). */
    private class ScriptedApi(
        private val homePage: Response<ResponseBody> = envelope(HOME_PAGE_BODY),
        private val personal: Response<ResponseBody> = envelope("""{"sid":9617,"sname":"2026-2027-1"}"""),
        private val summary: Response<ResponseBody> = envelope(SUMMARY_BODY),
        private val userInfo: Response<ResponseBody> = envelope(
            """{"uid":"14865409","nickname":"阿七","username":"20231234","campusName":"东湖校区"}""",
        ),
        private val baseUserInfo: Response<ResponseBody> = envelope("""{"uid":"14865409","name":"阿七"}"""),
    ) : SportsWorldApi {
        override suspend fun homePage(body: RequestBody): Response<ResponseBody> = homePage
        override suspend fun semesterInfo(body: RequestBody): Response<ResponseBody> = personal
        override suspend fun semesterRunSummary(body: RequestBody): Response<ResponseBody> = summary
        override suspend fun userInfo(): Response<ResponseBody> = userInfo
        override suspend fun homePageBaseUserInfo(uid: String): Response<ResponseBody> = baseUserInfo
        override suspend fun logout(body: RequestBody): Response<ResponseBody> = unsupported()

        override suspend fun checkGeeUse(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun geeValidate(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun login(authorization: String, body: RequestBody): Response<ResponseBody> =
            unsupported()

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
        override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun serverTime(): Response<ResponseBody> = unsupported()
        override suspend fun uploadOriginalSign(body: RequestBody): Response<ResponseBody> = unsupported()

        private fun unsupported(): Nothing = error("not used by the profile tests")
    }

    private companion object {
        /** A body whose field names must never appear in a message the tab renders. */
        const val ACCOUNT_ECHO = "13900000000"

        fun accountEcho(): ResponseBody =
            """{"error":500,"message":"账号 $ACCOUNT_ECHO 状态异常","data":null}"""
                .toResponseBody("application/json".toMediaType())

        fun envelope(data: String): Response<ResponseBody> = Response.success(
            """{"error":10000,"message":"成功","data":$data}"""
                .toResponseBody("application/json".toMediaType()),
        )

        const val HOME_PAGE_BODY = """
            {"semesterInfoModel":{"sid":9617,"sname":"2026-2027-1","semesterGoal":100000.0,
            "semesterGoalCount":0,"goalMethod":0},"runModel":{"totalDis":6.168}}
        """

        const val SUMMARY_BODY = """
            {"semesterCount":3,"semesterDis":6168,"semesterValidCount":3,
             "semesterValidDis":6168,"sname":"2026-2027-1"}
        """
    }
}
