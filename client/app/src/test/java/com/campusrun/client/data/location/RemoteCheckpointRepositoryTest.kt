package com.campusrun.client.data.location

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.RequestSigner
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.run.RunPolicy
import com.campusrun.client.data.run.RunPolicyParser
import com.campusrun.client.data.run.RunPolicyRepository
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * The live run chain: policy → fence → points, with **no bundled fallback**.
 *
 * The defect this pins: the old repository answered every error with the points from
 * `assets/campus-zones.json`, so a run "passed" fake checkpoints while the real route was a 404.
 * Each failure mode below must come back as a failure whose sentence the UI can show verbatim.
 */
class RemoteCheckpointRepositoryTest {
    private val policyOne = """
        {"error":10000,"data":{"policy":1,"runRuleModel":{"minDistance":1500},
         "runAreaModels":[{"id":77,"valid":true,"select":true,"name":"东区操场","fenceIds":[1421]}]}}
    """.trimIndent()

    @Test
    fun policyTwoStopsBeforeAnyPointRequestAndSaysWhy() = runTest {
        val api = FakeApi(policyBody = """
            {"error":10000,"data":{"policy":2,"runRuleModel":{"minDistance":3000},
             "runAreaModels":[{"id":31,"valid":true,"select":true,"name":"定点区","fenceIds":[1421]}],
             "message":"该校未开定点跑"}}
        """.trimIndent())

        val result = repository(api).load(anchor)

        val error = result.exceptionOrNull() as RunChainUnavailable
        assertEquals(RunChainStage.MODE_UNAVAILABLE, error.stage)
        assertEquals("该校未开定点跑", error.message)
        assertEquals(0, api.geoFenceCalls)
        assertEquals(0, api.pointCalls)
    }

    @Test
    fun a404OnThePointRouteIsAReadableFailureAndNotBundledPoints() = runTest {
        val api = FakeApi(
            policyBody = policyOne,
            pointResponse = Response.error(404, "".toResponseBody(JSON.toMediaType())),
        )

        val result = repository(api).load(anchor)

        assertTrue("no fallback zone may be returned", result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("got: $message", message.contains("拿不到点位"))
        assertFalse("raw status leaked: $message", message.contains("HTTP 404"))
        assertEquals(RunChainStage.POINTS, (result.exceptionOrNull() as RunChainUnavailable).stage)
    }

    @Test
    fun aPolicyFailureKeepsTheServerMessageAndStopsTheChain() = runTest {
        val api = FakeApi(policyResponse = errorResponse(401))

        val result = repository(api).load(anchor)

        val error = result.exceptionOrNull() as RunChainUnavailable
        assertEquals(RunChainStage.POLICY, error.stage)
        assertFalse("raw status leaked: ${error.message}", error.message.orEmpty().contains("HTTP 401"))
        assertEquals(0, api.geoFenceCalls)
        assertEquals(0, api.pointCalls)
    }

    @Test
    fun aFenceFailureStopsBeforeThePointRequest() = runTest {
        val api = FakeApi(policyBody = policyOne, fenceResponse = Response.error(404, "".toResponseBody(JSON.toMediaType())))

        val result = repository(api).load(anchor)

        val error = result.exceptionOrNull() as RunChainUnavailable
        assertEquals(RunChainStage.FENCE, error.stage)
        assertTrue(error.message.orEmpty().contains("跑区围栏"))
        assertEquals(0, api.pointCalls)
    }

    @Test
    fun anEmptyPointListIsAFailureNotAnEmptyRun() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = """{"error":10000,"data":null}""")

        val result = repository(api).load(anchor)

