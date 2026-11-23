package com.campusrun.client.ui.map

import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.SchoolRoads
import com.campusrun.client.data.run.track.CheckpointState

/**
 * Everything [RunMapView] draws, independent of the ViewModel.
 *
 * All coordinates are GCJ-02, like the fence, the checkpoints and the device fix. [fences] are the
 * server's rings (open, first vertex not repeated); [roads] is the campus basemap, which the map
 * drops when it belongs to a different fence. [schoolRoads] is the account's school network from
 * `campus-nav` — an overlay, not a basemap, so it is drawn whenever it is loaded.
 */
data class RunMapState(
    val runner: GeoPoint? = null,
    /** Reported accuracy in metres; null or non-positive means "do not draw a ring". */
    val accuracyMeters: Float? = null,
    val checkpoints: List<CheckpointState> = emptyList(),
    /** The point the runner is heading for, ringed more strongly than the rest. */
    val nextCheckpoint: CheckpointState? = null,
    val track: List<GeoPoint> = emptyList(),
    val fences: List<List<GeoPoint>> = emptyList(),
    /**
     * Points picked on the map, in visit order, drawn as one polyline plus a node per point.
     *
     * The record page fills this; a live run leaves it empty, so the layers it drives stay empty
     * and nothing on the run console changes.
     */
    val waypoints: List<GeoPoint> = emptyList(),
    val roads: CampusRoads? = null,
    /** The school's `campus-nav` road network. Null until it loads, or on the run console. */
    val schoolRoads: SchoolRoads? = null,
)
