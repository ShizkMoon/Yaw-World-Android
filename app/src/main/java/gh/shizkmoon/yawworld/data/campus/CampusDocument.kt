package gh.shizkmoon.yawworld.data.campus

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.runarea.RunFence
import com.google.gson.JsonParser

/**
 * One campus's standing configuration: the mod-shaped document the whole app reads — policy
 * (both sexes), the fence, the road network — plus a `yaw` ledger of where each segment came
 * from and when.
 *
 * The four mod keys are the mods repository's own file shape ([meta][school] / [policy] /
 * [fence] / [roads]); when a segment came from the mod it is stored verbatim. A segment the mod
 * does not carry (roads, today) is simply absent: `policy`/`fence` then come from the official
 * chain, and `roads` missing or empty means the simulation page cannot plan for this campus —
 * the record generator walks the road network and refuses a mod without one.
 *
 * The fence is stored **GCJ-02 only** (2026-12-06 用户口径：不需要上传两份坐标). The upload's
 * `geoFencesJson` quotes the BD-09 pair from a conversion, which core's `geoFencesJson` 门
 * does for a fence that arrived without one.
 *
 * `yaw` is this client's own ledger; neither the mods repository nor any parser of the mod shape
 * knows the key, so the document as a whole is a legal mod and can be handed to
 * [gh.shizkmoon.yawworld.data.api.NativeSimulator.simRun] whole.
 */
