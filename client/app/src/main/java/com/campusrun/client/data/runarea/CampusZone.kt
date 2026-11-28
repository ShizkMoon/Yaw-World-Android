package com.campusrun.client.data.runarea

import com.campusrun.client.data.geo.CoordinateSystem
import com.campusrun.client.data.geo.GeoMath
import com.campusrun.client.data.geo.GeoPoint

import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS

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
