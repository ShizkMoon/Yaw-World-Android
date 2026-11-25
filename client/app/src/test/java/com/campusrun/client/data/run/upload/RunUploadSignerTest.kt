package com.campusrun.client.data.run.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The two record signatures written into `api/v70260/runnings/save/record` (`.agents/knowledge/run-session-contract.md` §3.1).
 *
 * `originalSign` and `signature` are hashes of the *same* 31-field map but differ in two ways at
 * once — sort order and salt — so the vectors below are the only thing that can tell a correct
 * implementation from one that got a single detail wrong:
 *
 * - `originalSign`: keys sorted by natural `String` order, joined `k=v&…`, no salt.
 * - `signature`: keys sorted case-insensitively (`compareToIgnoreCase`), salt5 appended verbatim.
 *
 * The expected digests were computed with `python3 hashlib.md5` from the plaintext strings, not
 * by running this class. The map below is deliberately shaped so the two sorts disagree
 * (`selDistance`/`selRunTime` sort before `selectedUnid` naturally, after it ignoring case;
 * likewise `totalDis`/`totalSteps` and `uid`/`unauthorized`, `uuid`/`validDis`).
 */
class RunUploadSignerTest {
    private val fields: Map<String, String> = mapOf(
        "address" to "",
        "avgPower" to "0",
        "avgStepFreq" to "163",
        "calorie" to "0",
        "complete" to "true",
        "errorCode" to "-999",
        "faceCheck" to "0",
        "geeToken" to "",
        "getPrize" to "false",
        "goalId" to "0",
        "policy" to "1",
        "selDistance" to "2000",
        "selRunTime" to "0",
        "selectedUnid" to "3001",
        "speed" to "5333330",
        "sportType" to "1",
        "startTime" to "1761792000000",
        "status" to "0",
        "stopTime" to "1761794400000",
        "themeId" to "0",
        "totalAscent" to "0",
        "totalDis" to "2500",
        "totalSteps" to "3200",
        "totalTime" to "1800000",
        "uid" to "123456",
        "unCompleteReason" to "0",
        "unauthorized" to "0",
        "useMobilityTools" to "0",
        "uuid" to "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        "validDis" to "2500",
        "validTime" to "1800000",
    )

    @Test
    fun originalSignIsTheNaturalOrderStringWithoutASalt() {
        assertEquals(
            "89134d946e7a5b61dc88fe9a75d76961",
            RunUploadSigner.originalSign(fields),
        )
    }

    @Test
    fun signatureIsTheCaseInsensitiveOrderStringWithSalt5() {
        assertEquals(
            "800dfe3a41e5029a9778db3892c9c47a",
            RunUploadSigner.signature(fields),
        )
    }

    @Test
    fun theTwoOrdersReallyDisagreeOnThisMap() {
        // Guards the vectors above: if someone "simplifies" the signer to one sort, one of the two
        // hashes still matches and the other silently stops being checked.
        assertNotEquals(
            RunUploadSigner.originalSign(fields),
            RunUploadSigner.signature(fields),
        )
    }

    @Test
    fun anExplicitNullGoalIdIsSignedAsTheLiteralNull() {
        // `UploadSignEntity.OooO00o()` puts `String.valueOf(null)` into the map, and the null-value
        // filter in `o00O00O.OooOO0` only drops real nulls — so "goalId=null" is part of the digest.
        val withoutGoal = fields + ("goalId" to "null")

        assertEquals("6e6d227c852094ae6862b19c9720a892", RunUploadSigner.originalSign(withoutGoal))
        assertEquals("5480e96ba1fb5f9ce3bba6654aa5e194", RunUploadSigner.signature(withoutGoal))
    }

    @Test
    fun resSigningABodyDropsTheSignatureFieldAndNullValues() {
        // `signRunRecord2` signs a map that already carries the old signature; the filter removes
        // the key by name, case-insensitively, and drops values that are actually null.
        val received = fields + mapOf("signature" to "stale", "Signature" to "stale")
        val withNull = received + mapOf("uuid" to null)

        assertEquals("89134d946e7a5b61dc88fe9a75d76961", RunUploadSigner.originalSign(received))
        assertEquals("800dfe3a41e5029a9778db3892c9c47a", RunUploadSigner.signature(received))
        // Dropping uuid changes the digest, which proves real nulls do not become "null".
        assertNotEquals(RunUploadSigner.originalSign(received), RunUploadSigner.originalSign(withNull))
    }

    @Test
    fun anEmptyMapStillHashesToTheHashOfTheEmptyString() {
        // Degenerate but real: `o00O00O` returns `""` for an empty map and `OooO0o0` then appends
        // salt5, so the salted digest is MD5(salt5).
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", RunUploadSigner.originalSign(emptyMap()))
    }
}
