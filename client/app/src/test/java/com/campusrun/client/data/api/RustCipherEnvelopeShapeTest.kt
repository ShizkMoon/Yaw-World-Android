package com.campusrun.client.data.api

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The JNI encrypt call returns `{"wrapper":..,"envelope":..}`. Depending on the
 * native build the wrapper is either a nested object or a JSON string that has
 * to be parsed again, and both spellings reached RustCipher through different
 * Gson casts. jsonMemberText is the single reader for the two members.
 */
class RustCipherEnvelopeShapeTest {

    private val wrapperText =
        """{"data":"Ym9keQ==","keyDataFour":"k4","keyDataOne":"k1",""" +
            """"keyDataThree":"k3","keyDataTwo":"k2","platform":2,"timeStamp":1700000000000}"""

    private val envelopeText = """{"d":"Zm9v","h":"00","k":"YmFy","p":"101","t":"0"}"""

    @Test
    fun nestedObjectMembersAreReadAsJsonText() {
        val out = JsonParser.parseString(
            """{"wrapper":$wrapperText,"envelope":$envelopeText}""",
        ).asJsonObject

        assertEquals(wrapperText, jsonMemberText(out, "wrapper"))
        assertEquals(envelopeText, jsonMemberText(out, "envelope"))
    }

    @Test
    fun doubleEncodedStringMembersAreReadAsJsonText() {
        val quoted = JsonObject().apply {
            addProperty("wrapper", wrapperText)
            addProperty("envelope", envelopeText)
        }

        assertEquals(wrapperText, jsonMemberText(quoted, "wrapper"))
        assertEquals(envelopeText, jsonMemberText(quoted, "envelope"))
    }

    @Test
    fun eitherShapeParsesBackToTheWrapperObject() {
        val nested = JsonParser.parseString("""{"wrapper":$wrapperText}""").asJsonObject
        val quoted = JsonObject().apply { addProperty("wrapper", wrapperText) }

        for (out in listOf(nested, quoted)) {
            val wrapper = JsonParser.parseString(jsonMemberText(out, "wrapper")!!).asJsonObject
            assertEquals("k1", wrapper.getAsJsonPrimitive("keyDataOne").asString)
            assertEquals("k4", wrapper.getAsJsonPrimitive("keyDataFour").asString)
        }
    }

    @Test
    fun missingOrNullMemberIsNull() {
        val out = JsonObject().apply { add("wrapper", JsonNull.INSTANCE) }

        assertNull(jsonMemberText(out, "wrapper"))
        assertNull(jsonMemberText(out, "absent"))
    }
}
