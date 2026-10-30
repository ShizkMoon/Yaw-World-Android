package com.campusrun.client.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The per-request `sign` of the run endpoints (docs/25 §3):
 *
 * ```
 * base = ("https://run.gxapp.iydsj.com" + path).replace("https", "http")
 * sign = MD5_hex_lower(base + salt5)
 * ```
 *
 * §3.3 of docs/25 lists two pre-computed values; both are used verbatim here as test vectors so a
 * refactor of the scheme (double `https`→`http`, upper-case hex, a trailing separator) cannot
 * pass unnoticed.
 */
class RunChainSignTest {
    @Test
    fun distance2000MatchesTheDocumentedVector() {
        assertEquals(
            "45732c140c185c94e096316a297a6065",
            RequestSigner.pathSign("/api/v560/get/1/distance/2000"),
        )
    }

    @Test
    fun destinationRunPointsMatchesTheDocumentedVector() {
        assertEquals(
            "959eb81bf04b7cf124f1a7c58ff5e7c0",
            RequestSigner.pathSign("/api/v560/get/destinationRun/points"),
        )
    }

    @Test
    fun distance1500MatchesTheIndependentlyComputedValue() {
        assertEquals(
            "aaea477fee58402c79f9f4d1bbcff3c5",
            RequestSigner.pathSign("api/v560/get/1/distance/1500"),
        )
    }

    @Test
    fun theLeadingSlashIsOptionalButNotIgnored() {
        assertEquals(
            RequestSigner.pathSign("/api/v560/get/1/distance/2000"),
            RequestSigner.pathSign("api/v560/get/1/distance/2000"),
        )
        assertNotEquals(
            "the path is part of the digest",
            RequestSigner.pathSign("/api/v560/get/1/distance/2000"),
            RequestSigner.pathSign("/api/v560/get/1/distance/2001"),
        )
    }

    @Test
    fun theSignIsThirtyTwoLowercaseHexCharacters() {
        val sign = RequestSigner.pathSign("/api/v560/get/1/distance/2000")

        assertEquals(32, sign.length)
        assertEquals(sign.lowercase(), sign)
    }

    @Test
    fun pathSignDoesNotNeedTheSessionSaltToBeSwappedOut() {
        // The body sign always uses salt5, not the token salt override: passing another salt must
        // produce a different digest, proving the salt is really appended.
        assertNotEquals(
            RequestSigner.pathSign("/api/v560/get/1/distance/2000"),
            RequestSigner.pathSign("/api/v560/get/1/distance/2000", salt = RequestSigner.FALLBACK_SALT),
        )
    }
}
