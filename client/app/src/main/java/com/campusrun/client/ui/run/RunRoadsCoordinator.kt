package com.campusrun.client.ui.run

import com.campusrun.client.data.api.ErrorMessages
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.campusrun.client.data.location.CampusBasemapRepository
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.RunFenceRepository
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.location.SchoolRoadsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Everything the run console's map needs from the network, which is **two** independent layers:
 *
 *  - the **basemap** — OSM vectors for the fence the run chain delivered, built on device and
 *    cached per campus;
 *  - the **school network** — `campus-nav`'s routing centerlines, from a different host, which
 *    replace the basemap's own road lines once they arrive.
 *
 * They are fetched independently and fail independently, and neither is ever a reason to block a
 * run: the map falls back to the bundled extract, then to the run area alone.
 *
 * This lived inside [RunViewModel] and made it the place where "which road lines are drawn" had to
 * be read next to the run state machine, the upload queue and the checkpoint tracker. It is
 * coordination, not run logic: nothing here decides whether a run may start, and nothing here
 * reads the track. Moving it out leaves the view model with one fewer job pair to cancel and one
 * fewer latch to reason about.
 *
 * State still lands in [RunUiState] — the coordinator writes through [update] rather than holding
 * a second copy — so the screen keeps a single source of truth.
 */
/**
 * The two repositories the map's network layers come from, plus the name that selects the school
 * network.
 *
 * Grouped rather than passed one by one because they are always configured together and always
 * absent together — a caller with no basemap repository has no business passing a fence one.
 * Holding them in a value type also lets the view model build the coordinator inside its own body,
 * where `viewModelScope` exists, instead of needing the caller to construct it first.
 */
data class RunRoadsDeps(
    /** Builds this campus's basemap from OSM after the fence arrives; null disables it. */
    val basemap: CampusBasemapRepository? = null,
    /**
     * Fallback frame source for the basemap: when the run chain stops before the fence (tonight's
     * closed run window stops it at `policy`), the fence endpoint is still reachable, and the map
     * should not stay blank just because a run cannot start.
     */
    val fences: RunFenceRepository? = null,
    /** The account's `campus-nav` network, drawn instead of OSM's `highway=*` lines. */
    val schoolRoads: SchoolRoadsRepository? = null,
    /** The signed-in account's `campusName`, which selects the network. */
    val school: () -> String? = { null },
)

