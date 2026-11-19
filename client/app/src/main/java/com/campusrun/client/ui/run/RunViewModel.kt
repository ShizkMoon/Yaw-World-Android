package com.campusrun.client.ui.run

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.api.ErrorMessages
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.location.CachedRunZone
import com.campusrun.client.data.location.CampusBasemapRepository
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CheckpointRepository
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.RunFenceRepository
import com.campusrun.client.data.location.RunChainStage
import com.campusrun.client.data.location.RunChainUnavailable
import com.campusrun.client.data.location.RunZoneCache
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.session.InMemoryRunSessionStore
import com.campusrun.client.data.run.session.RunLaunch
import com.campusrun.client.data.run.session.RunSessionController
import com.campusrun.client.data.run.session.RunSessionEvent
import com.campusrun.client.data.run.session.RunSessionState
import com.campusrun.client.data.run.session.RunSessionStatus
import com.campusrun.client.data.run.session.RunSessionServiceControl
import com.campusrun.client.data.run.session.RunSessions
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.CheckpointTracker
import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TEN_SECOND_INTERVAL_MILLIS
import com.campusrun.client.data.run.track.TrackRecordsHealth
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.data.run.track.analysisQueueNum
import com.campusrun.client.data.run.upload.RunFivePoint
import com.campusrun.client.data.run.upload.RunUploadQueue
import com.campusrun.client.data.run.upload.UploadContext
import com.campusrun.client.data.session.UserSession
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.model.TeacherBindingStatus
import com.campusrun.client.data.teacher.SelectedTeacherStore
import com.campusrun.client.data.teacher.TeacherRepository
import java.time.LocalDateTime
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
    /** True while the foreground service hosts the run, so recording survives backgrounding. */
    val serviceActive: Boolean = false,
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
    /**
     * True when [zone] came from the on-disk answer instead of a request made in this process.
     * The status sheet says so; the strip does not, because the cached state is normal.
     */
    val zoneFromCache: Boolean = false,
    /** When the cached [zone] was fetched; 0 when it came from this session. */
    val zoneCachedAtMillis: Long = 0L,
    /** The anchor has been outside the cached fence for long enough to offer 「切换跑区」. */
    val outsideRunArea: Boolean = false,
    /** A refresh the runner asked for arrived before the cooldown: the request was not made. */
    val refreshBlockedUntilMillis: Long = 0L,
    val samples: List<TrackSample> = emptyList(),
    val savedRuns: List<SavedRun> = emptyList(),
    val lastRun: SavedRun? = null,
    /** True when this account has an upload queue; false in demo mode. */
    val uploadSupported: Boolean = false,
    /** Upload state of [lastRun], mirrored from [RunUploadQueue] while it is being sent. */
    val upload: UploadState? = null,
    /** Server sentence for a refusal, or the transport message for a pending retry. */
    val uploadMessage: String? = null,
    /** PENDING plus this flag means the automatic schedule ran out; the runner must tap 重试. */
    val uploadExhausted: Boolean = false,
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
    /** How much of the campus basemap there is, and why it is missing when it is. */
    val basemapStats: BasemapStats? = null,
) {
    data class BasemapStats(
        val roads: Int = 0,
        val buildings: Int = 0,
        val areas: Int = 0,
        val loading: Boolean = false,
        val error: String? = null,
    )
}

