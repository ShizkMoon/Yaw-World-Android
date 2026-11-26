package com.campusrun.client.data.location

import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import kotlin.math.max

/**
 * A campus running zone as the backend describes it: a closed polygon in GCJ-02, plus the
 * check-in/destination points that belong to it.
 *
 * Field names mirror `api/v560/running/campusZoneList` and
 * `api/v560/get/destinationRun/points`; see `.agents/knowledge/run-session-contract.md` for which parts are confirmed and which are
 * still inferred.
 */
data class CampusZone(
    val id: Int,
    val name: String,
    /** Closed ring; the first vertex is not repeated at the end. */
    val boundary: List<GeoPoint>,
    val checkpoints: List<RunCheckpoint> = emptyList(),
) {
    init {
        require(boundary.all { it.system == CoordinateSystem.GCJ02 }) {
            "campus zone boundary must be GCJ-02"
        }
    }

    fun contains(point: GeoPoint): Boolean =
        GeoMath.contains(point.asSystem(CoordinateSystem.GCJ02), boundary)

    fun centroid(): GeoPoint = GeoMath.centroid(boundary)

    /**
     * Distance to the zone edge in metres: 0 when inside, otherwise the shortest distance to any
     * vertex or ring segment. Uses a local equirectangular projection, which is exact enough at
     * the few-kilometre scale of a campus.
     */
    fun distanceToEdgeMeters(point: GeoPoint): Double =
        GeoMath.distanceToPolygonEdge(point.asSystem(CoordinateSystem.GCJ02), boundary)

    fun nearestCheckpoint(point: GeoPoint): RunCheckpoint? =
        checkpoints.minByOrNull { it.distanceMeters(point) }
}

/**
 * One check-in point. [point] is **GCJ-02**: the server sends each point twice (`lon/lat` in
 * WGS-84, `glon/glat` in GCJ-02), and only the GCJ-02 copy lines up with the fence, the device
 * fixes and the map. Named `gcj02` so no caller can mistake the datum for a choice.
 */
data class RunCheckpoint(
    val id: Int,
    val name: String,
    val gcj02: GeoPoint,
    /**
     * Inside this radius the checkpoint counts as reached (`<=`, matching the official client).
     * A server-supplied `radius` still wins; the default is [CHECKPOINT_RADIUS_METERS] because the
     * server does not send the field today, so the default *is* the judgement value.
     */
    val radiusMeters: Double = DEFAULT_RADIUS_METERS,
    /** `pointsResModels[].isFixed == 1`: the one fixed point of this round, else a random one. */
    val isFixed: Boolean = false,
) {
    /** Same as [gcj02]; the name the older call sites use. */
    val point: GeoPoint get() = gcj02

    init {
        require(point.system == CoordinateSystem.GCJ02) { "checkpoint must be GCJ-02" }
    }

    fun distanceMeters(from: GeoPoint): Double =
        GeoMath.distanceMeters(from.asSystem(CoordinateSystem.GCJ02), point)

    /** Closed interval: the official client passes at exactly 25.0 m (`RunRandomPImpl.java:338-360`). */
    fun isReached(from: GeoPoint): Boolean = distanceMeters(from) <= radiusMeters

    companion object {
        /**
         * Same value as [CHECKPOINT_RADIUS_METERS], not a zone-polygon radius: the only use of
         * [radiusMeters] is [isReached], i.e. the check-in judgement. It was 50 m, which silently
         * overrode the tracker's 30 m (`radiusMeters.takeIf { it > 0.0 }`), so the two code paths
         * disagreed. One number now.
         *
         * The server does not send `radius` today (probe evidence log, 2026-10-30:
         * `grep -c radius` = 0 across the zonelist responses; see
         * `.agents/knowledge/api-endpoint-contracts.md`, "探针批次地图"), so this
         * default is the value that decides whether a point passes.
         */
        const val DEFAULT_RADIUS_METERS: Double = CHECKPOINT_RADIUS_METERS
    }
}

/** Result of matching the current position against the zone list. */
sealed interface ZoneMatch {
    /** Position is inside [zone]. [nearestCheckpoint] is the closest check-in point, if any. */
    data class Inside(
        val zone: CampusZone,
        val nearestCheckpoint: RunCheckpoint? = null,
        val checkpointDistanceMeters: Double = Double.NaN,
    ) : ZoneMatch

    /** Position is outside every zone; [distanceMeters] is to the nearest edge. */
    data class Outside(
        val zone: CampusZone,
        val distanceMeters: Double,
        val bearingDegrees: Double,
        val nearestCheckpoint: RunCheckpoint? = null,
        val checkpointDistanceMeters: Double = Double.NaN,
    ) : ZoneMatch

    data object NoZones : ZoneMatch

    data object NoFix : ZoneMatch
}

object CampusLocator {
    /** Picks the containing zone, else the nearest one. Input must be a real fix. */
    fun locate(point: GeoPoint, zones: List<CampusZone>): ZoneMatch {
        if (zones.isEmpty()) return ZoneMatch.NoZones
        if (!point.isValid) return ZoneMatch.NoFix
        val gcj = point.asSystem(CoordinateSystem.GCJ02)
        zones.firstOrNull { it.contains(gcj) }?.let { zone ->
            val checkpoint = zone.nearestCheckpoint(gcj)
            return ZoneMatch.Inside(
                zone = zone,
                nearestCheckpoint = checkpoint,
                checkpointDistanceMeters = checkpoint?.distanceMeters(gcj) ?: Double.NaN,
            )
        }
        val nearest = zones.minBy { it.distanceToEdgeMeters(gcj) }
        val distance = nearest.distanceToEdgeMeters(gcj)
        val anchor = GeoMath.nearestPointOnPolygon(gcj, nearest.boundary)
        val checkpoint = nearest.nearestCheckpoint(gcj)
        return ZoneMatch.Outside(
            zone = nearest,
            distanceMeters = distance,
            bearingDegrees = GeoMath.bearingDegrees(gcj, anchor),
            nearestCheckpoint = checkpoint,
            checkpointDistanceMeters = checkpoint?.distanceMeters(gcj) ?: Double.NaN,
        )
    }

    /** Distance kept for display: metres under 1 km, otherwise one decimal in km. */
    fun formatDistance(meters: Double): String = when {
        meters.isNaN() -> "—"
        meters < 1000.0 -> "${meters.toInt()} m"
        else -> String.format(java.util.Locale.ROOT, "%.1f km", meters / 1000.0)
    }

    /** Rough "walking minutes" for the distance-outside card; 1.4 m/s is a brisk campus walk. */
    fun walkingMinutes(meters: Double, speedMetersPerSecond: Double = 1.4): Int {
        if (meters <= 0 || speedMetersPerSecond <= 0) return 0
        return max(1, Math.ceil(meters / speedMetersPerSecond / 60.0).toInt())
    }

    /**
     * One-line "how do I get there" hint, or null when a walking estimate would be nonsense
     * (another city). The same reasoning hides a 1000 km checkpoint distance.
     */
    fun walkingHint(meters: Double, maxWalkMeters: Double = 5_000.0): String? =
        if (meters.isNaN() || meters > maxWalkMeters) null
        else "走约 ${walkingMinutes(meters)} 分钟"
}
