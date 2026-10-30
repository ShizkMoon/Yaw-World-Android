package com.campusrun.client.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * The wire contract the Retrofit interface encodes: verb, path and query-parameter names.
 *
 * These are the parts a scripted fake cannot catch — a fake `campusZoneList` answers regardless of
 * whether the real annotation POSTs to a 404 path (which is exactly the defect the live run
 * found). Reflecting on the annotations pins them without a server.
 */
class ApiContractTest {
    private fun method(name: String) = SportsWorldApi::class.java.methods
        .first { it.name == name }

    /** Suspend functions carry a trailing `Continuation`; only the declared parameters matter. */
    private fun declaredParameters(name: String) = method(name).parameters
        .filterNot { it.type.name == "kotlin.coroutines.Continuation" }

    @Test
    fun campusZoneListIsAGetWithTheUnidQuery() {
        val method = method("campusZoneList")

        assertEquals("api/v61101/campus/zonelist", method.getAnnotation(GET::class.java).value)
        val parameter = declaredParameters(method.name).single()
        assertEquals("unid", parameter.getAnnotation(Query::class.java).value)
        assertEquals(String::class.java, parameter.type)
    }

    @Test
    fun homePageIsAPostAndCarriesNeitherQueryNorPathParameters() {
        val method = method("homePage")

        assertEquals("api/v77/home/page", method.getAnnotation(POST::class.java).value)
        assertEquals(1, declaredParameters("homePage").size)
    }

    @Test
    fun homePageBaseUserInfoSendsTheUidAsAString() {
        val method = method("homePageBaseUserInfo")

        assertEquals("api/v76/user/homePageBaseUserInfo", method.getAnnotation(GET::class.java).value)
        val parameter = declaredParameters(method.name).single()
        assertEquals("uid", parameter.getAnnotation(Query::class.java).value)
        assertEquals(
            "uid is a string on the wire; an Int parameter would fail on a non-numeric id",
            String::class.java,
            parameter.type,
        )
    }

    /** `runModePolicy` is the only source of the run mode; the verb and path are the contract. */
    @Test
    fun runModePolicyIsAPostWithoutParameters() {
        assertEquals(
            "api/v70103/runModePolicy",
            method("runModePolicy").getAnnotation(POST::class.java).value,
        )
        assertEquals(1, declaredParameters("runModePolicy").size)
    }

    /** `{distance}` must be the path segment, not a query parameter. */
    @Test
    fun runDistancePointsPutsTheDistanceInThePath() {
        val method = method("runDistancePoints")

        assertEquals("api/v560/get/1/distance/{distance}", method.getAnnotation(POST::class.java).value)
        val distance = declaredParameters(method.name).first()
        assertEquals("distance", distance.getAnnotation(Path::class.java).value)
        assertEquals(Int::class.javaPrimitiveType, distance.type)
    }

    /** The polygons come from here; `campus/zonelist` has none. */
    @Test
    fun runGeoFencesIsAPostToTheGeofencePath() {
        assertEquals(
            "api/v1/getGeoFenceForRun",
            method("runGeoFences").getAnnotation(POST::class.java).value,
        )
    }

    @Test
    fun semesterSummaryAndInfoArePostsWithNoPathParameters() {
        assertEquals(
            "api/v55/runnings/recordssummary/semester",
            method("semesterRunSummary").getAnnotation(POST::class.java).value,
        )
        assertEquals(
            "api/v41/running/getPersonalSemesterInfo",
            method("semesterInfo").getAnnotation(POST::class.java).value,
        )
        assertEquals(1, declaredParameters("semesterRunSummary").size)
    }
}
