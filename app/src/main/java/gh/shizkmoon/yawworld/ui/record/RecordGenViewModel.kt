package gh.shizkmoon.yawworld.ui.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.runarea.CheckpointRepository
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.runarea.RunZoneCache
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import gh.shizkmoon.yawworld.data.run.track.RunTrackStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackFabricator
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.data.run.upload.RunCompletion
import gh.shizkmoon.yawworld.data.run.upload.RunFivePoint
import gh.shizkmoon.yawworld.data.run.upload.RunUploadQueue
import gh.shizkmoon.yawworld.data.run.upload.RunUploadTask
import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.session.UserSession
import gh.shizkmoon.yawworld.data.teacher.SelectedTeacherStore
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where the record page is in its two-step job: build a route, look at it, then commit it.
 *
 * 生成 and 上传 are separate taps on purpose. A generated track is the one thing on this page a
 * runner has to *see* before it becomes a record — the trajectory is the whole point of the page,
 * and it is also where a new router (the school's road network, later) is checked by eye. So
 * building one writes nothing: [PREVIEWED] means the geometry is on the map and on nobody's server,
 * and only [upload] appends it to the store.
 */
enum class RecordGenPhase {
    /** Form is editable; nothing has been generated for the current inputs yet. */
    IDLE,

    /** The core (or the Kotlin fallback) is building the track. */
    GENERATING,

    /** A track is drawn on the map and waiting for 上传; nothing has been written yet. */
    PREVIEWED,

    /** 上传 was tapped and the previewed track is being appended to the store. */
    SAVING,

    /** The previewed track was appended; [RecordGenUiState.uploadTask] says what the queue did. */
    SAVED,

    /** The last build or save failed; [RecordGenUiState.message] says why. */
    FAILED,
}

/**
 * What 生成 left on the map: the trajectory 上传 will save, in the runner's own numbers.
 *
 * [track] is the fix positions only — the same geometry the map draws and the store keeps.
 * [distanceMeters] is the length of that polyline, not the form's figure: the generator draws a
 * recorded length inside 50 m of the request, and the saved row and the uploaded `totalDis` both
 * read this number.
 */
data class RecordPreview(
    val track: List<GeoPoint>,
    val distanceMeters: Int,
    val durationSeconds: Long,
)

/**
 * The record page's state: the loaded run area, the points picked on the map, the four parameters,
 * the previewed trajectory, and the last save's outcome.
 *
 * [uploadTask] is the queue's own object, copied in rather than re-derived: a generation that was
 * never queued (no session, a run under the upload gate) leaves it null while
 * [uploadState] is also null, and the page says which of those happened in [message].
 *
 * [preview] is the only thing 生成 writes. It is dropped whenever an input changes, so what the map
 * draws and what 上传 would save are always the same plan.
 */
data class RecordGenUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val zoneName: String? = null,
    val fences: List<List<GeoPoint>> = emptyList(),
    val checkpoints: List<CheckpointState> = emptyList(),
    val waypoints: List<GeoPoint> = emptyList(),
    /** Requested distance, kilometres. */
    val distanceKm: Float = RecordGenViewModel.DEFAULT_DISTANCE_KM,
    /** Requested pace, seconds per kilometre. */
    val paceSecondsPerKm: Int = RecordGenViewModel.DEFAULT_PACE_SECONDS_PER_KM,
    /** Steps per minute; 0 asks the generator for a random runner (170-190). */
    val stepFrequency: Int = 0,
    /** How far the whole run is pushed back from "just now", in minutes. */
    val offsetMinutes: Int = 0,
    val phase: RecordGenPhase = RecordGenPhase.IDLE,
    /** The trajectory the last 生成 built: on the map, in nobody's store. */
    val preview: RecordPreview? = null,
    val message: String? = null,
    val runId: String? = null,
    val uploadState: UploadState? = null,
    val uploadTask: RunUploadTask? = null,
    /**
     * The account's school road network (`campus-nav`), drawn under the run area.
     *
     * Null until it loads, and null forever when the school has no published network — the page
     * then says so in [schoolRoadsError] and keeps working on the basemap alone.
     */
    val schoolRoads: SchoolRoads? = null,
    val schoolRoadsLoading: Boolean = false,
    val schoolRoadsError: String? = null,
) {
    /** The distance the plan will record, in metres. */
    val distanceMeters: Double get() = distanceKm * 1000.0

    /** The run clock the plan will record, in seconds. */
    val durationSeconds: Long get() = (distanceKm * paceSecondsPerKm).roundToLong()

    /**
     * Whether 生成 can do anything: the run area's points are loaded and no build is running.
     *
     * The waypoint list is deliberately not required: the Rust core tours the checkpoints and the
     * fence by itself, and a runner who wants the plain loop should not have to place two pins to
     * get one.
     */
    val canGenerate: Boolean
        get() = !loading && checkpoints.isNotEmpty() &&
            phase != RecordGenPhase.GENERATING && phase != RecordGenPhase.SAVING

    /**
     * Whether 上传 can do anything: there is a preview and nothing is being written.
     *
     * It is a separate button, not a follow-up to 生成, because the preview is the thing being
     * approved. 生成 again replaces it, which is how a route is re-rolled.
     */
    val canUpload: Boolean get() = phase == RecordGenPhase.PREVIEWED && preview != null
}

