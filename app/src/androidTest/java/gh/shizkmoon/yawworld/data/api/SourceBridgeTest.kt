package gh.shizkmoon.yawworld.data.api

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The `source/` layer's JNI entry point (`geojson`), on a device.
 *
 * `cargo test` already pins what each one does to a scripted `HttpClient`. What it cannot answer is
 * whether the symbols are in the shipped `.so` and whether the JNI signatures line up — a wrong
 * parameter type or a forgotten `#[no_mangle]` compiles fine and fails at the first call, on the
 * device, in front of a runner.
 *
 * So the assertions here are about the seam, not the semantics:
 *
 * - every symbol resolves (a missing one throws `UnsatisfiedLinkError`, which fails the test);
 * - each one answers the documented JSON shape;
 * - the inputs that need no network are the ones used, so this test does not depend on OSM being
 *   reachable from the emulator. A refused input proves the wiring without a request leaving the
 *   process.
 *
 * The network paths themselves are covered by `cargo test` against a scripted client and by live
 * use; making this test depend on a third-party host would turn someone else's outage into a red
 * build.
 */
@RunWith(AndroidJUnit4::class)
class SourceBridgeTest {

    private fun parse(text: String) = JsonParser.parseString(text).asJsonObject

    @Test
    fun everySourceSymbolIsInTheShippedLibrary() {
        // `version()` first: if the whole library failed to load, this is the failure that explains
        // every other one, and it names the version the `.so` was built from.
        assertTrue(NativeCore.version(), NativeCore.version().startsWith("0.1.0+"))

        // A refused input still proves the symbol resolved and the signature matched: the answer is
        // this layer's own `{"error":..}`, not `UnsatisfiedLinkError`. (The reverse geocoders
        // retired with the runtime geocode chain, 2026-12-14 — `geojson` is the one left.)
        assertTrue(parse(NativeSource.geojson("{}")).has("error"))
    }

    @Test
    fun theGeojsonEntryPointRefusesAMissingUrl() {
        val answer = parse(NativeSource.geojson("{}"))
        assertEquals("missing url", answer["error"].asString)
    }

}
