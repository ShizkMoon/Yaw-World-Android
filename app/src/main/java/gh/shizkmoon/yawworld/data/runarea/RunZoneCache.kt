package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import gh.shizkmoon.yawworld.data.run.RunArea
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The last successful run-chain answer for one school's campus, kept between launches.
 *
 * What is cached is the campus's standing configuration — the fence, the policy, the run-mode
 * decision — the things that do not change overnight. The checkpoint points are NOT cached
 * (2026-12-06 用户口径：打卡点不应该被缓存): the server generates a fresh set for every request,
 * and a stored set would show yesterday's points as today's. Every reader paints the cached
 * fence/policy first and then asks the point route for a new set.
 *
 * Entries are per school *and* per campus: the file key is the school-name digest (the same
 * digest the school-road cache uses), because every field in an answer — fence, policy —
 * describes the campus and nothing about the account, so any account of that school reuses the
 * file. [fence] is the ring the chain returned, so a campus the runner moved away from is still
 * there, without ever being drawn under another one.
 */
data class CachedRunZone(
    /** `System.currentTimeMillis()` when the chain answered. */
    val savedAtMillis: Long,
    val zone: RunZoneData,
    /**
     * `SchoolKey.digestOf(school)` of the campus this answer describes, written when the entry is
     * stored. Empty on entries written before the field existed — those can only be matched by
     * geometry ([covers]/[sameCampusAs]), which is the fallback the readers keep.
     */
    val schoolDigest: String = "",
) {
    /** The fence ring of this answer, or empty when the server never got that far. */
    val fence: List<GeoPoint> get() = zone.fence?.boundary ?: zone.zone?.boundary.orEmpty()

    val frame: GeoFrame? get() = GeoFrame.of(fence)

    /**
     * The anchor is inside this campus.
     *
     * No fence means the answer never got past the points request, so it cannot claim *or* deny a
     * location — [covers] treats it as covering anything, which is what keeps the cached fence on
     * screen instead of triggering a new request on every launch.
     */
    fun covers(point: GeoPoint?): Boolean {
        if (fence.size < 3) return true
        if (point == null || !point.isValid) return true
        return GeoMath.contains(point.asSystem(CoordinateSystem.GCJ02), fence)
    }

    fun sameCampusAs(other: CachedRunZone): Boolean {
        val mine = frame ?: return false
        val theirs = other.frame ?: return false
        return GeoFrame.sameCampus(mine, theirs)
    }

    /** Old enough that a refresh is due even though nothing moved. */
    fun isStale(nowMillis: Long, maxAgeMillis: Long = MAX_AGE_MILLIS): Boolean =
        nowMillis - savedAtMillis >= maxAgeMillis

    /**
     * Whether this entry can stand in for the campus: a policy with a distance to route on.
     * The checkpoint points take no part — they are fetched fresh on every entry into a page
     * that needs them, never from this store.
     */
    val usable: Boolean
        get() = zone.policy.minDistance > 0

    /**
     * Whether this entry belongs to [digest]. Entries without a stored digest (pre-field files)
     * belong to whichever campus geometry says, so they pass; a written digest must match
     * exactly — that is the whole point of carrying it.
     */
    fun belongsTo(digest: String): Boolean =
        schoolDigest.isBlank() || schoolDigest == digest

    companion object {
        /**
         * 一学期（约 4 个月，2026-12-05 用户口径：fence/rules 准常量，打卡点本来就是随机
         * 生成的——缓存里没有一样东西会因为「过了一夜」而失效）。12 h 的旧值是「服务端每天
         * 换点位」时代的遗留，那条理由随打卡点改由 sim 自造而不成立。
         */
        const val MAX_AGE_MILLIS = 120L * 24L * 60L * 60L * 1000L
    }
}

/** Storage for [CachedRunZone]s. One file per school key, newest entry first. */
interface RunZoneCache {
    /** Every stored answer, newest first. Never throws: an unreadable store is an empty list. */
    suspend fun read(): List<CachedRunZone>

    /** Stores [entry], replacing the stored answer for the same campus. */
    suspend fun write(entry: CachedRunZone)

    suspend fun clear()
}

