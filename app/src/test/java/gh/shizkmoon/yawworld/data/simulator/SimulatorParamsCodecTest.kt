package gh.shizkmoon.yawworld.data.simulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The record page's parameter blob is plain JSON; the round trip and the damaged-blob paths are
 * pinned here so a restore never turns a broken store into a half-readable plan (the same
 * posture as `TrackStoreTest` for the run records).
 */
class SimulatorParamsCodecTest {

    @Test
    fun roundTripKeepsBothHalves() {
        val original = SimulatorParams(
            distanceKm = 5.5f,
            physio = mapOf(
                "runSpeedMps" to 2.1f,
                "staminaM" to 1200f,
                "staminaDecay" to 0.85f,
            ),
        )

        val restored = SimulatorParamsCodec.decode(SimulatorParamsCodec.encode(original))

        assertEquals(original, restored)
    }

    @Test
    fun aHalfIsRestorableOnItsOwn() {
        // The distance half only: the physio sliders stay on their defaults on restore.
        val distanceOnly = SimulatorParams(distanceKm = 3f)

        val restored = SimulatorParamsCodec.decode(SimulatorParamsCodec.encode(distanceOnly))

        assertEquals(distanceOnly, restored)
        assertNull(restored!!.physio)
    }

    @Test
    fun damagedAndEmptyBlobsReadAsNothingRemembered() {
        assertNull(SimulatorParamsCodec.decode(null))
        assertNull(SimulatorParamsCodec.decode(""))
        assertNull(SimulatorParamsCodec.decode("   "))
        assertNull(SimulatorParamsCodec.decode("{not json"))
        // A JSON document without either field carries no plan to restore.
        assertNull(SimulatorParamsCodec.decode("""{"other":"stuff"}"""))
    }

    /**
     * Gson builds a numeric map's values as `Double`; the decode re-types them to `Float` so the
     * restore never throws `ClassCastException` at the first unboxing (found by the device test
     * after the JVM round trip missed it — the in-memory fake skipped Gson entirely).
     */
    @Test
    fun aGsonWrittenBlobRestoresAsFloatsNotDoubles() {
        // Encode goes through the same Gson, so the blob here is the real disk shape.
        val blob = SimulatorParamsCodec.encode(
            SimulatorParams(
                distanceKm = 4.5f,
                physio = mapOf(
                    "runSpeedMps" to 2.8341463f,
                    "walkSpeedMps" to 1.7f,
                    "staminaM" to 800f,
                ),
            ),
        )

        val restored = SimulatorParamsCodec.decode(blob)!!

        assertEquals(4.5f, restored.distanceKm!!, 1e-6f)
        assertEquals(2.8341463f, restored.physio!!.getValue("runSpeedMps"), 1e-6f)
        assertEquals(1.7f, restored.physio!!.getValue("walkSpeedMps"), 1e-6f)
        assertEquals(800f, restored.physio!!.getValue("staminaM"), 1e-6f)
    }

    /**
     * A blob Gson cannot bind at the field level (a string where the map expects numbers) reads
     * as nothing remembered — the same posture as any other damaged blob.
     */
    @Test
    fun aBlobWithNonNumericValuesReadsAsNothingRemembered() {
        assertNull(
            SimulatorParamsCodec.decode(
                """{"distanceKm":3.0,"physio":{"runSpeedMps":"fast","staminaM":1200.0}}""",
            ),
        )
    }
}
