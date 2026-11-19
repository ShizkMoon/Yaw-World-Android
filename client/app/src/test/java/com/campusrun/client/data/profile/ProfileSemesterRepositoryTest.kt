package com.campusrun.client.data.profile

import com.campusrun.client.data.api.SportsWorldApi
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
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

/**
 * The 我的 tab's semester card, end to end against a scripted wire.
 *
 * The defects these pin (2026-10-30 live acceptance §7):
 *  - `recordssummary` was sent `{"sid":0}` while the live server returns an all-zero object for
 *    that body, so the card never showed a distance;
 *  - the goal was read from `v41`, whose `semesterGoal` is 0 on the live account, so the bar never
 *    appeared even when the mileage did;
 *  - the resulting all-zero object was reported as "契约可能已变", which sends whoever reads the
 *    screen after the wrong thing.
 */
class ProfileSemesterRepositoryTest {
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
    fun summaryIsRequestedWithTheSemesterIdFromHomePageNeverZero() = runTest {
        val api = ScriptedApi()
        val result = repository(api).load()

        assertTrue(result.isSuccess)
        val sent = api.summaryBodies.map { it["sid"].asInt }
        assertEquals(listOf(9617), sent)
        assertFalse("sid 0 must never be sent", 0 in sent)
    }

    @Test
    fun mileageIsTheSemesterValidDistanceInKilometres() = runTest {
        val api = ScriptedApi()
        val summary = repository(api).load().getOrThrow().semester!!

        // The live capture has semesterDis == semesterValidDis == 6168, so this pins the value;
        // mileageCountsOnlyTheGradedDistance below separates the two fields.
        assertEquals(6.168, summary.distanceKm, 1e-9)
        assertEquals(3, summary.runCount)
        assertEquals("2026-2027-1", summary.semesterName)
    }

    @Test
    fun mileageCountsOnlyTheGradedDistance() = runTest {
        val api = ScriptedApi(
            summary = envelope(
                """{"semesterCount":5,"semesterDis":8200,"semesterValidCount":4,"semesterValidDis":6168,"sname":"2026-2027-1"}""",
            ),
        )
        val summary = repository(api).load().getOrThrow().semester!!

        // 8.2 km run, 6.168 km graded: the card shows the graded number and its percentage.
        assertEquals(6.168, summary.distanceKm, 1e-9)
        assertEquals(6.168, summary.validKm!!, 1e-9)
        assertEquals(5, summary.runCount)
        assertEquals(4, summary.validCount)
        assertEquals(6, summary.progressPercent)
    }

    @Test
    fun goalComesFromHomePageInMetresSoTheProgressBarAppears() = runTest {
        val api = ScriptedApi()
        val summary = repository(api).load().getOrThrow().semester!!

        assertEquals(100.0, summary.goalKm!!, 1e-9)
        assertEquals(6, summary.progressPercent)
        assertTrue("home/page is the goal source", api.homePageCalls == 1)
        assertTrue("v41 must not be asked when home/page has a sid", api.personalCalls == 0)
    }

    @Test
    fun fallsBackToThePersonalSemesterIdWhenHomePageHasNoSid() = runTest {
        val api = ScriptedApi(
            homePage = envelope("""{"semesterInfoModel":{}}"""),
            personal = envelope("""{"sid":9029,"sname":"2025-2026-2","semesterGoal":0,"goalMethod":2}"""),
        )
        val summary = repository(api).load().getOrThrow().semester!!

        assertEquals(listOf(9029), api.summaryBodies.map { it["sid"].asInt })
        assertEquals(6.168, summary.distanceKm, 1e-9)
        // v41's semesterGoal is 0 on the live account; it must not become a 0 km goal.
        assertNull(summary.goalKm)
        assertNull(summary.progressPercent)
        // v41's semester name is the sibling label; the mileage payload's `sname` wins.
        assertEquals("2026-2027-1", summary.semesterName)
    }

    @Test
    fun theGoalSurvivesEvenWhenOnlyTheFallbackKnowsTheSemesterId() = runTest {
        val api = ScriptedApi(
            homePage = envelope("""{"semesterInfoModel":{"sid":0,"semesterGoal":100000.0}}"""),
            personal = envelope("""{"sid":9029,"sname":"2025-2026-2"}"""),
        )
        val summary = repository(api).load().getOrThrow().semester!!

        assertEquals(listOf(9029), api.summaryBodies.map { it["sid"].asInt })
        assertEquals(100.0, summary.goalKm!!, 1e-9)
        assertEquals(6, summary.progressPercent)
    }

