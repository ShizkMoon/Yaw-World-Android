package com.campusrun.client.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The prefill file is pushed to a device from outside every repository, so the only contract the
 * repo can pin is the JSON shape: both fields required, values verbatim, anything malformed
 * meaning "no prefill" rather than a crash on the login screen.
 */
class TestAccountTest {
    @Test
    fun parseReturnsBothFieldsVerbatim() {
        // No trimming on purpose: a password with surrounding spaces is that password.
        assertEquals(
            " 20231234" to "p@ss word ",
            TestAccount.parse("""{"account":" 20231234","password":"p@ss word "}"""),
        )
    }

    @Test
    fun missingEitherFieldMeansNoPrefill() {
        assertNull(TestAccount.parse("""{"account":"20231234"}"""))
        assertNull(TestAccount.parse("""{"password":"pw"}"""))
        assertNull(TestAccount.parse("{}"))
    }

    @Test
    fun malformedJsonMeansNoPrefill() {
        assertNull(TestAccount.parse("not json at all"))
        assertNull(TestAccount.parse("""{"account":{"x":1},"password":"pw"}"""))
    }

    @Test
    fun numericAccountIsAcceptedAsString() {
        // Gson converts a JSON number primitive to its string form; a student number written
        // unquoted must still prefill.
        assertEquals("20231234" to "pw", TestAccount.parse("""{"account":20231234,"password":"pw"}"""))
    }

    @Test
    fun emptyValuesAreTreatedAsAbsent() {
        assertNull(TestAccount.parse("""{"account":"","password":"pw"}"""))
        assertNull(TestAccount.parse("""{"account":"a","password":""}"""))
    }
}
