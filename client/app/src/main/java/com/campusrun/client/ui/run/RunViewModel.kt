package com.campusrun.client.ui.run

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.location.CampusBasemapRepository
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CheckpointRepository
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.RunFenceRepository
import com.campusrun.client.data.location.RunChainStage
import com.campusrun.client.data.location.RunChainUnavailable
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.CheckpointTracker
import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import com.campusrun.client.data.run.track.RunTrack
import com.campusrun.client.data.run.track.SampleRejection
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.model.TeacherBindingStatus
import com.campusrun.client.data.teacher.SelectedTeacherStore
import com.campusrun.client.data.teacher.TeacherRepository
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class RunUiState(
    val status: RunStatus = RunStatus.IDLE,
    val elapsedMillis: Long = 0L,
    val distanceMeters: Double = 0.0,
    /** Overall pace for the run so far, seconds per kilometre; 0 when unknown. */
    val averagePaceSecondsPerKm: Double = 0.0,
    /** Pace over the last few accepted samples, which is what "当前配速" means on a run. */
    val currentPaceSecondsPerKm: Double = 0.0,
    val checkpointsPassed: Int = 0,
    val checkpointsTotal: Int = 0,
    val checkpointStates: List<CheckpointState> = emptyList(),
    val nextCheckpoint: CheckpointState? = null,
    val accuracyMeters: Float? = null,
    val mockFix: Boolean = false,
    val usedMockFix: Boolean = false,
    val permission: LocationPermission = LocationPermission.NOT_REQUESTED,
    val locationState: LocationState = LocationState.Idle,
    val zone: RunZoneData = RunZoneData.EMPTY,
    val zoneLoading: Boolean = false,
    /** Readable sentence for a failed run chain; never a raw HTTP status line. */
    val zoneError: String? = null,
    /** Which step of policy → fence → points failed, or null when the chain loaded. */
    val zoneStage: RunChainStage? = null,
    /** Run mode the server assigned; null until `runModePolicy` has answered. */
    val policyMode: RunMode? = null,
    val samples: List<TrackSample> = emptyList(),
    val savedRuns: List<SavedRun> = emptyList(),
    val lastRun: SavedRun? = null,
    val recordsError: String? = null,
    /**
     * What `student/get/class` said about this semester (quit flag + name). Read for the note line
     * only — binding is how a result is credited, not a precondition for running.
     */
    val teacherBinding: TeacherBindingStatus = TeacherBindingStatus.NONE,
    /**
     * Basemap built on device for the campus the server is serving (OSM → GCJ-02, cached).
     * Null while it is being built, or when OSM has nothing there — the map then falls back to
     * the bundled extract if that belongs to the same campus.
     */
    val basemap: CampusRoads? = null,
    /**
     * AMap raster underneath the overlay (GCJ-02, no POI labels). Null until it is fetched, and
     * stays null when the tile endpoint fails — the OSM extract above is then the basemap.
     */
)

/**
 * The run state machine.
 *
 * Distance comes from the device's own GNSS fixes, never from a simulated pace. A run is always
 * saved locally; nothing is uploaded, so the UI can honestly label every record "仅本机".
 */