    @Test
    fun anAllZeroSummaryForARealSidMeansNoRunsNotAContractChange() = runTest {
        val api = ScriptedApi(
            summary = envelope(
                """{"semesterCount":0,"semesterDis":0,"semesterValidCount":0,"semesterValidDis":0,"sname":""}""",
            ),
        )
        val result = repository(api).load()

        assertTrue(result.isSuccess)
        val snapshot = result.getOrThrow()
        assertNull(snapshot.semester)
        val message = snapshot.semesterError!!
        assertTrue(message, message.contains("还没有跑步记录"))
        assertFalse("sid=0 is a wrong id, not a contract change", message.contains("契约"))
        // The call still carried the real semester id, so "no data" is a real answer.
        assertEquals(listOf(9617), api.summaryBodies.map { it["sid"].asInt })
    }

    @Test
    fun noUsableSemesterSkipsTheSummaryCallAndSaysSo() = runTest {
        val api = ScriptedApi(
            homePage = Response.error(404, "".toResponseBody("application/json".toMediaType())),
            personal = envelope("""{"sid":0,"sname":""}"""),
        )
        val result = repository(api).load()

        assertTrue(result.isSuccess)
        assertTrue("no summary request without a sid", api.summaryBodies.isEmpty())
        val message = result.getOrThrow().semesterError!!
        assertTrue(message, message.contains("sid"))
        assertFalse(message, message.contains("契约"))
    }

    @Test
    fun homePageFailureDoesNotTakeDownTheUserCard() = runTest {
        val api = ScriptedApi(
            homePage = Response.error(500, "".toResponseBody("application/json".toMediaType())),
        )
        val snapshot = repository(api).load().getOrThrow()

        assertEquals("阿七", snapshot.user.displayName)
        assertEquals("20231234", snapshot.user.studentNo)
        assertNotNull(snapshot.semester)
    }

    /** The wire, scripted with live-shaped bodies (2026-10-30 probe outputs, identities masked). */
    private class ScriptedApi(
        private val homePage: Response<ResponseBody> = envelope(HOME_PAGE_BODY),
        private val personal: Response<ResponseBody> = envelope("""{"sid":9617,"sname":"2026-2027-1"}"""),
        private val summary: Response<ResponseBody> = envelope(SUMMARY_BODY),
    ) : SportsWorldApi {
        val summaryBodies = mutableListOf<JsonObject>()
        var homePageCalls = 0
            private set
        var personalCalls = 0
            private set

        override suspend fun homePage(body: RequestBody): Response<ResponseBody> {
            homePageCalls++
            return homePage
        }

        override suspend fun semesterInfo(body: RequestBody): Response<ResponseBody> {
            personalCalls++
            return personal
        }

        override suspend fun semesterRunSummary(body: RequestBody): Response<ResponseBody> {
            summaryBodies += body.asJson()
            return summary
        }

        override suspend fun userInfo(): Response<ResponseBody> =
            envelope("""{"uid":"14865409","nickname":"阿七","username":"20231234","campusName":"东湖校区"}""")

        override suspend fun checkGeeUse(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun geeValidate(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun login(authorization: String, body: RequestBody): Response<ResponseBody> =
            unsupported()

        override suspend fun homePageBaseUserInfo(uid: String): Response<ResponseBody> = unsupported()
        override suspend fun logout(body: RequestBody): Response<ResponseBody> = unsupported()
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

}

/** `POST api/v77/home/page {}` as captured on 2026-10-30 (names masked). */
private const val HOME_PAGE_BODY = """
    {"semesterInfoModel":{"sid":9617,"sname":"2026-2027-1","semesterGoal":100000.0,
    "semesterGoalCount":0,"goalMethod":0},"runModel":{"totalDis":6.168}}
"""

/** `POST api/v55/runnings/recordssummary/semester {"sid":9617}` (names masked). */
private const val SUMMARY_BODY = """
    {"semesterCount":3,"semesterDis":6168,"semesterValidCount":3,
     "semesterValidDis":6168,"sname":"2026-2027-1"}
"""

private fun envelope(data: String): Response<ResponseBody> = Response.success(
    """{"error":10000,"message":"成功","data":$data}"""
        .toResponseBody("application/json".toMediaType()),
)

private fun RequestBody.asJson(): JsonObject {
    val buffer = Buffer()
    writeTo(buffer)
    return JsonParser.parseString(buffer.readUtf8()).asJsonObject
}