/**
 * The run state machine.
 *
 * Distance comes from the device's own GNSS fixes, never from a simulated pace. A run is always
 * saved locally, then handed to the upload queue when one is configured; the FINISHED panel
 * mirrors that queue's state instead of claiming the record never leaves the device.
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
    /** The app-scoped retry queue; null in demo mode, where there is nothing to send to. */
    private val uploadQueue: RunUploadQueue? = null,
    /**
     * The live run, shared with the foreground service.
     *
     * Production passes the process-wide controller installed by `MainActivity`, so rotation and
     * process recreation find the same run. Tests and previews get a private in-memory one built
     * from the same dependencies, which keeps every existing call site unchanged.
     */
    sessionController: RunSessionController? = null,
    /**
     * Last successful run-chain answer, per account, kept between launches.
     *
     * The server allows three point requests per five minutes and answers each one with a
     * different set, so the client must not re-ask. With a cache the first paint after a cold
     * start is the answer the runner already saw; without one the app behaves as it always did.
     */
    private val zoneCache: RunZoneCache? = null,
    /** Wall clock for cache age and the outside-fence timer; injected for JVM tests. */
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    /**
     * The account the row-retry button sends under. The queue's own `contextFor` is the same
     * session, but it refuses a row without a snapshot; the runner tapping 「重试上传」 has already
     * decided, so the view model reads the session itself and hands the queue a context.
     */
    private val uploadSession: () -> UserSession? = { null },
    /**
     * `SportRecord.unauthorized` 的来源（`OooOo.java:448`）：容器按权限实况现算，重试按钮构
     * [UploadContext] 时取一次。默认 0 只给不读权限的 JVM 测试。
     */
    private val uploadUnauthorized: () -> Int = { 0 },
) : ViewModel() {

    val selectedTeacher = selectedTeacherStore.selected

    /** The checkpoint set loaded for the current zone. Read-only outside the view model. */
    val checkpoints: CheckpointTracker get() = checkpointTracker

    private val _uiState = MutableStateFlow(RunUiState())
    val uiState: StateFlow<RunUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var locationJob: Job? = null
    private var zoneJob: Job? = null
    private var basemapJob: Job? = null
    private var cacheJob: Job? = null
    private var outsideJob: Job? = null

    private var checkpointTracker = CheckpointTracker.empty()

    /** The answer on screen, cached form; null until the chain has answered in this process. */
    private var shownZone: CachedRunZone? = null

    /** When the last point request actually left the device; drives the 5-minute cooldown. */
    private var lastRequestAtMillis: Long = 0L

    /**
     * The campus the runner said they left, by fence ring. Set only by [switchRunArea], and only
     * until a new answer replaces it — it is the one explicit way a cached campus is replaced
     * without a refresh tap.
     */
    private var dismissedCampus: List<GeoPoint>? = null

    private val controller: RunSessionController = sessionController ?: RunSessionController(
        trackStore = trackStore,
        stateStore = InMemoryRunSessionStore(),
        provider = locationProvider,
        sensorRecorder = com.campusrun.client.data.run.sensor.RunSensorRecorder.NONE,
        uploadSink = com.campusrun.client.data.run.session.RunUploadSink.NONE,
        clock = nowMillis,
        nowDateTime = nowDateTime,
        scope = viewModelScope,
        serviceControl = RunSessionServiceControl.NONE,
        checkpointRadiusMeters = checkpointRadiusMeters,
    )

    init {
        refreshSavedRuns()
        observeRecordsHealth()
        // Cache first, request only if there is nothing usable: a cold start with a stored answer
        // paints immediately and does not spend one of the three allowed point requests.
        loadZoneFromCacheThenMaybeRefresh()
        refreshTeacherBinding()
        observeSession()
        observeLocation()
        observeUploads()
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
                // A store that could not decode its blob must not render as "no records yet":
                // 2026-10-31's incident report included "没存" and there was no way to tell an
                // empty list from a lost one. When nothing could be read the list is replaced by
                // the error (the page has a retry for exactly that); a partial decode keeps the
                // rows that survived and is surfaced by the store's own health channel.
                val decodeError = trackStore.lastReadError?.takeIf { runs.isEmpty() }
                _uiState.update { it.copy(savedRuns = runs, recordsError = decodeError) }
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(recordsError = error.message ?: "无法读取本机跑步记录")
                }
            }
        }
    }

    /**
     * Partial decodes are reported by the store itself: `RunTrackStore.read()` returns rows, not a
     * result, and widening that interface for every in-memory fake in the tests is not worth it. A
     * single bad row keeps the good ones on screen and raises `recordsError` to the store's reason,
     * so 跑步记录 says "有 N 条记录格式不正确" instead of quietly showing a shorter list.
     */
    private fun observeRecordsHealth() {
        viewModelScope.launch {
            TrackRecordsHealth.lastDecodeError.collect { error ->
                // A full failure already owns this field and has a retry of its own; the store's
                // partial-decode wording must not overwrite it, and a clean read must not clear
                // an error that the reader has not retried yet.
                if (error != null) _uiState.update { it.copy(recordsError = error) }
            }
        }
    }

    // ---- zone / checkpoints ----------------------------------------------

    /**
     * Refreshes the run chain only when the runner asked for it, plus the cold-start path.
     *
     * What used to call this on every page resume is exactly what exhausted the server's point
     * quota (three requests per five minutes) and, once the server said no, emptied the map: the
     * failure branch cleared `checkpointStates`, the fence disappeared with it, and the basemap
     * was filtered out because it no longer "belonged" to a campus. Nothing here is automatic
     * except the first load — see [loadZoneFromCacheThenMaybeRefresh].
     *
     * A tap during the cooldown does not send anything: [refreshBlockedUntilMillis] is set and
     * the UI says when the server will accept another request.
     *
     * @param userInitiated true for the sheet's 「刷新点位」 and the strip's retry. Those are the
     * only paths allowed to replace a cached campus without the runner having left it.
     */
    fun refreshZone(userInitiated: Boolean = true) {
        if (isSessionLive()) return
        if (zoneJob?.isActive == true) return
        if (userInitiated) {
            val wait = cooldownRemainingMillis()
            if (wait > 0) {
                _uiState.update { it.copy(refreshBlockedUntilMillis = wait) }
                _events.tryEmit(cooldownMessage(wait))
                return
            }
        }
        requestZone(anchor = locationProvider.currentFix()?.gcj02)
    }

    /** 「切换跑区」: the runner confirmed they are somewhere else, so ask for the new campus. */
    fun switchRunArea() {
        if (isSessionLive()) return
        dismissedCampus = null
        _uiState.update { it.copy(outsideRunArea = false) }
        refreshZone(userInitiated = true)
    }

    /**
     * The cold-start path: paint the stored answer, then decide whether to ask.
     *
     * Rules, in order:
     * 1. a usable answer younger than 12 h, and either the anchor is inside its fence or there is
     *    no anchor yet, is shown as-is — no request;
     * 2. a stale answer, or one whose fence the anchor is clearly outside of, is still painted
     *    first (the map must never be empty while a request is in flight) and then refreshed once;
     * 3. with no answer at all, the request is made as it always was.
     *
     * The 30-second outside-fence rule from [startOutsideWatcher] extends a fresh answer: a single
     * bad cell-tower fix must not swap the campus, so only a *sustained* absence triggers a refresh.
     */
    private fun loadZoneFromCacheThenMaybeRefresh() {
        val cache = zoneCache
        if (cache == null) {
            refreshZone(userInitiated = false)
            return
        }
        cacheJob = viewModelScope.launch {
            val entries = cache.read()
            val anchor = locationProvider.currentFix()?.gcj02
            val fresh = entries.firstOrNull { it.usable && it.covers(anchor) && !it.isStale(wallClock()) }
            shownZone = fresh ?: entries.firstOrNull()?.takeIf { it.usable }
        shownZone?.let { applyZone(it.zone, fromCache = true) }
        when {
            fresh != null -> {
                ensureBasemap(fresh.zone)
                startOutsideWatcher()
            }
            // Stale or off-campus answer: show it now, then replace it.
            else -> refreshZone(userInitiated = false)
        }
        }
    }

    /**
     * Watches the live anchor against the cached fence and offers 「切换跑区」 after 30 s outside.
     *
     * The timer is what makes "one coarse fix" harmless. Leaving needs to be *persistent*: the
     * app sits next to a campus with bad GNSS, and a single fix in the car park used to re-request
     * the chain and renumber the points under the runner's feet.
     */
    private fun startOutsideWatcher() {
        val shown = shownZone ?: return
        if (shown.fence.size < 3) return
        outsideJob?.cancel()
        var outsideSince = 0L
        outsideJob = viewModelScope.launch {
            locationProvider.state.collect { state ->
                val fix = (state as? LocationState.Active)?.fix?.gcj02 ?: return@collect
                if (shown.covers(fix) || !shown.isStale(wallClock(), FRESH_ANSWER_MILLIS)) {
                    outsideSince = 0L
                    if (_uiState.value.outsideRunArea) _uiState.update { it.copy(outsideRunArea = false) }
                    return@collect
                }
                if (outsideSince == 0L) outsideSince = wallClock()
                if (wallClock() - outsideSince >= OUTSIDE_GRACE_MILLIS) {
                    _uiState.update { it.copy(outsideRunArea = true) }
                }
            }
        }
    }

    /** One point request. [anchor] is the GCJ-02 position the server should pick the area from. */
    private fun requestZone(anchor: GeoPoint?) {
        if (isSessionLive()) return
        _uiState.update { it.copy(zoneLoading = true, zoneError = null, refreshBlockedUntilMillis = 0L) }
        zoneJob = viewModelScope.launch {
            lastRequestAtMillis = wallClock()
            try {
                checkpointRepository.load(anchor)
                    .onSuccess { data ->
                        // The policy is only known once this response lands, which is the same
                        // moment the points arrive — so the tracker is built with it here, never
                        // before. A resume while a run is live rebuilds the tracker in place and
                        // carries the pass flags over by id (a rebuild from zero would un-pass
                        // points the runner already reached).
                        checkpointTracker = if (checkpointTracker.total == 0) {
                            CheckpointTracker(data.checkpoints, checkpointRadiusMeters, sequentialOf(data))
                        } else {
                            checkpointTracker.rebuilt(data.checkpoints, sequentialOf(data))
                        }
                        val entry = CachedRunZone(wallClock(), data)
                        shownZone = entry
                        dismissedCampus = null
                        _uiState.update {
                            it.copy(
                                zone = data,
                                zoneLoading = false,
                                zoneError = null,
                                zoneStage = null,
                                policyMode = data.policy.mode,
                                zoneFromCache = false,
                                zoneCachedAtMillis = entry.savedAtMillis,
                                outsideRunArea = false,
                                checkpointsTotal = checkpointTracker.total,
                                checkpointsPassed = checkpointTracker.passedCount,
                                checkpointStates = checkpointTracker.all,
                                nextCheckpoint = checkpointTracker.nextCheckpoint(),
                            )
                        }
                        zoneCache?.write(entry)
                        ensureBasemap(data)
                        startOutsideWatcher()
                    }
                    .onFailure { error ->
                        // Keep whatever is already on screen: a refused refresh must not erase the
                        // points and fence the runner can still use. The tracker is rebuilt only
                        // when the chain had nothing before — otherwise the map would go blank at
                        // the exact moment the server said "too many requests", which is what the
                        // runner was complaining about.
                        val chain = error as? RunChainUnavailable
                        val sentence = chain?.let { it.pointsOnly() }
                            ?: ErrorMessages.forDisplay(error, "暂时拿不到点位")
                        val throttled = ThrottleText.looksThrottled(sentence)
                        val partial = chain?.partial ?: RunZoneData.EMPTY
                        val keepOld = shownZone?.takeIf { it.usable } != null ||
                            _uiState.value.checkpointsTotal > 0
                        if (!keepOld) {
                            checkpointTracker = CheckpointTracker.empty()
                        }
                        _uiState.update {
                            it.copy(
                                zone = if (keepOld) it.zone else partial,
                                zoneLoading = false,
                                // Even when the old points are kept the strip carries the server's
                                // sentence: "点位请求太频繁" is the reason nothing changed, and
                                // hiding it was how the runner came to believe the map had
                                // silently lost half its content.
                                zoneError = if (throttled) ThrottleText.MESSAGE else sentence,
                                zoneStage = chain?.stage,
                                policyMode = it.policyMode.takeIf { _ -> keepOld },
                                checkpointsTotal = if (keepOld) it.checkpointsTotal else 0,
                                checkpointsPassed = if (keepOld) it.checkpointsPassed else 0,
                                checkpointStates = if (keepOld) it.checkpointStates else emptyList(),
                                nextCheckpoint = if (keepOld) it.nextCheckpoint else null,
                                refreshBlockedUntilMillis = if (throttled) COOLDOWN_MILLIS else 0L,
                            )
                        }
                        // Even a points failure carries the fence: the map can still be drawn.
                        ensureBasemap(if (keepOld) _uiState.value.zone else partial)
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        zoneLoading = false,
                        zoneError = ErrorMessages.forDisplay(error, "暂时拿不到点位"),
                        zoneStage = null,
                    )
                }
            }
        }
    }

    /**
     * Puts a stored answer on screen exactly like a live one, minus the request.
     *
     * [fromCache] is reported in the sheet (「跑区来源：本机缓存」), because a runner who sees
     * different points after tapping 刷新 needs to know why they moved.
     */
    private fun applyZone(data: RunZoneData, fromCache: Boolean) {
        checkpointTracker = CheckpointTracker(
            data.checkpoints,
            checkpointRadiusMeters,
            sequentialOf(data),
        )
        _uiState.update {
            it.copy(
                zone = data,
                zoneLoading = false,
                zoneError = null,
                zoneStage = null,
                policyMode = data.policy.mode,
                zoneFromCache = fromCache,
                zoneCachedAtMillis = shownZone?.savedAtMillis ?: 0L,
                checkpointsTotal = checkpointTracker.total,
                checkpointsPassed = 0,
                checkpointStates = checkpointTracker.all,
                nextCheckpoint = checkpointTracker.nextCheckpoint(),
            )
        }
    }

    private fun sequentialOf(data: RunZoneData): Boolean =
        data.policy.mode == RunMode.SEQUENCE

    /** Milliseconds left of the server's 5-minute / 3-request window; 0 when a request may go. */
    private fun cooldownRemainingMillis(): Long {
        if (lastRequestAtMillis <= 0L) return 0L
        val elapsed = wallClock() - lastRequestAtMillis
        return (COOLDOWN_MILLIS - elapsed).coerceAtLeast(0L)
    }

    /**
     * Whether the server's refusal is the rate limit rather than a real "no".
     *
     * The live wording is 「您在前5分钟内获取点位已达到3次，在5分钟内无法再次获取点…」; the check is
     * deliberately broad because the server is free to rephrase it.
     */
    internal object ThrottleText {
        const val MESSAGE = "点位请求太频繁，5 分钟后可再试；现在先按原点位跑"

        fun looksThrottled(sentence: String): Boolean =
            sentence.contains("5分钟") || sentence.contains("5 分钟") ||
                sentence.contains("频繁") || sentence.contains("次数")
    }

    private fun cooldownMessage(waitMillis: Long): String {
        val seconds = ((waitMillis + 999) / 1000).coerceAtLeast(1)
        val minutes = seconds / 60
        return if (minutes >= 1) {
            "刚刷新过点位，${minutes} 分钟后再试；现在先按原点位跑"
        } else {
            "刚刷新过点位，${seconds} 秒后再试；现在先按原点位跑"
        }
    }

    /**
     * Builds (or reads from cache) the basemap for the fence the chain just delivered.
     *
     * The frame is the server's own fence, so the basemap follows the account to whatever campus it
     * is at — no per-school build step, no bundled geometry for the wrong school. Failure is not
     * an error state: the map draws the run area alone, and the bundled extract is still used when
     * it happens to cover this campus (see `RunMapView`).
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
     * 「重新下载底图」: forget this campus's cached basemap and build it again.
     *
     * Without this a campus that was first built while Overpass was rate-limiting stayed blank
     * until the runner cleared app data.
     */
    fun reloadBasemap() {
        val frame = _uiState.value.basemap?.frame
            ?: CampusRoads.Frame.of(_uiState.value.zone.zone?.boundary.orEmpty())
        if (frame == null) {
            _events.tryEmit("还没有拿到跑区，先刷新点位")
            return
        }
        basemapJob?.cancel()
        basemapRepository?.invalidate(frame)
        _uiState.update { it.copy(basemap = null, basemapStats = RunUiState.BasemapStats(loading = true)) }
        basemapJob = viewModelScope.launch { ensureRoads(frame, force = true) }
    }

    /**
     * OSM vectors for [frame] — the fallback when the AMap tiles cannot be had, and the layer that
     * gives buildings and water a label-free fill.
     */
    private suspend fun ensureRoads(frame: CampusRoads.Frame, force: Boolean = false) {
        val repository = basemapRepository ?: return
        if (!force && _uiState.value.basemap?.belongsTo(frame) == true) return
        _uiState.update {
            it.copy(basemapStats = (it.basemapStats ?: RunUiState.BasemapStats()).copy(loading = true, error = null))
        }
        repository.forFrame(frame)
            .onSuccess { roads ->
                _uiState.update {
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
                _uiState.update {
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
        fenceRepository?.load()?.getOrNull()?.fences
            ?.maxByOrNull { it.boundary.size }
            ?.let { CampusRoads.Frame.of(it.boundary) }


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
        if (isSessionLive()) return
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
        checkpointTracker.reset()
        // The service's controller owns the subscription from here. Stopping the screen's provider
        // first keeps a device that restored the run from having two GPS listeners.
        locationProvider.stop()
        if (!controller.start(launchOf(state))) return
        // `CampusRun` is on LogCollector's whitelist: this line is the fallback evidence on a
        // build where reading logcat is refused, and the full log's "the run began" marker.
        DiagnosticsLog.i(
            RUN_TAG,
            "start points=${state.checkpointsTotal} mode=${state.policyMode} service=${controller.state.value.serviceActive}",
        )
        _uiState.update {
            it.copy(
                status = RunStatus.RUNNING,
                elapsedMillis = 0L,
                distanceMeters = 0.0,
                averagePaceSecondsPerKm = 0.0,
                currentPaceSecondsPerKm = 0.0,
                checkpointsPassed = 0,
                checkpointStates = checkpointTracker.all,
                // Reset above: the first point is what the ring marks while the run is live.
                nextCheckpoint = checkpointTracker.nextCheckpoint(),
                lastRun = null,
                samples = emptyList(),
                accuracyMeters = null,
                mockFix = false,
                usedMockFix = false,
                upload = null,
                uploadMessage = null,
                uploadExhausted = false,
            )
        }
    }

    /**
     * What the session needs from the zone the screen has already loaded.
     *
     * The points, rule and fence are copied **once, here**: from the moment the run starts the
     * session owns them, [refreshZone] refuses to run while a session is live, and the answers
     * the server would give to a new request (a different set every time) never reach the run.
     */
    private fun launchOf(state: RunUiState): RunLaunch {
        // The campus the screen is showing is authoritative: when the answer came from the cache,
        // `shownZone` has it even if a later failed refresh replaced `state.zone` with a partial.
        val zone = shownZone?.takeIf { it.usable }?.zone ?: state.zone
        // The repository's own list is the server's order; the tracker is only a fallback for a
        // state that was rebuilt from a persisted session.
        val checkpoints = zone.checkpoints.ifEmpty {
            checkpointTracker.all.map { point ->
                com.campusrun.client.data.location.RunCheckpoint(
                    id = point.id,
                    name = point.name,
                    gcj02 = point.point,
                    radiusMeters = point.radiusMeters,
                )
            }
        }
        return RunLaunch(
            zoneName = zone.zone?.name ?: "未识别校园区",
            teacherName = selectedTeacher.value?.name ?: "未绑定",
            unid = -1,
            selDistance = zone.policy.minDistanceMeters,
            selMinRunTimeSeconds = zone.policy.minRunTimeSeconds,
            // `RunRuleModel.timeInterval`：决定上传各行 `queueNum` 的分段长度，随起跑进入会话。
            // 服务端没给就是 0（官方同样不启用分段），不猜 10。
            timeIntervalSeconds = zone.policy.timeIntervalSeconds,
            // 分析分段（上传信封 `segment_json` 与 `useMobilityTools`）要用的另外四个规则值，
            // 与 `timeInterval` 同一次 `runModePolicy` 响应、同一个 `runRuleModel`。
            unqualifiedRate = zone.policy.unqualifiedRate,
            stepBottom = zone.policy.stepBottom,
            intervalStepModel = zone.policy.intervalStepModel,
            speedStandard = zone.policy.speedStandard,
            policy = zone.policy.policy,
            runAreaId = zone.policy.runAreaId,
            freedomElectronicFence = zone.policy.freedomElectronicFence,
            geoFencesJson = zone.geoFencesJson,
            checkpoints = checkpoints,
            sequential = state.policyMode == RunMode.SEQUENCE,
        )
    }

    /**
     * Keeps fixes flowing while the screen is visible and no run is active.
     *
     * The start gate needs a live fix before it enables "开始定点跑", and the provider re-reads the
     * system location toggle on every [DefaultLocationProvider.start], so this is also what makes
     * the "系统定位已关闭" card appear again after the runner comes back from settings.
     */
    fun ensureLocationUpdates() {
        val status = _uiState.value.status
        if (status == RunStatus.RUNNING) {
            // Mid-run: re-read the system toggle and permission without dropping the subscription,
            // so turning location off in settings shows up as ServiceDisabled on return.
            controller.recheckLocation()
            return
        }
        // A paused run has no live fix and no subscription to refresh; resume restarts it.
        if (status == RunStatus.PAUSED) return
        if (_uiState.value.locationState == LocationState.PermissionMissing) return
        locationProvider.start()
        if (locationJob?.isActive != true) observeLocation()
    }

    fun pauseRun() {
        if (_uiState.value.status != RunStatus.RUNNING) return
        controller.pause()
        val elapsed = controller.state.value.elapsedMillis
        DiagnosticsLog.i(RUN_TAG, "pause elapsed=${elapsed / 1000}s samples=${controller.state.value.samples.size}")
        // A paused run has no live fix; the compact gate card says "waiting for GPS" instead.
        _uiState.update { it.copy(status = RunStatus.PAUSED, elapsedMillis = elapsed, accuracyMeters = null) }
    }

    fun resumeRun() {
        if (_uiState.value.status != RunStatus.PAUSED) return
        controller.resume()
        DiagnosticsLog.i(RUN_TAG, "resume samples=${controller.state.value.samples.size}")
        _uiState.update { it.copy(status = RunStatus.RUNNING) }
    }

    fun finishRun() {
        val current = _uiState.value
        if (current.status != RunStatus.RUNNING && current.status != RunStatus.PAUSED) return

        val outcome = controller.finish()
        val run = outcome.run
        // The record's fate is the question every field report asks. `error` is null when it was
        // written through `TrackStore`; the upload queue then takes it from there.
        DiagnosticsLog.i(
            RUN_TAG,
            "finish distance=${run?.distanceMeters} samples=${run?.samples?.size} " +
                "saved=${run != null && outcome.error == null} error=${outcome.error}",
        )

        _uiState.update {
            it.copy(
                status = RunStatus.FINISHED,
                elapsedMillis = controller.state.value.elapsedMillis,
                lastRun = run ?: it.lastRun,
                distanceMeters = run?.distanceMeters?.toDouble() ?: it.distanceMeters,
                accuracyMeters = null,
                upload = run?.upload?.state ?: it.upload,
                uploadMessage = run?.upload?.message ?: it.uploadMessage,
                uploadExhausted = false,
            )
        }
        // The queue may have published its first attempt before `lastRun` existed above.
        syncUploadState()

        val error = outcome.error
        if (error != null) {
            refreshSavedRuns()
            _events.tryEmit(error)
            return
        }
        if (run != null) refreshSavedRuns()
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
        if (!controller.abandon()) return
        checkpointTracker.reset()
        _uiState.update {
            it.clearedRun()
        }
        // An idling page still watches the position (the start gate and the map's dot depend on
        // it), so the provider is restarted here without a collector. The next resume's
        // `ensureLocationUpdates()` picks the state up again — and a new run subscribes anyway.
        locationProvider.start()
    }

    /**
     * Debug entry: fabricates a complete 8 km / 56 min record inside the loaded fence and pushes it
     * through the same append-then-enqueue path a real finish takes.
     *
     * Why: the live chain (sign, encrypt, OBS PUT, `save/record`) can only be exercised with a
     * finished run, and a run without a single GNSS fix produces an empty track that the queue
     * refuses to send. 结束并保存 therefore routes an empty-track finish here, so a phone sitting on
     * a desk can still walk the chain end to end. A track that is not empty finishes normally;
     * this is the empty-track branch only.
     *
     * The record has the same shape [RunSessionController] builds: GCJ-02 samples at the official
     * 5 s cadence inside the fence, 10-second step/speed rows carrying the rule's `timeInterval`
     * segment numbers, the checkpoint set with its visit flags, and every policy field copied from
     * the launch this run started with. The server signs all of it.
     */
    fun debugInjectAndFinish() {
        val state = _uiState.value
        if (state.status != RunStatus.RUNNING && state.status != RunStatus.PAUSED) return
        // Real fixes exist: this was a normal finish, not an injection.
        if (controller.state.value.samples.isNotEmpty()) {
            finishRun()
            return
        }
        val launch = launchOf(state)
        val zone = shownZone?.takeIf { it.usable }?.zone ?: state.zone
        val ring = (zone.fence?.boundary ?: zone.zone?.boundary).orEmpty()
        if (ring.size < 3) {
            _events.tryEmit("没有跑区围栏，无法注入调试记录")
            return
        }

        // End the live session without writing its (empty) record: `abandon` is the only exit that
        // neither appends a row nor starts an upload, so the fabricated record below is the only
        // one this tap leaves in 跑步记录.
        if (controller.state.value.status == RunSessionStatus.RUNNING) controller.pause()
        if (controller.state.value.live) controller.abandon()

        val totalDistanceMeters = 8_000.0
        val totalDurationMillis = 3_360_000L
        val sampleIntervalMillis = 5_000L
        val sampleCount = (totalDurationMillis / sampleIntervalMillis).toInt() + 1
        val stopEpochMillis = System.currentTimeMillis()
        val startEpochMillis = stopEpochMillis - totalDurationMillis
        val endedAt = nowDateTime()
        val startedAt = endedAt.minusSeconds(totalDurationMillis / 1000L)

        // An inset copy of the fence, so every fabricated fix is strictly inside it.
        val centroid = GeoMath.centroid(ring)
        val inset = ring.map { vertex ->
            GeoPoint(
                latitude = vertex.latitude + (centroid.latitude - vertex.latitude) * FENCE_INSET,
                longitude = vertex.longitude + (centroid.longitude - vertex.longitude) * FENCE_INSET,
                system = CoordinateSystem.GCJ02,
            )
        }
        // Cumulative arc length of the inset ring. The walk below is parameterised by metres along
        // the loop rather than by vertex, so a fence shorter than 8 km simply laps.
        val arcStarts = DoubleArray(inset.size)
        var perimeterMeters = 0.0
        for (index in inset.indices) {
            arcStarts[index] = perimeterMeters
            perimeterMeters += GeoMath.distanceMeters(inset[index], inset[(index + 1) % inset.size])
        }
        if (perimeterMeters < 100.0) {
            _events.tryEmit("跑区围栏太小，无法注入调试记录")
            return
        }

        val random = Random(startEpochMillis)
        val strideMeters = totalDistanceMeters / (sampleCount - 1)
        val baseSpeed = totalDistanceMeters / (totalDurationMillis / 1000.0)
        val samples = ArrayList<TrackSample>(sampleCount)
        var segment = 0
        for (index in 0 until sampleCount) {
            var arc = strideMeters * index
            if (arc >= perimeterMeters) arc %= perimeterMeters
            if (arc < arcStarts[segment]) segment = 0
            while (segment + 1 < inset.size && arcStarts[segment + 1] <= arc) segment++
            val from = inset[segment]
            val to = inset[(segment + 1) % inset.size]
            val segmentMeters = GeoMath.distanceMeters(from, to)
            val along = if (segmentMeters <= 0.0) {
                0.0
            } else {
                ((arc - arcStarts[segment]) / segmentMeters).coerceIn(0.0, 1.0)
            }
            val baseLatitude = from.latitude + (to.latitude - from.latitude) * along
            val baseLongitude = from.longitude + (to.longitude - from.longitude) * along

            // Lateral wobble: ±0.9 m perpendicular to the direction of travel, a slow sinusoid plus
            // noise. Wide enough that the trajectory is not a straight line, narrow enough to stay
            // inside the inset.
            val perpendicularBearing = GeoMath.bearingDegrees(from, to) + 90.0
            val lateralMeters = 0.9 * sin(2 * PI * index / 16.0) + (random.nextDouble() - 0.5) * 0.6
            val latitude = baseLatitude +
                lateralMeters * cos(Math.toRadians(perpendicularBearing)) / METERS_PER_DEGREE_LATITUDE
            val longitude = baseLongitude +
                lateralMeters * sin(Math.toRadians(perpendicularBearing)) /
                (METERS_PER_DEGREE_LATITUDE * cos(Math.toRadians(baseLatitude)).coerceAtLeast(0.01))

            // Reported speed follows the pace with an AR(1) wobble; nothing pauses, so no sample
            // opens a new pace segment.
            val previousSpeed = samples.lastOrNull()?.speedMetersPerSecond?.toDouble() ?: baseSpeed
            val speed = (
                baseSpeed +
                    0.88 * (previousSpeed - baseSpeed) +
                    (random.nextDouble() - 0.5) * 0.24 * baseSpeed
                ).coerceIn(0.5, 4.0).toFloat()

            // Ellipsoidal height: the campus is flat, so this is a slow wander around 16 m plus noise.
            val altitude = ALTITUDE_BASE_METERS +
                4.2 * sin(2 * PI * index / (sampleCount / 2.3)) +
                1.5 * sin(2 * PI * index / (sampleCount / 10.5)) +
                (random.nextDouble() - 0.5) * 0.7

            samples.add(
                TrackSample(
                    point = GeoPoint(
                        latitude = latitude,
                        longitude = longitude,
                        system = CoordinateSystem.GCJ02,
                        altitudeMeters = altitude,
                    ),
                    timestampMillis = startEpochMillis + index * sampleIntervalMillis,
                    accuracyMeters = 4.2f + random.nextFloat() * 13.7f,
                    altitudeMeters = altitude,
                    // The first three fixes are pinned high: the official app's scoring rejects a
                    // run whose early points look like a network fix.
                    satellites = if (index < 3) 16 else 9 + random.nextInt(9),
                    provider = "gps",
                    speedMetersPerSecond = speed,
                    rowType = when (index) {
                        0 -> TrackSample.TYPE_START
                        sampleCount - 1 -> TrackSample.TYPE_FINISH
                        else -> TrackSample.TYPE_VALID
                    },
                ),
            )
        }

        // 10-second windows: one step row and one speed row each, both keyed by the same window and
        // the same `queueNum`, which is what keeps the two arrays row-aligned.
        val windowCount = (totalDurationMillis / TEN_SECOND_INTERVAL_MILLIS).toInt()
        val windowMeters = DoubleArray(windowCount)
        for (index in 1 until samples.size) {
            val elapsed = samples[index].timestampMillis - startEpochMillis
            val window = ((elapsed - 1) / TEN_SECOND_INTERVAL_MILLIS).toInt().coerceIn(0, windowCount - 1)
            windowMeters[window] += GeoMath.distanceMeters(samples[index - 1].point, samples[index].point)
        }
        val stepRows = ArrayList<StepsPerTenSec>(windowCount)
        val speedRows = ArrayList<SpeedPerTenSec>(windowCount)
        var totalSteps = 0
        for (window in 0 until windowCount) {
            val windowStart = window * TEN_SECOND_INTERVAL_MILLIS
            val windowEnd = windowStart + TEN_SECOND_INTERVAL_MILLIS
            val stepsNum = (STEPS_PER_TEN_SECONDS + random.nextGaussian() * 1.8).toInt().coerceAtLeast(20)
            totalSteps += stepsNum
            val queueNum = analysisQueueNum(windowEnd / 1000L, launch.timeIntervalSeconds)
            stepRows.add(
                StepsPerTenSec(
                    stepsNum = stepsNum,
                    beginTime = startEpochMillis + windowStart,
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
                    queueNum = queueNum,
                ),
            )
            speedRows.add(
                SpeedPerTenSec(
                    distance = windowMeters[window],
                    beginTime = startEpochMillis + windowStart,
                    endTime = startEpochMillis + windowEnd,
                    flag = startEpochMillis,
                    queueNum = queueNum,
                ),
            )
        }

        // `launch.checkpoints` and the tracker are index-aligned (the tracker is built from that
        // list), which is also how the official `FivePoint.position` is read: the 0-based index
        // into its own list.
        val tracked = checkpointTracker.all
        val fivePoints = launch.checkpoints.mapIndexed { index, checkpoint ->
            RunFivePoint(
                id = checkpoint.id,
                name = checkpoint.name,
                gcj02 = checkpoint.gcj02,
                isFixed = checkpoint.isFixed,
                passed = tracked.getOrNull(index)?.passed == true,
                position = index,
            )
        }

        val session = uploadSession()
        // `RunLaunch.unid` is -1 in this client (the campus comes from the session), so the row is
        // stamped with the session's school id, which is the value `save/record` would have posted.
        val unid = launch.unid.takeIf { it >= 0 } ?: session?.unid?.toIntOrNull() ?: -1
        val run = SavedRun(
            id = "debug-${startEpochMillis}",
            startedAt = startedAt,
            endedAt = endedAt,
            startedAtEpochMillis = startEpochMillis,
            calibratedStartEpochMillis = startEpochMillis,
            stoppedAtEpochMillis = stopEpochMillis,
            durationMillis = totalDurationMillis,
            distanceMeters = totalDistanceMeters.toInt(),
            checkpointsPassed = fivePoints.count { it.passed },
            checkpointsTotal = fivePoints.size,
            coachName = launch.teacherName,
            zoneName = launch.zoneName,
            samples = samples,
            stepsPerTenSec = stepRows,
            speedPerTenSec = speedRows,
            totalSteps = totalSteps,
            unid = unid,
            fivePoints = fivePoints,
            geoFencesJson = launch.geoFencesJson,
            runAreaId = launch.runAreaId,
            freedomElectronicFence = launch.freedomElectronicFence,
            sequential = launch.sequential,
            complete = true,
        )

        val saveError = runCatching { trackStore.append(run) }
            .exceptionOrNull()
            ?.let { it.message ?: "记录保存失败" }
        val queue = uploadQueue
        if (saveError == null && queue != null && session != null) {
            queue.enqueue(
                run,
                UploadContext(
                    uid = session.uid,
                    unid = unid,
                    selDistance = launch.selDistance,
                    policy = launch.policy,
                    selMinRunTimeSeconds = launch.selMinRunTimeSeconds,
                    timeIntervalSeconds = launch.timeIntervalSeconds,
                    unqualifiedRate = launch.unqualifiedRate,
                    stepBottom = launch.stepBottom,
                    intervalStepModel = launch.intervalStepModel,
                    speedStandard = launch.speedStandard,
                    teacherName = launch.teacherName,
                    unauthorized = uploadUnauthorized(),
                ),
            )
        }
        DiagnosticsLog.i(
            RUN_TAG,
            "debug-inject distance=${run.distanceMeters} samples=${run.samples.size} " +
                "steps=${run.totalSteps} rows=${run.stepsPerTenSec.size} " +
                "fence=${perimeterMeters.toInt()}m saved=${saveError == null} error=$saveError",
        )

        _uiState.update {
            it.copy(
                status = RunStatus.FINISHED,
                elapsedMillis = totalDurationMillis,
                distanceMeters = totalDistanceMeters,
                averagePaceSecondsPerKm = paceFor(totalDistanceMeters, totalDurationMillis),
                currentPaceSecondsPerKm = 0.0,
                checkpointsPassed = run.checkpointsPassed,
                checkpointsTotal = run.checkpointsTotal,
                samples = if (saveError == null) run.samples else it.samples,
                accuracyMeters = null,
                lastRun = if (saveError == null) run else it.lastRun,
                upload = run.upload?.state,
                uploadMessage = run.upload?.message,
                uploadExhausted = false,
            )
        }
        // The queue may publish its first attempt before the copy above lands.
        syncUploadState()
        if (saveError != null) _events.tryEmit(saveError)
        refreshSavedRuns()
    }

    fun resetToIdle() {
        if (_uiState.value.status != RunStatus.FINISHED) return
        controller.reset()
        _uiState.update { it.clearedRun() }
    }

    /**
     * Ask for another upload attempt after the automatic schedule gave up or the server refused.
     *
     * The queue keeps the run's `uuid`, so a retry cannot create a second record.
     */
    fun retryUpload() {
        val queue = uploadQueue
        val run = _uiState.value.lastRun ?: return
        if (queue == null) {
            _events.tryEmit("当前没有可用的上传通道")
            return
        }
        // The export file is the only channel a Live build has; a manual retry that silently did
        // nothing is exactly what this task is about, so the tap itself is recorded.
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            RETRY_TAG,
            "手动重试 记录=${run.id} 会话=${if (uploadSession() != null) "有" else "无"}",
        )
        // The run's own snapshot is the rule snapshot; the session only supplies who is sending.
        // Built here because the queue's `contextFor` refuses a run whose snapshot is missing,
        // which would turn this button into a silent no-op.
        val snapshot = run.upload
        val session = uploadSession()
        val context = if (snapshot != null && session != null) {
            UploadContext(
                uid = session.uid,
                unid = run.unid.takeIf { it >= 0 } ?: session.unid.toIntOrNull() ?: -1,
                selDistance = snapshot.selDistance,
                policy = snapshot.policy,
                selMinRunTimeSeconds = snapshot.selRunTime,
                timeIntervalSeconds = snapshot.timeIntervalSeconds,
                unqualifiedRate = snapshot.unqualifiedRate,
                stepBottom = snapshot.stepBottom,
                intervalStepModel = snapshot.intervalStepModel,
                speedStandard = snapshot.speedStandard,
                teacherName = snapshot.teacherName,
                unauthorized = uploadUnauthorized(),
            )
        } else {
            null
        }
        queue.retry(run.id, force = true, context = context)
        syncUploadState()
        // The queue writes the row asynchronously; read it back rather than leaving the UI showing
        // the state it was tapped in.
        refreshSavedRuns()
    }

    /** IDLE with no trace of the run that just ended; the zone's points survive, un-passed. */
    private fun RunUiState.clearedRun(): RunUiState = copy(
        status = RunStatus.IDLE,
        elapsedMillis = 0L,
        distanceMeters = 0.0,
        averagePaceSecondsPerKm = 0.0,
        currentPaceSecondsPerKm = 0.0,
        checkpointsPassed = 0,
        checkpointStates = checkpointTracker.all,
        // The next point keeps its ring: the runner is about to start again and the map has to
        // say which point that is before they tap 开始.
        nextCheckpoint = checkpointTracker.nextCheckpoint(),
        samples = emptyList(),
        lastRun = null,
        // The old fix is not a statement about the current one: without this the idle screen kept
        // advertising "+/-5 m" after the system location toggle was off.
        accuracyMeters = null,
        mockFix = false,
        usedMockFix = false,
        upload = null,
        uploadMessage = null,
        uploadExhausted = false,
    )

    // ---- upload status ----------------------------------------------------

    /**
     * Mirror the queue's per-run task into the screen state.
     *
     * The queue is app-scoped and outlives this view model, so this is the only source of truth
     * for "sent / waiting / refused" after the finish dialog closes.
     */
    private fun observeUploads() {
        val queue = uploadQueue ?: return
        _uiState.update { it.copy(uploadSupported = true) }
        viewModelScope.launch {
            queue.tasks.collect { syncUploadState() }
        }
    }

    private fun syncUploadState() {
        val state = _uiState.value
        val run = state.lastRun ?: return
        val task = uploadQueue?.taskOf(run.id)
        if (task != null) {
            _uiState.update {
                it.copy(
                    upload = task.state,
                    uploadMessage = task.message,
                    uploadExhausted = task.exhausted,
                )
            }
            return
        }
        val snapshot = run.upload ?: return
        _uiState.update {
            it.copy(
                upload = snapshot.state,
                uploadMessage = snapshot.message,
                uploadExhausted = false,
            )
        }
    }

    // ---- live session -----------------------------------------------------

    /** A run is live if either the rendered state or the controller says so (restore can race). */
    private fun isSessionLive(): Boolean =
        _uiState.value.status == RunStatus.RUNNING ||
            _uiState.value.status == RunStatus.PAUSED ||
            controller.state.value.live

    /**
     * Mirror the controller into the screen state and forward its events as one-line messages.
     *
     * IDLE is skipped on purpose: going idle is the view model's own transition, and re-applying
     * the controller's empty run would wipe the zone's un-passed points from the start gate.
     */
    private fun observeSession() {
        viewModelScope.launch {
            controller.state.collect { session ->
                if (session.status == RunSessionStatus.IDLE) return@collect
                _uiState.update { it.mergedWith(session) }
            }
        }
        viewModelScope.launch {
            controller.events.collect { event -> _events.emit(event.message()) }
        }
    }

    private fun RunSessionEvent.message(): String = when (this) {
        is RunSessionEvent.CheckpointPassed -> "已通过打卡点：$name"
        RunSessionEvent.PermissionMissing -> NO_PERMISSION_MESSAGE
        RunSessionEvent.WeakSignal -> "定位信号不足，这一段没有计入轨迹"
        is RunSessionEvent.LocationLost -> when (state) {
            LocationState.ServiceDisabled -> "系统定位被关闭，这段没有记录轨迹"
            LocationState.PermissionMissing -> "定位权限被收回，这段没有记录轨迹"
            is LocationState.Failed -> "定位中断：${state.reason}"
            else -> "定位中断，正在重新获取信号"
        }
        is RunSessionEvent.ServiceUnavailable ->
            "后台服务没能启动（$reason），切到后台可能停止记录"
        RunSessionEvent.ServiceStopped -> "后台服务被系统停止，计时已暂停"
    }

    private fun RunUiState.mergedWith(session: RunSessionState): RunUiState = copy(
        status = session.status.toRunStatus(),
        elapsedMillis = session.elapsedMillis,
        distanceMeters = session.distanceMeters,
        averagePaceSecondsPerKm = paceFor(session.distanceMeters, session.elapsedMillis),
        currentPaceSecondsPerKm = paceOf(session.samples),
        checkpointsPassed = session.checkpointsPassed,
        checkpointsTotal = session.checkpointsTotal,
        checkpointStates = session.checkpoints,
        nextCheckpoint = session.nextCheckpoint,
        samples = session.samples,
        accuracyMeters = session.lastAccuracyMeters,
        mockFix = session.lastFixMock,
        usedMockFix = session.usedMockFix,
        serviceActive = session.serviceActive,
    )

    // ---- location feed ----------------------------------------------------

    /**
     * The screen's own view of the provider: the idle gate and the map's dot.
     *
     * Mid-run the controller ingests fixes; this collector only mirrors the state, which is what
     * keeps `locationState` (and therefore the map's current dot) live on the same provider.
     */
    private fun observeLocation() {
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            locationProvider.state.collect { state ->
                _uiState.update { it.copy(locationState = state) }
            }
        }
    }

    /** After a stop/pause the last accuracy belongs to a fix that is no longer live. */
    fun dropStaleAccuracy() {
        _uiState.update { it.copy(accuracyMeters = null) }
    }

    /** Pace from the last accepted minute of movement, so a stop does not instantly ruin it. */
    internal fun recentPace(): Double = paceOf(_uiState.value.samples)

    private fun paceOf(samples: List<TrackSample>): Double {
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

    override fun onCleared() {
        locationJob?.cancel()
        zoneJob?.cancel()
        cacheJob?.cancel()
        outsideJob?.cancel()
        // A live run belongs to the app-scoped controller now: stopping the shared provider here
        // would cut the background service's fixes as well.
        if (!controller.state.value.live) locationProvider.stop()
        super.onCleared()
    }

    companion object {
        private const val PACE_WINDOW_MILLIS = 60_000L

        /**
         * How far the debug record's path is pulled toward the fence centroid, as a fraction of
         * each vertex's distance to it. Large enough that the ±0.9 m lateral wobble cannot cross
         * the fence, small enough that the loop is not a dot.
         */
        private const val FENCE_INSET = 0.15

        /** Metres per degree of latitude; good to a few centimetres at campus latitudes. */
        private const val METERS_PER_DEGREE_LATITUDE = 111_320.0

        /** Starting ellipsoidal height for the debug record's altitude wander, in metres. */
        private const val ALTITUDE_BASE_METERS = 16.0

        /** Steps per 10-second window for the debug record: 204 steps/min at a 7 min/km pace. */
        private const val STEPS_PER_TEN_SECONDS = 34

        /** Prefix of the manual-retry lines in DiagnosticsStore, so one grep finds them all. */
        const val RETRY_TAG = "RetryUpload"

        /**
         * Logcat tag for the run's own lifecycle lines (start/pause/resume/finish).
         *
         * `Log.*` is the raw channel [com.campusrun.client.data.diagnostics.LogCollector] mirrors
         * into its full log; the curated `DiagnosticsStore` ring only ever holds what the app
         * decided was worth a summary. Diagnostics only — no branch above depends on it.
         */
        const val RUN_TAG = "CampusRun"

        /** The server's own window: three point requests per five minutes. */
        const val COOLDOWN_MILLIS = 5L * 60L * 1000L

        /** A fix must be outside the cached fence this long before 「切换跑区」 is offered. */
        const val OUTSIDE_GRACE_MILLIS = 30L * 1000L

        /** A cached answer this fresh is never replaced even if the anchor looks off-campus. */
        const val FRESH_ANSWER_MILLIS = 2L * 60L * 60L * 1000L

        const val NO_PERMISSION_MESSAGE = "还没有定位权限，先允许定位再开始"
        const val SERVICE_DISABLED_MESSAGE = "系统定位已关闭，先打开系统定位再开始"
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

        /**
         * Whether the map has points to draw even though the last request failed.
         *
         * The strip then says the server's sentence (so the runner can act on it) instead of the
         * start gate's 「拿不到点位」, which would be a lie about what is on screen.
         */
        fun hasUsablePoints(state: RunUiState): Boolean = state.checkpointsTotal > 0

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
            // A failure with the old points still on screen is about the *refresh*, not about
            // starting: 「点位请求太频繁」 would otherwise read as "you cannot run".
            state.zoneError != null && !hasUsablePoints(state) -> state.zoneError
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
                    uploadQueue = container.runUploadQueue,
                    uploadSession = { container.sessionStore.session.value },
                    uploadUnauthorized = { container.unauthorized },
                    zoneCache = container.runZoneCache,
                    sessionController = RunSessions.current(),
                )
            }
        }
    }
}

/** The screen's status vocabulary is the older one; the session's is the storage one. */
private fun RunSessionStatus.toRunStatus(): RunStatus = when (this) {
    RunSessionStatus.IDLE -> RunStatus.IDLE
    RunSessionStatus.RUNNING -> RunStatus.RUNNING
    RunSessionStatus.PAUSED -> RunStatus.PAUSED
    RunSessionStatus.FINISHED -> RunStatus.FINISHED
}
