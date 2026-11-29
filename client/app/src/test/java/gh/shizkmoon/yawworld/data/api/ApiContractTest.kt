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
 * of `core/src/api/endpoints.rs` and core builds the request. Two defects remain possible on this
 * side — a row name that core does not have (a runtime "unknown endpoint") and a row name that two
 * methods share (one call would silently answer for the other). Both are checked here against the
 * actual Rust table, so the test fails in the same run that introduces the typo.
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
        // new row in core/src/api/endpoints.rs.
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
        val file = File(repoRoot(), "core/src/api/endpoints.rs")
        assumeTrue("core endpoint table not present at $file", file.isFile)
        val pattern = Regex("""\b(?:get|post|put)(?:_query|_path)?\(\s*"([A-Za-z]+)"""")
        return pattern.findAll(file.readText()).map { it.groupValues[1] }.toSet()
    }

    private fun gatewaySource(): String = File(gatewayDir(), "CoreGateway.kt").readText()

    private fun sportsWorldApiSource(): String = File(gatewayDir(), "SportsWorldApi.kt").readText()

    private fun gatewayDir(): File {
        val file = File(repoRoot(), "client/app/src/main/java/gh/shizkmoon/yawworld/data/api")
        assumeTrue("client api sources not present at $file", file.isDirectory)
        return file
    }

    /** `client/app` is the unit test's working directory; walk up to the repo root. */
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "core/src/api/endpoints.rs").isFile) return dir
            dir = dir.parentFile
        }
        return File(".").absoluteFile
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
