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
 * The server rate-limits the point route (`5 分钟内 3 次`), and its answer for an identical request
 * changes every time. Re-asking on every cold start, tab switch and resume therefore burned the
 * quota and handed the runner a different point set — that is what emptied the map on device.
 * The cache is the fix: the app paints what it already knows first and only asks when the answer
 * is missing, stale, or the runner explicitly tapped 刷新.
 *
 * Entries are per school *and* per campus: the file key is the school-name digest (the same
 * digest the school-road cache uses), because every field in an answer — fence, points, policy —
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
     * location — [covers] treats it as covering anything, which is what keeps a cached point set on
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

    /** Whether this answer can start a run: points, a policy and a run area. */
    val usable: Boolean
        get() = zone.checkpoints.isNotEmpty() && zone.policy.minDistanceMeters > 0

    /**
     * Whether this entry belongs to [digest]. Entries without a stored digest (pre-field files)
     * belong to whichever campus geometry says, so they pass; a written digest must match
     * exactly — that is the whole point of carrying it.
     */
    fun belongsTo(digest: String): Boolean =
        schoolDigest.isBlank() || schoolDigest == digest

    companion object {
        /**
         * 12 hours. Long enough that a runner who opens the app twice in a day never touches the
         * point quota, short enough that yesterday's points are not run today.
         */
        const val MAX_AGE_MILLIS = 12L * 60L * 60L * 1000L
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

    private data class StoredCheckpoint(
        val id: Int,
        val name: String,
        val lat: Double,
        val lng: Double,
        val radius: Double,
        val isFixed: Boolean = false,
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
        val checkpoints: List<StoredCheckpoint>? = null,
        /** 同 [schoolDigest]：必须可空，Gson 对缺键的 non-null String 会塞 null。 */
        val geoFencesJson: String? = null,
    ) {
        fun toModel(): CachedRunZone? {
            val storedPolicy = policy ?: return null
            val points = checkpoints.orEmpty().mapNotNull { point ->
                GeoPoint(point.lat, point.lng, CoordinateSystem.GCJ02)
                    .takeIf { it.isValid }
                    ?.let {
                        RunCheckpoint(
                            id = point.id,
                            name = point.name,
                            gcj02 = it,
                            radiusMeters = point.radius,
                            isFixed = point.isFixed,
                        )
                    }
            }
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
                        CampusZone(id = it.id, name = it.name, boundary = ring, checkpoints = points)
                    },
                    checkpoints = points,
                    policy = RunPolicy(
                        policy = storedPolicy.policy,
                        mode = RunMode.fromPolicy(storedPolicy.policy),
                        minDistanceMeters = storedPolicy.minDistance,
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
                        minDistance = data.policy.minDistanceMeters,
                        areas = data.policy.areas.map { area ->
                            StoredArea(area.id, area.name, area.valid, area.select, area.fenceIds)
                        },
                        geoFenceUpdateTime = data.policy.geoFenceUpdateTime,
                        freedomElectronicFence = data.policy.freedomElectronicFence,
                        message = data.policy.message,
                    ),
                    checkpoints = data.checkpoints.map { point ->
                        StoredCheckpoint(
                            id = point.id,
                            name = point.name,
                            lat = point.gcj02.latitude,
                            lng = point.gcj02.longitude,
                            radius = point.radiusMeters,
                            isFixed = point.isFixed,
                        )
                    },
                    geoFencesJson = data.geoFencesJson,
                )
            }
        }
    }

    private data class StoredFile(val schemaVersion: Int = 0, val entries: List<StoredEntry>? = null)
}
