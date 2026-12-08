package gh.shizkmoon.yawworld.data.campus

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import gh.shizkmoon.yawworld.data.runarea.RunFence
import gh.shizkmoon.yawworld.data.runarea.RunFenceRepository
import gh.shizkmoon.yawworld.data.runarea.RunFenceSet
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SCHOOL = "Demo University Main Campus"

private fun ruleSlot(minDistance: Int, dayGoal: Double) = mapOf<String, com.google.gson.JsonElement>(
    "minDistance" to com.google.gson.JsonPrimitive(minDistance),
    "dayGoal" to com.google.gson.JsonPrimitive(dayGoal),
    "minRunTime" to com.google.gson.JsonPrimitive(360),
    "sequenceRule" to com.google.gson.JsonPrimitive(1),
)

/** A mod document text whose roads carry one feature; the fence/policy slots ride too. */
private fun modText(school: String = SCHOOL): String {
    val root = com.google.gson.JsonObject()
    root.add("meta", com.google.gson.JsonObject().apply { addProperty("school", school) })
    root.add("policy", com.google.gson.JsonArray().apply {
        add(com.google.gson.Gson().toJsonTree(ruleSlot(1_000, 5_000.0)))
        add(com.google.gson.Gson().toJsonTree(ruleSlot(1_500, 8_000.0)))
    })
    root.add("fence", com.google.gson.JsonObject().apply {
        addProperty("id", 1421)
        add("points", com.google.gson.JsonArray().apply {
            listOf(30.0 to 120.0, 30.0 to 120.01, 30.01 to 120.01).forEach { (lat, lng) ->
                add(com.google.gson.JsonArray().apply { add(lat); add(lng) })
            }
        })
    })
    root.add("roads", com.google.gson.JsonObject().apply {
        addProperty("type", "FeatureCollection")
        add("features", com.google.gson.JsonArray().apply {
            add(com.google.gson.JsonObject().apply {
                addProperty("type", "Feature")
                add("geometry", com.google.gson.JsonObject().apply {
                    addProperty("type", "LineString")
                    add("coordinates", com.google.gson.JsonArray().apply {
                        add(com.google.gson.JsonArray().apply { add(120.0); add(30.0) })
                        add(com.google.gson.JsonArray().apply { add(120.01); add(30.01) })
                    })
                })
            })
        })
    })
    return root.toString()
}

private class FakeMods(private val text: String?) : SchoolModRepository {
    override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> =
        text?.let { Result.success(SchoolModPick(text = it, ref = "ref1")) }
            ?: Result.failure(IllegalStateException("no mods"))
}

private class FakePolicy(private val policy: RunPolicy?) : RunPolicyRepository {
    override suspend fun fetch(selectUnid: Int): Result<RunPolicy> =
        policy?.let { Result.success(it) } ?: Result.failure(IllegalStateException("no policy"))
}

private class FakeFences(private val fences: List<RunFence>) : RunFenceRepository {
    override suspend fun load(): Result<RunFenceSet> = Result.success(RunFenceSet(0L, fences))
}

private class MemoryStore : CampusStore {
    val files = mutableMapOf<String, String>()
    override suspend fun read(digest: String): CampusDocument? =
        files[digest]?.let { CampusDocument.fromJson(it, digest, fallbackSchool = "") }
    override suspend fun write(document: CampusDocument) {
        files[document.digest] = document.toJson()
    }
}

class CampusDocumentTest {
    @Test
    fun theDocumentRoundTripsThroughItsOwnJson() {
        val digest = "a".repeat(64)
        val document = CampusDocument(
            school = SCHOOL,
            digest = digest,
            savedAtMillis = 42L,
            policy = listOf(ruleSlot(1_000, 5_000.0), ruleSlot(1_500, 8_000.0)),
            fenceId = 1421,
            fence = listOf(
                GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
                GeoPoint(30.0, 120.01, CoordinateSystem.GCJ02),
                GeoPoint(30.01, 120.01, CoordinateSystem.GCJ02),
            ),
            roads = com.google.gson.JsonParser.parseString("""{"type":"FeatureCollection","features":[{}]}""").asJsonObject,
            policyStamp = CampusDocument.Stamp(42L, CampusDocument.FROM_SERVER),
            fenceStamp = CampusDocument.Stamp(42L, CampusDocument.FROM_MOD),
            roadsStamp = CampusDocument.Stamp(42L, "ref1"),
        )
        val parsed = CampusDocument.fromJson(document.toJson(), digest, fallbackSchool = "")
        assertNotNull(parsed)
        assertEquals(SCHOOL, parsed!!.school)
        assertEquals(1_500, parsed.toRunPolicy(1)!!.minDistance)
        assertEquals(8_000.0, parsed.toRunPolicy(1)!!.dayGoal, 0.001)
        assertEquals(RunMode.SEQUENCE, parsed.toRunPolicy(1)!!.mode)
        assertEquals(3, parsed.fence.size)
        assertEquals(1421, parsed.fenceId)
        assertTrue(parsed.hasRoads)
        assertEquals("ref1", parsed.roadsStamp?.from)
        assertEquals(CampusDocument.FROM_MOD, parsed.fenceStamp?.from)
    }

