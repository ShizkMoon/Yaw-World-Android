package gh.shizkmoon.yawworld.data.progress

import com.google.gson.JsonParser
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 进展页读路径：全量记录进 core 的 `progressForm`，core 的清单原样解析。 */
class ProgressRepositoryTest {

    private class RecordsGateway : FakeGateway() {
        override suspend fun runHistory(body: String): ApiReply = replyOf(
            """{"error":10000,"message":"成功","data":[""" +
                """{"rrid":1,"uuid":"u-1","totalTime":1800,"totalDis":5000.0,"startTime":1769769600,"complete":true},""" +
                """{"rrid":2,"uuid":"u-2","totalTime":3600,"totalDis":8500.0,"startTime":1769856000,"complete":true}]}""",
        )
    }

    @Test
    fun loadSendsEveryRecordAndParsesTheCoreTable() = runTest {
        var captured: String? = null
        val repository = ProgressRepository(
            history = RunHistoryRepository(RecordsGateway()),
            progressForm = { request ->
                captured = request
                """
                {
                  "totalDistanceMeters": 13500,
                  "weekDistanceMeters": 5000,
                  "calendar": [
                    {"epochDay": 20470, "dayOfMonth": 14, "isToday": false, "ran": false},
                    {"epochDay": 20473, "dayOfMonth": 17, "isToday": true, "ran": true}
                  ],
                  "best": {
                    "week": {"longestDistanceMeters": null, "longestDurationSeconds": null, "bestPaceSecondsPerKm": null},
                    "month": {"longestDistanceMeters": 8500, "longestDurationSeconds": 3600, "bestPaceSecondsPerKm": 423.5}
                  }
                }
                """.trimIndent()
            },
            modText = { """{"policy":{}}""" },
            sex = { 0 },
            nowMillis = { 1_790_000_000_000L },
            zoneOffsetSeconds = { 28800 },
        )

        val stats = repository.load().getOrThrow()

        assertEquals(13_500L, stats.totalDistanceMeters)
        assertEquals(5_000L, stats.weekDistanceMeters)
        assertEquals(2, stats.calendar.size)
        assertEquals(20473L, stats.calendar[1].epochDay)
        assertEquals(17, stats.calendar[1].dayOfMonth)
        assertTrue(stats.calendar[1].isToday)
        assertTrue(stats.calendar[1].ran)
        assertNull(stats.weekBest.longestDistanceMeters)
        assertNull(stats.weekBest.bestPaceSecondsPerKm)
        assertEquals(8500, stats.monthBest.longestDistanceMeters)
        assertEquals(3600L, stats.monthBest.longestDurationSeconds)
        assertEquals(423.5, stats.monthBest.bestPaceSecondsPerKm!!, 1e-9)

        val request = JsonParser.parseString(captured!!).asJsonObject
        assertEquals(2, request.getAsJsonArray("records").size())
        assertEquals("""{"policy":{}}""", request.get("mod").asString)
        assertEquals(0, request.get("sex").asInt)
        assertEquals(28800, request.get("zoneOffsetSeconds").asInt)
        assertEquals(1_790_000_000_000L, request.get("nowMillis").asLong)
    }

    @Test
    fun aCoreRefusalBecomesAFailureWithItsSentence() = runTest {
        val repository = ProgressRepository(
            history = RunHistoryRepository(RecordsGateway()),
            progressForm = { """{"error":"timeWindows span is missing"}""" },
        )

        val error = repository.load().exceptionOrNull()!!
        assertTrue(error.message.orEmpty().contains("timeWindows"))
    }
}
