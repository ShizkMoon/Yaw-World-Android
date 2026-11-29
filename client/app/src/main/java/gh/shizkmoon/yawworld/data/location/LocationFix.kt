package gh.shizkmoon.yawworld.data.location

import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms
import gh.shizkmoon.yawworld.data.geo.GeoPoint

/** Single position report from the platform, kept in the datum the platform gave us (WGS-84). */
data class LocationFix(
    val point: GeoPoint,
    val accuracyMeters: Float,
    val provider: String,
    val timestampMillis: Long,
    /**
     * Android sets this when the fix came from a mock provider (developer options, Fake GPS…
     * apps). It is advisory — a rooted device can clear it — so it feeds a warning, not a refusal.
     */
    val isMock: Boolean = false,
    val speedMetersPerSecond: Float = 0f,
    val bearingDegrees: Float = 0f,
    /** GNSS satellite count when the platform reports it (`GnssStatus`, API 24+). */
    val satellites: Int = 0,
) {
    /** Position in the datum the campus zones and the run backend use. */
    val gcj02: GeoPoint get() = CoordinateTransforms.wgs84ToGcj02(point)

    fun ageMillis(nowMillis: Long): Long = (nowMillis - timestampMillis).coerceAtLeast(0L)

    fun isStale(nowMillis: Long, maxAgeMillis: Long = STALE_AFTER_MILLIS): Boolean =
        ageMillis(nowMillis) > maxAgeMillis

    /** Fixes worse than this cannot tell "at the gate" from "across the road". */
    fun isCoarse(maxAccuracyMeters: Float = COARSE_ACCURACY_METERS): Boolean =
        accuracyMeters > maxAccuracyMeters

    companion object {
        const val STALE_AFTER_MILLIS = 30_000L
        const val COARSE_ACCURACY_METERS = 65f
    }
}

/** Where the location subsystem currently stands. Drives the status line on the run screen. */
sealed interface LocationState {
    /** No request made yet, or updates stopped. */
    data object Idle : LocationState

    /** Provider registered, no fix has arrived yet. */
    data object Acquiring : LocationState

    data class Active(val fix: LocationFix) : LocationState

    /** Location permission missing. */
    data object PermissionMissing : LocationState

    /** Permission granted but the system location toggle is off / no provider is enabled. */
    data object ServiceDisabled : LocationState

    data class Failed(val reason: String) : LocationState
}

enum class LocationPermission {
    NOT_REQUESTED,

    /** Precise (fine) location — required to register GPS. */
    GRANTED,

    /** Approximate only. Enough for "which campus am I near", not for a run track. */
    GRANTED_COARSE,
    DENIED,

    /** "Don't ask again" — the only way back is the system settings page. */
    DENIED_PERMANENTLY,
    ;

    val granted: Boolean
        get() = this == GRANTED || this == GRANTED_COARSE

    /** True when fixes will be too coarse to attribute a run track to. */
    val isCoarseOnly: Boolean
        get() = this == GRANTED_COARSE
}
