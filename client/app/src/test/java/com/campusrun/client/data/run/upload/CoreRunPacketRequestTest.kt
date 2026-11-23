package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The one document the core and the client have to agree on before any packet exists: the request
 * JSON [CoreRunPacket.requestJson] hands to `NativeCore.buildRunPacket`.
 *
 * The corpus stores exactly that document per case (`core/src/report/corpus.rs` writes each
 * `ReportInput` through its own serde shape), so the check is: read the corpus input into this
 * client's [RunReportInput], serialise it back, and compare. A key the client forgets, renames or
 * types differently fails here instead of on a phone, where it would surface as a packet the
 * server scores differently.
 *
 * The ten-second rows are derived from the corpus `windows` the way production derives them
 * (three constants now: `0 / 0 / 1000` on every row, matching the official device records), so the columns are
 * inside the compared surface rather than sidestepped. This reader is a copy of the one in
 * `RunReportCorpusParityTest` on purpose: that test is the oracle for the packet bytes and stays
 * frozen while the wire shape is checked here.
 *
 * The client spells out three keys the corpus leaves to serde's defaults: `flagMillis` (absent when
 * the record had no separate stamp, and then the core falls back to `startMillis`), and each
 * window's `id` and `flag` (absent in the corpus, and then the core writes the row number and
 * `flagMillis`). [RunReportInput] has no null state for any of them, and a row's own `id`/`flag` are
 * what the stored packet contains, so the request writes them; the comparison therefore strips
 * exactly those three keys and asserts the rest is the corpus document, unchanged.
 */
class CoreRunPacketRequestTest {

    @Test
    fun everyCorpusInputSurvivesTheRoundTripThroughTheClient() {
        val corpus = fixture()
        val salt5 = corpus["salt5"].asString
        val cases = corpus.getAsJsonArray("cases")
        for (element in cases) {
            val case = element.asJsonObject
            val name = case["name"].asString
            val expected = case.getAsJsonObject("input").deepCopy()
            // `flagMillis` 是 client 必写、语料可缺的第三个键：缺了就是 `startMillis`，所以先把它
            // 归一成同一个数再比其余部分。
            val expectedFlag = if (expected.has("flagMillis")) {
                expected.remove("flagMillis").asLong
            } else {
                expected["startMillis"].asLong
            }
            val text = CoreRunPacket.requestJson(inputOf(case.getAsJsonObject("input")), case["rrid"].asString)
            assertNotNull("$name: the corpus windows must be expressible as core windows", text)
            val request = JsonParser.parseString(text).asJsonObject
            assertEquals("$name: rrid", case["rrid"].asString, request["rrid"].asString)
            assertEquals("$name: salt5", salt5, request["salt5"].asString)
            assertEquals(
                "$name: flagMillis",
                expectedFlag,
                request.getAsJsonObject("input")["flagMillis"].asLong,
            )
            assertEquals("$name: input", expected, corpusShapeOf(request.getAsJsonObject("input")))
        }
    }

    /**
     * Two 10-second columns that disagree cannot be projected onto core's one-row-per-window model.
     * Refusing here is what keeps the fallback honest: the alternative is a packet whose
     * `step_freq_json` / `speed_json` do not match the rows the run was stored with.
     */
    @Test
    fun aRowPairThatDisagreesIsRefused() {
        val case = fixture().getAsJsonArray("cases")[0].asJsonObject["input"].asJsonObject
        val longer = inputOf(case).let { input ->
            input.copy(speedPerTenSec = input.speedPerTenSec + input.speedPerTenSec.last())
        }
        assertNull(CoreRunPacket.requestJson(longer, "0"))

        val shifted = inputOf(case).let { input ->
            val moved = input.speedPerTenSec.first().copy(endTime = input.speedPerTenSec.first().endTime + 1)
            input.copy(speedPerTenSec = listOf(moved) + input.speedPerTenSec.drop(1))
        }
        assertNull(CoreRunPacket.requestJson(shifted, "0"))

        val splitFlag = inputOf(case).let { input ->
            val flagged = input.speedPerTenSec.first().copy(flag = input.flagMillis + 1)
            input.copy(speedPerTenSec = listOf(flagged) + input.speedPerTenSec.drop(1))
        }
        assertNull(CoreRunPacket.requestJson(splitFlag, "0"))

        val splitId = inputOf(case).let { input ->
            val renumbered = input.speedPerTenSec.first().copy(id = 99)
            input.copy(speedPerTenSec = listOf(renumbered) + input.speedPerTenSec.drop(1))
        }
        assertNull(CoreRunPacket.requestJson(splitId, "0"))
    }

    /** A sample whose platform gave no accuracy or altitude leaves the keys out, as serde expects. */
    @Test
    fun aSampleWithoutMeasurementsOmitsThem() {
        val case = fixture().getAsJsonArray("cases")[0].asJsonObject["input"].asJsonObject
        val input = inputOf(case).let { base ->
            base.copy(
                samples = base.samples.map { it.copy(accuracyMeters = Float.NaN, altitudeMeters = Double.NaN) },
            )
        }
        val request = JsonParser.parseString(
            CoreRunPacket.requestJson(input, "0")!!,
        ).asJsonObject
        val sample = request.getAsJsonObject("input").getAsJsonArray("samples")[0].asJsonObject
        assertEquals(false, sample.has("accuracyMeters"))
        assertEquals(false, sample.has("altitudeMeters"))
        assertEquals(true, sample.has("satellites"))
    }

    // ---- corpus readers ------------------------------------------------------

    /**
     * The request input with the three client-spelled keys removed: `flagMillis`, and every window's
     * `id` / `flag`. What is left has to equal the corpus document byte for byte, key for key.
     */
    private fun corpusShapeOf(input: JsonObject): JsonObject {
        val copy = input.deepCopy()
        val flagMillis = copy.remove("flagMillis").asLong
        val windows = copy.getAsJsonArray("windows")
        for (index in 0 until windows.size()) {
            val row = windows[index].asJsonObject
            // 行号从 1 起连续（真机记录的行号起点任意但从不为 0），所以第 index 行就是 index + 1。
            assertEquals("window $index id", (index + 1).toLong(), row.remove("id").asLong)
            assertEquals("window $index flag", flagMillis, row.remove("flag").asLong)
        }
        return copy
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
}
