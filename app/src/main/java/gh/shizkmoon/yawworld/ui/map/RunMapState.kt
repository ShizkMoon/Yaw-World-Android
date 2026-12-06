package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.run.track.CheckpointState

/**
 * Everything the campus map draws, independent of the ViewModel.
 *
 * All coordinates are GCJ-02, like the fence, the checkpoints and the device fix. [fences] are the
 * server's rings (open, first vertex not repeated). [schoolRoads] is the account's school network
 * from the school mod, drawn whenever it is loaded.
 *
 * The renderer reads only this: it owns no state of its own beyond the camera, so a run console, a
 * plan preview and a history detail differ purely in what they put here.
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
    /** The school's own road network (the school mod's `roads` segment). Null until it loads. */
    val schoolRoads: SchoolRoads? = null,
    /**
     * Fit the first camera move to [track] alone, with the road network and the fences as
     * reference layers instead of fit subjects.
     *
     * The history detail page sets this: its subject is the recorded run, so the camera opens on
     * the run's own extent whether or not a school network loaded — panning and zooming reach the
     * rest. The default (false) keeps the run console's fit: fence first, then everything.
     */
    val fitToTrack: Boolean = false,
)