class RunRoadsCoordinator(
    private val deps: RunRoadsDeps,
    private val scope: CoroutineScope,
    /** The state to read the current basemap / zone from. */
    private val currentState: () -> RunUiState,
    /** Writes into [RunUiState]; passed as `MutableStateFlow.update` so each change stays atomic. */
    private val update: ((RunUiState) -> RunUiState) -> Unit,
    /** One line for the status sheet — a tap that could not be served, never a failure. */
    private val emit: (String) -> Unit,
) {

    private var basemapJob: Job? = null
    private var schoolRoadsJob: Job? = null

    /** The school network is asked for once per process; a tab switch must not re-fetch. */
    private var schoolRoadsRequested = false

    /**
     * Called whenever the run chain hands over an answer.
     *
     * [RunZoneData] carries the fence, so this is the first moment the basemap can be keyed. Both
     * layers are asked for here because they share the event, not because they depend on each
     * other.
     */
    fun ensure(data: RunZoneData) {
        ensureSchoolRoads()
        if (deps.basemap == null) return
        // Same campus already built or being built: the fence shifts by metres between requests,
        // and rebuilding on every refresh would be a network call per tab switch.
        if (basemapJob?.isActive == true) return
        val known = CampusRoads.Frame.of(data.zone?.boundary.orEmpty())
        if (known != null && currentState().basemap?.belongsTo(known) == true) return
        basemapJob = scope.launch {
            val frame = known ?: fenceFrame() ?: return@launch
            ensureBasemap(frame, force = false)
        }
    }

    /**
     * 「重新下载底图」: forget this campus's cached basemap and build it again.
     *
     * Without this a campus that was first built while Overpass was rate-limiting stayed blank
     * until the runner cleared app data.
     */
    fun reload() {
        val frame = currentState().basemap?.frame
            ?: CampusRoads.Frame.of(currentState().zone.zone?.boundary.orEmpty())
        if (frame == null) {
            emit("还没有拿到跑区，先刷新点位")
            return
        }
        basemapJob?.cancel()
        deps.basemap?.invalidate(frame)
        update { it.copy(basemap = null, basemapStats = RunUiState.BasemapStats(loading = true)) }
        basemapJob = scope.launch { ensureBasemap(frame, force = true) }
    }

    /**
     * The account's `campus-nav` network, drawn as the campus road layer.
     *
     * Latched like the record page's copy: a tab switch, a rotation or a zone refresh must not
     * re-fetch. Failure is not an error state — the basemap's OSM roads stay, and the map is
     * exactly what it was before this feature existed.
     */
    fun ensureSchoolRoads() {
        val repository = deps.schoolRoads ?: return
        if (schoolRoadsRequested) return
        schoolRoadsRequested = true
        schoolRoadsJob = scope.launch {
            repository.load(deps.school().orEmpty())
                .onSuccess { roads ->
                    DiagnosticsLog.i(RUN_TAG, "school network ${roads.label} for the run map")
                    update { it.copy(schoolRoads = roads) }
                }
                .onFailure { error ->
                    DiagnosticsLog.w(RUN_TAG, "school network unavailable: ${error.message}")
                    // Deliberately silent on screen: the record page is where the network is the
                    // subject. Here it only decides which road lines are drawn.
                }
        }
    }

    /**
     * OSM vectors for [frame] — the fallback when the AMap tiles cannot be had, and the layer that
     * gives buildings and water a label-free fill.
     */
    private suspend fun ensureBasemap(frame: CampusRoads.Frame, force: Boolean) {
        val repository = deps.basemap ?: return
        if (!force && currentState().basemap?.belongsTo(frame) == true) return
        update {
            it.copy(
                basemapStats = (it.basemapStats ?: RunUiState.BasemapStats())
                    .copy(loading = true, error = null),
            )
        }
        repository.forFrame(frame)
            .onSuccess { roads ->
                update {
                    it.copy(
                        basemap = roads,
                        basemapStats = RunUiState.BasemapStats(
                            roads = roads.roads.size,
                            buildings = roads.areas.count { area -> area.kind == "building" },
                            areas = roads.areas.size,
                            loading = false,
                            error = null,
                        ),
                    )
                }
            }
            .onFailure { error ->
                // A failure leaves `basemap` as it was: the bundled extract (if it is this campus)
                // or nothing. It is a basemap, never a reason to block a run — but the sheet says
                // why it is missing instead of hiding it.
                update {
                    it.copy(
                        basemapStats = RunUiState.BasemapStats(
                            roads = it.basemap?.roads?.size ?: 0,
                            buildings = it.basemap?.areas?.count { area -> area.kind == "building" } ?: 0,
                            areas = it.basemap?.areas?.size ?: 0,
                            loading = false,
                            error = ErrorMessages.forDisplay(error, "底图下载失败"),
                        ),
                    )
                }
            }
    }

    /**
     * The fence the server holds for this account, used when the chain never got past `policy`.
     *
     * `getGeoFenceForRun` is independent of the run window: the window gates starting a run, not
     * printing the campus. The largest ring is the one the run happens in — the server sends one
     * per run area.
     */
    private suspend fun fenceFrame(): CampusRoads.Frame? =
        deps.fences?.load()?.getOrNull()?.fences
            ?.maxByOrNull { it.boundary.size }
            ?.let { CampusRoads.Frame.of(it.boundary) }

    private companion object {
        const val RUN_TAG = "CampusRun"
    }
}