/**
 * The record generator: pick points on the campus map, build a plausible trajectory through them,
 * look at it on the map, then commit it to the store and the upload queue.
 *
 * The page is deliberately two taps. 生成 builds a track and draws it; it writes nothing anywhere.
 * 上传 takes the track that is on screen, appends it to [RunTrackStore] and hands it to the app's
 * upload queue. That split exists so the trajectory can be judged before it becomes a record —
 * today by the runner, tomorrow by whoever is checking a route planner against the school's road
 * network — and 生成 again re-rolls it, so a route that reads wrong costs one tap, not one upload.
 *
 * The trajectory comes from `NativeCore.genRunTrack` when the bundled core has it. A core without
 * the symbol (an APK built from an older `libyaw_world_protocol`), a rejected plan, or a malformed
 * answer falls back to [TrackFabricator], so the page, the store and the upload chain all stay
 * exercisable on the build the phone actually has. Which one produced the record is logged and
 * shown on the preview line: the saved row is the same shape either way.
 *
 * The run area is read cache-first for the reason the run page is: the server allows three point
 * requests per five minutes, and opening a second page must not spend one of them.
 */
class RecordGenViewModel(
    private val trackStore: RunTrackStore,
    private val checkpointRepository: CheckpointRepository,
    private val selectedTeacherStore: SelectedTeacherStore,
    private val zoneCache: RunZoneCache? = null,
    /** Null in tests that build the view model without a queue. */
    private val uploadQueue: RunUploadQueue? = null,
    private val uploadSession: () -> UserSession? = { null },
    private val uploadUnauthorized: () -> Int = { 0 },
    /** Where the runner is, so the repository picks the campus they stand on; null is "unknown". */
    private val locationAnchor: () -> GeoPoint? = { null },
    /**
     * The account's school name (`campusName` from the profile), which selects the road network.
     * Null in a build with no session; the school network is then simply not loaded.
     */
    private val school: () -> String? = { null },
    /** The school → network manifest lookup. Null disables the overlay entirely (old builds). */
    private val schoolRoadsRepository: SchoolRoadsRepository? = null,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    /**
     * Where the trajectory is built. Injected so a test can pin it to the dispatcher its clock runs
     * on: the walk is tens of thousands of arithmetic steps and has no business on the main thread.
     */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * The core call, injected so a JVM test can drive both branches: a canned `samples` answer, and
     * an `{"error":..}` or an absent symbol, which must fall back to [TrackFabricator].
     */
    private val generateTrack: (String) -> String = { input -> NativeCore.genRunTrack(input) },
) : ViewModel() {

    private val _uiState = MutableStateFlow(RecordGenUiState())
    val uiState: StateFlow<RecordGenUiState> = _uiState.asStateFlow()

    /** The answer the map and the saved row are built from; kept out of the UI state on purpose. */
    private var loadedZone: RunZoneData? = null

    /**
     * The built trajectory behind [RecordGenUiState.preview], with its rows.
     *
     * Kept out of the UI state for the same reason as [loadedZone]: the page draws a polyline and
     * four numbers, not the ten-second rows. It is what 上传 saves, so it is only ever the track
     * the preview describes — an input change drops both.
     */
    private var previewedTrack: PreviewedTrack? = null

    private var zoneJob: Job? = null
    private var generateJob: Job? = null
    private var uploadJob: Job? = null
    private var schoolRoadsJob: Job? = null

    /** Whether this ViewModel has already asked for the run area; [ensureZone]'s latch. */
    private var zoneRequested = false

    /** Whether the school network has been asked for; its own latch, so both loads stay cheap. */
    private var schoolRequested = false

    /**
     * How many 生成 taps this ViewModel has made, which is what makes each one a different track.
     *
     * The generators seed from the plan's own numbers, and the only number that changes between two
     * taps with the same form is the clock. Pushing the plan window back [REROLL_STEP_MILLIS] per
     * tap moves the seed, and because the whole window moves with it the fixes, the row timestamps
     * and the saved record's clock all still describe the same run.
     */
    private var reroll = 0

    init {
        observeUploads()
    }

    // ---- run area ---------------------------------------------------------

    /**
     * The record page's first-composition call: asks for the run area at most once per ViewModel.
     *
     * The shell creates this ViewModel on cold start, next to the run console's, so loading from
     * `init` spent one of the allow-listed point requests before the page had ever been opened. The
     * page calls this instead, and the latch means a recomposition, a second entry into 记录, or a
     * failed load all leave the quota alone; only 「重新加载跑区」 spends another request.
     */
    fun ensureZone() {
        if (zoneRequested) return
        loadZone()
    }

    // ---- school road network ----------------------------------------------

    /**
     * The record page's second first-composition call: load the account's school network once.
     *
     * Separate from [ensureZone] on purpose. The two come from different places (the server's run
     * chain vs. a jsDelivr-hosted `campus-nav` document), fail for different reasons, and one must
     * never block the other: a school with no published network still gets its run area, and a
     * server hiccup still gets the overlay if it was cached.
     */
    fun ensureSchoolRoads() {
        if (schoolRequested) return
        loadSchoolRoads()
    }

    /**
     * Fetches (or reads from cache) the network for [school]. [force] is 「重新加载路网」.
     *
     * The school is resolved per call rather than stored: the profile can load after this page is
     * first composed, and a `campusName` that arrives late must still pick the right network.
     */
    fun loadSchoolRoads(force: Boolean = false) {
        if (schoolRoadsJob?.isActive == true) return
        val repository = schoolRoadsRepository ?: return
        // A blank name is handed to the repository rather than rejected here: in a debug build an
        // on-device document is the source of truth regardless of what the account says, and the
        // repository is where "which source applies" is decided.
        val name = school().orEmpty()
        schoolRequested = true
        schoolRoadsJob = viewModelScope.launch {
            _uiState.update { it.copy(schoolRoadsLoading = true, schoolRoadsError = null) }
            repository.load(name, force)
                .onSuccess { roads ->
                    DiagnosticsLog.i(
                        TAG,
                        "school network ${roads.label}: ${roads.roads.size} roads, " +
                            "${roads.rings.size} rings, ${roads.areas.size} areas",
                    )
                    _uiState.update {
                        it.copy(schoolRoads = roads, schoolRoadsLoading = false, schoolRoadsError = null)
                    }
                }
                .onFailure { error ->
                    // The page keeps working: the basemap and the run area are enough to plan.
                    // The sentence says which of the two it is — not published, or not reachable.
                    val message = error.message?.takeIf { it.isNotBlank() } ?: "校内路网加载失败"
                    DiagnosticsLog.w(TAG, "school network load failed: $message")
                    _uiState.update {
                        it.copy(schoolRoadsLoading = false, schoolRoadsError = message)
                    }
                }
        }
    }

    /**
     * Paints the stored answer first, then asks the server only when there is nothing usable.
     *
     * [force] is the 「重新加载」 tap: it spends one of the three point requests the server allows
     * per five minutes, so nothing else may set it.
     */
    fun loadZone(force: Boolean = false) {
        if (zoneJob?.isActive == true) return
        zoneRequested = true
        zoneJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadError = null) }
            // The run console's filter, verbatim (`RunViewModel.loadZoneFromCacheThenMaybeRefresh`):
            // a stored answer the anchor sits outside of is not this campus's points.
            val anchor = locationAnchor()
            // 条目自证归属（写入时落的校名 digest）：digest 不匹配的条目不属于当前校区，
            // 不能因为几何恰好覆盖就当成这个校区的点位。无 digest 的旧条目按几何兜底。
            val digest = school()?.takeIf(String::isNotBlank)?.let(SchoolKey::digestOf).orEmpty()
            val cached = zoneCache?.read()?.firstOrNull {
                it.usable && it.belongsTo(digest) && it.covers(anchor) && !it.isStale(nowMillis())
            }
            if (cached != null) {
                applyZone(cached.zone)
                if (!force) {
                    _uiState.update { it.copy(loading = false) }
                    return@launch
                }
            }
            checkpointRepository.load(anchor)
                .onSuccess { data ->
                    applyZone(data)
                    _uiState.update { it.copy(loading = false, loadError = null) }
                }
                .onFailure { error ->
                    val message = error.message ?: "拿不到跑区数据"
                    DiagnosticsLog.w(TAG, "run area load failed: ${error.message}")
                    _uiState.update {
                        it.copy(
                            loading = false,
                            loadError = message,
                            message = if (it.checkpoints.isEmpty()) message else it.message,
                        )
                    }
                }
        }
    }

    private fun applyZone(data: RunZoneData) {
        loadedZone = data
        val checkpoints = data.checkpoints.mapIndexed { index, checkpoint ->
            CheckpointState(
                id = checkpoint.id,
                name = checkpoint.name,
                point = checkpoint.gcj02,
                radiusMeters = checkpoint.radiusMeters,
                // Nothing has run yet: the points are targets on this page, not visited ones. The
                // saved record marks them all passed, because the generator visits every one.
                passed = false,
                order = index + 1,
            )
        }
        _uiState.update {
            it.copy(
                zoneName = data.zone?.name,
                fences = listOfNotNull(data.fence?.boundary ?: data.zone?.boundary)
                    .filter { ring -> ring.size >= 3 },
                checkpoints = checkpoints,
                loadError = null,
            )
        }
    }

    // ---- pick points ------------------------------------------------------

    /**
     * One tap on the map. Ignored while a build or a save is running, so the plan cannot move
     * under it.
     *
     * A tap outside the run area's fence is refused by name: the row is saved as a run that stayed
     * inside the campus, so a pin out in the street would make it a lie.
     */
    fun addWaypoint(point: GeoPoint) {
        if (!point.isValid) return
        if (isBusy()) return
        val fence = _uiState.value.fences.firstOrNull()
        if (fence != null && !GeoMath.contains(point, fence)) {
            _uiState.update { it.copy(message = OUTSIDE_FENCE) }
            return
        }
        dropStalePreview()
        _uiState.update { it.copy(waypoints = it.waypoints + point, message = null) }
    }

    fun undoWaypoint() {
        if (isBusy()) return
        if (_uiState.value.waypoints.isEmpty()) return
        dropStalePreview()
        _uiState.update { it.copy(waypoints = it.waypoints.dropLast(1)) }
    }

    fun clearWaypoints() {
        if (isBusy()) return
        dropStalePreview()
        _uiState.update { it.copy(waypoints = emptyList()) }
    }

    // ---- parameters -------------------------------------------------------

    fun setDistanceKm(value: Float) {
        dropStalePreview()
        _uiState.update {
            it.copy(distanceKm = value.coerceIn(MIN_DISTANCE_KM, MAX_DISTANCE_KM))
        }
    }

    fun setPaceSecondsPerKm(value: Int) {
        dropStalePreview()
        _uiState.update {
            it.copy(paceSecondsPerKm = value.coerceIn(MIN_PACE_SECONDS, MAX_PACE_SECONDS))
        }
    }

    fun setStepFrequency(value: Int) {
        dropStalePreview()
        _uiState.update { it.copy(stepFrequency = value.coerceIn(0, MAX_STEP_FREQUENCY)) }
    }

    fun setOffsetMinutes(value: Int) {
        dropStalePreview()
        _uiState.update { it.copy(offsetMinutes = value.coerceIn(0, MAX_OFFSET_MINUTES)) }
    }

    /** A build or a save owns the plan; taps and sliders wait for it. */
    private fun isBusy(): Boolean = when (_uiState.value.phase) {
        RecordGenPhase.GENERATING, RecordGenPhase.SAVING -> true
        else -> false
    }

    /**
     * Drops a drawn preview because the form moved under it.
     *
     * Only a preview is dropped, and only while it is still uncommitted. A record that was already
     * saved keeps its row and its upload line: that happened, and nudging a slider cannot
     * un-happen it — the next 生成 starts a new plan and clears the old outcome itself.
     */
    private fun dropStalePreview() {
        val state = _uiState.value
        val stale = state.phase == RecordGenPhase.PREVIEWED ||
            (state.phase == RecordGenPhase.FAILED && state.preview != null)
        if (!stale) return
        previewedTrack = null
        _uiState.update { it.copy(phase = RecordGenPhase.IDLE, preview = null) }
    }

    // ---- generate (preview only) ------------------------------------------

    /**
     * Builds the route for the current plan and draws it. Writes nothing.
     *
     * Every tap re-rolls. The generators seed from the plan's own numbers (`startMillis` first), so
     * the plan window is pushed back one second per tap: that is what makes a second tap a
     * different track rather than the same one again, and it keeps the saved record's clock, the
     * fixes' timestamps and the upload rows on the same stretch of time. A run that ended 8 seconds
     * ago instead of 0 is what a phone would have logged anyway.
     *
     * Nothing is appended to the store here. 上传 is the only thing that commits, and it commits
     * exactly the geometry on the map.
     */
    fun generate() {
        val state = _uiState.value
        if (isBusy()) return
        val zone = loadedZone
        if (zone == null || zone.checkpoints.isEmpty()) {
            _uiState.update {
                it.copy(phase = RecordGenPhase.FAILED, message = "还没有点位，先点「重新加载跑区」")
            }
            return
        }

        val request = GenRequest(
            distanceMeters = state.distanceMeters,
            durationSeconds = state.durationSeconds,
            stopMillis = nowMillis() - state.offsetMinutes * 60_000L - reroll * REROLL_STEP_MILLIS,
            waypoints = state.waypoints,
            stepFrequency = state.stepFrequency,
            timeIntervalSeconds = zone.policy.timeIntervalSeconds,
        )
        // Counted after the request is built, so the first tap is exactly the clock the form says
        // and every later tap is one step further back.
        reroll++
        previewedTrack = null
        _uiState.update {
            it.copy(
                phase = RecordGenPhase.GENERATING,
                preview = null,
                message = null,
                runId = null,
                uploadState = null,
                uploadTask = null,
            )
        }
        generateJob = viewModelScope.launch {
            val built = withContext(computeDispatcher) { buildTrack(request, zone) }
            built
                .onSuccess { track -> preview(track, request) }
                .onFailure { error ->
                    DiagnosticsLog.w(TAG, "generate failed: ${error.message}")
                    _uiState.update {
                        it.copy(
                            phase = RecordGenPhase.FAILED,
                            message = error.message ?: "生成失败",
                        )
                    }
                }
        }
    }

    /** Publishes a built track as the preview: the map's polyline and the four numbers above it. */
    private fun preview(track: GeneratedTrack, request: GenRequest) {
        // The previewed length is the trajectory's own, not the form's number: the generator draws
        // a recorded length inside 50 m of the request (a real run never ends on the round figure
        // the form was filled with), and the packet spreads this value across the rows, so reading
        // it back off the samples is what keeps the preview, the saved row and the uploaded
        // `totalDis` in step.
        val meters = track.samples.zipWithNext { a, b ->
            GeoMath.distanceMeters(a.point, b.point)
        }.sum().roundToInt()
        previewedTrack = PreviewedTrack(track = track, request = request, distanceMeters = meters)
        _uiState.update {
            it.copy(
                phase = RecordGenPhase.PREVIEWED,
                preview = RecordPreview(
                    track = track.samples.map { sample -> sample.point },
                    distanceMeters = meters,
                    durationSeconds = request.durationSeconds,
                ),
                message = null,
            )
        }
        DiagnosticsLog.i(
            TAG,
            "previewed source=${track.source} distance=$meters " +
                "duration=${request.durationSeconds}s samples=${track.samples.size}",
        )
    }

    /** Core first, [TrackFabricator] second. Pure apart from the injected call; off the main thread. */
    private fun buildTrack(request: GenRequest, zone: RunZoneData): Result<GeneratedTrack> {
        val random = Random(request.startMillis)
        val fromCore = runCatching {
            val raw = generateTrack(
                trackRequestJson(
                    distanceMeters = request.distanceMeters,
                    durationSeconds = request.durationSeconds,
                    startMillis = request.startMillis,
                    checkpoints = zone.checkpoints.map { it.gcj02 },
                    // The core has no idea where the fence is: it is handed the inset ring, the
                    // same one the Kotlin fabricator walks.
                    polygon = TrackFabricator.insetFence(
                        zone.fence?.boundary ?: zone.zone?.boundary.orEmpty(),
                    ),
                    waypoints = request.waypoints,
                    stepFrequency = request.stepFrequency,
                ),
            )
            parseTrackSamples(raw).also { samples ->
                // The row's clock comes from the form, not from the fixes. A track covering a
                // different stretch of time would be saved under a duration it never ran, so it
                // counts as a refused plan and the fabricator walks the plan instead.
                val spanMillis = samples.last().timestampMillis - samples.first().timestampMillis
                check(abs(spanMillis - request.durationSeconds * 1000L) <= DURATION_SLACK_MILLIS) {
                    "轨迹跨度 ${spanMillis / 1000} s，计划 ${request.durationSeconds} s"
                }
            }
        }
        fromCore.getOrNull()?.let { samples ->
            val rows = TrackFabricator.rowsFor(
                samples = samples,
                stepFrequency = request.stepFrequency,
                timeIntervalSeconds = request.timeIntervalSeconds,
                random = random,
            )
            return Result.success(
                GeneratedTrack(
                    samples = samples,
                    stepsPerTenSec = rows.steps,
                    speedPerTenSec = rows.speeds,
                    totalSteps = rows.totalSteps,
                    source = SOURCE_CORE,
                ),
            )
        }
        DiagnosticsLog.w(
            TAG,
            "genRunTrack unavailable or rejected the plan, fabricating in Kotlin: " +
                (fromCore.exceptionOrNull()?.message ?: "no reason"),
        )
        val fabricated = TrackFabricator.fabricate(
            TrackFabricator.Plan(
                distanceMeters = request.distanceMeters,
                durationMillis = request.durationSeconds * 1000L,
                fenceRing = zone.fence?.boundary ?: zone.zone?.boundary.orEmpty(),
                startEpochMillis = request.startMillis,
                // Checkpoints first, then the picks: the saved row says every point was passed, so
                // the route has to go through them. The core does the same on its side, where it
                // splices `pathWaypoints` into the checkpoint tour.
                waypoints = zone.checkpoints.map { it.gcj02 } + request.waypoints,
                stepFrequency = request.stepFrequency,
                timeIntervalSeconds = request.timeIntervalSeconds,
                random = random,
            ),
        ).getOrElse { failure ->
            return Result.failure(
                IllegalStateException(failure.message ?: "围栏无法生成轨迹", failure),
            )
        }
        return Result.success(
            GeneratedTrack(
                samples = fabricated.samples,
                stepsPerTenSec = fabricated.stepsPerTenSec,
                speedPerTenSec = fabricated.speedPerTenSec,
                totalSteps = fabricated.totalSteps,
                source = SOURCE_KOTLIN,
            ),
        )
    }

    // ---- upload (commit the preview) --------------------------------------

    /**
     * Commits the previewed track: append it to the store, then hand it to the upload queue.
     *
     * This is the only path that writes anything, and it writes exactly what 生成 drew — the
     * captured [PreviewedTrack], never the form as it stands now. The order is the one a finished
     * run takes (`RunViewModel.debugInjectAndFinish`): the row is written first and the queue is
     * handed the same object, so a failed upload can be retried from 跑步记录 without regenerating
     * anything.
     *
     * Nothing here is a network call on the page's own thread: `enqueue` starts the queue's job.
     */
    fun upload() {
        if (!_uiState.value.canUpload) return
        val previewed = previewedTrack ?: return
        val zone = loadedZone ?: return
        uploadJob = viewModelScope.launch {
            _uiState.update { it.copy(phase = RecordGenPhase.SAVING, message = null) }
            save(previewed.track, previewed.request, zone, previewed.distanceMeters)
        }
    }

    private fun save(
        track: GeneratedTrack,
        request: GenRequest,
        zone: RunZoneData,
        recordedMeters: Int,
    ) {
        val session = uploadSession()
        val teacherName = selectedTeacherStore.selected.value?.name ?: UNBOUND_TEACHER
        val unid = session?.unid?.toIntOrNull() ?: -1
        // The generator reaches every mandatory point (that is what it is for), so the rows are the
        // whole set with the visit flag set and `position` as the server's array index.
        val fivePoints = zone.checkpoints.mapIndexed { index, checkpoint ->
            RunFivePoint(
                id = checkpoint.id,
                name = checkpoint.name,
                gcj02 = checkpoint.gcj02,
                isFixed = checkpoint.isFixed,
                passed = true,
                position = index,
            )
        }
        val run = SavedRun(
            id = "gen-${request.startMillis}",
            startedAt = localDateTimeOf(request.startMillis),
            endedAt = localDateTimeOf(request.stopMillis),
            startedAtEpochMillis = request.startMillis,
            calibratedStartEpochMillis = request.startMillis,
            stoppedAtEpochMillis = request.stopMillis,
            durationMillis = request.durationSeconds * 1000L,
            distanceMeters = recordedMeters,
            checkpointsPassed = fivePoints.size,
            checkpointsTotal = fivePoints.size,
            coachName = teacherName,
            zoneName = zone.zone?.name ?: UNKNOWN_ZONE,
            samples = track.samples,
            stepsPerTenSec = track.stepsPerTenSec,
            speedPerTenSec = track.speedPerTenSec,
            totalSteps = track.totalSteps,
            unid = unid,
            fivePoints = fivePoints,
            geoFencesJson = zone.geoFencesJson,
            runAreaId = zone.policy.runAreaId,
            freedomElectronicFence = zone.policy.freedomElectronicFence,
            sequential = zone.policy.mode == RunMode.SEQUENCE,
            complete = true,
        )

        val saveError = runCatching { trackStore.append(run) }.exceptionOrNull()
        if (saveError != null) {
            DiagnosticsLog.w(TAG, "append failed: ${saveError.message}")
            // The preview survives a failed save: the track is still on the map and 上传 can be
            // tapped again without rebuilding it.
            _uiState.update {
                it.copy(
                    phase = RecordGenPhase.PREVIEWED,
                    message = saveError.message ?: "记录保存失败",
                )
            }
            return
        }

        val queue = uploadQueue
        val uploadable = RunCompletion.isUploadable(
            run.durationMillis / 1000,
            run.distanceMeters.toDouble(),
        )
        var queued = false
        if (queue != null && session != null && uploadable) {
            queue.enqueue(
                run,
                UploadContext(
                    uid = session.uid,
                    unid = unid,
                    selDistance = zone.policy.minDistanceMeters,
                    policy = zone.policy.policy,
                    selMinRunTimeSeconds = zone.policy.minRunTimeSeconds,
                    timeIntervalSeconds = zone.policy.timeIntervalSeconds,
                    unqualifiedRate = zone.policy.unqualifiedRate,
                    stepBottom = zone.policy.stepBottom,
                    intervalStepModel = zone.policy.intervalStepModel,
                    speedStandard = zone.policy.speedStandard,
                    speedTop = zone.policy.speedTop,
                    stepTop = zone.policy.stepTop,
                    teacherName = teacherName,
                    unauthorized = uploadUnauthorized(),
                ),
            )
            queued = true
        }

        DiagnosticsLog.i(
            TAG,
            "saved source=${track.source} distance=${run.distanceMeters} " +
                "duration=${run.durationMillis / 1000}s samples=${run.samples.size} " +
                "rows=${run.stepsPerTenSec.size} steps=${run.totalSteps} queued=$queued",
        )
        // The committed track is no longer a preview: it is a record, and 上传 has nothing left to
        // send until the next 生成. Dropping it here is also what stops a second tap from writing
        // the same run twice.
        previewedTrack = null
        _uiState.update {
            it.copy(
                phase = RecordGenPhase.SAVED,
                preview = null,
                runId = run.id,
                uploadState = if (queued) UploadState.PENDING else null,
                uploadTask = null,
                message = when {
                    !uploadable -> "时长或距离不到上传门槛，记录只落盘"
                    queue == null -> "没有上传通道，记录只落盘"
                    session == null -> "没有登录会话，记录只落盘"
                    else -> "已落盘并进入上传队列"
                },
            )
        }
    }

    /** The queue publishes per-run progress; the page shows the row it just saved, nothing else. */
    private fun observeUploads() {
        val queue = uploadQueue ?: return
        viewModelScope.launch {
            queue.tasks.collect { tasks ->
                val runId = _uiState.value.runId ?: return@collect
                val task = tasks[runId] ?: return@collect
                _uiState.update { it.copy(uploadState = task.state, uploadTask = task) }
            }
        }
    }

    /** The plan one 生成并上传 tap commits to; captured so the build cannot read a moving form. */
    private data class GenRequest(
        val distanceMeters: Double,
        val durationSeconds: Long,
        /** Wall clock at the moment the run ended; [startMillis] is this minus the run clock. */
        val stopMillis: Long,
        val waypoints: List<GeoPoint>,
        val stepFrequency: Int,
        val timeIntervalSeconds: Int,
    ) {
        val startMillis: Long get() = stopMillis - durationSeconds * 1000L
        val durationMillis: Long get() = durationSeconds * 1000L
    }

    /** One built trajectory, whichever side produced it. */
    private data class GeneratedTrack(
        val samples: List<TrackSample>,
        val stepsPerTenSec: List<StepsPerTenSec>,
        val speedPerTenSec: List<SpeedPerTenSec>,
        val totalSteps: Int,
        val source: String,
    )

    /**
     * What 生成 built and 上传 will commit: the track, the plan it was built from, and the length
     * read off its own samples.
     *
     * The request is captured here rather than re-read from the form at 上传 time: a slider nudged
     * between the two taps would otherwise save a row whose clock and distance disagree with the
     * geometry under them.
     */
    private data class PreviewedTrack(
        val track: GeneratedTrack,
        val request: GenRequest,
        val distanceMeters: Int,
    )

    companion object {
        const val TAG = "RecordGen"

        /** Which generator produced the row, for the diagnostics line. */
        const val SOURCE_CORE = "core"
        const val SOURCE_KOTLIN = "kotlin"

        const val DEFAULT_DISTANCE_KM = 8f
        const val DEFAULT_PACE_SECONDS_PER_KM = 420

        // The floors are the upload gate's, with room to spare: the shortest plan this page can
        // express is 0.5 km at 3'30"/km, i.e. 105 s and 500 m, both above `save/record`'s 30 s and
        // 100 m. Lower either and `RunUploadQueue.enqueue` starts refusing what the page builds.
        const val MIN_DISTANCE_KM = 0.5f
        const val MAX_DISTANCE_KM = 21f
        const val MIN_PACE_SECONDS = 210
        const val MAX_PACE_SECONDS = 600
        const val MAX_STEP_FREQUENCY = 220
        const val MAX_OFFSET_MINUTES = 120

        const val UNKNOWN_ZONE = "未识别校园区"
        const val UNBOUND_TEACHER = "未绑定"

        /** What a tap outside the fence says. */
        const val OUTSIDE_FENCE = "点在围栏外，未采用"

        /**
         * How far each 生成 tap pushes the plan's clock back, in milliseconds.
         *
         * Two taps on the same form must not produce the same track, and the generators' seed is
         * built from the plan's numbers. One second is enough to change the seed and small enough
         * that a re-roll still reads as "just now" — the page's own offsets are whole minutes.
         */
        private const val REROLL_STEP_MILLIS = 1_000L

        /** Two sample periods: the slack a core answer's span may differ from the planned clock. */
        private const val DURATION_SLACK_MILLIS = 10_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                RecordGenViewModel(
                    trackStore = container.trackStore,
                    checkpointRepository = container.checkpointRepository,
                    selectedTeacherStore = container.selectedTeacherStore,
                    zoneCache = container.runZoneCache,
                    uploadQueue = container.runUploadQueue,
                    uploadSession = { container.sessionStore.session.value },
                    uploadUnauthorized = { container.unauthorized },
                    locationAnchor = { container.locationProvider.currentFix()?.gcj02 },
                    school = { container.sessionStore.session.value?.school },
                    schoolRoadsRepository = container.schoolRoadsRepository,
                )
            }
        }
    }
}

