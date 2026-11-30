package gh.shizkmoon.yawworld.data.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `RandomConfigBean` → [RunPolicy].
 *
 * `policy` is 100 % server-driven (`.agents/knowledge/client-architecture.md` §1: no client constant, no fallback), so the three
 * values the app branches on — 0 random / 1 sequential / 2 destination — each need a mapping test,
 * and the failure path must carry the server's own `message` instead of swallowing it.
 */
class RunPolicyParserTest {
    @Test
    fun policyZeroIsRandom() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_0)

        assertEquals(0, policy.policy)
        assertEquals(RunMode.RANDOM, policy.mode)
        assertTrue(policy.usesDistanceChain)
        assertEquals(2_000, policy.minDistanceMeters)
    }

    @Test
    fun policyOneIsSequentialAndKeepsTheAreaIdForThePointRequest() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_1)

        assertEquals(1, policy.policy)
        assertEquals(RunMode.SEQUENCE, policy.mode)
        assertEquals(1_500, policy.minDistanceMeters)

        val area = policy.selectedArea
        assertEquals(77, area?.id)
        assertEquals("东区操场", area?.name)
        assertTrue(area?.valid == true)
        assertEquals(listOf(1421, 1422), area?.fenceIds)
        // runAreaId is the selected area's id — never 0 (`.agents/knowledge/run-session-contract.md` §2.3).
        assertEquals(77, policy.runAreaId)
        assertEquals(listOf(1421, 1422), policy.fenceIds)
    }

    @Test
    fun policyTwoIsDestinationAndTheDistanceChainIsNotAvailable() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_2)

        assertEquals(2, policy.policy)
        assertEquals(RunMode.DESTINATION, policy.mode)
        // The destination route (`v560/get/destinationRun/points`) is a 404 live; the UI must show
        // "该校未开定点跑" instead of firing that request.
        assertFalse(policy.usesDistanceChain)
        assertFalse(policy.distanceChainReady)
    }

    @Test
    fun anUnknownPolicyFallsBackToTheRandomChainLikeTheOfficialClient() {
        val policy = RunPolicyParser.parseEnvelope(
            """{"error":10000,"data":{"policy":7,"runRuleModel":{"minDistance":2000}}}""",
        )

        assertEquals(7, policy.policy)
        assertEquals(RunMode.UNKNOWN, policy.mode)
        assertTrue(policy.usesDistanceChain)
    }

    @Test
    fun theDailyBoundsAreReadFromTheRulesNotDerivedFromMinDistance() {
        // `minDistance` is the lower bound (the point request's {d}); `dayGoal` is the school's
        // per-day cap, sent per account (male 8000 / female 5000 at the captured school). Neither
        // can be derived from the other, so both have to survive parsing as the server sent them.
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_DAILY_BOUNDS)

        assertEquals(1_500, policy.minDistanceMeters)
        assertEquals(8_000.0, policy.dayGoalMeters, 0.0)
    }

    @Test
    fun aRuleWithoutDayGoalReadsAsZeroInsteadOfAGuess() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_1)

        assertEquals(0.0, policy.dayGoalMeters, 0.0)
    }

    @Test
    fun aBusinessErrorKeepsTheServerMessageWordForWord() {
        try {
            RunPolicyParser.parseEnvelope(
                """{"error":10137,"message":"该校暂未开放校园跑","data":null}""",
            )
            fail("expected the business error to propagate")
        } catch (error: gh.shizkmoon.yawworld.data.api.ApiException) {
            assertEquals("该校暂未开放校园跑", error.message)
            assertEquals(10137, error.code)
        }
    }

    @Test
    fun aMissingDataStillCarriesTheServerMessage() {
        try {
            RunPolicyParser.parseEnvelope("""{"error":0,"message":"当前不在跑步时间","data":null}""")
            fail("expected an error")
        } catch (error: gh.shizkmoon.yawworld.data.api.ApiException) {
            assertEquals("当前不在跑步时间", error.message)
        }
    }

    @Test
    fun missingPolicyIsAnErrorNotASilentDefault() {
        try {
            RunPolicyParser.parseEnvelope("""{"error":10000,"data":{"runRuleModel":{"minDistance":2000}}}""")
            fail("expected an error")
        } catch (error: gh.shizkmoon.yawworld.data.api.ApiException) {
            assertEquals("跑法配置缺少 policy 字段", error.message)
        }
    }

    @Test
    fun theRuleTimeIntervalIsReadFromTheRunRuleModel() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_0)

        // `RunRuleModel.timeInterval`: 分析分段长度，决定上传各行的 queueNum。
        assertEquals(30, policy.timeIntervalSeconds)
    }

    @Test
    fun aRuleWithoutTimeIntervalReadsZeroNotTen() {
        val policy = RunPolicyParser.parseEnvelope(ENVELOPE_POLICY_1)

        assertEquals(
            "缺字段 = 服务端没给 = 0；10 是 RunRuleModel 的下限而不是默认值，不能猜",
            0,
            policy.timeIntervalSeconds,
        )
    }

    @Test
    fun noAreaMeansRunAreaIdMinusOne() {
        val policy = RunPolicyParser.parseEnvelope(
            """{"error":10000,"data":{"policy":1,"runRuleModel":{"minDistance":1500},"runAreaModels":[]}}""",
        )

        assertNull(policy.selectedArea)
        assertEquals(-1, policy.runAreaId)
        assertTrue(policy.fenceIds.isEmpty())
        assertTrue(policy.distanceChainReady)
    }

    @Test
    fun noMinDistanceBlocksThePointRequestInsteadOfAskingForDistanceZero() {
        val policy = RunPolicyParser.parseEnvelope(
            """{"error":10000,"data":{"policy":1,"runAreaModels":[{"id":5,"valid":true,"select":true,"name":"x"}]}}""",
        )

        assertEquals(0, policy.minDistanceMeters)
        assertFalse(policy.distanceChainReady)
    }

    private companion object {
        const val ENVELOPE_POLICY_0 = """
        {"error":10000,"message":"成功","data":{
          "policy":0,
          "runRuleModel":{"minDistance":2000,"minRunTime":60,"sequenceRule":1,"timeInterval":30},
          "runAreaModels":[{"id":12,"valid":true,"select":false,"name":"南区","fenceIds":[900]}],
          "geoFence":{"updateTime":1733276813000}
        }}
        """

        const val ENVELOPE_POLICY_1 = """
        {"error":10000,"message":"成功","data":{
          "policy":1,
          "runRuleModel":{"minDistance":1500},
          "runAreaModels":[
            {"id":77,"valid":true,"select":true,"name":"东区操场","fenceIds":[1421,1422]},
            {"id":78,"valid":false,"select":false,"name":"北区","fenceIds":[]}
          ],
          "geoFence":{"updateTime":1733276813000}
        }}
        """

        const val ENVELOPE_DAILY_BOUNDS = """
        {"error":10000,"message":"成功","data":{
          "policy":1,
          "runRuleModel":{"minDistance":1500,"minRunTime":360,"dayGoal":8000.0,
                          "validTime":[{"start":"06:00:00","end":"21:00:00"}]},
          "runAreaModels":[{"id":1421,"valid":true,"select":true,"name":"学校","fenceIds":[1421]}],
          "geoFence":{"updateTime":1733276813000}
        }}
        """

        const val ENVELOPE_POLICY_2 = """
        {"error":10000,"message":"成功","data":{
          "policy":2,
          "runRuleModel":{"minDistance":3000},
          "runAreaModels":[{"id":31,"valid":true,"select":true,"name":"定点区","fenceIds":[1421]}],
          "message":"该校未开定点跑"
        }}
        """
    }
}