/**
 * `files/run-zones/<school-key>.json` → the last few campus answers for that school.
 *
 * [account] is the caller's notion of "which school asked": the app passes the school-name
 * digest, so every account of the same school shares one file, and an empty key (no session) is
 * "anonymous" — disposable, gone at the next sign-in's write.
 *
 * Deliberately a plain file rather than SharedPreferences: the blob is a few kilobytes of
 * coordinates, it is disposable, and a corrupt file must degrade to "ask the server" instead of
 * throwing out of a preference read.
 */
class FileRunZoneCache(
    private val directory: File,
    /**
     * The school key the files are filed under — the app passes `SchoolKey.digestOf(campusName)`.
     * An empty key files under "anonymous": nothing readable for any signed-in school.
     */
    private val account: () -> String,
) : RunZoneCache {

    override suspend fun read(): List<CachedRunZone> = withContext(Dispatchers.IO) {
        runCatching {
            val file = fileFor(account()) ?: return@runCatching emptyList()
            if (!file.isFile || file.length() > MAX_BYTES) return@runCatching emptyList()
            RunZoneCodec.decode(file.readText())
        }.getOrDefault(emptyList())
    }

    override suspend fun write(entry: CachedRunZone) = withContext(Dispatchers.IO) {
        runCatching {
            val file = fileFor(account()) ?: return@runCatching
            directory.mkdirs()
            val kept = RunZoneCodec.decode(file.takeIf { it.isFile }?.readText())
                .filterNot { it.sameCampusAs(entry) }
            // Newest first, newest campus wins; a runner has one campus at a time and the older
            // entries only exist so a campus they came back to still opens instantly.
            file.writeText(RunZoneCodec.encode((listOf(entry) + kept).take(MAX_ENTRIES)))
        }
        Unit
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        runCatching { fileFor(account())?.delete() }
        Unit
    }

    private fun fileFor(account: String): File? {
        // 64 hex characters is a full SchoolKey digest; longer keys would only come from something
        // that is not ours, and those are truncated rather than turned into paths.
        val safe = account.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(64)
            .ifBlank { "anonymous" }
        return File(directory, "$safe.json")
    }

    companion object {
        /** A campus answer is a few kB; anything larger is not one of ours. */
        const val MAX_BYTES = 256 * 1024
        const val MAX_ENTRIES = 4
    }
}

/**
 * JSON for [CachedRunZone].
 *
 * Every coordinate is stored as the bare `[lat, lon]` pair in GCJ-02 — the only datum the map,
 * the fence and the tracker use. Gson maps the small `Stored*` shapes below rather than the domain
 * models, so a field added to [RunZoneData] is a compile error here until the codec is updated
 * instead of a silent loss on disk.
 */
internal object RunZoneCodec {
    const val SCHEMA_VERSION = 1

    private val gson = Gson()

    fun encode(entries: List<CachedRunZone>): String =
        gson.toJson(StoredFile(SCHEMA_VERSION, entries.map(StoredEntry::fromModel)))