/**
 * The request body `NativeCore.genRunTrack` parses: GCJ-02 `[lat, lng]` pairs, metres, seconds.
 *
 * `polygon` is the fence **already inset** by the caller, and `stepFreq` is carried for the core's
 * own step rows; a core that does not read it yet ignores the key.
 */
internal fun trackRequestJson(
    distanceMeters: Double,
    durationSeconds: Long,
    startMillis: Long,
    checkpoints: List<GeoPoint>,
    polygon: List<GeoPoint>,
    waypoints: List<GeoPoint>,
    stepFrequency: Int,
): String = JsonObject().apply {
    addProperty("distanceMeters", distanceMeters)
    addProperty("durationSeconds", durationSeconds)
    addProperty("startMillis", startMillis)
    add("checkpoints", positions(checkpoints))
    add("polygon", positions(polygon))
    add("pathWaypoints", positions(waypoints))
    addProperty("stepFreq", stepFrequency)
}.toString()

/**
 * Reads `{"samples":[{"lat","lng","alt","acc","speed","sats","type","t","bdG","locType",
 * "rowState","stepDistance"}]}` into the app's sample type, or throws with the core's own sentence
 * when it answered `{"error":..}`.
 *
 * Every fix is tagged GCJ-02 because that is the datum the request was made in; the core never
 * reprojects. A missing key is a broken answer, not a default: an invented altitude or accuracy
 * would be signed into the record. The four row-shape columns are the exception: a `.so` built
 * before the core carried them answers without them, and the fallback is the sample's own default
 * (`locType = 1`, `rowState = 1`, `stepDistance = 0.0`), which is the shape those rows really had.
 * `bdG` is not read here because the client derives it from `locType` and `satellites` itself.
 */
