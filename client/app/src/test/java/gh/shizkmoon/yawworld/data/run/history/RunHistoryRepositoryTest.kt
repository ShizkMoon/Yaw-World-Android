package gh.shizkmoon.yawworld.data.run.history

import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.model.RunRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The history read path, pinned against the wire shapes in
 * `.agents/knowledge/api-endpoint-contracts.md` §5.1/§5.2: `totalDis` metres (float),
 * `totalTime` seconds (int), `startTime` epoch seconds in the list; a short page ends paging;
 * the OBS track parse reads core's `obsRunRead` output document.
 */
class RunHistoryRepositoryTest {

    /** `runHistory` answers `rows` pages of the given sizes; every other row stays unsupported. */
    private class PagedGateway(private val pages: List<List<String>>) : FakeGateway() {
        var asked = 0
        override suspend fun runHistory(body: String): gh.shizkmoon.yawworld.data.api.ApiReply {
            val page = pages[asked.coerceAtMost(pages.size - 1)]
            asked += 1
            return replyOf(
                """{"error":10000,"message":"成功","data":[${page.joinToString(",")}]}""",
            )
        }
    }

    private class DetailGateway(private val detail: String) : FakeGateway() {
        var lastBody: String? = null
            private set
        override suspend fun runRecord(body: String): gh.shizkmoon.yawworld.data.api.ApiReply {
            lastBody = body
            return replyOf("""{"error":10000,"message":"成功","data":$detail}""")
        }
    }

    companion object {
        /** One list row with only the fields the mapping reads; others are the server's nulls. */
        fun row(rrid: Int, uuid: String, dis: Double, seconds: Int, start: Long, complete: Boolean) =
            """{"rrid":$rrid,"uuid":"$uuid","sportType":1,"totalTime":$seconds,"totalDis":$dis,""" +
                """"startTime":$start,"stopTime":${start + seconds * 1000},"complete":$complete,""" +
                """"recordUrl":null,"prizeName":null,"status":1,"avgStepFreq":150,"appealStatus":0,""" +
                """"stepFreqStatus":0,"validDis":${dis - 100.0},"validTime":${seconds - 60},""" +
                """"themeImg":null,"type":null,"prize":null}"""
    }

    @Test
    fun aFullPageMeansMore() = runTest {
        // A "full" page is PAGE_SIZE rows — the hasMore rule is `rows >= pageSize`.
        val gateway = PagedGateway(
            pages = listOf(
                List(RunHistoryRepository.PAGE_SIZE) { i ->
                    row(i + 1, "u-$i", 7950.0, 3520, 1_795_434_240, true)
                },
            ),
        )
        val page = RunHistoryRepository(gateway).loadPage(1).getOrThrow()
        assertEquals(RunHistoryRepository.PAGE_SIZE, page.records.size)
        assertTrue(page.hasMore)
        assertEquals(7950, page.records[0].distanceMeters)
        // totalTime seconds → millis, the mapping's unit contract.
        assertEquals(3_520_000L, page.records[0].durationMillis)
        assertTrue(page.records[0].complete)
    }

    @Test
    fun aShortPageEndsPaging() = runTest {
        val gateway = PagedGateway(pages = listOf(listOf(row(1, "u-1", 1000.0, 600, 1_795_434_240, false))))
        val page = RunHistoryRepository(gateway).loadPage(1).getOrThrow()
        assertEquals(1, page.records.size)
        assertFalse(page.hasMore)
        assertFalse(page.records[0].complete)
    }

    @Test
    fun loadAllStopsAtTheFirstShortPage() = runTest {
        val gateway = PagedGateway(
            pages = listOf(
                List(20) { i -> row(i + 1, "u-$i", 1000.0, 600, 1_795_434_240, true) },
                listOf(row(99, "u-last", 2000.0, 1200, 1_795_000_000, false)),
            ),
        )
        val all = RunHistoryRepository(gateway).loadAll().getOrThrow()
        assertEquals(21, all.size)
        assertEquals(2, gateway.asked)
    }