    fun decode(text: String?): List<CachedRunZone> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val file = gson.fromJson(text, StoredFile::class.java) ?: return emptyList()
            if (file.schemaVersion != SCHEMA_VERSION) return emptyList()
            file.entries.orEmpty().mapNotNull { it.toModel() }
        }.getOrDefault(emptyList())
    }

    private data class StoredPoint(val lat: Double, val lng: Double)

    private data class StoredArea(
        val id: Int,
        val name: String,
        val valid: Boolean,
        val select: Boolean,
        val fenceIds: List<Int>? = null,
    )

    private data class StoredPolicy(
        val policy: Int,
        val minDistance: Int,
        val areas: List<StoredArea>? = null,
        val geoFenceUpdateTime: Long = 0L,
        val freedomElectronicFence: Boolean = false,
        val message: String? = null,
    )

    private data class StoredZone(val id: Int, val name: String, val points: List<StoredPoint>? = null)

    private data class StoredFence(
        val id: Int,
        val name: String,
        val points: List<StoredPoint>? = null,
        val bare: List<StoredPoint>? = null,
    )

    private data class StoredEntry(
        val savedAt: Long,
        /**
         * 归一化校名的 SHA-256。**必须可空**：Gson 用 Unsafe 分配绕过 Kotlin 默认值，存量文件
         * 缺这个键时这里会塞 null 而不是空串——non-null 声明会让每一条旧条目在 [toModel] 里
         * 抛 NPE、整份文件被 runCatching 吞成空列表。
         */
        val schoolDigest: String? = null,
        val zone: StoredZone? = null,
        val fence: StoredFence? = null,
        val policy: StoredPolicy? = null,
        // `checkpoints` 故意不在了：打卡点不缓存（2026-12-06 用户口径）。存量文件里的这个键
        // Gson 直接忽略，读出的条目点位为空，读者向服务端现取。
        /** 同 [schoolDigest]：必须可空，Gson 对缺键的 non-null String 会塞 null。 */
        val geoFencesJson: String? = null,
    ) {
        fun toModel(): CachedRunZone? {
            val storedPolicy = policy ?: return null
            val ring = zone?.points.orEmpty().mapNotNull(::toGcj)
            val fenceRing = fence?.points.orEmpty().mapNotNull(::toGcj)
            val bare = fence?.bare.orEmpty().mapNotNull { point ->
                GeoPoint(point.lat, point.lng, CoordinateSystem.BD09).takeIf { it.isValid }
            }
            return CachedRunZone(
                savedAtMillis = savedAt,
                schoolDigest = schoolDigest.orEmpty(),
                zone = RunZoneData(
                    zone = zone?.let {
                        CampusZone(id = it.id, name = it.name, boundary = ring)
                    },
                    // Points are deliberately absent: the cache stores the campus's standing
                    // configuration only, and every reader fetches a fresh point set from the
                    // server. An old file's `checkpoints` key is ignored on read.
                    checkpoints = emptyList(),
                    policy = RunPolicy(
                        policy = storedPolicy.policy,
                        mode = RunMode.fromPolicy(storedPolicy.policy),
                        minDistance = storedPolicy.minDistance,
                        areas = storedPolicy.areas.orEmpty().map { area ->
                            RunArea(
                                id = area.id,
                                name = area.name,
                                valid = area.valid,
                                select = area.select,
                                fenceIds = area.fenceIds.orEmpty(),
                            )
                        },
                        geoFenceUpdateTime = storedPolicy.geoFenceUpdateTime,
                        freedomElectronicFence = storedPolicy.freedomElectronicFence,
                        message = storedPolicy.message,
                    ),
                    fence = fence?.takeIf { fenceRing.size >= 3 }?.let {
                        RunFence(
                            id = it.id,
                            name = it.name,
                            boundary = fenceRing,
                            bareBoundary = bare.takeIf { entry -> entry.size == fenceRing.size },
                        )
                    },
                    geoFencesJson = geoFencesJson.orEmpty(),
                ),
            )
        }

        private fun toGcj(point: StoredPoint): GeoPoint? =
            GeoPoint(point.lat, point.lng, CoordinateSystem.GCJ02).takeIf { it.isValid }

        companion object {
            fun fromModel(entry: CachedRunZone): StoredEntry {
                val data = entry.zone
                fun store(point: GeoPoint) = StoredPoint(point.latitude, point.longitude)
                return StoredEntry(
                    savedAt = entry.savedAtMillis,
                    schoolDigest = entry.schoolDigest.ifBlank { null },
                    zone = data.zone?.let { zone ->
                        StoredZone(zone.id, zone.name, zone.boundary.map(::store))
                    },
                    fence = data.fence?.let { fence ->
                        StoredFence(
                            id = fence.id,
                            name = fence.name,
                            points = fence.boundary.map(::store),
                            bare = fence.bareBoundary?.map(::store),
                        )
                    },
                    policy = StoredPolicy(
                        policy = data.policy.policy,
                        minDistance = data.policy.minDistance,
                        areas = data.policy.areas.map { area ->
                            StoredArea(area.id, area.name, area.valid, area.select, area.fenceIds)
                        },
                        geoFenceUpdateTime = data.policy.geoFenceUpdateTime,
                        freedomElectronicFence = data.policy.freedomElectronicFence,
                        message = data.policy.message,
                    ),
                    geoFencesJson = data.geoFencesJson,
                )
            }
        }
    }

    private data class StoredFile(val schemaVersion: Int = 0, val entries: List<StoredEntry>? = null)
}
