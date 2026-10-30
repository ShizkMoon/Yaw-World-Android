package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The upload packet of `api/v70260/runnings/save/record`, rebuilt from the business dex.
 *
 * Every expectation below comes from somewhere other than this class's own arithmetic:
 *
 * - the 11 envelope keys and their order are the `JSONObject.put` sequence in `core/o0OO00O.java`;
 * - the 30 `MyLocation` keys and their order are the field declaration order in
 *   `entity/database/MyLocation.java` (Gson uses it as-is);
 * - the 31 signed keys are the field list of `entity/UploadSignEntity.java`;
 * - the numeric vector is the live record captured on 2026-10-30 (`totalDis` 6168 m,
 *   `totalTime` 2609 s, 5087 steps, `speed` 7.05 m/s on the read-side detail): its derived
 *   `avgStepFreq` 117 and stored `speed` 7047540 were computed with `python3`, not by this code.
 */
class RunReportBuilderTest {
    /** Three fixes a minute apart along the meridian, roughly the shape of a real walk. */
    private val samples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
        TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
        TrackSample(GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
    )

    private fun input(
        distanceMeters: Double = 6_168.0,
        durationMillis: Long = 2_609_000L,
        totalSteps: Int = 5_087,
        samples: List<TrackSample> = this.samples,
    ) = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = 1_761_792_000_000L,
        stopMillis = 1_761_794_609_000L,
        samples = samples,
        distanceMeters = distanceMeters,
        totalSteps = totalSteps,
        fivePoints = listOf(
            RunFivePoint(
                id = 11,
                name = "起点",
                gcj02 = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
                isFixed = true,
                passed = true,
                position = 0,
            ),
        ),
        geoFencesJson = "",
        runAreaId = -1,
        freedomElectronicFence = false,
        selDistance = 1_500,
        policy = 1,
        roomId = 0,
        themeId = -1,
    )

    // ---- envelope ---------------------------------------------------------

    @Test
    fun envelopeCarriesTheElevenKeysInTheBuildersOrder() {
        val envelope = RunReportBuilder.buildEnvelope(input(), rrid = "0")

        assertEquals(
            listOf(
                "rrid", "uid", "uuid", "run_data", "step_freq_json", "speed_json",
                "segment_json", "fixed_point_json", "runFaceCheck", "extension_json", "laps_json",
            ),
            JsonParser.parseString(envelope).asJsonObject.keySet().toList(),
        )
    }

    @Test
    fun everyEnvelopeValueIsGzipThenBase64AndDecodesBackToItsPlaintext() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject

        // rrid/uid/uuid are the identity strings themselves, not JSON.
        assertEquals("0", envelope.plain("rrid"))
        assertEquals("123456", envelope.plain("uid"))
        assertEquals("0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f", envelope.plain("uuid"))

        // The three the real-time path always sends as an empty JSON array.
        for (key in listOf("step_freq_json", "speed_json", "laps_json")) {
            assertEquals(key, "[]", envelope.plain(key))
        }
        // No photos and no face check → the helper returns "" for both.
        assertEquals("", envelope.plain("runFaceCheck"))
        assertEquals("", envelope.plain("extension_json"))
        assertEquals("", envelope.plain("segment_json"))
    }

    @Test
    fun runDataDecodesToTheLocJsonEntityWithEveryTrackRow() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject
        val loc = JsonParser.parseString(envelope.plain("run_data")).asJsonObject

        assertEquals(listOf("allLocJson", "useZip"), loc.keySet().toList())
        assertFalse(loc.get("useZip").asBoolean)
        val rows = JsonParser.parseString(loc.get("allLocJson").asString).asJsonArray
        assertEquals(samples.size, rows.size())
    }

    @Test
    fun fixedPointJsonCarriesThePointJsonEntityShape() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject
        val point = JsonParser.parseString(envelope.plain("fixed_point_json")).asJsonObject

        assertEquals(
            listOf("fivePointJson", "freedomShowFence", "geoFencesJson", "runAreaId", "useZip"),
            point.keySet().toList(),
        )
        assertEquals(-1, point.get("runAreaId").asInt)
        assertFalse(point.get("useZip").asBoolean)
        val five = JsonParser.parseString(point.get("fivePointJson").asString).asJsonArray
        assertEquals(1, five.size())
        assertEquals(
            listOf("id", "lat", "lon", "glat", "glon", "pointName", "isFixed", "isPass", "flag", "position", "state"),
            five.get(0).asJsonObject.keySet().toList(),
        )
    }

    // ---- track rows -------------------------------------------------------

    @Test
    fun eachTrackRowCarriesBothDatumsAndTheCumulativeTotals() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals(
            listOf(
                "avgSpeed", "bdA", "bdD", "bdG", "bdS", "coorType", "count", "dtr", "flag",
                "gLat", "gLng", "gainTime", "id", "im", "lat", "lng", "locType", "locationId",
                "mp", "queueNum", "ra", "radius", "speed", "state", "stepDistance", "totalDis",
                "totalTime", "type", "validDis", "validTime",
            ),
            rows.get(0).asJsonObject.keySet().toList(),
        )

        val first = rows.get(0).asJsonObject
        // `gLat/gLng` are the coordinates the dex fills (GCJ-02); `lat/lng` keep MyLocation's
        // -1 default, which is what every original run row carries.
        assertEquals(samples[0].point.latitude, first.get("gLat").asDouble, 1e-9)
        assertEquals(samples[0].point.longitude, first.get("gLng").asDouble, 1e-9)
        assertEquals(-1.0, first.get("lat").asDouble, 0.0)
        assertEquals(-1.0, first.get("lng").asDouble, 0.0)

        // Type: 5 start, 0 body, 6 finish — the three the dex writes.
        assertEquals(5, first.get("type").asInt)
        assertEquals(0, rows.get(1).asJsonObject.get("type").asInt)
        assertEquals(6, rows.get(2).asJsonObject.get("type").asInt)

        // Totals grow with the track and never reset.
        val last = rows.get(2).asJsonObject
        assertTrue(last.get("totalTime").asLong > first.get("totalTime").asLong)
        assertTrue(last.get("totalDis").asDouble > first.get("totalDis").asDouble)
        assertEquals(last.get("totalDis").asDouble, report.distanceMeters, 1e-6)
        assertEquals(last.get("totalTime").asLong, report.durationSeconds)
        // `o00O0O.OooO00o`: `yyyy-MM-dd HH:mm:ss` with Locale.CHINA (device zone in the original;
        // pinned to Asia/Shanghai here so the packet does not depend on phone settings).
        assertEquals("2025-10-30 10:40:00", first.get("gainTime").asString)
    }

    // ---- signed fields ----------------------------------------------------

    @Test
    fun theSignedMapIsExactlyThe31FieldsOfUploadSignEntity() {
        val fields = RunReportBuilder.build(input(), rrid = "0").signFields

        assertEquals(
            setOf(
                "address", "avgPower", "avgStepFreq", "calorie", "complete", "errorCode",
                "faceCheck", "geeToken", "getPrize", "goalId", "policy", "selDistance",
                "selRunTime", "selectedUnid", "speed", "sportType", "startTime", "status",
                "stopTime", "themeId", "totalAscent", "totalDis", "totalSteps", "totalTime",
                "uid", "unCompleteReason", "unauthorized", "useMobilityTools", "uuid",
                "validDis", "validTime",
            ),
            fields.keys,
        )
    }

    @Test
    fun theCapturedRecordReproducesEveryDerivedNumber() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val fields = report.signFields

        // 6168 m / 2609 s / 5087 steps — the live record's own numbers.
        assertEquals("6168", fields["totalDis"])
        assertEquals("6168", fields["validDis"])
        assertEquals("2609", fields["totalTime"])
        assertEquals("2609", fields["validTime"])
        assertEquals("5087", fields["totalSteps"])
        // round(5087 * 60 / 2609) = 117
        assertEquals("117", fields["avgStepFreq"])
        // (2609 / round2(6.168)) * 50 / 3 = 7047.5418… s per 1000 m, stored as milli → 7047540
        assertEquals("7047540", fields["speed"])
        assertEquals("1500", fields["selDistance"])
        assertEquals("0", fields["status"])
        assertEquals("-999", fields["errorCode"])
        assertEquals("", fields["geeToken"])
        assertEquals("true", fields["complete"])
        assertEquals("0", fields["unCompleteReason"])
        assertEquals("0", fields["goalId"])
        assertEquals("3001", fields["selectedUnid"])
        assertEquals("123456", fields["uid"])
        assertEquals("1", fields["policy"])
        assertEquals("1761792000000", fields["startTime"])
        assertEquals("1761794609000", fields["stopTime"])
    }

    @Test
    fun bothHashesAreComputedOverTheSameFieldMap() {
        val report = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(RunUploadSigner.originalSign(report.signFields), report.originalSign)
        assertEquals(RunUploadSigner.signature(report.signFields), report.signature)
    }

    @Test
    fun theBodyIsTheFormatEntityAndOmitsWhatTheRealTimePathNeverSets() {
        val body = JsonParser.parseString(RunReportBuilder.build(input(), rrid = "0").bodyJson).asJsonObject

        assertEquals("", body.get("allLocJson").asString)
        assertEquals(1, body.get("sportType").asInt)
        assertEquals(true, body.get("more").asBoolean)
        assertEquals(false, body.get("isUpload").asBoolean)
        assertEquals(0, body.get("minSteps").asInt)
        assertEquals(0, body.get("maxRunTime").asInt)
        assertEquals(-1, body.get("themeId").asInt)
        assertEquals(0, body.get("roomId").asInt)
        assertNotNull(body.get("stepsPerTenSec"))
        assertNotNull(body.get("speedPerTenSec"))
        assertTrue(body.get("stepsPerTenSec").asJsonArray.isEmpty)
        // `buildUploadData` never calls setSegmentJson, so Gson drops the null field entirely.
        assertFalse(body.has("segmentJson"))
        // The two hashes are written back into the body before it is serialised.
        assertEquals(RunUploadSigner.originalSign(RunReportBuilder.build(input(), rrid = "0").signFields), body.get("originalSign").asString)
    }

    // ---- OBS object key ---------------------------------------------------

    @Test
    fun theObjectKeyIsTypeStartHourUuid() {
        val report = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(
            "run_data/2025103010/0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f.json",
            report.objectKey,
        )
    }

    // ---- helpers ----------------------------------------------------------

    private fun com.google.gson.JsonObject.plain(key: String): String {
        val raw = Base64.getDecoder().decode(get(key).asString)
        return GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