    @Test
    fun detailMapsTheUnitsContract() = runTest {
        val detail = """
            {"rrid":5,"uuid":"u-5","sportType":1,"totalTime":3520.0,"totalDis":7950,"startTime":1795434240,
             "stopTime":1795437760000,"complete":true,"calorie":546,"totalSteps":9785,"avgStepFreq":149,
             "speed":8.2,"status":1,"statusInfo":"达标","appealStatus":0,"canAppeal":1,
             "totalAscent":52,"avgPower":127,"validDis":7850,"validTime":3400,
             "jsonFromObs":1,"allLocJson":null,"isCheat":0,"policy":0}
        """.trimIndent()
        val mapped = RunHistoryRepository(DetailGateway(detail)).loadDetail("u-5", 5).getOrThrow()
        assertNotNull(mapped)
        // The detail's totalTime is a **float** of seconds (the list's is int) — same unit.
        assertEquals(3520L, mapped!!.durationSeconds)
        // speed 8.2 分/公里 → 492 秒/公里（×60 的浮点尾差用容差吸收）。
        assertEquals(492.0, mapped.averageSpeed, 1e-9)
        assertEquals(546, mapped.calorieKcal)
        assertEquals(52, mapped.totalAscentMeters)
        assertEquals(127, mapped.averagePowerWatts)
        assertTrue(mapped.complete)
        assertTrue(mapped.canAppeal)
    }

    @Test
    fun theDetailRequestCarriesTheRealRridEvenWhenTheUuidIsPresent() = runTest {
        // 2026-11-30 acceptance: uuid non-empty cards opened with rrid=0 and the server answered
        // 「请求参数和期望请求参数不一致」 on every detail. rrid is the endpoint's key parameter.
        val gateway = DetailGateway("""{"rrid":77001,"uuid":"u-77001","startTime":1795434240,"totalDis":7950}""")
        RunHistoryRepository(gateway).loadDetail("u-77001", 77001).getOrThrow()

        val body = gateway.lastBody!!
        assertTrue("rrid must ride along with the uuid", body.contains("\"rrid\":77001"))
        assertFalse("rrid=0 is the rejected shape", body.contains("\"rrid\":0"))
    }

    @Test
    fun runTrackParsesCoreOutput() {
        // The document core's obsRunRead returns: rows are the run_data array, laps carry the
        // official camelCase keys, speeds carry the ten-second distance column.
        val document = com.google.gson.JsonParser.parseString(
            """
            {"source":"obs object",
             "runData":[{"gLat":22.5,"gLng":113.4,"bdA":10.5,"timestamp":1795434240000},
                        {"gLat":22.501,"gLng":113.401,"bdA":11.0,"timestamp":1795434245000}],
             "steps":[{"beginTime":1,"stepsNum":15}],
             "speeds":[{"beginTime":1,"distance":38.5},{"beginTime":11,"distance":0.0}],
             "laps":[{"lapIndex":1,"distance":1000.0,"duration":345,"cumulativeDuration":345,
                      "avgPace":5.75,"avgCadence":149.0},
                     {"lapIndex":2,"distance":60.0,"duration":30,"cumulativeDuration":375,
                      "avgPace":0.0,"avgCadence":150.0}],
             "segments":[],"fixedPoints":[],
             "columnBytes":{"run_data":1234,"laps_json":567}}
            """.trimIndent(),
        ).asJsonObject
        val track = RunTrack.of(document)
        assertEquals("obs object", track.source)
        assertEquals(2, track.rows.size)
        assertEquals(22.5, track.rows[0].latitude, 1e-9)
        assertEquals(10.5, track.rows[0].altitude, 1e-9)
        assertEquals(38.5, track.speeds[0].value, 1e-9)
        // Official avgPace is 分/公里 floating point like the detail's speed (5.75 → 345 s/km);
        // it wins over the duration-derived pace.
        assertEquals(345.0, track.laps[0].paceSecondsPerKm, 1e-9)
        // …but a zero official pace falls back to duration ÷ km.
        assertEquals(500.0, track.laps[1].paceSecondsPerKm, 1e-9)
        assertEquals(375L, track.laps[1].cumulativeSeconds)
    }

    @Test
    fun aRecordWithoutTrackSourcesIsACarriedNote() = runTest {
        // jsonFromObs=1 with a null allLocJson and a detail whose startTime/uuid cannot build a
        // key: loadTrack fails with the ticket sentence, which the ViewModel carries as a note.
        val repository = RunHistoryRepository(DetailGateway("""{"rrid":7,"uuid":"u-7","startTime":0}"""))
        val outcome = repository.loadTrack("u-7", 7)
        assertTrue(outcome.isFailure)
    }
}

