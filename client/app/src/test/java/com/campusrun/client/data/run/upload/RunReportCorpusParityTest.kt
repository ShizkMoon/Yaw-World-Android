package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cross-language parity for the upload packet.
 *
 * `core/fixtures/run_report_corpus.json` holds five recorded runs (an all-qualified baseline, a
 * closing partial lap, repeated `queueNum` switches, mixed unqualified segments, and a run whose
 * every segment is unqualified) together with the exact texts the **Rust core** produces for them.
 * This client is the reference implementation, so every text below has to come out byte for byte
 * the same; the runner's `TrackParityTest` reads the same file. Whoever changes one side and not
 * the others breaks a test instead of shipping a packet the server scores differently.
 *
 * The comparison runs through the public [RunReportBuilder.build], so the rows, the two series,
 * the lap and segment tables, the five-point container, the body and both signatures are all
 * covered by one call. The envelope is gzip+Base64, whose bytes are not part of the contract (the
 * deflate implementation differs per runtime), so the test decodes it and compares the plaintexts.
 */
class RunReportCorpusParityTest {

    @Test
    fun everyCorpusCaseMatchesTheClientByteForByte() {
        val document = fixture()
        assertEquals("corpus version", 2, document["version"].asInt)
        assertEquals("the constant both sides sign with", NATIVE_SALT, document["salt5"].asString)
        val cases = document["cases"].asJsonArray
        assertEquals("case count", 6, cases.size())

        for (element in cases) {
            val case = element.asJsonObject
            val name = case["name"].asString
            val input = inputOf(case.getAsJsonObject("input"))
            val report = RunReportBuilder.build(input, case["rrid"].asString)!!
            val expected = case.getAsJsonObject("expected")

            assertEquals("$name: distance", expected["distanceMeters"].asDouble, input.distanceMeters, 0.0)
            assertEquals("$name: duration", expected["durationSeconds"].asLong, report.durationSeconds)
            assertSameText("$name: body", expected["body"].asString, report.bodyJson)
            assertSameText("$name: objectKey", expected["objectKey"].asString, report.objectKey)
            assertSameText("$name: originalSign", expected["originalSign"].asString, report.originalSign)
            assertSameText("$name: signature", expected["signature"].asString, report.signature)

            val wanted = expected.getAsJsonObject("signFields")
            assertEquals("$name: signed key set", wanted.keySet(), report.signFields.keys)
            for (key in wanted.keySet()) {
                assertEquals("$name: signed $key", wanted[key].asString, report.signFields[key])
            }

            val envelope = JsonParser.parseString(report.envelopeJson).asJsonObject
            // `run_data` is the `{allLocJson, useZip}` container; the corpus stores the inner array.
            val container = JsonParser.parseString(gunzip(envelope, "run_data")).asJsonObject
            assertSameText("$name: allLocJson", expected["runData"].asString, container["allLocJson"].asString)
            assertSameText(
                "$name: step_freq_json",
                expected["stepsPerTenSec"].asString,
                gunzip(envelope, "step_freq_json"),
            )
            assertSameText(
                "$name: speed_json",
                expected["speedPerTenSec"].asString,
                gunzip(envelope, "speed_json"),
            )
            assertSameText("$name: laps_json", expected["laps"].asString, gunzip(envelope, "laps_json"))
            assertSameText("$name: segment_json", expected["segments"].asString, gunzip(envelope, "segment_json"))
            assertSameText(
                "$name: fixed_point_json",
                expected["fivePointJson"].asString,
                gunzip(envelope, "fixed_point_json"),
            )
        }
    }

    /**
     * Byte comparison that reports the first differing offset instead of two packets. The plaintexts
     * run to tens of kilobytes and JUnit truncates a `ComparisonFailure` at the first divergence
     * anyway, so this only makes the message say where.
     */
    private fun assertSameText(label: String, expected: String, actual: String) {
        if (expected == actual) return
        var at = 0
        while (at < expected.length && at < actual.length && expected[at] == actual[at]) at++
        val from = (at - 70).coerceAtLeast(0)
        val left = expected.substring(from, (from + 160).coerceAtMost(expected.length))
        val right = actual.substring(from, (from + 160).coerceAtMost(actual.length))
        val where = "differs at " + at + " of " + expected.length + "/" + actual.length
        assertEquals(label + " " + where + " | " + left + " | " + right, expected, actual)
    }

