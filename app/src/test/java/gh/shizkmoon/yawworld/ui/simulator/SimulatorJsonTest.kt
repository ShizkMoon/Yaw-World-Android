package gh.shizkmoon.yawworld.ui.simulator

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SimRecordBuilder
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two halves of the `NativeSimulator.simRun` contract that live in Kotlin: the request body the
 * sim parses (GCJ-02 `[lng, lat]` pairs, metres, seed) and the reading of its answer into the
 * app's record shape.
 *
 * The sim's own side of this contract is pinned by the sim's tests (`cargo test` in its crate);
 * what is pinned here is that the page sends what that parser expects and refuses to turn a
 * broken answer into a record.
 */
class SimulatorJsonTest {
    private val eastGate = GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02)
    private val southField = GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02)

    @Test
    fun theRequestCarriesEveryKeyTheSimReads() {
        val json = JsonParser.parseString(
            SimRecordBuilder.requestJson(
                modJson = """{"meta":{"school":"Demo"},"policy":[{},{}]}""",
                start = eastGate,
                checkpoints = listOf(
                    SimPoint(1, "东门", eastGate, isFixed = false),
                    SimPoint(2, "南田", southField, isFixed = true),
                ),
                sex = 1,
                targetMeters = 8_000.0,
                seed = 42,
            ),
        ).asJsonObject

        assertEquals(1, json["sex"].asInt)
        assertEquals(8_000.0, json["targetM"].asDouble, 1e-9)
        assertEquals(42L, json["seed"].asLong)
        // [lng, lat], the sim's own order: pair[0] is longitude.
        val start = json["start"].asJsonArray
        assertEquals(120.0100, start[0].asDouble, 1e-9)
        assertEquals(30.0000, start[1].asDouble, 1e-9)
        val points = json["points"].asJsonArray
        assertEquals(2, points.size())
        val first = points[0].asJsonObject
        assertEquals(1L, first["id"].asLong)
        assertEquals(120.0100, first["gcj02"].asJsonArray[0].asDouble, 1e-9)
        assertEquals(30.0000, first["gcj02"].asJsonArray[1].asDouble, 1e-9)
        org.junit.Assert.assertFalse(first["isFixed"].asBoolean)
        val second = points[1].asJsonObject
        assertTrue(second["isFixed"].asBoolean)
    }

    @Test
    fun aFixedPointIsExactlyOneAndCarriedThrough() {
        val json = JsonParser.parseString(
            SimRecordBuilder.requestJson(
                modJson = """{"meta":{"school":"Demo"},"policy":[{},{}]}""",
                start = eastGate,
                checkpoints = listOf(
                    SimPoint(1, "东门", eastGate, isFixed = false),
                    SimPoint(2, "南田", southField, isFixed = false),
                    SimPoint(3, "西门", eastGate, isFixed = true),
                ),
                sex = 0,
                targetMeters = 0.0,
                seed = 0,
            ),
        ).asJsonObject
        assertEquals(3, json["points"].asJsonArray.size())
        assertEquals(1, json["points"].asJsonArray.count { it.asJsonObject["isFixed"].asBoolean })
    }

    /**
     * A sim answer in the shape the CLI produced on 2026-12-05 (`wrote … (2246 m, 19.2 min,
     * 230 fixes)`): snake_case keys, relative-second `t`, cumulative `steps`, receiver columns
     * nested under `receiver`.
     */
    @Test
    fun aSimRecordBecomesWallClockSamplesWithTenSecondRows() {
        val record = SimRecordBuilder.parse(SIM_ANSWER, startWallMillis = 1_760_000_000_000)

        assertEquals(5, record.samples.size)
        val first = record.samples.first()
        assertEquals(30.0010, first.point.latitude, 1e-9)
        assertEquals(120.0010, first.point.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, first.point.system)
        // Relative t = 0 and t = 5 s → absolute stamps starting at the wall clock.
        assertEquals(1_760_000_000_000L, first.timestampMillis)
        assertEquals(1_760_000_005_000L, record.samples[1].timestampMillis)
        assertEquals(TrackSample.TYPE_START, first.rowType)
        assertEquals(TrackSample.TYPE_FINISH, record.samples.last().rowType)
        // Receiver columns ride through verbatim.
        assertEquals(3.79f, first.accuracyMeters, 1e-6f)
        assertEquals(48, first.satellites)
        assertEquals("gps", first.provider)
        assertEquals(1, first.locType)

        // The sim's own totals, not a re-derivation.
        assertEquals(2_247, record.distanceMeters)
        assertEquals(45L, record.durationSeconds)
        assertEquals(23, record.totalSteps)
        // 45 s of sampled fixes → four 10-second windows; the cumulative counter's last value per
        // window splits into per-window increments (23 in the first window, static tail after).
        assertEquals(4, record.stepsPerTenSec.size)
        assertEquals(23, record.stepsPerTenSec[0].stepsNum)
        assertEquals(0, record.stepsPerTenSec[1].stepsNum)
        assertEquals(4, record.speedPerTenSec.size)
        assertEquals(record.stepsPerTenSec[0].beginTime, record.speedPerTenSec[0].beginTime)
        // Row clock: the first window starts at the run's own first second.
        assertEquals(1_760_000_000_000L, record.stepsPerTenSec[0].beginTime)
        assertEquals(1_760_000_010_000L, record.stepsPerTenSec[0].endTime)
        // Effective pace from the sim's own numbers: 45 s over 2246.9 m ≈ 20.0 s/km.
        assertEquals(20, record.paceSecondsPerKm)
        // Mean moving cadence of the fixture's series.
        assertEquals(143, record.avgCadenceSpm)
    }

    @Test
    fun aRefusedPlanIsReportedInTheSimsWords() {
        val failure = assertThrows(IllegalStateException::class.java) {
            SimRecordBuilder.parse(
                """{"error":"target mileage 9000 m outside the rules' bounds [1500, 8000] m"}""",
                startWallMillis = 0,
            )
        }
        assertTrue(failure.message.orEmpty().contains("outside the rules' bounds"))
    }

    @Test
    fun anEmptyOrIncompleteAnswerIsNotARecord() {
        assertThrows(IllegalStateException::class.java) {
            SimRecordBuilder.parse("""{"fixes":[]}""", startWallMillis = 0)
        }
        assertThrows(IllegalStateException::class.java) {
            SimRecordBuilder.parse("""{"result":0}""", startWallMillis = 0)
        }
    }

    /** A checkpoint for the request tests, satisfying the sim's field set. */
    private data class SimPoint(
        override val id: Int,
        override val name: String,
        override val point: GeoPoint,
        override val isFixed: Boolean,
    ) : SimRecordBuilder.RunCheckpointLite {
        override val radiusMeters: Double = 25.0
    }

    private companion object {
        /**
         * The sim's answer, trimmed from a real CLI run (the same shape `simRun` serialises):
         * 4 fixes over 20 s, cumulative steps 11/16/23/23, mean moving cadence ≈ 143.
         */
        val SIM_ANSWER = """
            {
              "school": "Demo",
              "seed": 42,
              "total_m": 2246.90524329375,
              "total_sec": 45.0,
              "fixes": [
                {"t": 0.0, "lng": 120.0010, "lat": 30.0010, "alt": 32.1, "steps": 11,
                 "receiver": {"acc": 3.79, "speed": 0.0, "sats": 48, "type": 5, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 5.0, "lng": 120.0011, "lat": 30.0011, "alt": 32.0, "steps": 16,
                 "receiver": {"acc": 6.1, "speed": 2.4, "sats": 47, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 10.0, "lng": 120.0012, "lat": 30.0012, "alt": 31.9, "steps": 23,
                 "receiver": {"acc": 5.8, "speed": 2.5, "sats": 44, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 40.0, "lng": 120.0013, "lat": 30.0013, "alt": 31.8, "steps": 23,
                 "receiver": {"acc": 6.2, "speed": 0.0, "sats": 41, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 45.0, "lng": 120.0013, "lat": 30.0013, "alt": 31.8, "steps": 23,
                 "receiver": {"acc": 6.2, "speed": 0.0, "sats": 41, "type": 6, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}}
              ],
              "pace_series": [1.8, 1.8, 1.8],
              "cadence_series": [142.02, 145.31, 142.03, 0.0],
              "stamina_series": [1200, 1180, 1150, 1150],
              "points_ll": [[120.0010, 30.0010]],
              "day_goal_m": 8000.0,
              "gender": "male",
              "limit_state": "track",
              "track_m": 400.0
            }
        """.trimIndent()
    }
}
