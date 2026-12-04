package gh.shizkmoon.yawworld.data.api

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Kotlin-to-core row contract.
 *
 * After the thin-shell cutover the client no longer carries paths, verbs or headers: it names a row
 * of the Rust endpoint table ([yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol),
 * `src/api/endpoints.rs`) and core builds the request. Two defects remain possible on this
 * side — a row name that core does not have (a runtime "unknown endpoint") and a row name that two
 * methods share (one call would silently answer for the other). Both are checked here against the
 * actual Rust table, so the test fails in the same run that introduces the typo. The core lives in
 * its own repository now, so the table is found through `YAW_WORLD_PROTOCOL_HOME` (the yaw-world-protocol
 * checkout); unset, the cross-repo assertions are skipped instead of guessed.
 */
class ApiContractTest {
    @Test
    fun everyGatewayRowExistsInTheCoreTable() {
        val coreRows = coreEndpointNames()
        assertTrue("core endpoint table looks empty: $coreRows", coreRows.size > 20)

        val (gateway, unknown) = gatewayRows().partition { it in coreRows }

        assertEquals("rows CoreGateway names but core does not have: $unknown", emptyList<String>(), unknown)
        assertEquals("CoreGateway row names are not unique", gateway.toSet().size, gateway.size)
    }

    @Test
    fun theGatewayRowSetIsThePinnedOne() {
        // A change here is a change to the wire surface; it must be deliberate and paired with a
        // new row in yaw-world-protocol/src/api/endpoints.rs.
        assertEquals(EXPECTED_ROWS, gatewayRows().toSortedSet().toList())
    }

    @Test
    fun theInterfaceSourceCarriesNoHttpClientOfItsOwn() {
        val source = sportsWorldApiSource()
        listOf("retrofit2", "okhttp3", "ResponseBody", "RequestBody").forEach { banned ->
            assertFalse("SportsWorldApi.kt must not mention $banned", source.contains(banned))
        }
    }

    /** Row names handed to `CoreGateway.call("...")`, in source order. */
    private fun gatewayRows(): List<String> {
        val source = gatewaySource()
        val pattern = Regex("""call\(\s*"([A-Za-z]+)"""")
        return pattern.findAll(source).map { it.groupValues[1] }.toList()
    }

    /** The first string literal of every `get(...)`/`post(...)` row in the Rust table. */
    private fun coreEndpointNames(): Set<String> {
        val file = coreRepoRoot()?.let { File(it, "src/api/endpoints.rs") }
        assumeTrue(
            "yaw-world-protocol checkout not found; set YAW_WORLD_PROTOCOL_HOME to run this assertion",
            file?.isFile == true,
        )
        val pattern = Regex("""\b(?:get|post|put)(?:_query|_path)?\(\s*"([A-Za-z]+)"""")
        return pattern.findAll(file!!.readText()).map { it.groupValues[1] }.toSet()
    }

    private fun gatewaySource(): String = File(gatewayDir(), "CoreGateway.kt").readText()

    private fun sportsWorldApiSource(): String = File(gatewayDir(), "SportsWorldApi.kt").readText()

    /** `app` is the unit test's working directory; walk up to the repo root. */
    private fun gatewayDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main/java/gh/shizkmoon/yawworld/data/api")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        val fallback = File("app/src/main/java/gh/shizkmoon/yawworld/data/api")
        assumeTrue("app api sources not present at $fallback", fallback.isDirectory)
        return fallback
    }

    /** The yaw-world-protocol checkout, pointed at by `YAW_WORLD_PROTOCOL_HOME`; null when unset. */
    private fun coreRepoRoot(): File? {
        val home = System.getenv("YAW_WORLD_PROTOCOL_HOME") ?: return null
        val dir = File(home).absoluteFile
        return if (dir.isDirectory) dir else null
    }

    private companion object {
        private val EXPECTED_ROWS = listOf(
            "cancelStudentClass",
            "checkGeeUse",
            "chooseStudentClass",
            "destinationRunPoints",
            "fivePoint",
            "geevalidate",
            "geofence",
            "gmttime",
            "homePage",
            "homePageBaseUserInfo",
            "logout",
            "obsTicket",
            "originalSign",
            "personalSemesterInfo",
            "recordDetail",
            "records",
            "runModePolicy",
            "saveRecord",
            "semesterSummary",
            "studentClass",
            "userInfo",
            "zonelist",
        )
    }
}