    private fun fixture(): JsonObject {
        val candidates = listOf(
            File("core/fixtures/run_report_corpus.json"),
            File("../../core/fixtures/run_report_corpus.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("fixture missing, looked from ${File(".").absolutePath}")
        return JsonParser.parseString(file.readText(Charsets.UTF_8)).asJsonObject
    }

    private fun gunzip(envelope: JsonObject, key: String): String {
        val bytes = Base64.getDecoder().decode(envelope[key].asString)
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * The corpus `input` block as this client's own input type.
     *
     * The ten-second windows are the one thing the corpus stores raw. The three interval
     * statistics (`maxDiff`/`minDiff`/`avgDiff`) are constants now (`0 / 0 / 1000`, every row of
     * the official device records), so they come from the row defaults and the ids are the
     * production ones (`index + 1`).
     */
    private fun inputOf(json: JsonObject): RunReportInput {
        val startMillis = json["startMillis"].asLong
        val flagMillis = if (json.has("flagMillis")) json["flagMillis"].asLong else startMillis
        val windows = json.getAsJsonArray("windows").map { it.asJsonObject }
        val steps = windows.mapIndexed { index, window ->
            val stepsNum = window["stepsNum"].asInt
            StepsPerTenSec(
                stepsNum = stepsNum,
                beginTime = window["beginTime"].asLong,
                endTime = window["endTime"].asLong,
                flag = flagMillis,
                id = index + 1,
            )
        }
        val speeds = windows.mapIndexed { index, window ->
            SpeedPerTenSec(
                distance = window["distance"].asDouble,
                beginTime = window["beginTime"].asLong,
                endTime = window["endTime"].asLong,
                flag = flagMillis,
                id = index + 1,
            )
        }
        return RunReportInput(
            uuid = json["uuid"].asString,
            uid = json["uid"].asInt,
            unid = json["unid"].asInt,
            startMillis = startMillis,
            flagMillis = flagMillis,
            stopMillis = json["stopMillis"].asLong,
            runDurationMillis = if (json.has("runDurationMillis")) json["runDurationMillis"].asLong else null,
            samples = json.getAsJsonArray("samples").map { element ->
                val sample = element.asJsonObject
                TrackSample(
                    point = GeoPoint(sample["lat"].asDouble, sample["lng"].asDouble, CoordinateSystem.GCJ02),
                    timestampMillis = sample["timestampMillis"].asLong,
                    accuracyMeters = sample["accuracyMeters"].asFloat,
                    altitudeMeters = sample["altitudeMeters"].asDouble,
                    startsNewSegment = sample["startsNewSegment"].asBoolean,
                    satellites = sample["satellites"].asInt,
                    rowType = sample["rowType"].asInt,
                    locType = if (sample.has("locType")) sample["locType"].asInt else 1,
                    rowState = if (sample.has("rowState")) sample["rowState"].asInt else 1,
                    stepDistanceMeters = if (sample.has("stepDistance")) {
                        sample["stepDistance"].asDouble
                    } else {
                        0.0
                    },
                )
            },
            distanceMeters = json["distanceMeters"].asDouble,
            totalSteps = json["totalSteps"].asInt,
            address = json["address"].asString,
            fivePoints = json.getAsJsonArray("fivePoints").map { element ->
                val point = element.asJsonObject
                RunFivePoint(
                    id = point["id"].asInt,
                    name = point["name"].asString,
                    gcj02 = GeoPoint(
                        point["gcj02Lat"].asDouble,
                        point["gcj02Lng"].asDouble,
                        CoordinateSystem.GCJ02,
                    ),
                    isFixed = point["isFixed"].asBoolean,
                    passed = point["passed"].asBoolean,
                    position = point["position"].asInt,
                )
            },
            geoFencesJson = json["geoFencesJson"].asString,
            runAreaId = json["runAreaId"].asInt,
            freedomElectronicFence = json["freedomElectronicFence"].asBoolean,
            selDistance = json["selDistance"].asInt,
            policy = json["policy"].asInt,
            selRunTime = json["selRunTime"].asInt,
            timeIntervalSeconds = json["timeIntervalSeconds"].asInt,
            complete = json["complete"].asBoolean,
            unCompleteReason = json["unCompleteReason"].asInt,
            unauthorized = json["unauthorized"].asInt,
            roomId = json["roomId"].asInt,
            themeId = json["themeId"].asInt,
            goalId = json["goalId"].asInt,
            sportType = json["sportType"].asInt,
            weightKg = json["weightKg"].asDouble,
            male = json["male"].asBoolean,
            stepsPerTenSec = steps,
            speedPerTenSec = speeds,
            unqualifiedRate = json["unqualifiedRate"].asInt,
            openTimeInterval = json["openTimeInterval"].asBoolean,
            stepBottom = json["stepBottom"].asDouble,
            intervalStepModel = json["intervalStepModel"].asInt,
            speedStandard = json["speedStandard"].asInt,
            speedTop = json["speedTop"].asDouble,
            stepTop = json["stepTop"].asInt,
        )
    }

    private companion object {
        /** `RequestSigner.NATIVE_SALT`; the corpus carries it so the fixture is self-describing. */
        const val NATIVE_SALT = "2slhe02lsfiwowlcixisla_sls-_slaor"
    }
}
