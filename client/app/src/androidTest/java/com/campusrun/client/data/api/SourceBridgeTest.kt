package com.campusrun.client.data.api

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The `source/` layer's four JNI entry points, on a device.
 *
 * `cargo test` already pins what each one does to a mocked `HttpClient`. What it cannot answer is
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
 * The network paths themselves are covered by `cargo test` against a mock and by live use; making
 * this test depend on a third-party host would turn someone else's outage into a red build.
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
        // this layer's own `{"error":..}`, not `UnsatisfiedLinkError`.
        assertTrue(parse(NativeCore.sourceAmap("{}")).has("error"))
        assertTrue(parse(NativeCore.sourceNominatim("{}")).has("error"))
        assertTrue(parse(NativeCore.sourceCatalog("{}")).has("ok"))
        assertTrue(parse(NativeCore.sourceGeojson("{}")).has("error"))
        assertTrue(parse(NativeCore.sourceOverpass("{}")).has("error"))
    }

    @Test
    fun aCoordinateOutsideTheGateIsAnsweredWithoutARequest() {
        // `lat > 1 && lng > 1` is the official gate. (0, 0) never leaves the process, so this is the
        // one geocoder case that is both meaningful and network-free.
        for (symbol in listOf("amap", "nominatim")) {
            val request = if (symbol == "amap") {
                """{"lat":0,"lng":0,"key":"x"}"""
            } else {
                """{"lat":0,"lng":0}"""
            }
            val answer = parse(
                if (symbol == "amap") {
                    NativeCore.sourceAmap(request)
                } else {
                    NativeCore.sourceNominatim(request)
                },
            )
            assertFalse("$symbol should refuse the coordinate: $answer", answer["ok"].asBoolean)
            assertTrue("$symbol carries a failure sentence", answer.has("failure"))
        }
    }

    @Test
    fun theManifestEntryPointAnswersItsDocumentedShape() {
        // A URL that cannot resolve: the answer must be the structured "unreachable", not a throw
        // and not an empty object. That is the difference the Kotlin caller branches on.
        val answer = parse(
            NativeCore.sourceCatalog("""{"url":"https://invalid.invalid/none.json","timeoutMillis":2000}"""),
        )
        assertFalse(answer["ok"].asBoolean)
        assertEquals("unreachable", answer["reason"].asString)
        assertTrue(answer.has("failure"))
    }

    @Test
    fun theGeojsonEntryPointRefusesAMissingUrl() {
        val answer = parse(NativeCore.sourceGeojson("{}"))
        assertEquals("missing url", answer["error"].asString)
    }

    @Test
    fun theOverpassEntryPointRefusesAMissingQuery() {
        val answer = parse(NativeCore.sourceOverpass("{}"))
        assertEquals("missing query", answer["error"].asString)
    }
}