    @Test
    fun aModTextWithoutTheLedgerParsesAsADocument() {
        val parsed = CampusDocument.fromJson(modText(), digest = "b".repeat(64), fallbackSchool = "")
        assertNotNull(parsed)
        assertEquals(SCHOOL, parsed!!.school)
        assertEquals(0L, parsed.savedAtMillis)
        assertTrue(parsed.hasRoads)
        assertNull(parsed.policyStamp)
    }

    @Test
    fun roadsAbsenceIsTheDegenerateCue() {
        val parsed = CampusDocument.fromJson(
            modText().replace(Regex(",\"roads\":\\{.*?\\}\""), "").let {
                // The regex above may leave the document malformed; rebuild without roads instead.
                val root = com.google.gson.JsonParser.parseString(modText()).asJsonObject
                root.remove("roads")
                root.toString()
            },
            digest = "c".repeat(64),
            fallbackSchool = "",
        )
        assertNotNull(parsed)
        assertFalse(parsed!!.hasRoads)
        assertTrue("policy/fence survive the roads absence", parsed.hasPolicy && parsed.hasFence)
    }

    @Test
    fun aDocumentWithoutMetaSchoolIsNotOurs() {
        assertNull(CampusDocument.fromJson("""{"policy":[{},{}]}""", "d".repeat(64), fallbackSchool = ""))
    }
}

class CampusRepositoryTest {
    private val fence = RunFence(
        id = 1421,
        name = SCHOOL,
        boundary = listOf(
            GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
            GeoPoint(30.0, 120.01, CoordinateSystem.GCJ02),
            GeoPoint(30.01, 120.01, CoordinateSystem.GCJ02),
        ),
    )

    private val policy = RunPolicy(
        policy = 1,
        mode = RunMode.SEQUENCE,
        minDistance = 1_500,
        dayGoal = 8_000.0,
        minRunTime = 360,
        areas = emptyList(),
    )

