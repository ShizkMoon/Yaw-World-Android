package com.campusrun.client.ui.record

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two halves of the `NativeCore.genRunTrack` contract that live in Kotlin: the request body the
 * core parses (GCJ-02 `[lat, lng]` pairs, metres, epoch milliseconds) and the reading of its answer.
 *
 * The core's own side of this contract is pinned by core's own tests (`cargo test`); what is
 * pinned here is that the page sends what that parser expects and refuses to turn a broken answer
 * into a record.
 */
class RecordGenJsonTest {
    private val eastGate = GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02)
    private val southField = GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02)

    @Test
    fun theRequestCarriesEveryKeyTheCoreReads() {
        val json = JsonParser.parseString(
            trackRequestJson(
                distanceMeters = 8_000.0,
                durationSeconds = 3_360,
                startMillis = 1_760_000_000_000,
                checkpoints = listOf(eastGate, southField),
                polygon = listOf(eastGate, southField, eastGate),
                waypoints = listOf(southField),
                stepFrequency = 185,
            ),
        ).asJsonObject

        assertEquals(8_000.0, json["distanceMeters"].asDouble, 1e-9)
        assertEquals(3_360L, json["durationSeconds"].asLong)
        assertEquals(1_760_000_000_000L, json["startMillis"].asLong)
        assertEquals(185, json["stepFreq"].asInt)
        // [lat, lng], in the order given: the core reads pair[0] as latitude.
        val first = json["checkpoints"].asJsonArray[0].asJsonArray
        assertEquals(30.0000, first[0].asDouble, 1e-9)
        assertEquals(120.0100, first[1].asDouble, 1e-9)
        assertEquals(2, json["checkpoints"].asJsonArray.size())
        assertEquals(3, json["polygon"].asJsonArray.size())
        assertEquals(1, json["pathWaypoints"].asJsonArray.size())
    }

    @Test
    fun invalidPointsAreLeftOutRatherThanSerialisedAsNaN() {
        val json = JsonParser.parseString(
            trackRequestJson(
                distanceMeters = 1_000.0,
                durationSeconds = 420,
                startMillis = 0,
                checkpoints = listOf(eastGate, GeoPoint(Double.NaN, Double.NaN, CoordinateSystem.GCJ02)),
                polygon = emptyList(),
                waypoints = emptyList(),
                stepFrequency = 0,
            ),
        ).asJsonObject

        assertEquals(1, json["checkpoints"].asJsonArray.size())
        assertEquals(0, json["polygon"].asJsonArray.size())
        assertTrue(json["pathWaypoints"].asJsonArray.isEmpty)
    }

    @Test
    fun samplesAreReadAsGcjFixesWithTheCoresOwnTiming() {
        val samples = parseTrackSamples(
            """
            {"samples":[
              {"lat":30.0010,"lng":120.0010,"alt":16.4,"acc":6.2,"speed":2.4,"sats":15,"type":5,"t":1760000000000},
              {"lat":30.0020,"lng":120.0020,"alt":16.1,"acc":7.8,"speed":2.3,"sats":11,"type":0,"t":1760000005000},
              {"lat":30.0030,"lng":120.0030,"alt":16.7,"acc":5.9,"speed":2.5,"sats":12,"type":6,"t":1760000010000}
            ]}
            """.trimIndent(),
        )

        assertEquals(3, samples.size)
        val first = samples.first()
        assertEquals(30.0010, first.point.latitude, 1e-9)
        assertEquals(120.0010, first.point.longitude, 1e-9)
        assertEquals(CoordinateSystem.GCJ02, first.point.system)
        assertEquals(16.4, first.altitudeMeters, 1e-9)
        assertEquals(16.4, first.point.altitudeMeters, 1e-9)
        assertEquals(6.2f, first.accuracyMeters, 1e-6f)
        assertEquals(2.4f, first.speedMetersPerSecond, 1e-6f)
        assertEquals(15, first.satellites)
        assertEquals(TrackSample.TYPE_START, first.rowType)
        assertEquals(1_760_000_000_000L, first.timestampMillis)
        assertEquals(TrackSample.TYPE_FINISH, samples.last().rowType)
        // 5 s apart, exactly as sent: the page does not resample the core's answer.
        assertEquals(5_000L, samples[1].timestampMillis - samples[0].timestampMillis)
    }

    @Test
    fun theOfficialRowShapeIsCarriedThroughTheCoreAnswer() {
        val samples = parseTrackSamples(
            """
            {"samples":[
              {"lat":30.0,"lng":120.0,"alt":16.0,"acc":3.79,"speed":0.0,"sats":48,"type":5,"t":1000,"bdG":1,"locType":1,"rowState":1,"stepDistance":0.0},
              {"lat":30.0,"lng":120.0,"alt":16.0,"acc":30.0,"speed":0.0,"sats":0,"type":-1,"t":6000,"bdG":-1,"locType":4,"rowState":2,"stepDistance":8.97610263824463},
              {"lat":30.001,"lng":120.001,"alt":16.2,"acc":6.0,"speed":2.4,"sats":47,"type":3,"t":11000,"bdG":1,"locType":1,"rowState":3,"stepDistance":8.97610263824463}
            ]}
            """.trimIndent(),
        )

        assertEquals(listOf(1, 4, 1), samples.map { it.locType })
        assertEquals(listOf(1, 2, 3), samples.map { it.rowState })
        assertEquals(0.0, samples[0].stepDistanceMeters, 0.0)
        assertEquals(8.97610263824463, samples[1].stepDistanceMeters, 1e-12)
        assertEquals(TrackSample.TYPE_REJECTED, samples[1].rowType)
        assertEquals(0, samples[1].satellites)
        assertEquals("gps", samples[0].provider)
        // 旧的 `.so` 没有这四列：退回样本自己的缺省值（就是那些行当时实际的列值），不报错。
        val old = parseTrackSamples(
            """{"samples":[{"lat":30.0,"lng":120.0,"alt":16.0,"acc":6.0,"speed":2.0,"sats":9,"type":0,"t":1}]}""",
        ).single()
        assertEquals(1, old.locType)
        assertEquals(1, old.rowState)
        assertEquals(0.0, old.stepDistanceMeters, 0.0)
    }

    @Test
    fun aRefusedPlanIsReportedInTheCoresWords() {
        val failure = assertThrows(IllegalStateException::class.java) {
            parseTrackSamples("""{"error":"durationSeconds below 30"}""")
        }
        assertTrue(failure.message.orEmpty().contains("durationSeconds below 30"))
    }

    @Test
    fun anEmptyOrIncompleteAnswerIsNotARecord() {
        assertThrows(IllegalStateException::class.java) {
            parseTrackSamples("""{"samples":[]}""")
        }
        assertThrows(IllegalStateException::class.java) {
            parseTrackSamples("""{"result":0}""")
        }
        val missing = assertThrows(IllegalStateException::class.java) {
            parseTrackSamples(
                """{"samples":[{"lat":30.0,"lng":120.0,"acc":6.0,"speed":2.0,"sats":9,"type":0,"t":1}]}""",
            )
        }
        // The altitude is named, so a core that changes its answer says which key broke.
        assertTrue(missing.message.orEmpty().contains("alt"))
    }
}
