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
 * The mod keys are the mods repository's own file shape (`meta` / `policy` / `fence` / `roads`);
 * when a segment came from the mod it is stored verbatim. A segment the mod
 * does not carry (roads, today) is simply absent: `policy`/`fence` then come from the official
 * chain, and `roads` missing or empty means the simulation page cannot plan for this campus —
 * the record generator walks the road network and refuses a mod without one. The campus name
 * rides neither the mod nor this file: it is the session's ([school]), and the file name's hash
 * prefix is the only name→file binding.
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
    /**
     * The mod's folded policy object, verbatim (`paceBand` / `cadenceBand` /
     * `distanceBandBySex` / … — the shape the mods repository publishes; see its README).
     * Null when unknown. The server chain writes the same shape ([CampusRepository]'s fold of
     * the official rule), so one reader serves both sources.
     */
    val policy: com.google.gson.JsonObject? = null,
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
    val hasPolicy: Boolean get() = policy != null && policy.entrySet().isNotEmpty()

    /** The fence ring has a usable polygon. */
    val hasFence: Boolean get() = fence.size >= 3

    /**
     * Whether the record generator can plan for this campus: the roads segment exists and
     * carries at least one feature. False = no run can be simulated here.
     */
    val hasRoads: Boolean get() = roads?.get("features")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0 > 0

    /**
     * The document as the mod-shape JSON text: the mod's keys plus `yaw`. This is what the
     * simulator's `simRun` request carries as its `mod` value and what the disk holds. The
     * campus name rides neither the mod nor this file — [school] lives in the session.
     */
    fun toJson(): String {
        val root = com.google.gson.JsonObject()
        root.add("meta", com.google.gson.JsonObject())
        if (policy != null) {
            root.add("policy", policy)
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
     * The policy as a [RunPolicy] for [sex]. The folded object's bands map 1:1 onto the run
     * chain's fields (`distanceBandBySex[sex]` is the only per-sex read); fields the policy
     * does not carry read as their zero values, which is how the official entity defaults.
     */
    fun toRunPolicy(sex: Int): RunPolicy? {
        val policy = this.policy ?: return null
        val bands = policy.get("distanceBandBySex")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.takeIf { it.size() == 2 } ?: return null
        val band = bands[sex.takeIf { it == 0 || it == 1 } ?: 1]
            ?.takeIf { it.isJsonArray && it.asJsonArray.size() >= 2 }?.asJsonArray ?: return null
        fun scalarOf(key: String): Double {
            val element = policy.get(key) ?: return 0.0
            if (!element.isJsonPrimitive) return 0.0
            return runCatching { element.asDouble }.getOrNull() ?: 0.0
        }
        fun bandOf(key: String, at: Int): Double {
            val array = policy.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return 0.0
            val element = if (at < array.size()) array[at] else return 0.0
            if (!element.isJsonPrimitive) return 0.0
            return runCatching { element.asDouble }.getOrNull() ?: 0.0
        }
        val minDistance = band[0].takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asDouble }.getOrNull() }?.toInt() ?: 0
        val policyValue = scalarOf("runMode").toInt().let { if (it == 1) 1 else 0 }
        return RunPolicy(
            policy = policyValue,
            mode = RunMode.fromPolicy(policyValue),
            minDistance = minDistance,
            areas = emptyList(),
            minRunTime = scalarOf("minRunSeconds").toInt(),
            dayGoal = band[1].takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble }.getOrNull() } ?: 0.0,
            timeInterval = scalarOf("segmentSeconds").toInt(),
            unqualifiedRate = scalarOf("unqualifiedRate").toInt(),
            stepBottom = bandOf("cadenceBand", 0),
            intervalStepModel = scalarOf("intervalStepModel").toInt(),
            speedStandard = scalarOf("speedStandard").toInt(),
            speedTop = bandOf("paceBand", 0),
            stepTop = bandOf("cadenceBand", 1).toInt(),
            freedomElectronicFence = policy.get("allowOutsideFence")
                ?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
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
         * written shape (`meta` + `yaw` ledger) and a plain mod text (no `yaw`): the mod's keys
         * are the same either way.
         *
         * `school` comes from the caller's fallback — the session's campus name; neither the mod
         * nor this file names its campus (2026-12-10 用户口径). A fallback-less reader (the
         * digest-keyed store) gets an empty [school]: the load path refills it from the session.
         */
        fun fromJson(text: String, digest: String, fallbackSchool: String): CampusDocument? {
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                ?: return null
            if (root.getAsJsonObject("meta") == null) return null
            val school = fallbackSchool
            // The folded policy object, verbatim. The old two-slot array shape (the pre-fold
            // mod shape, still in old disk files) reads as absent: the scheduler refills it
            // from the mod or the server.
            val policy = root.get("policy")?.takeIf { it.isJsonObject }?.asJsonObject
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
                policy = policy,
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