    @Test
    fun theModFillsRoadsAndItsRefRidesTheStamp() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(modText()),
            runPolicyRepository = FakePolicy(null),
            runFenceRepository = FakeFences(emptyList()),
        )
        val document = repository.load(SCHOOL)
        assertTrue(document.hasRoads)
        assertEquals("ref1", document.roadsStamp?.from)
        assertEquals(SCHOOL, document.school)
        // The mod's own policy/fence ride the document; the official fakes would have refused.
        assertTrue("the mod's policy is used", document.hasPolicy)
        assertEquals(CampusDocument.FROM_MOD, document.policyStamp?.from)
        assertTrue("the mod's fence is used", document.hasFence)
        assertEquals(CampusDocument.FROM_MOD, document.fenceStamp?.from)
        assertTrue(store.files.containsKey(document.digest))
    }

    @Test
    fun aModWithoutPolicyStillServesItsFenceAndAsksOfficialForTheRules() = runTest {
        val root = com.google.gson.JsonParser.parseString(modText()).asJsonObject
        root.remove("policy")
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(root.toString()),
            runPolicyRepository = FakePolicy(policy),
            runFenceRepository = FakeFences(emptyList()),
        )
        val document = repository.load(SCHOOL)
        // Fence and rules fall back independently: the fence is the mod's, the rules the server's.
        assertTrue("the fence rides the mod", document.hasFence)
        assertEquals(CampusDocument.FROM_MOD, document.fenceStamp?.from)
        assertTrue("the rules fall back to the official chain", document.hasPolicy)
        assertEquals(CampusDocument.FROM_SERVER, document.policyStamp?.from)
        assertEquals(1_500, document.toRunPolicy(1)!!.minDistance)
    }

    @Test
    fun aSchoolWithoutAModKeepsItsPolicyAndFenceRoadless() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(null),
            runPolicyRepository = FakePolicy(policy),
            runFenceRepository = FakeFences(listOf(fence)),
        )
        val document = repository.load(SCHOOL)
        assertFalse("roads stay absent — the degenerate cue", document.hasRoads)
        assertTrue(document.hasPolicy)
        assertTrue(document.hasFence)
        assertEquals(CampusDocument.FROM_SERVER, document.policyStamp?.from)
    }

    @Test
    fun aStoredDocumentIsServedWithoutAskingTheSourcesAgain() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(modText()),
            runPolicyRepository = FakePolicy(policy),
            runFenceRepository = FakeFences(listOf(fence)),
        )
        val first = repository.load(SCHOOL)
        val second = repository.load(SCHOOL)
        // One write: the first load merged everything; the second was a pure hit.
        assertEquals(1, store.files.size)
        assertEquals(first.savedAtMillis, second.savedAtMillis)
    }

    @Test
    fun storeRecordsALiveAnswerWithFreshStampsAndNoPoints() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(null),
            runPolicyRepository = FakePolicy(null),
            runFenceRepository = FakeFences(emptyList()),
        )
        val zone = gh.shizkmoon.yawworld.data.runarea.RunZoneData(
            zone = null,
            checkpoints = listOf(
                gh.shizkmoon.yawworld.data.runarea.RunCheckpoint(
                    1, "东门", GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
                ),
            ),
            policy = policy,
            fence = fence,
        )
        repository.store(zone, digest = "e".repeat(64), atMillis = 99L)
        val document = store.read("e".repeat(64))!!
        assertEquals(99L, document.fenceStamp?.at)
        assertEquals(CampusDocument.FROM_SERVER, document.fenceStamp?.from)
        assertTrue(document.fence.isNotEmpty())
        assertTrue("points never enter the campus document", document.roads == null)
    }

    /** 显式切换/重下的 mod 文本盖掉存量里它带着的段，ref 骑在 roads 的戳上。 */
    @Test
    fun anAppliedModReplacesEverySegmentItCarries() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(modText()),
            runPolicyRepository = FakePolicy(policy),
            runFenceRepository = FakeFences(listOf(fence)),
            wallClock = { 1L },
        )
        repository.load(SCHOOL)

        val updated = com.google.gson.JsonParser.parseString(modText()).asJsonObject
        updated.getAsJsonObject("roads").getAsJsonArray("features").add(
            com.google.gson.JsonObject().apply { addProperty("type", "Feature") },
        )
        repository.applyModDocument(SCHOOL, updated.toString(), "ref2")

        val document = store.read(store.files.keys.single())!!
        assertEquals(2, document.roads!!.getAsJsonArray("features").size())
        assertEquals("ref2", document.roadsStamp?.from)
        assertEquals(CampusDocument.FROM_MOD, document.policyStamp?.from)
        assertEquals(CampusDocument.FROM_MOD, document.fenceStamp?.from)
    }

    /** mod 没带的段（这里去掉 policy/fence）原样留在存量里。 */
    @Test
    fun anAppliedRoadsOnlyModLeavesTheStoredRulesAndFence() = runTest {
        val store = MemoryStore()
        val repository = CampusRepository(
            store = store,
            mods = FakeMods(modText()),
            runPolicyRepository = FakePolicy(policy),
            runFenceRepository = FakeFences(listOf(fence)),
            wallClock = { 1L },
        )
        repository.load(SCHOOL)
        val before = store.read(store.files.keys.single())!!

        val roadsOnly = com.google.gson.JsonParser.parseString(modText()).asJsonObject
        roadsOnly.remove("policy")
        roadsOnly.remove("fence")
        repository.applyModDocument(SCHOOL, roadsOnly.toString(), "ref2")

        val after = store.read(store.files.keys.single())!!
        assertEquals(before.policy, after.policy)
        assertEquals(before.fenceId, after.fenceId)
        assertEquals(before.fenceStamp?.from, after.fenceStamp?.from)
        assertEquals("ref2", after.roadsStamp?.from)
    }
}