internal fun parseTrackSamples(raw: String): List<TrackSample> {
    val root = JsonParser.parseString(raw).asJsonObject
    root.get("error")?.let { throw IllegalStateException("这份计划没能生成轨迹：${it.asString}") }
    val rows = root.getAsJsonArray("samples")
        ?: throw IllegalStateException("轨迹生成没有返回轨迹数据")
    if (rows.size() == 0) throw IllegalStateException("轨迹生成返回了空轨迹")
    return rows.map { element ->
        val row = element.asJsonObject
        val altitude = row.required("alt")
        TrackSample(
            point = GeoPoint(
                latitude = row.required("lat"),
                longitude = row.required("lng"),
                system = CoordinateSystem.GCJ02,
                altitudeMeters = altitude,
            ),
            timestampMillis = row.required("t").toLong(),
            accuracyMeters = row.required("acc").toFloat(),
            altitudeMeters = altitude,
            satellites = row.required("sats").toInt(),
            provider = if (row.optionalInt("locType", 1) == 1) "gps" else "network",
            speedMetersPerSecond = row.required("speed").toFloat(),
            rowType = row.required("type").toInt(),
            // 形态层给的三个列值：网络补点的 `locType` 4/5、屏幕状态 1→2→3、锁死的步距。缺了就是
            // 旧 `.so` 的答案，退回样本自己的缺省值（与那些行当时实际的列值一致）。
            locType = row.optionalInt("locType", 1),
            rowState = row.optionalInt("rowState", 1),
            stepDistanceMeters = row.optionalDouble("stepDistance", 0.0),
        )
    }
}

private fun positions(points: List<GeoPoint>): JsonArray = JsonArray().apply {
    points.filter { it.isValid }.forEach { point ->
        add(
            JsonArray().apply {
                add(point.latitude)
                add(point.longitude)
            },
        )
    }
}

private fun JsonObject.required(key: String): Double {
    val element = get(key) ?: throw IllegalStateException("轨迹缺少 $key")
    if (!element.isJsonPrimitive) throw IllegalStateException("轨迹的 $key 不是数字")
    return element.asDouble
}

private fun JsonObject.optionalInt(key: String, fallback: Int): Int =
    get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: fallback

private fun JsonObject.optionalDouble(key: String, fallback: Double): Double =
    get(key)?.takeIf { it.isJsonPrimitive }?.asDouble ?: fallback

private fun localDateTimeOf(epochMillis: Long): LocalDateTime =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
