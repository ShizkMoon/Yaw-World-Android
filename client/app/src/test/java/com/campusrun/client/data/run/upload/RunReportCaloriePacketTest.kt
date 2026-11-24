package com.campusrun.client.data.run.upload

import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The packet-level calorie wiring: the signed map and the body must carry the same integer, and
 * the integer must be the per-10-second accumulation (zero when the run has no windows).
 *
 * **The arithmetic itself is not re-tested here.** It moved to campusrun-core with the rest of the
 * packet (`core/src/data/calorie.rs`), whose `#[test]` set pins every hand-computed expectation the
 * old Kotlin oracle used to verify — the MET table with `Math.rint` half-to-even, the 12 min/km
 * walk branch for segments under 10 m, the Jensen counter-example (order of the rows moves the
 * answer), the 67/54 kg fallback, and the tail segment that is never billed. This JVM test runs the
 * real core through the desktop DLL, so the wiring it checks — one value, two writers — is the only
 * thing the JVM side can add.
 */
class RunReportCaloriePacketTest {

    /** A `speed_json` row worth `distance` metres in its 10-second window. */
    private fun row(distance: Double) = SpeedPerTenSec(distance = distance)

    /**
     * Core's window model carries both columns of a window, and the production sampler writes them
     * as a pair — so the fixture does too. `calorie` reads only the distances; the step rows ride
     * along with zero steps, which is what a stationary window records.
     */
    private fun inputOf(rows: List<SpeedPerTenSec>, durationMillis: Long = rows.size * 10_000L) =
        RunReportInput(
            uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            uid = 123456,
            unid = 3001,
            startMillis = 1_761_792_000_000L,
            stopMillis = 1_761_792_000_000L + durationMillis,
            runDurationMillis = durationMillis,
            samples = emptyList(),
            distanceMeters = 250.0,
            totalSteps = 300,
            selDistance = 1_500,
            policy = 1,
            male = true,
            stepsPerTenSec = List(rows.size) { StepsPerTenSec(beginTime = 0, endTime = 0) },
            speedPerTenSec = rows,
        )

    /** 10 rows of 25 m: the core's own fixture, 16 kcal at the 67 kg fallback. */
    @Test
    fun thePacketCarriesTheCoreCalorieFigure() {
        val report = RunReportBuilder.build(inputOf(List(10) { row(25.0) }), rrid = "0")!!

        assertEquals("16", report.signFields["calorie"])
        val body = JsonParser.parseString(report.bodyJson).asJsonObject
        assertEquals(16, body.get("calorie").asInt)
    }

    /** No windows → no stored `RunConsumption` row → the packet signs 0, not a whole-run figure. */
    @Test
    fun aRunWithNoTenSecondRowSignsZeroCalorie() {
        val report = RunReportBuilder.build(inputOf(emptyList()), rrid = "0")!!

        assertEquals("0", report.signFields["calorie"])
        assertEquals(0, JsonParser.parseString(report.bodyJson).asJsonObject.get("calorie").asInt)
    }

    /** The two writers read one number: `calorie` is computed once, in core, for both. */
    @Test
    fun theBodyAndTheSignedMapShareOneCalorieValue() {
        val report = RunReportBuilder.build(inputOf(List(10) { row(25.0) }), rrid = "0")!!
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals(body.get("calorie").asInt.toString(), report.signFields["calorie"])

        // A different run shape must not show a zero: three rows of real distance over 30 s.
        val withRows = RunReportBuilder.build(
            inputOf(List(3) { row(41.5) }, durationMillis = 30_000L),
            rrid = "0",
        )!!
        val withRowsBody = JsonParser.parseString(withRows.bodyJson).asJsonObject
        assertTrue("three rows must burn something", withRowsBody.get("calorie").asInt > 0)
        assertEquals(withRowsBody.get("calorie").asInt.toString(), withRows.signFields["calorie"])
    }
}
