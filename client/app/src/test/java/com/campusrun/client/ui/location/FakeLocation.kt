package com.campusrun.client.ui.location

import com.campusrun.client.data.location.CachedRunZone
import com.campusrun.client.data.location.CampusZone
import com.campusrun.client.data.location.CampusZoneRepository
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CampusZoneParser
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationSource
import com.campusrun.client.data.location.PermissionGate
import com.campusrun.client.data.location.RunCheckpoint
import com.campusrun.client.data.location.RunZoneCache

class FakeLocationSource(
    var enabled: Boolean = true,
    var lastKnown: LocationFix? = null,
) : LocationSource {
    var started = 0
        private set
    private var onFix: ((LocationFix) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    override fun isLocationEnabled(): Boolean = enabled
    override fun lastKnownFix(): LocationFix? = lastKnown
    override fun start(onFix: (LocationFix) -> Unit, onError: (String) -> Unit) {
        started++
        this.onFix = onFix
        this.onError = onError
    }

    override fun stop() {
        onFix = null
        onError = null
    }

    fun emit(fix: LocationFix) = requireNotNull(onFix) { "source not started" }.invoke(fix)
    fun fail(message: String) = requireNotNull(onError) { "source not started" }.invoke(message)
}

class FakePermissionGate(
    var permission: LocationPermission = LocationPermission.GRANTED,
) : PermissionGate {
    override fun status(): LocationPermission = permission
    override val canRequest: Boolean get() = true
}

class FakeZoneRepository(
    var zones: List<CampusZone> = emptyList(),
    var failure: String? = null,
) : CampusZoneRepository {
    override suspend fun loadZones(): Result<List<CampusZone>> =
        failure?.let { Result.failure(IllegalStateException(it)) } ?: Result.success(zones)
}

/**
 * In-memory stand-in for `files/run-zones`. Same contract as `FileRunZoneCache` minus the disk:
 * newest first, one entry per campus.
 */
class FakeRunZoneCache(
    entries: List<CachedRunZone> = emptyList(),
) : RunZoneCache {
    val entries = entries.toMutableList()
    var writes = 0
        private set
    var reads = 0
        private set

    override suspend fun read(): List<CachedRunZone> {
        reads++
        return entries.toList()
    }

    override suspend fun write(entry: CachedRunZone) {
        writes++
        entries.removeAll { it.sameCampusAs(entry) }
        entries.add(0, entry)
    }

    override suspend fun clear() {
        entries.clear()
    }
}

object TestGeo {
    const val NOW = 1_700_000_000_000L

    fun fix(
        lat: Double,
        lng: Double,
        accuracy: Float = 10f,
        mock: Boolean = false,
        timestamp: Long = NOW,
        provider: String = "gps",
        satellites: Int = 12,
    ) = LocationFix(
        point = GeoPoint(lat, lng, CoordinateSystem.WGS84),
        accuracyMeters = accuracy,
        provider = provider,
        timestampMillis = timestamp,
        isMock = mock,
        satellites = satellites,
    )

    /** The demo campus square, in GCJ-02. */
    val zone: CampusZone = CampusZone(
        id = 1,
        name = "江城大学 · 东湖校区",
        boundary = listOf(
            GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
            GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0100, CoordinateSystem.GCJ02),
            GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02),
        ),
        checkpoints = listOf(
            // Array order is the server's order: the run policy reads it as the visiting order.
            RunCheckpoint(11, "东门", GeoPoint(30.0000, 120.0100, CoordinateSystem.GCJ02), 50.0),
            RunCheckpoint(12, "南操场", GeoPoint(30.0100, 120.0000, CoordinateSystem.GCJ02), 50.0),
        ),
    )

    /** WGS-84 input that lands inside [zone] once converted (centre of the square). */
    fun insideZoneFix(): LocationFix {
        val centreGcj = GeoPoint(30.0050, 120.0050, CoordinateSystem.GCJ02)
        val centreWgs = com.campusrun.client.data.location.CoordinateTransforms
            .gcj02ToWgs84(centreGcj)
        return fix(centreWgs.latitude, centreWgs.longitude)
    }

    fun parse(json: String): List<CampusZone> = CampusZoneParser.parse(json)
}