class RunViewModel(
    private val trackStore: RunTrackStore,
    private val checkpointRepository: CheckpointRepository,
    private val locationProvider: DefaultLocationProvider,
    private val selectedTeacherStore: SelectedTeacherStore,
    /** Read-only here: the semester status line, never a start gate. */
    private val teacherRepository: TeacherRepository? = null,
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val nowDateTime: () -> LocalDateTime = { LocalDateTime.now() },
    private val checkpointRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
    /** Builds this campus's basemap from OSM after the fence arrives; null disables the feature. */
    private val basemapRepository: CampusBasemapRepository? = null,
    /**
     * Fallback frame source for the basemap: when the run chain stops before the fence (tonight's
     * closed run window stops it at `policy`), the fence endpoint is still reachable, and the map
     * should not stay blank just because a run cannot start.
     */
    private val fenceRepository: RunFenceRepository? = null,
) : ViewModel() {

    val selectedTeacher = selectedTeacherStore.selected

    /** The checkpoint set loaded for the current zone. Read-only outside the view model. */
    val checkpoints: CheckpointTracker get() = checkpointTracker

    private val _uiState = MutableStateFlow(RunUiState())
    val uiState: StateFlow<RunUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var ticker: Job? = null
    private var locationJob: Job? = null
    private var zoneJob: Job? = null
    private var basemapJob: Job? = null

    private var track = RunTrack()
    private var checkpointTracker = CheckpointTracker.empty()
    private var accumulatedMillis = 0L
    private var runningSinceMillis = 0L
    private var wallClockStart: LocalDateTime? = null
    private var locationLossNotified = false

    init {
        refreshSavedRuns()
        refreshZone()
        refreshTeacherBinding()
    }

    /**
     * Loads the semester flags for the note line ("本学期课程已退出，成绩不会记录").
     *
     * Deliberately independent of [selectedTeacher]: a missing binding does not stop a run, it only
     * means the record is not credited to a course. run-start e2e round 2 found the opposite rule
     * hard-coded here, which made the start button unreachable for `quitClass=1` accounts.
     */
    fun refreshTeacherBinding() {
        val repository = teacherRepository ?: return
        viewModelScope.launch {
            repository.bindingStatus()
                .onSuccess { status -> _uiState.update { it.copy(teacherBinding = status) } }
            // A failed read leaves NONE in place: the note is a nicety, never a reason not to run.
        }
    }

    // ---- saved runs -------------------------------------------------------

    fun refreshSavedRuns() {
        viewModelScope.launch {
            try {
                val runs = trackStore.read().sortedByDescending { it.startedAt }
                _uiState.update { it.copy(savedRuns = runs, recordsError = null) }
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(recordsError = error.message ?: "无法读取本机跑步记录")
                }
            }
        }
    }

    fun clearSavedRuns() {
        viewModelScope.launch {
            runCatching { trackStore.clear() }
                .onSuccess {
                    refreshSavedRuns()
                    _events.emit("本机记录已清空")
                }
                .onFailure { _events.emit(it.message ?: "清空失败") }
        }
    }

    // ---- zone / checkpoints ----------------------------------------------

    /** Re-pick the zone for the current position (called on page resume and before a run). */
    fun refreshZone() {
        // Frozen while a run is live: the server answers the *same* request body with a different
        // point set every time (three identical probe requests, three sets —
        // analysis/findings/2026-10-30-run-abandon-and-order-e2e.md §7 P1-2), and `rebuilt()` moves
        // pass flags by id, so a new set can drop a point the runner already reached, renumber
        // `order` 1..N under their feet, and — under policy=1, which only judges the first unpassed
        // point — leave the sequence unreachable. It also stops the tab-switch replay of
        // policy → fence → points (§P2-2). IDLE/FINISHED still load: the points are the `canStart`
        // precondition, so the start gate must be able to (re)load them.
        if (_uiState.value.status == RunStatus.RUNNING || _uiState.value.status == RunStatus.PAUSED) {
            return
        }
        if (zoneJob?.isActive == true) return
        _uiState.update { it.copy(zoneLoading = true, zoneError = null) }
        zoneJob = viewModelScope.launch {
            try {
                val anchor = locationProvider.currentFix()?.gcj02
                checkpointRepository.load(anchor)
                    .onSuccess { data ->
                        // The policy is only known once this response lands, which is the same
                        // moment the points arrive — so the tracker is built with it here, never
                        // before. A resume while a run is live rebuilds the tracker in place and
                        // carries the pass flags over by id (a rebuild from zero would un-pass
                        // points the runner already reached).
                        val sequential = data.policy.mode == RunMode.SEQUENCE
                        checkpointTracker = if (checkpointTracker.total == 0) {
                            CheckpointTracker(data.checkpoints, checkpointRadiusMeters, sequential)
                        } else {
                            checkpointTracker.rebuilt(data.checkpoints, sequential)
                        }
                        _uiState.update {
                            it.copy(
                                zone = data,
                                zoneLoading = false,
                                zoneError = null,
                                zoneStage = null,
                                policyMode = data.policy.mode,
                                checkpointsTotal = checkpointTracker.total,
                                checkpointsPassed = checkpointTracker.passedCount,
                                checkpointStates = checkpointTracker.all,
                                nextCheckpoint = checkpointTracker.nextCheckpoint(),
                            )
                        }
                        ensureBasemap(data)
                    }
                    .onFailure { error ->
                        // No points means no start: the tracker stays empty and the button stays
                        // off. But a fence the server did deliver is kept, so the map still shows
                        // the run area and the card only blames the points (P2, run-start e2e).
                        val chain = error as? RunChainUnavailable
                        val partial = chain?.partial ?: RunZoneData.EMPTY
                        checkpointTracker = CheckpointTracker.empty()
                        _uiState.update {
                            it.copy(
                                zone = partial,
                                zoneLoading = false,
                                zoneError = chain?.let { chain.pointsOnly() }
                                    ?: (error.message ?: "暂时拿不到点位"),
                                zoneStage = chain?.stage,
                                policyMode = null,
                                checkpointsTotal = 0,
                                checkpointsPassed = 0,
                                checkpointStates = emptyList(),
                                nextCheckpoint = null,
                            )
                        }
                        // Even a points failure carries the fence: the map can still be drawn.
                        ensureBasemap(partial)
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        zoneLoading = false,
                        zoneError = error.message ?: "暂时拿不到点位",
                        zoneStage = null,
                    )
                }
            }
        }
    }

    /**
     * Builds (or reads from cache) the basemap for the fence the chain just delivered.
     *
     * The frame is the server's own fence, so the basemap follows the account to whatever campus it
     * is at — no per-school build step, no bundled geometry for the wrong school. Failure is not
     * an error state: the map draws the run area alone, and the bundled extract is still used when
     * it happens to cover this campus (see `CampusMap`).
     */
    private fun ensureBasemap(data: RunZoneData) {
        if (basemapRepository == null) return
        // Same campus already built or being built: the fence shifts by metres between requests,
        // and rebuilding on every refresh would be a network call per tab switch.
        if (basemapJob?.isActive == true) return
        val known = CampusRoads.Frame.of(data.zone?.boundary.orEmpty())
        if (known != null && _uiState.value.basemap?.belongsTo(known) == true) return
        basemapJob = viewModelScope.launch {
            val frame = known ?: fenceFrame() ?: return@launch
            ensureRoads(frame)
        }
    }

    /**
     * OSM vectors for [frame] — the fallback when the AMap tiles cannot be had, and the layer that
     * gives buildings and water a label-free fill.
     */
    private suspend fun ensureRoads(frame: CampusRoads.Frame) {
        val repository = basemapRepository ?: return
        if (_uiState.value.basemap?.belongsTo(frame) == true) return
        repository.forFrame(frame)
            .onSuccess { roads -> _uiState.update { it.copy(basemap = roads) } }
        // A failure leaves `basemap` as it was: the bundled extract (if it is this campus) or
        // nothing. It is a basemap, never a reason to block a run.
    }

    /**
     * The fence the server holds for this account, used when the chain never got past `policy`.
     *
     * `getGeoFenceForRun` is independent of the run window: the window gates starting a run, not
     * printing the campus. The largest ring is the one the run happens in — the server sends one
     * per run area.
     */
    private suspend fun fenceFrame(): CampusRoads.Frame? =
        fenceRepository?.load()?.getOrNull()?.fences
            ?.maxByOrNull { it.boundary.size }
            ?.let { CampusRoads.Frame.of(it.boundary) }

    // ---- run lifecycle ----------------------------------------------------

    fun onPermissionResult(permission: LocationPermission) {
        _uiState.update { it.copy(permission = permission) }
        // A fresh grant has to reach the provider immediately, or the gate card keeps saying
        // "需要定位权限" (and the start button stays off) until the next resume.
        if (permission.granted) {
            // The provider is a singleton that remembers the last `status()` it saw. After a revoke
            // it sits on PermissionMissing even once the system dialog granted the permission, and
            // asking it to start again would have been a no-op — the run screen just kept rendering
            // the permission card (smoke round 2, N1). Reset that stale verdict, then start.
            locationProvider.update { state ->
                if (state == LocationState.PermissionMissing) LocationState.Idle else state
            }
            _uiState.update {
                if (it.locationState == LocationState.PermissionMissing) {
                    it.copy(locationState = LocationState.Idle)
                } else {
                    it
                }
            }
            ensureLocationUpdates()
        }
    }

    fun startRun() {
        if (_uiState.value.status == RunStatus.RUNNING) return
        // Teacher binding is not checked here on purpose: it decides whether the result is credited
        // to a course, not whether the runner may run. A missing binding surfaces as a note line.
        // Without permission or with the system location toggle off, a run would tick for the whole
        // session and save an unexplained 0.00 km. Refuse up front; the gate card carries the fix.
        // NOT_REQUESTED means the screen has not reported yet, so ask the platform directly.
        val state = _uiState.value
        val granted = if (state.permission == LocationPermission.NOT_REQUESTED) {
            locationProvider.hasPermission()
        } else {
            state.permission.granted
        }
        // The run chain is a precondition, not an enhancement: without the server's policy, its
        // minDistance and the real points, a run would "pass" checkpoints that nobody drew.
        if (state.zoneError != null || state.zoneLoading) {
            _events.tryEmit(blockReason(state)?.takeIf { it.isNotBlank() } ?: NO_POINTS_MESSAGE)
            return
        }
        if (state.checkpointsTotal == 0) {
            _events.tryEmit(blockReason(state)?.takeIf { it.isNotBlank() } ?: NO_POINTS_MESSAGE)
            return
        }
        if (!granted) {
            _events.tryEmit(NO_PERMISSION_MESSAGE)
            return
        }
        if (state.locationState == LocationState.ServiceDisabled) {
            _events.tryEmit(SERVICE_DISABLED_MESSAGE)
            return
        }
        track = RunTrack()
        checkpointTracker.reset()
        accumulatedMillis = 0L
        runningSinceMillis = nowMillis()
        wallClockStart = nowDateTime()
        locationLossNotified = false
        _uiState.update {
            it.copy(
                status = RunStatus.RUNNING,
                elapsedMillis = 0L,
                distanceMeters = 0.0,
                averagePaceSecondsPerKm = 0.0,
                currentPaceSecondsPerKm = 0.0,
                checkpointsPassed = 0,
                checkpointStates = checkpointTracker.all,
                nextCheckpoint = null,
                lastRun = null,
                samples = emptyList(),
                accuracyMeters = null,
                mockFix = false,
                usedMockFix = false,
            )
        }
        startTicker()
        locationProvider.start()
        observeLocation()
    }

    /**
     * Keeps fixes flowing while the screen is visible and no run is active.
     *
     * The start gate needs a live fix before it enables "开始定点跑", and the provider re-reads the
     * system location toggle on every [DefaultLocationProvider.start], so this is also what makes
     * the "系统定位是关的" card appear again after the runner comes back from settings.
     */
    fun ensureLocationUpdates() {
        if (_uiState.value.status == RunStatus.RUNNING) {
            // Mid-run: re-read the system toggle and permission without dropping the subscription,
            // so turning location off in settings shows up as ServiceDisabled on return.
            locationProvider.recheck()
            return
        }
        if (_uiState.value.locationState == LocationState.PermissionMissing) return
        locationProvider.start()
        if (locationJob?.isActive != true) observeLocation()
    }

    fun pauseRun() {
        if (_uiState.value.status != RunStatus.RUNNING) return
        val elapsed = currentElapsedMillis()
        accumulatedMillis = elapsed
        ticker?.cancel()
        ticker = null
        locationJob?.cancel()
        locationJob = null
        locationProvider.stop()
        // A paused run has no live fix; the compact gate card says "waiting for GPS" instead.
        _uiState.update { it.copy(status = RunStatus.PAUSED, elapsedMillis = elapsed, accuracyMeters = null) }
    }

    fun resumeRun() {
        if (_uiState.value.status != RunStatus.PAUSED) return
        runningSinceMillis = nowMillis()
        _uiState.update { it.copy(status = RunStatus.RUNNING) }
        startTicker()
        locationProvider.start()
        observeLocation()
    }

    fun finishRun() {
        val current = _uiState.value
        if (current.status != RunStatus.RUNNING && current.status != RunStatus.PAUSED) return

        val elapsed = currentElapsedMillis()
        accumulatedMillis = elapsed
        ticker?.cancel()
        ticker = null
        locationJob?.cancel()
        locationJob = null
        locationProvider.stop()

        val run = SavedRun(
            id = "local-${System.currentTimeMillis()}",
            startedAt = wallClockStart ?: nowDateTime(),
            endedAt = nowDateTime(),
            durationMillis = elapsed,
            distanceMeters = track.distanceMeters.roundToInt(),
            checkpointsPassed = checkpointTracker.passedCount,
            checkpointsTotal = checkpointTracker.total,
            coachName = selectedTeacher.value?.name ?: "未绑定",
            zoneName = current.zone.zone?.name ?: "未识别校园区",
            samples = track.samples.toList(),
        )

        _uiState.update {
            it.copy(
                status = RunStatus.FINISHED,
                elapsedMillis = elapsed,
                lastRun = run,
                distanceMeters = run.distanceMeters.toDouble(),
            )
        }

        viewModelScope.launch {
            runCatching { trackStore.append(run) }
                .onSuccess {
                    refreshSavedRuns()
                    _events.emit(savedMessage(trackEmpty = run.samples.isEmpty(), onlyMock = current.usedMockFix))
                }
                .onFailure { _events.emit(it.message ?: "记录保存失败") }
        }
    }

    /**
     * Throws the current run away without saving it.
     *
     * [finishRun] is the only other way out of RUNNING/PAUSED and it always appends to
     * [trackStore], so until now a mis-tapped "开始跑步" had no exit that did not write a 0.00 km
     * record (run-start e2e round 3, P1). This drops the timer, the track and the checkpoint
     * progress and never touches the store — the recorded runs are exactly what they were.
     *
     * Only PAUSED is accepted on purpose. On RUNNING the abandon button would sit next to "暂停"
     * on the same panel, one thumb-width apart; the screen makes the runner pause first.
     */
    fun abandonRun() {
        if (_uiState.value.status != RunStatus.PAUSED) return
        ticker?.cancel()
        ticker = null
        locationJob?.cancel()
        locationJob = null
        locationProvider.stop()
        accumulatedMillis = 0L
        runningSinceMillis = 0L
        wallClockStart = null
        track = RunTrack()
        locationLossNotified = false
        checkpointTracker.reset()
        _uiState.update {
            it.copy(
                status = RunStatus.IDLE,
                elapsedMillis = 0L,
                distanceMeters = 0.0,
                averagePaceSecondsPerKm = 0.0,
                currentPaceSecondsPerKm = 0.0,
                checkpointsPassed = 0,
                checkpointStates = checkpointTracker.all,
                nextCheckpoint = null,
                samples = emptyList(),
                lastRun = null,
                accuracyMeters = null,
                mockFix = false,
                usedMockFix = false,
            )
        }
        // An idling page still watches the position (the start gate and the map's dot depend on
        // it), so the provider is restarted here without a collector. The next resume's
        // `ensureLocationUpdates()` picks the state up again — and a new run subscribes anyway.
        locationProvider.start()
    }

    fun resetToIdle() {
        if (_uiState.value.status != RunStatus.FINISHED) return
        accumulatedMillis = 0L
        runningSinceMillis = 0L
        wallClockStart = null
        track = RunTrack()
        locationLossNotified = false
        _uiState.update {
            it.copy(
                status = RunStatus.IDLE,
                elapsedMillis = 0L,
                distanceMeters = 0.0,
                averagePaceSecondsPerKm = 0.0,
                currentPaceSecondsPerKm = 0.0,
                checkpointsPassed = 0,
                checkpointStates = checkpointTracker.all,
                samples = emptyList(),
                lastRun = null,
                // The old fix is not a statement about the current one: without this the idle
                // screen kept advertising "+/-5 m" after the system location toggle was off.
                accuracyMeters = null,
                mockFix = false,
                usedMockFix = false,
            )
        }
    }

    // ---- location feed ----------------------------------------------------

    private fun observeLocation() {
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            locationProvider.state.collect { state ->
                val wasActive = _uiState.value.locationState is LocationState.Active
                _uiState.update { it.copy(locationState = state) }
                if (state is LocationState.Active) {
                    ingest(state)
                } else if (wasActive && _uiState.value.status == RunStatus.RUNNING) {
                    onLocationLost(state)
                }
            }
        }
    }

    /**
     * The start gate only guarantees a service at the start; the runner can turn location off
     * mid-run. Say so once, in the compact hint, instead of quietly recording nothing.
     */
    private fun onLocationLost(state: LocationState) {
        dropStaleAccuracy()
        if (locationLossNotified) return
        locationLossNotified = true
        _events.tryEmit(
            when (state) {
                LocationState.ServiceDisabled -> "系统定位被关闭，这段没有记录轨迹"
                LocationState.PermissionMissing -> "定位权限被收回，这段没有记录轨迹"
                is LocationState.Failed -> "定位中断：${state.reason}"
                else -> "定位中断，正在重新获取信号"
            },
        )
    }

    /** After a stop/pause the last accuracy belongs to a fix that is no longer live. */
    fun dropStaleAccuracy() {
        _uiState.update { it.copy(accuracyMeters = null) }
    }

    /** One line under the result card: a 0.00 km record must say why it is 0.00 km. */
    internal fun savedMessage(trackEmpty: Boolean, onlyMock: Boolean): String = when {
        onlyMock -> "本次没有有效定位（只有模拟位置），记录已保存在本机"
        trackEmpty -> "本次没有定位，记录 0.00 km 已保存在本机"
        else -> "本次记录只保存在本机"
    }

    private fun ingest(state: LocationState.Active) {
        if (_uiState.value.status != RunStatus.RUNNING) return
        val fix = state.fix
        val sample = TrackSample(
            point = fix.gcj02,
            timestampMillis = fix.timestampMillis,
            accuracyMeters = fix.accuracyMeters,
        )
        val result = track.append(sample, isMock = fix.isMock)
        val newlyPassed = checkpointTracker.update(sample.point)
        val elapsed = currentElapsedMillis()

        _uiState.update {
            val next = checkpointTracker.nextCheckpoint()
            it.copy(
                distanceMeters = track.distanceMeters,
                averagePaceSecondsPerKm = paceFor(track.distanceMeters, elapsed),
                currentPaceSecondsPerKm = recentPace(),
                accuracyMeters = if (fix.accuracyMeters.isNaN()) null else fix.accuracyMeters,
                mockFix = fix.isMock,
                usedMockFix = it.usedMockFix || fix.isMock,
                checkpointsPassed = checkpointTracker.passedCount,
                checkpointsTotal = checkpointTracker.total,
                checkpointStates = checkpointTracker.all,
                nextCheckpoint = next,
                samples = track.samples.toList(),
            )
        }
        newlyPassed.forEach { _events.tryEmit("已通过打卡点：${it.name}") }
        // A rejected sample is not an error the runner must act on: the next fix may be better.
        if (!result.appended && result.rejection == SampleRejection.LOW_ACCURACY) {
            _events.tryEmit("定位精度不足，这一段没有计入轨迹")
        }
    }

    /** Pace from the last accepted minute of movement, so a stop does not instantly ruin it. */
    internal fun recentPace(): Double {
        val samples = track.samples
        if (samples.size < 2) return 0.0
        val last = samples.last()
        val window = samples.takeLastWhile { last.timestampMillis - it.timestampMillis <= PACE_WINDOW_MILLIS }
        if (window.size < 2) return 0.0
        val first = window.first()
        val spanMillis = last.timestampMillis - first.timestampMillis
        if (spanMillis <= 0L) return 0.0
        val distance = GeoMath.pathLengthMeters(window.map { it.point })
        return paceFor(distance, spanMillis)
    }

    private fun paceFor(distanceMeters: Double, elapsedMillis: Long): Double {
        if (distanceMeters < 1.0 || elapsedMillis <= 0L) return 0.0
        return elapsedMillis / 1000.0 / (distanceMeters / 1000.0)
    }

    // ---- ticker -----------------------------------------------------------

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                val elapsed = currentElapsedMillis()
                _uiState.update {
                    it.copy(
                        elapsedMillis = elapsed,
                        averagePaceSecondsPerKm = paceFor(track.distanceMeters, elapsed),
                    )
                }
                delay(TICK_INTERVAL_MILLIS)
            }
        }
    }

    private fun currentElapsedMillis(): Long {
        val state = _uiState.value
        return if (state.status == RunStatus.RUNNING) {
            accumulatedMillis + (nowMillis() - runningSinceMillis).coerceAtLeast(0L)
        } else {
            accumulatedMillis
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        locationJob?.cancel()
        zoneJob?.cancel()
        locationProvider.stop()
        super.onCleared()
    }

    companion object {
        private const val TICK_INTERVAL_MILLIS = 200L
        private const val PACE_WINDOW_MILLIS = 60_000L

        const val NO_PERMISSION_MESSAGE = "还没有定位权限，先允许定位再开始"
        const val SERVICE_DISABLED_MESSAGE = "系统定位是关的，先打开系统定位再开始"
        const val NO_POINTS_MESSAGE = "暂时拿不到点位，先点「重试」再开始"

        /** One line under "下一个", only for `policy=1`: the points must be reached in order. */
        const val SEQUENCE_HINT = "按序号依次到达每个点"

        /** Shown above the start button when nothing is bound; it does not block the start. */
        const val UNBOUND_NOTE = "未绑定老师，本次成绩不会记入课程"

        /**
         * Whether "开始定点跑" can produce a track at all.
         *
         * A live fix is always enough. Otherwise the permission must be granted and the system
         * toggle must not be known-off. Still acquiring is allowed: the runner may start outside a
         * building and pick up a signal mid-run, and the result says so when nothing was recorded.
         * NOT_REQUESTED counts as not granted here, which matches the permission gate card the
         * screen shows on a cold start.
         */
        /**
         * Whether "开始" can start a real run: the server's points must be loaded, and the device
         * must be able to produce a track. A failed chain (404/401/policy=2) keeps the button off
         * and the card says why, instead of letting the runner start an imaginary route.
         */
        fun canStart(state: RunUiState): Boolean =
            state.zoneError == null && !state.zoneLoading && state.checkpointsTotal > 0 &&
                canAcquireLocation(state)

        /** Alias kept next to [canStart]: the reason the start is unavailable, or null when it can start. */
        fun blockReason(state: RunUiState): String? =
            if (canStart(state)) null else noStartMessage(state)

        /**
         * The ignorable teacher line above the start button. Never used to disable the button.
         *
         * [teacher] is the selected binding; null means this account is not bound to a teacher
         * (`myTeacher == false` on every row, which is also what a quit semester looks like).
         * Both cases are notes, ordered so the more specific "quit" sentence wins when they coincide.
         */
        fun bindingNote(state: RunUiState, teacher: Teacher?): String? = when {
            teacher != null -> null
            state.teacherBinding.quitClass -> state.teacherBinding.sentence() ?: UNBOUND_NOTE
            else -> UNBOUND_NOTE
        }

        /**
         * Why "开始" is off, in the runner's terms; the chain reasons come first.
         *
         * When the chain failed, the card shows the server's own sentence (`zoneError`): "不在有效
         * 跑步时间内" is a completely different problem from "the network is down", and replacing it
         * with the generic [NO_POINTS_MESSAGE] told the runner nothing they could act on.
         */
        fun noStartMessage(state: RunUiState): String = when {
            state.zoneLoading -> "正在加载跑区点位…"
            state.zoneError != null -> state.zoneError
            state.checkpointsTotal == 0 -> NO_POINTS_MESSAGE
            else -> noLocationMessage(state)
        }

        /** Human label for the server-assigned run mode. */
        fun modeLabel(mode: RunMode?): String = when (mode) {
            RunMode.RANDOM -> "随机跑"
            RunMode.SEQUENCE -> "顺序跑"
            RunMode.DESTINATION -> "定点跑"
            RunMode.UNKNOWN, null -> "跑法未知"
        }

        fun canAcquireLocation(state: RunUiState): Boolean {
            if (state.locationState is LocationState.Active) return true
            return state.permission.granted && state.locationState != LocationState.ServiceDisabled
        }

        /** Why the start button is off, in the runner's terms rather than the state machine's. */
        fun noLocationMessage(state: RunUiState): String = when {
            !state.permission.granted -> NO_PERMISSION_MESSAGE
            state.locationState == LocationState.ServiceDisabled -> SERVICE_DISABLED_MESSAGE
            else -> "还没有定位，等定位成功后再开始"
        }

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                RunViewModel(
                    trackStore = container.trackStore,
                    checkpointRepository = container.checkpointRepository,
                    locationProvider = container.locationProvider,
                    selectedTeacherStore = container.selectedTeacherStore,
                    teacherRepository = container.teacherRepository,
                    basemapRepository = container.campusBasemapRepository,
                    fenceRepository = container.runFenceRepository,
                )
            }
        }
    }
}
