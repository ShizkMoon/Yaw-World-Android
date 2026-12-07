package gh.shizkmoon.yawworld.data.profile

import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.replyOf
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        user = ProfileUser(displayName = "登录名", campusName = "登录校区", username = ""),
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

        println("DBG result=" + result + " semesterError=" + result.getOrNull()?.semesterError)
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
        assertEquals(3, summary.semesterCount)
        assertEquals("2026-2027-1", summary.sname)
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
        assertEquals(5, summary.semesterCount)
        assertEquals(4, summary.semesterValidCount)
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
    fun theWindowFractionClampsToTheSpan() {
        val window = SemesterWindow(
            start = LocalDate.parse("2026-09-15"),
            end = LocalDate.parse("2026-12-27"),
        )
        assertEquals(0f, window.fraction(LocalDate.parse("2026-09-14")), 1e-6f)
        assertEquals(0f, window.fraction(LocalDate.parse("2026-09-15")), 1e-6f)
        assertEquals(1f, window.fraction(LocalDate.parse("2026-12-27")), 1e-6f)
        assertEquals(1f, window.fraction(LocalDate.parse("2027-01-01")), 1e-6f)
        assertTrue(
            "mid-semester sits near half",
            window.fraction(LocalDate.parse("2026-11-06")) in 0.4f..0.6f,
        )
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
        assertEquals("2026-2027-1", summary.sname)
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
            homePage = replyOf("", status = 404),
            personal = envelope("""{"sid":0,"sname":""}"""),
        )
        val result = repository(api).load()

        assertTrue(result.isSuccess)
        assertTrue("no summary request without a sid", api.summaryBodies.isEmpty())
        val message = result.getOrThrow().semesterError!!
        assertTrue(message, message.contains("学期号"))
        assertFalse(message, message.contains("契约"))
    }

    @Test
    fun homePageFailureDoesNotTakeDownTheUserCard() = runTest {
        val api = ScriptedApi(
            homePage = replyOf("", status = 500),
        )
        val snapshot = repository(api).load().getOrThrow()

        assertEquals("阿七", snapshot.user.displayName)
        assertEquals("20231234", snapshot.user.username)
        assertNotNull(snapshot.semester)
    }

    /** The wire, scripted with live-shaped bodies (2026-10-30 probe outputs, identities masked). */
    private class ScriptedApi(
        private val homePage: ApiReply = envelope(HOME_PAGE_BODY),
        private val personal: ApiReply = envelope("""{"sid":9617,"sname":"2026-2027-1"}"""),
        private val summary: ApiReply = envelope(SUMMARY_BODY),
    ) : FakeGateway() {
        val summaryBodies = mutableListOf<JsonObject>()
        var homePageCalls = 0
            private set
        var personalCalls = 0
            private set

        override suspend fun homePage(body: String): ApiReply {
            homePageCalls++
            return homePage
        }

        override suspend fun semesterInfo(body: String): ApiReply {
            personalCalls++
            return personal
        }

        override suspend fun semesterRunSummary(body: String): ApiReply {
            summaryBodies += body.asJson()
            return summary
        }

        override suspend fun userInfo(): ApiReply =
            envelope("""{"uid":"14865409","nickname":"阿七","username":"20231234","campusName":"东湖校区"}""")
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

private fun envelope(data: String): ApiReply =
    replyOf("""{"error":10000,"message":"成功","data":$data}""")

private fun String.asJson(): JsonObject = JsonParser.parseString(this).asJsonObject
