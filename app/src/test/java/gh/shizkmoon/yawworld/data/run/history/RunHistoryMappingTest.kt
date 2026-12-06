package gh.shizkmoon.yawworld.data.run.history

import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.EntityCodec
import gh.shizkmoon.yawworld.data.model.entity.RunHistoryBean
import gh.shizkmoon.yawworld.data.model.entity.RunHistoryDetailBean
import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `api/v70230/runnings/records` → `List<RunHistoryBean>` and the card mapping.
 *
 * Units under test (`.agents/knowledge/api-endpoint-contracts.md` §5.1): `totalDis` metres, `totalTime` seconds. The bean used here is
 * built from the §9 field table; the test that matters most is
 * [recordKeepsDistanceInMetresAndDurationInSeconds] — the previous parser guessed both.
 */
class RunHistoryMappingTest {
    private val gson = Gson()

    private fun bean(json: String): RunHistoryBean =
        gson.fromJson(json, RunHistoryBean::class.java)

    private fun detail(json: String): RunHistoryDetailBean =
        gson.fromJson(json, RunHistoryDetailBean::class.java)

    @Test
    fun recordCarriesTheServersSingleRowValidDistance() {
        val withValid = RunHistoryMapping.toRecord(
            bean("""{"rrid": 1, "uuid": "u", "startTime": 1761800000, "totalDis": 2480, "validDis": 2400}"""),
        )!!
        // 单条口径：服务端自己的判定里程，不含每日上限（日上限只在学期汇总里体现）。
        assertEquals(2400, withValid.validDistanceMeters)

        val withoutValid = RunHistoryMapping.toRecord(
            bean("""{"rrid": 2, "uuid": "v", "startTime": 1761800000, "totalDis": 2480}"""),
        )!!
        assertEquals(2480, withoutValid.validDistanceMeters)
    }

    @Test
    fun recordKeepsDistanceInMetresAndDurationInSeconds() {
        val record = RunHistoryMapping.toRecord(
            bean("""{"rrid": 77001, "uuid": "uuid-77001", "startTime": 1761800000, "totalDis": 2480, "totalTime": 1122}"""),
        )!!

        assertEquals("uuid-77001", record.id)
        // The rrid must survive even when the uuid wins the id slot: the detail request sends
        // both, and rrid=0 is what the server rejects with a parameter error.
        assertEquals(77001, record.rrid)
        assertEquals(2480, record.distanceMeters)
        assertEquals(1_122_000L, record.durationMillis)
        // Timezone-safe round trip: epoch seconds in, same instant out.
        assertEquals(
            1761800000L,
            record.startedAt.atZone(java.time.ZoneId.systemDefault()).toEpochSecond(),
        )
    }

    @Test
    fun recordFallsBackToRridWhenUuidIsMissing() {
        val record = RunHistoryMapping.toRecord(bean("""{"rrid": 12, "startTime": 1761800000, "totalDis": 10}"""))!!

        assertEquals("remote-12", record.id)
    }

    @Test
    fun rowsWithoutStartTimeAreNotTurnedIntoRecords() {
        assertNull(RunHistoryMapping.toRecord(bean("""{"rrid": 1, "totalDis": 10}""")))
        assertNull(RunHistoryMapping.toRecord(bean("""{"rrid": 1, "startTime": 0, "totalDis": 10}""")))
    }

    @Test
    fun alreadyMillisecondTimestampsAreAccepted() {
        val record = RunHistoryMapping.toRecord(
            bean("""{"rrid": 1, "uuid": "u", "startTime": 1761800000000, "totalDis": 10, "totalTime": 300000}"""),
        )!!

        assertEquals(300_000L, record.durationMillis)
    }

    @Test
    fun recordsDecodeAsAListAndEmptyListIsAValidAnswer() {
        val json = JsonParser.parseString(
            """
            [
              {"rrid": 1, "uuid": "a", "startTime": 1761800000, "totalDis": 1000, "totalTime": 600},
              {"rrid": 2, "uuid": "b", "startTime": 1761700000, "totalDis": 2000, "totalTime": 1200}
            ]
            """.trimIndent(),
        )

        val records = EntityCodec.decodeArray(json, RunHistoryBean::class.java, "test")
            .mapNotNull(RunHistoryMapping::toRecord)

        assertEquals(listOf("a", "b"), records.map { it.id })
        assertEquals(listOf(1000, 2000), records.map { it.distanceMeters })

        val empty = EntityCodec.decodeArray(JsonParser.parseString("[]"), RunHistoryBean::class.java, "test")
        assertTrue(empty.isEmpty())
    }

    @Test
    fun nonArrayPayloadIsAnErrorNotEmptyRecords() {
        try {
            EntityCodec.decodeArray(
                JsonParser.parseString("""{"records": []}"""),
                RunHistoryBean::class.java,
                "api/v70230/runnings/records",
            )
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertTrue(error.message!!.contains("不是 JSON 数组"))
        }
    }

    @Test
    fun detailMappingNormalisesTheDetailContract() {
        val detail = RunHistoryMapping.toDetail(
            detail(
                """
                {
                  "uuid": "uuid-77001", "rrid": 77001, "startTime": 1761800000,
                  "totalDis": 2480, "validDis": 2400, "totalTime": 1122,
                  "calorie": 145, "totalSteps": 3120, "avgStepFreq": 168, "speed": 2.2,
                  "statusInfo": "成绩有效", "appealStatus": 1, "canAppeal": 1
                }
                """.trimIndent(),
            ),
        )!!

        assertEquals("uuid-77001", detail.uuid)
        assertEquals(77001, detail.rrid)
        assertEquals(2480, detail.distanceMeters)
        assertEquals(2400, detail.validDistanceMeters)
        assertEquals(1122L, detail.durationSeconds)
        assertEquals(145, detail.calorieKcal)
        assertEquals(3120, detail.totalSteps)
        assertEquals(168, detail.avgStepFreq)
        // detail 的 speed 是分/公里的浮点（2026-11-30 实机验收），×60 归一成秒/公里。
        assertEquals(132.0, detail.averageSpeed, 0.0)
        assertEquals("成绩有效", detail.statusInfo)
        assertEquals(1, detail.appealStatus)
        assertTrue(detail.canAppeal)
    }

    @Test
    fun detailWithoutStartTimeIsRejected() {
        assertNull(RunHistoryMapping.toDetail(detail("""{"rrid": 1, "totalDis": 1}""")))
    }

    @Test
    fun legacyFallbackKeysAreNoLongerNeeded() {
        // The old parser also looked for "recordId"/"id", "distance", "duration". A row that only
        // has those must now come back as zero, proving nothing is silently re-guessed.
        val record = RunHistoryMapping.toRecord(
            bean("""{"rrid": 5, "startTime": 1761800000, "distance": 999, "duration": 999}"""),
        )

        assertNotNull(record)
        assertEquals(0, record!!.distanceMeters)
        assertEquals(0L, record.durationMillis)
    }
}