data class CampusDocument(
    /** The school string the document was filed under, as the session spells it. */
    val school: String,
    /**
     * `SchoolKey.digestOf(school)` — the folded digest, the file key. Kept on the model so a
     * reader can verify the document it got is the one it asked for.
     */
    val digest: String,
    /** When the document as a whole was last written; drives the policy/fence staleness rule. */
    val savedAtMillis: Long,
    /** Both sexes' rule objects, verbatim; index = the server's sex value. Empty when unknown. */
    val policy: List<Map<String, com.google.gson.JsonElement>>? = null,
    /** The fence id the server or the mod carries; -1 when unknown. */
    val fenceId: Int = -1,
    /** The fence ring, GCJ-02 [lat, lng] as `GeoPoint`s. Empty when the chain never got one. */
    val fence: List<GeoPoint> = emptyList(),
    /**
     * The road segment, verbatim from the mod. Null = the campus has no published mod roads, so
     * the simulation page has nothing to plan a run through. A document with the key but an
     * empty `features` array is treated the same way.
     */
    val roads: com.google.gson.JsonObject? = null,
    /** Where the policy came from and when; null before the first write. */
    val policyStamp: Stamp? = null,
    /** Where the fence came from and when. */
    val fenceStamp: Stamp? = null,
    /** Where the roads came from and when; the stamp's `from` is the ref. */
    val roadsStamp: Stamp? = null,
) {
    /** One segment's provenance line in the `yaw` ledger. */
    data class Stamp(
        val at: Long,
        /** `"mod"` / `"server"` / `"debug"` for policy and fence; the ref for roads. */
        val from: String,
    )

    /** `policy` was never filled: the chain has not answered and no mod carries one. */
    val hasPolicy: Boolean get() = !policy.isNullOrEmpty()

    /** The fence ring has a usable polygon. */
    val hasFence: Boolean get() = fence.size >= 3

    /**
     * Whether the record generator can plan for this campus: the roads segment exists and
     * carries at least one feature. False = no run can be simulated here.
     */
    val hasRoads: Boolean get() = roads?.get("features")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0 > 0

    /**
     * The document as the mod-shape JSON text: the four mod keys plus `yaw`. This is what the
     * simulator's `simRun` request carries as its `mod` value and what the disk holds.
     */
    fun toJson(): String {
        val root = com.google.gson.JsonObject()
        root.add("meta", com.google.gson.JsonObject().apply {
            addProperty("school", school)
        })
        if (policy != null) {
            val array = com.google.gson.JsonArray()
            policy.forEach { array.add(com.google.gson.Gson().toJsonTree(it)) }
            root.add("policy", array)
        }
        if (fence.size >= 3) {
            root.add("fence", com.google.gson.JsonObject().apply {
                addProperty("id", fenceId)
                add("points", com.google.gson.JsonArray().apply {
                    fence.forEach { point ->
                        add(com.google.gson.JsonArray().apply {
                            add(point.latitude)
                            add(point.longitude)
                        })
                    }
                })
            })
        }
        roads?.let { root.add("roads", it) }
        root.add("yaw", com.google.gson.JsonObject().apply {
            addProperty("schemaVersion", SCHEMA_VERSION)
            addProperty("savedAt", savedAtMillis)
            policyStamp?.let { stamp ->
                add("policy", com.google.gson.JsonObject().apply {
                    addProperty("at", stamp.at)
                    addProperty("from", stamp.from)
                })
            }
            fenceStamp?.let { stamp ->
                add("fence", com.google.gson.JsonObject().apply {
                    addProperty("at", stamp.at)
                    addProperty("from", stamp.from)
                })
            }
            roadsStamp?.let { stamp ->
                add("roads", com.google.gson.JsonObject().apply {
                    addProperty("at", stamp.at)
                    addProperty("from", stamp.from)
                })
            }
        })
        return root.toString()
    }

    /**
     * The fence as a [RunFence]: GCJ-02 ring, name from the school string. Null before a fence
     * exists — the same "no ring, no draw" rule the run pages keep.
     */
    fun toRunFence(): RunFence? =
        fence.takeIf { it.size >= 3 }?.let { RunFence(id = fenceId, name = school, boundary = it) }

    /**
     * The policy as a [RunPolicy] for [sex]. The rule fields map 1:1 off the wire shapes, the
     * same mapping [gh.shizkmoon.yawworld.data.runarea.ModRunZoneParser] does; fields the rule
     * does not carry read as their zero values, which is how the official entity defaults.
     */
    fun toRunPolicy(sex: Int): RunPolicy? {
        val slot = policy?.getOrNull(sex.takeIf { it == 0 || it == 1 } ?: 1) ?: return null
        fun intOf(key: String): Int {
            val element = slot[key] ?: return 0
            if (!element.isJsonPrimitive) return 0
            return runCatching { element.asInt }.getOrNull() ?: 0
        }
        fun doubleOf(key: String): Double {
            val element = slot[key] ?: return 0.0
            if (!element.isJsonPrimitive) return 0.0
            return runCatching { element.asDouble }.getOrNull() ?: 0.0
        }
        val minDistance = intOf("minDistance")
        val policyValue = intOf("sequenceRule").let { if (it == 1) 1 else 0 }
        return RunPolicy(
            policy = policyValue,
            mode = RunMode.fromPolicy(policyValue),
            minDistance = minDistance,
            areas = emptyList(),
            minRunTime = intOf("minRunTime"),
            dayGoal = doubleOf("dayGoal"),
            timeInterval = intOf("timeInterval"),
            unqualifiedRate = intOf("unqualifiedRate"),
            stepBottom = doubleOf("stepBottom"),
            intervalStepModel = intOf("intervalStepModel"),
            speedStandard = intOf("speedStandard"),
            speedTop = doubleOf("speedTop"),
            stepTop = intOf("stepTop"),
            freedomElectronicFence = intOf("freedomElectronicFence") == 1,
        )
    }

    /** The fence ring as `[lng, lat]` GCJ-02 pairs, the order the simulator's CLI takes. */
    fun fenceLngLat(): List<Pair<Double, Double>> = fence.map { it.longitude to it.latitude }

    companion object {
        const val SCHEMA_VERSION = 1

        /** Stamp label for a segment that came from the school mod. */
        const val FROM_MOD = "mod"
        /** Stamp label for a segment the official chain delivered. */
        const val FROM_SERVER = "server"
        /** Stamp label for the debug escape-hatch document. */
        const val FROM_DEBUG = "debug"

        /**
         * Parses the disk's JSON (or a mod's verbatim text) back into the model. Accepts the full
         * written shape (`meta` + `yaw` ledger) and a plain mod text (no `yaw`): the four mod keys
         * are the same either way.
         *
         * `school` falls back to `meta.school`'s own value; a document without one is not ours.
         */
        fun fromJson(text: String, digest: String, fallbackSchool: String): CampusDocument? {
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                ?: return null
            val meta = root.getAsJsonObject("meta") ?: return null
            val school = meta.get("school")?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf(String::isNotBlank) ?: fallbackSchool.takeIf(String::isNotBlank)
                ?: return null
            val policy = root.getAsJsonArray("policy")?.takeIf { it.size() == 2 }?.map { slot ->
                val obj = slot.takeIf { it.isJsonObject }?.asJsonObject
                // A rule slot that is not an object is not storable; the map keeps the slot's
                // own keys so nothing else is lost.
                obj?.entrySet()?.associate { it.key to it.value } ?: emptyMap()
            }
            val fencePoints = root.getAsJsonObject("fence")?.getAsJsonArray("points")
                ?.mapNotNull { pair ->
                    val arr = pair.takeIf { it.isJsonArray && it.asJsonArray.size() >= 2 }?.asJsonArray
                        ?: return@mapNotNull null
                    GeoPoint(arr[0].asDouble, arr[1].asDouble, CoordinateSystem.GCJ02)
                        .takeIf { it.isValid }
                }
                .orEmpty()
            val yaw = root.getAsJsonObject("yaw")
            fun stampOf(key: String): Stamp? {
                val obj = yaw?.getAsJsonObject(key) ?: return null
                val atElement = obj.get("at")
                val at = if (atElement != null && atElement.isJsonPrimitive) {
                    runCatching { atElement.asLong }.getOrNull()
                } else {
                    null
                } ?: return null
                return Stamp(at = at, from = obj.get("from")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
            }
            fun longOf(key: String): Long {
                val element = yaw?.get(key) ?: return 0L
                if (!element.isJsonPrimitive) return 0L
                return runCatching { element.asLong }.getOrNull() ?: 0L
            }
            fun intOf(key: String): Int {
                val element = root.getAsJsonObject("fence")?.get(key) ?: return -1
                if (!element.isJsonPrimitive) return -1
                return runCatching { element.asInt }.getOrNull() ?: -1
            }
            return CampusDocument(
                school = school,
                digest = digest,
                savedAtMillis = longOf("savedAt"),
                policy = policy?.takeIf { list -> list.any { it.isNotEmpty() } },
                fenceId = intOf("id"),
                fence = fencePoints,
                roads = root.getAsJsonObject("roads")?.takeIf { it.get("features")?.isJsonArray == true },
                policyStamp = stampOf("policy"),
                fenceStamp = stampOf("fence"),
                roadsStamp = stampOf("roads"),
            )
        }
    }
}
