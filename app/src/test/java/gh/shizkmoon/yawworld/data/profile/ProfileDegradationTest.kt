package gh.shizkmoon.yawworld.data.profile

import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.schoolroads.docWithValidDate
import gh.shizkmoon.yawworld.data.schoolroads.docWithWindows
import gh.shizkmoon.yawworld.data.schoolroads.schoolModStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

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
    @get:Rule
    val mainDispatcherRule = gh.shizkmoon.yawworld.MainDispatcherRule()

    private val fallback = ProfileSnapshot(
        user = ProfileUser(displayName = "登录名", campusName = "登录校区", username = ""),
    )

    private fun repository(
        api: SportsWorldApi,
        teacherCount: (suspend () -> Result<TeacherCount>)? = null,
        modState: gh.shizkmoon.yawworld.data.schoolroads.SchoolModState? = null,
    ) = RemoteProfileRepository(
        api = api,
        uid = { "14865409" },
        fallback = fallback,
        teacherCount = teacherCount,
        modState = modState,
    )

    @Test
    fun bothSemesterSourcesFailingNameEveryEndpointAndKeepTheUserCard() = runTest {
        val api = ScriptedApi(
            homePage = failed(accountEcho(), 500),
            personal = failed(accountEcho(), 503),
        )

        val snapshot = repository(api).load().getOrThrow()

        val message = snapshot.semesterError!!
        assertTrue(message, message.contains(SemesterMessages.HOME_PAGE))
        assertTrue(message, message.contains("500"))
        assertTrue(message, message.contains(SemesterMessages.SEMESTER_INFO))
        assertTrue(message, message.contains("503"))
        assertTrue("the card says what to do next", message.contains("刷新"))
        // The user card is unaffected by a semester-chain failure.
        assertEquals("阿七", snapshot.user.displayName)
        assertEquals("20231234", snapshot.user.username)
        assertNull(snapshot.userError)
        // And no mileage was invented.
        assertNull(snapshot.semester)
    }

    @Test
    fun aFailingSummaryEndpointIsNamedAndNoDistanceIsFaked() = runTest {
        val api = ScriptedApi(
            summary = failed(accountEcho(), 502),
        )

        val snapshot = repository(api).load().getOrThrow()

        assertNull(snapshot.semester)
        val message = snapshot.semesterError!!
        assertTrue(message, message.contains(SemesterMessages.RUN_SUMMARY))
        assertTrue(message, message.contains("502"))
        assertTrue(message, message.contains("刷新"))
        assertFalse("the body never reaches the screen", message.contains(ACCOUNT_ECHO))
    }

    @Test
    fun theHttpStatusIsQuotedInsteadOfTheErrorBody() = runTest {
        val api = ScriptedApi(
            summary = failed(accountEcho(), 500),
        )

        val message = repository(api).load().getOrThrow().semesterError!!

        assertTrue(message, message.contains("500"))
        assertFalse("no account field from the failed body", message.contains(ACCOUNT_ECHO))
        assertFalse("no phone number from the failed body", message.contains("13900000000"))
    }

    @Test
    fun aFailedUserReadKeepsTheSessionIdentityAndExplainsTheFallback() = runTest {
        val api = ScriptedApi(
            userInfo = failed(accountEcho(), 401),
            baseUserInfo = failed(accountEcho(), 404),
        )

        val snapshot = repository(api).load().getOrThrow()

        assertEquals("登录名", snapshot.user.displayName)
        // The session's uid still reaches the tab, masked by the UI.
        assertEquals("14865409", snapshot.user.uid)
        val message = snapshot.userError!!
        assertTrue(message, message.contains("拿不到用户信息"))
        assertTrue(message, message.contains("404"))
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
        assertTrue(message, message.contains("拿不到老师门数"))
        assertTrue(message, message.contains("500"))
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

    @Test
    fun aSessionRejectionFailsTheWholeLoadInsteadOfRenderingBehindTheLoginScreen() = runTest {
        val api = ScriptedApi(
            userInfo = failed(accountEcho(), 401),
            baseUserInfo = failed(accountEcho(), 401),
        )

        val result = repository(api).load()

        // The login screen takes over; per-card error text would render behind it.
        val error = result.exceptionOrNull()!!
        assertTrue("expected an ApiException", error is ApiException)
        assertEquals(401, (error as ApiException).code)
    }

    @Test
    fun anOrdinaryFailureIsStillFoldedIntoTheSnapshotCards() = runTest {
        val api = ScriptedApi(
            userInfo = failed(accountEcho(), 11016),
            baseUserInfo = failed(accountEcho(), 11016),
        )

        val snapshot = repository(api).load().getOrThrow()

        // A business refusal says nothing about the session; the tab keeps its error lines.
        assertEquals("登录名", snapshot.user.displayName)
        assertTrue(snapshot.userError!!.contains("11016"))
    }

    /**
     * 服务端的 semesterCount/semesterValidCount 恒 0（死字段），次数必须从 records 推导：
     * 条数即次数，complete 旗标即有效次数。
     */
    @Test
    fun theRunCountsComeFromTheRecordsListNotTheDeadSummaryKeys() = runTest {
        val api = ScriptedApi(
            records = envelope(
                """
                [{"rrid":11,"complete":true,"startTime":1759000000},
                 {"rrid":12,"complete":false,"startTime":1759100000},
                 {"rrid":13,"complete":true,"startTime":1759200000}]
                """.trimIndent(),
            ),
        )

        val semester = repository(api).load().getOrThrow().semester!!

        assertEquals("three rows = three runs", 3, semester.semesterCount)
        assertEquals("two complete rows = two valid runs", 2, semester.semesterValidCount)
    }

    /** 次数读取失败不挡学期卡：里程与学期名照常，次数回落到 summary 自带字段。 */
    @Test
    fun aFailedCountsReadKeepsTheSemesterCardWithoutCounts() = runTest {
        val api = ScriptedApi(records = failed(accountEcho(), 500))

        val semester = repository(api).load().getOrThrow().semester!!

        // 里程仍来自 summary；次数回落到 summary 的自带字段（线上恒 0 → UI 显示 —，
        // 语料里给 3 是为了钉「回落链存在」）。
        assertEquals(6.168, semester.distanceKm, 1e-9)
        assertEquals(3, semester.semesterCount)
        assertEquals(3, semester.semesterValidCount)
    }

    /**
     * 窗外开跑的 complete 记录不计入有效次数（2026-12-05 凌晨那条：complete=true 但服务端
     * 不计里程）。mod 未加载或没带窗口时不减——无从判定不是判定。
     */
    @Test
    fun aCompleteRunOutsideTheValidTimeWindowIsNotCountedAsValid() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // modState 挂在同一个调度器上：它的加载协程排在上面，advanceUntilIdle 推进得到。
            val dispatcher = mainDispatcherRule.dispatcher
            Dispatchers.setMain(dispatcher)
            try {
                val window = docWithWindows("06:00:00" to "21:00:00")
                val modState = schoolModStateOf(
                    doc = window,
                    dispatcher = dispatcher,
                )
                modState.load("Demo University")
                advanceUntilIdle()

                // 一条白天（窗内）、一条凌晨（窗外），都是 complete。
                val day = java.time.LocalDateTime.parse("2026-03-10T08:00:00")
                    .atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                val night = java.time.LocalDateTime.parse("2026-03-10T03:30:00")
                    .atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                val api = ScriptedApi(
                    records = envelope(
                        """
                        [{"rrid":21,"complete":true,"startTime":$day},
                         {"rrid":22,"complete":true,"startTime":$night}]
                        """.trimIndent(),
                    ),
                )

                val semester = repository(api, modState = modState).load().getOrThrow().semester!!

                assertEquals("两次都计入跑步次数", 2, semester.semesterCount)
                assertEquals("凌晨那次不计有效次数", 1, semester.semesterValidCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    /** 学期卡日期条读 mod 的 `validDate`；mod 没带就不画那条。 */
    @Test
    fun theSemesterWindowComesFromTheModsValidDate() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val dispatcher = mainDispatcherRule.dispatcher
            Dispatchers.setMain(dispatcher)
            try {
                val modState = schoolModStateOf(
                    doc = docWithValidDate("2026-09-15", "2026-12-27"),
                    dispatcher = dispatcher,
                )
                modState.load("Demo University")
                advanceUntilIdle()

                val snapshot = repository(ScriptedApi(), modState = modState).load().getOrThrow()

                assertEquals(java.time.LocalDate.parse("2026-09-15"), snapshot.semesterWindow?.start)
                assertEquals(java.time.LocalDate.parse("2026-12-27"), snapshot.semesterWindow?.end)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun withoutAValidDateTheSemesterWindowIsAbsent() = runTest {
        val snapshot = repository(ScriptedApi()).load().getOrThrow()

        assertNull(snapshot.semesterWindow)
    }

    /** The wire, scripted with live-shaped bodies (2026-10-30 probe outputs, identities masked). */
    private class ScriptedApi(
        private val homePage: ApiReply = envelope(HOME_PAGE_BODY),
        private val personal: ApiReply = envelope("""{"sid":9617,"sname":"2026-2027-1"}"""),
        private val summary: ApiReply = envelope(SUMMARY_BODY),
        private val userInfo: ApiReply = envelope(
            """{"uid":"14865409","nickname":"阿七","username":"20231234","campusName":"东湖校区"}""",
        ),
        private val baseUserInfo: ApiReply = envelope("""{"uid":"14865409","name":"阿七"}"""),
        private val records: ApiReply = envelope("[]"),
    ) : FakeGateway() {
        override suspend fun homePage(body: String): ApiReply = homePage
        override suspend fun semesterInfo(body: String): ApiReply = personal
        override suspend fun semesterRunSummary(body: String): ApiReply = summary
        override suspend fun userInfo(): ApiReply = userInfo
        override suspend fun homePageBaseUserInfo(uid: String): ApiReply = baseUserInfo
        override suspend fun runHistory(body: String): ApiReply = records
    }

    private companion object {
        /** A body whose field names must never appear in a message the tab renders. */
        const val ACCOUNT_ECHO = "13900000000"

        fun accountEcho(): String =
            """{"error":500,"message":"账号 $ACCOUNT_ECHO 状态异常","data":null}"""

        fun failed(body: String, status: Int): ApiReply = replyOf(body, status = status)

        fun envelope(data: String): ApiReply =
            replyOf("""{"error":10000,"message":"成功","data":$data}""")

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
