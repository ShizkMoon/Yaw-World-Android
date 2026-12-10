package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.run.RunArea
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live run chain: policy → fence → points, with **no bundled fallback**.
 *
 * The defect this pins: the old repository answered every error with the points from a bundled
 * demo asset (`assets/campus-zones.json`, deleted with demo mode), so a run "passed" fake
 * checkpoints while the real route was a 404.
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
        val api = FakeApi(policyBody = policyOne)

        val result = repository(api, pointFailure = ApiException("HTTP 404", code = 404)).load(anchor)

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
        val api = FakeApi(policyBody = policyOne, fenceResponse = replyOf("", status = 404))

        val result = repository(api).load(anchor)

        val error = result.exceptionOrNull() as RunChainUnavailable
        assertEquals(RunChainStage.FENCE, error.stage)
        assertTrue(error.message.orEmpty().contains("围栏"))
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
        assertEquals("围栏已拿到，服务端没有返回可用点位", error.pointsOnly())
    }

    @Test
    fun aFenceFailureHasNothingPartialToCarry() = runTest {
        val api = FakeApi(policyBody = policyOne, fenceResponse = replyOf("", status = 404))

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

        // The door request carries every documented field; path 与 `sign` 的口径由 core 的
        // `five_point_body` 测试钉住（sign 是 core 内算的，这里观察不到 wire）。
        val sent = JsonParser.parseString(api.doorInputs.single()).asJsonObject
        assertEquals(113.4200, sent.get("longitude").asDouble, 1e-9)
        assertEquals(22.4800, sent.get("latitude").asDouble, 1e-9)
        assertEquals(18401, sent.get("selectedUnid").asInt)
        assertEquals(36, sent.get("uuid").asString.length)
        assertEquals(77, sent.get("runAreaId").asInt)
        assertEquals(1500.0, sent.get("distance").asDouble, 1e-9)
        assertNotNull(sent.get("session"))

        // Policy + fence + points all made it through to the model.
        assertEquals(3, data.checkpoints.size)
        assertEquals(1500, data.policy.minDistance)
        assertEquals(77, data.zone?.id)
        assertEquals("东区操场", data.zone?.name)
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
        assertEquals(4, data.zone.boundary.size)
    }

    // ---- the mod prefix (2026-12-05: 无缓存先 mod 后官方) -------------------

    /** The campus name the fake session hands in — the fence's name and upload's geoFencesJson name. */
    private val SCHOOL_NAME = "示例大学"

    /** The mod document the prefix reads: the folded policy object, one fence, male rules. The
     * mod itself does not name its campus — the caller supplies it. */
    private val modJson = """
        {"meta": {},
         "policy": {"paceBand": [2.17, 10.0], "cadenceBand": [60, 300],
                   "distanceBandBySex": [[1000, 5000.0], [1500, 8000.0]],
                   "minRunSeconds": 360, "segmentSeconds": 30, "unqualifiedRate": 30,
                   "intervalStepModel": 0, "speedStandard": 900, "runMode": 1,
                   "allowOutsideFence": false},
         "fence": {"id": 1421, "points": [[22.47, 113.41], [22.47, 113.43], [22.49, 113.43], [22.49, 113.41]]},
         "roads": {"features": []}}
    """.trimIndent()

    @Test
    fun theModPrefixSkipsPolicyAndFenceAndAsksPointsAlone() = runTest {
        val api = FakeApi(pointBody = POINTS_BODY)

        val data = repository(api, modJson = modJson, sex = 1).load(anchor).getOrThrow()

        // No policy, no geofence round-trip: the mod delivered both.
        assertEquals(0, api.policyCalls)
        assertEquals(0, api.geoFenceCalls)
        assertEquals(1, api.doorInputs.size)
        // runAreaId -1: the mod carries no area list, and the capture proves the server takes it.
        assertEquals(-1, api.doorInputs.single().let { JsonParser.parseString(it).asJsonObject.get("runAreaId").asInt })
        // The mod's fence and rules are the ones the answer carries.
        assertEquals(1421, data.fence?.id)
        assertEquals(4, data.fence?.boundary?.size)
        assertEquals(1500, data.policy.minDistance)
        assertEquals(360, data.policy.minRunTime)
        assertEquals(30, data.policy.timeInterval)
        assertEquals(8000.0, data.policy.dayGoal, 1e-9)
        assertEquals(1, data.policy.policy)
        assertEquals(3, data.checkpoints.size)
    }

    @Test
    fun aModWithoutTheGenderSideFallsBackToTheOfficialChain() = runTest {
        // The mod's sex-0 band carries a zero `minDistance` — the parser refuses it, and the
        // official chain answers everything.
        val femaleLess = modJson.replace(
            """"distanceBandBySex": [[1000, 5000.0], [1500, 8000.0]],""",
            """"distanceBandBySex": [[0, 5000.0], [1500, 8000.0]],""",
        )
        val api = FakeApi(policyBody = policyOne, pointBody = POINTS_BODY)

        val data = repository(api, modJson = femaleLess, sex = 0).load(anchor).getOrThrow()

        assertEquals(1, api.policyCalls)
        assertEquals(1, api.geoFenceCalls)
        assertEquals(77, api.doorInputs.last().let { JsonParser.parseString(it).asJsonObject.get("runAreaId").asInt })
        assertEquals(1500, data.policy.minDistance)
    }

    @Test
    fun aModPointFailureFallsBackToTheOfficialChain() = runTest {
        // The mod path's point request dies; the official chain (whose own point request
        // succeeds) still answers.
        val api = FakeApi(
            policyBody = policyOne,
            pointBody = POINTS_BODY,
            failFirstPointCall = true,
        )

        val data = repository(api, modJson = modJson, sex = 1).load(anchor).getOrThrow()

        assertEquals(2, api.doorInputs.size)
        assertEquals(1, api.policyCalls)
        assertEquals(77, api.doorInputs.last().let { JsonParser.parseString(it).asJsonObject.get("runAreaId").asInt })
        assertEquals(3, data.checkpoints.size)
    }

    private fun repository(
        api: FakeApi,
        modJson: String? = null,
        sex: Int? = null,
        pointFailure: Exception? = null,
    ): RemoteCheckpointRepository = RemoteCheckpointRepository(
        policyRepository = FakePolicyRepository(api),
        fenceRepository = FakeFenceRepository(api),
        selectedUnid = { 18401 },
        session = { "{}" },
        modZone = modJson?.let { text -> { Triple(SCHOOL_NAME, text, sex!!) } },
        modZoneSource = ModRunZoneSource { school, text, g -> ModRunZoneParser.parse(text, g, school) },
        // 点位门 canned：core 的门答 {ok,status,…,points}——fake 把 pointBody 的 data 原文搬进
        // dataJson，根上的 error/message（10137 等业务拒绝）按门读法带过来；点表直译夹具
        // （宽容口径在 core 测试钉住，这里只钉接线与失败语义）。
        fivePoint = { input ->
            api.doorInputs += input
            // 传输层失败（404、断网）在门调用处抛出，与真门的 JNI/HTTP 异常同一路径。
            pointFailure?.let { throw it }
            val body = runCatching {
                com.google.gson.JsonParser.parseString(api.pointBody).asJsonObject
            }.getOrNull()
            val data = api.pointData
            val rootError = body?.get("error")?.takeIf { it.isJsonPrimitive }?.asInt ?: 10000
            val rootMessage = body?.get("message")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            // failFirstPointCall：mod 路径的点请求第一次死，链落回官方——同一失败语义。
            val firstAttemptDies = api.failFirstPointCall && api.doorInputs.size == 1
            val root = com.google.gson.JsonObject()
            root.addProperty("endpoint", "fivePoint")
            root.addProperty("ok", !firstAttemptDies && rootError in listOf(0, 10000))
            root.addProperty("status", if (firstAttemptDies) 0 else 200)
            root.addProperty("error", if (rootError == 10000) "" else rootError.toString())
            root.addProperty("message", if (firstAttemptDies) "模拟器断网" else rootMessage)
            root.add("dataJson", data ?: com.google.gson.JsonNull.INSTANCE)
            root.add("raw", com.google.gson.JsonNull.INSTANCE)
            root.add("decrypted", com.google.gson.JsonNull.INSTANCE)
            val points = com.google.gson.JsonArray()
            val rows = data as? com.google.gson.JsonArray
                ?: (data as? com.google.gson.JsonObject)?.let { obj ->
                    listOf("pointsResModels", "pointList", "points").firstNotNullOfOrNull { key ->
                        obj.getAsJsonArray(key)
                    }
                }
            rows?.forEach { element ->
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val lat = obj.get("lat")?.takeIf { it.isJsonPrimitive }?.asDouble
                val lng = obj.get("lng")?.takeIf { it.isJsonPrimitive }?.asDouble
                if (lat == null || lng == null) return@forEach
                points.add(
                    com.google.gson.JsonObject().apply {
                        addProperty("id", obj.get("id")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0)
                        addProperty("name", obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: "打卡点")
                        add(
                            "gcj02",
                            com.google.gson.JsonObject().apply {
                                addProperty("latitude", lat)
                                addProperty("longitude", lng)
                            },
                        )
                        addProperty("radiusMeters", 25.0)
                        addProperty("isFixed", false)
                    },
                )
            }
            root.add("points", points)
            root.toString()
        },
    )

    private val anchor = GeoPoint(22.4800, 113.4200, CoordinateSystem.GCJ02)

    /** Answers `runModePolicy` from a canned body, so the repository is exercised end to end. */
    private class FakePolicyRepository(private val api: FakeApi) : RunPolicyRepository {
        override suspend fun fetch(selectUnid: Int): Result<RunPolicy> {
            val response = api.runModePolicy("{}")
            return try {
                val envelope = ApiEnvelopes.read(response)
                val data = envelope.data as? com.google.gson.JsonObject ?: return Result.failure(ApiException("empty"))
                val policy = data.get("policy")?.takeIf { it.isJsonPrimitive }?.asInt ?: -1
                val minDistance = data.getAsJsonObject("runRuleModel")
                    ?.get("minDistance")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                val areas = (data.getAsJsonArray("runAreaModels") ?: com.google.gson.JsonArray()).mapNotNull { element ->
                    val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    RunArea(
                        id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                        name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
                        valid = obj.get("valid")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true,
                        select = obj.get("select")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                        fenceIds = (obj.getAsJsonArray("fenceIds") ?: com.google.gson.JsonArray())
                            .mapNotNull { f -> f.takeIf { it.isJsonPrimitive }?.asInt },
                    )
                }
                Result.success(
                    RunPolicy(
                        policy = policy,
                        mode = gh.shizkmoon.yawworld.data.run.RunMode.fromPolicy(policy),
                        minDistance = minDistance,
                        areas = areas,
                    ),
                )
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    private class FakeFenceRepository(private val api: FakeApi) : RunFenceRepository {
        override suspend fun load(): Result<RunFenceSet> = try {
            val envelope = ApiEnvelopes.read(api.runGeoFences("{}"))
            val data = envelope.data ?: return Result.failure(ApiException("empty"))
            Result.success(RunFenceParser.parse(data))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private class FakeApi(
        /** canned 点应答原文；点位门 fake 从这里搬 data 与业务错误语义。 */
        val pointBody: String = """{"error":10000,"data":{"pointList":[]}}""",
        /** 门输入的采集面（canned fivePoint 记录）。 */
        val doorInputs: MutableList<String> = mutableListOf(),
        private val policyBody: String? = null,
        private val policyResponse: ApiReply? = null,
        private val fenceResponse: ApiReply? = null,
        private val policyError: Exception? = null,
        val failFirstPointCall: Boolean = false,
    ) : FakeGateway() {
        var geoFenceCalls = 0
        var pointCalls = 0
        var policyCalls = 0

        /** 点位门的 canned `dataJson`（[fivePoint] fake 从这里搬原文），取自 [pointBody] 的 data。 */
        val pointData: com.google.gson.JsonElement? by lazy {
            runCatching {
                com.google.gson.JsonParser.parseString(pointBody).asJsonObject.get("data")
            }.getOrNull()
        }

        /** FakePolicyRepository 的 canned 读取（原 SportsWorldApi 行已收编进 core 门，fake 直接给回执）。 */
        suspend fun runModePolicy(body: String): ApiReply {
            policyCalls += 1
            policyError?.let { throw it }
            return policyResponse ?: replyOf(
                policyBody ?: """{"error":10000,"data":{"policy":1,"runRuleModel":{"minDistance":1500}}}""",
            )
        }

        override suspend fun runGeoFences(body: String): ApiReply {
            geoFenceCalls += 1
            return fenceResponse ?: replyOf(GEOFENCE_BODY)
        }

    }

    private companion object {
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

        fun errorResponse(code: Int): ApiReply = replyOf("", status = code)

        /** `.agents/knowledge/run-session-contract.md` §3.3 vector: the sign of the exact path the point request goes to. */
        const val SIGN_1500 = "aaea477fee58402c79f9f4d1bbcff3c5"
    }
}
