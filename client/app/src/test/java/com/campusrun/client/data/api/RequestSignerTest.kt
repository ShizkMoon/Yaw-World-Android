package com.campusrun.client.data.api

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestSignerTest {
    @Test
    fun defaultSaltUsesNativeVectorFromDocs() {
        val preSign = RequestSigner.preSign(
            uid = 12345,
            token = "abc",
            timeStamp = "1700000000000",
        )

        assertEquals(
            "timeStamp=1700000000000&token=abc&uid=123452slhe02lsfiwowlcixisla_sls-_slaor",
            preSign,
        )
        assertEquals(
            "e562c357b803321d3641cc02f21bd798",
            RequestSigner.tokenSign(12345, "abc", "1700000000000"),
        )
    }

    @Test
    fun fallbackSaltKeepsAmpersandBeforeMd5() {
        val preSign = RequestSigner.preSign(
            uid = 12345,
            token = "abc",
            timeStamp = "1700000000000",
            salt = RequestSigner.FALLBACK_SALT,
        )

        assertEquals("timeStamp=1700000000000&token=abc&uid=12345&wh2016_swcampus", preSign)
        assertEquals(
            "aa1f7e621b1990a3ac35be4c812fbb8b",
            RequestSigner.tokenSign(
                12345,
                "abc",
                "1700000000000",
                salt = RequestSigner.FALLBACK_SALT,
            ),
        )
    }

    @Test
    fun overrideAliasesSelectKnownSaltsAndLiteralsPassThrough() {
        assertEquals(RequestSigner.NATIVE_SALT, RequestSigner.resolveSalt(null))
        assertEquals(RequestSigner.NATIVE_SALT, RequestSigner.resolveSalt("native"))
        assertEquals(RequestSigner.FALLBACK_SALT, RequestSigner.resolveSalt("fallback"))
        assertEquals(
            "&wh2016_swcampus",
            RequestSigner.resolveSalt("&wh2016_swcampus"),
        )
        assertEquals("custom-salt", RequestSigner.resolveSalt("custom-salt"))
    }
}