        assertEquals(RunChainStage.POINTS, (result.exceptionOrNull() as RunChainUnavailable).stage)
        assertEquals("服务端没有返回可用点位", result.exceptionOrNull()?.message)
    }

    /**
     * P2 (run-start e2e, 2026-10-30): the fence answered 200 with ring 1421 and the point request
     * then failed; the failure used to carry nothing, so the UI dropped the fence as well and the
     * map stayed blank. The fence must survive the failure as `partial`, without any points.
     */
    @Test
    fun aPointFailureStillCarriesTheFenceThatWasAlreadyFetched() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = """{"error":10000,"data":{"pointsResModels":[]}}""")

        val error = repository(api).load(anchor).exceptionOrNull() as RunChainUnavailable

        assertEquals(RunChainStage.POINTS, error.stage)
        val partial = error.partial
        assertNotNull("the fence the server sent must not be dropped", partial)
        assertEquals(1421, partial!!.fence?.id)
        assertEquals(4, partial.fence?.boundary?.size)
        // Fence yes, points no: the map draws, the start button does not.
        assertTrue(partial.zone?.boundary?.isNotEmpty() == true)
        assertTrue(partial.checkpoints.isEmpty())
        assertEquals("跑区已拿到，服务端没有返回可用点位", error.pointsOnly())
    }

    @Test
    fun aFenceFailureHasNothingPartialToCarry() = runTest {
        val api = FakeApi(policyBody = policyOne, fenceResponse = Response.error(404, "".toResponseBody(JSON.toMediaType())))

        val error = repository(api).load(anchor).exceptionOrNull() as RunChainUnavailable

        assertNull(error.partial)
        assertEquals(error.message, error.pointsOnly())
    }

    @Test
    fun a10137KeepsTheServerWording() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = """{"error":10137,"message":"请求不合法","data":null}""")

        val result = repository(api).load(anchor)

        assertEquals("请求不合法", result.exceptionOrNull()?.message)
        assertEquals(RunChainStage.POINTS, (result.exceptionOrNull() as RunChainUnavailable).stage)
    }

    @Test
    fun thePointRequestCarriesTheSevenDocumentedFieldsUnderThePolicyPath() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = POINTS_BODY)

        val data = repository(api).load(anchor).getOrThrow()

        // Route: v560/get/1/distance/{minDistance}, and the sign is of exactly that path.
        assertEquals(1500, api.requestedDistance)
        assertEquals(RequestSigner.pathSign("/api/v560/get/1/distance/1500"), api.body["sign"])

        assertEquals(113.4200, api.bodyAsDouble("longitude"), 1e-9)
        assertEquals(22.4800, api.bodyAsDouble("latitude"), 1e-9)
        assertEquals(18401, api.bodyAsInt("selectedUnid"))
        assertEquals(36, api.bodyString("uuid").length)
        assertEquals("", api.bodyString("runec"))
        assertEquals(77, api.bodyAsInt("runAreaId"))

        // Policy + fence + points all made it through to the model.
        assertEquals(3, data.checkpoints.size)
        assertEquals(1500, data.policy.minDistanceMeters)
        assertEquals(77, data.zone?.id)
        assertEquals("东区操场", data.zone?.name)
        assertFalse(data.isDemo)
        assertNotNull(data.fence)
    }

    /**
     * `SportRecord.geoFencesJson` is `toJson(List<GeoFencesBean>)` of the **selected** ring(s),
     * written in the entity's declaration order (`distance, id, name, points[{glat, glng, lat,
     * lng}]`). The app posts it back inside `PointJsonEntity`; the client must hand the upload the
     * same object it drew the map from, not an empty string.
     */
    @Test
    fun theZoneCarriesTheSelectedRingInTheShapeTheRunRecordPostsBack() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = POINTS_BODY)

        val data = repository(api).load(anchor).getOrThrow()

        assertEquals(
            """[{"distance":0.0,"id":1421,"name":"东区","points":[""" +
                """{"glat":22.47,"glng":113.41,"lat":22.55,"lng":113.49},""" +
                """{"glat":22.47,"glng":113.43,"lat":22.55,"lng":113.51},""" +
                """{"glat":22.49,"glng":113.43,"lat":22.57,"lng":113.51},""" +
                """{"glat":22.49,"glng":113.41,"lat":22.57,"lng":113.49}]}]""",
            data.geoFencesJson,
        )
    }

    @Test
    fun theFenceIsTheAreaPolygonAndNotAZonelistIdentity() = runTest {
        val api = FakeApi(policyBody = policyOne, pointBody = POINTS_BODY)

        val data = repository(api).load(anchor).getOrThrow()

        // The captured ring is a square around (22.48, 113.42); the anchor is inside it.
        assertTrue(data.zone!!.contains(anchor))
        assertEquals(4, data.zone!!.boundary.size)
    }

    private fun repository(api: FakeApi): RemoteCheckpointRepository = RemoteCheckpointRepository(
        api = api,
        policyRepository = FakePolicyRepository(api),
        fenceRepository = FakeFenceRepository(api),
        selectedUnid = { 18401 },
    )

    private val anchor = GeoPoint(22.4800, 113.4200, CoordinateSystem.GCJ02)

    /** Answers `runModePolicy` from a canned body, so the repository is exercised end to end. */
    private class FakePolicyRepository(private val api: FakeApi) : RunPolicyRepository {
        override suspend fun fetch(selectUnid: Int): Result<RunPolicy> {
            val response = api.runModePolicy(emptyBody())
            return try {
                val envelope = ApiEnvelopes.read(response)
                val data = envelope.data ?: return Result.failure(ApiException("empty"))
                Result.success(RunPolicyParser.parse(data))
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    private class FakeFenceRepository(private val api: FakeApi) : RunFenceRepository {
        override suspend fun load(): Result<RunFenceSet> = try {
            val envelope = ApiEnvelopes.read(api.runGeoFences(emptyBody()))
            val data = envelope.data ?: return Result.failure(ApiException("empty"))
            Result.success(RunFenceParser.parse(data))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private class FakeApi(
        private val policyBody: String? = null,
        private val policyResponse: Response<ResponseBody>? = null,
        private val fenceResponse: Response<ResponseBody>? = null,
        private val pointResponse: Response<ResponseBody>? = null,
        private val pointBody: String = """{"error":10000,"data":{"pointList":[]}}""",
        private val policyError: Exception? = null,
    ) : SportsWorldApi {
        var geoFenceCalls = 0
        var pointCalls = 0
        var requestedDistance: Int? = null
        var body: Map<String, Any?> = emptyMap()

        override suspend fun runModePolicy(body: RequestBody): Response<ResponseBody> {
            policyError?.let { throw it }
            return policyResponse ?: Response.success(
                (policyBody ?: """{"error":10000,"data":{"policy":1,"runRuleModel":{"minDistance":1500}}}""")
                    .toResponseBody(JSON.toMediaType()),
            )
        }

        override suspend fun runGeoFences(body: RequestBody): Response<ResponseBody> {
            geoFenceCalls += 1
            return fenceResponse ?: Response.success(GEOFENCE_BODY.toResponseBody(JSON.toMediaType()))
        }

        override suspend fun runDistancePoints(distance: Int, body: RequestBody): Response<ResponseBody> {
            pointCalls += 1
            requestedDistance = distance
            this.body = JsonParser.parseString(readBody(body)).asJsonObject.entrySet()
                .associate { (key, value) -> key to value.asString }
            return pointResponse ?: Response.success(pointBody.toResponseBody(JSON.toMediaType()))
        }

        fun bodyAsDouble(key: String): Double = bodyString(key).toDouble()
        fun bodyAsInt(key: String): Int = bodyString(key).toInt()
        fun bodyString(key: String): String = body[key] as String

        override suspend fun checkGeeUse(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun geeValidate(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun login(authorization: String, body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun homePageBaseUserInfo(uid: String): Response<ResponseBody> = unsupported()
        override suspend fun logout(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun userInfo(): Response<ResponseBody> = unsupported()
        override suspend fun studentClass(): Response<ResponseBody> = unsupported()
        override suspend fun cancelStudentClass(): Response<ResponseBody> = unsupported()
        override suspend fun chooseStudentClass(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runHistory(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun runRecord(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun saveRunRecord(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun campusZoneList(unid: String): Response<ResponseBody> = unsupported()
        override suspend fun destinationRunPoints(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun semesterRunSummary(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun semesterInfo(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun homePage(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> = unsupported()
        override suspend fun serverTime(): Response<ResponseBody> = unsupported()
        override suspend fun uploadOriginalSign(body: RequestBody): Response<ResponseBody> = unsupported()

        private fun unsupported(): Nothing = error("not used by the run-chain tests; the dead call would be a bug")
    }

    private companion object {
        const val JSON = "application/json"

        val POINTS_BODY = """
        {"error":10000,"data":{"pointList":[
          {"id":1,"name":"东门","lat":22.4801,"lng":113.4201},
          {"id":2,"name":"图书馆","lat":22.4820,"lng":113.4250},
          {"id":3,"name":"操场","lat":22.4780,"lng":113.4180}
        ]}}
        """

        /** Square ring in `glon/glat`, the live spelling. */
        const val GEOFENCE_BODY = """
        {"error":10000,"data":{"updateTime":1733276813000,"geoFences":[
          {"id":1421,"name":"东区","points":[
            {"lon":113.49,"lat":22.55,"glon":113.41,"glat":22.47},
            {"lon":113.51,"lat":22.55,"glon":113.43,"glat":22.47},
            {"lon":113.51,"lat":22.57,"glon":113.43,"glat":22.49},
            {"lon":113.49,"lat":22.57,"glon":113.41,"glat":22.49}
          ]}
        ]}}
        """

        fun errorResponse(code: Int): Response<ResponseBody> =
            Response.error(code, "".toResponseBody("application/json".toMediaType()))

        fun emptyBody(): RequestBody = "{}".toRequestBody("application/json".toMediaType())

        fun readBody(body: RequestBody): String = Buffer().also { body.writeTo(it) }.readUtf8()
    }
}
