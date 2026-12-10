package gh.shizkmoon.yawworld.ui.run

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.campus.CampusDocument
import gh.shizkmoon.yawworld.data.runarea.CheckpointBoard
import gh.shizkmoon.yawworld.data.runarea.CheckpointRepository
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.runarea.RunChainStage
import gh.shizkmoon.yawworld.data.runarea.RunChainUnavailable
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.session.InMemoryRunSessionStore
import gh.shizkmoon.yawworld.data.run.session.FixStalled
import gh.shizkmoon.yawworld.data.run.session.RunLaunch
import gh.shizkmoon.yawworld.data.run.session.NativeRunCollector
import gh.shizkmoon.yawworld.data.run.session.RunCollectorEngine
import gh.shizkmoon.yawworld.data.run.session.RunSessionController
import gh.shizkmoon.yawworld.data.run.session.RunSessionEvent
import gh.shizkmoon.yawworld.data.run.session.RunSessionState
import gh.shizkmoon.yawworld.data.run.session.RunSessionStatus
import gh.shizkmoon.yawworld.data.run.session.RunSessionServiceControl
import gh.shizkmoon.yawworld.data.run.session.RunSessions
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import gh.shizkmoon.yawworld.data.run.track.CheckpointTracker
import gh.shizkmoon.yawworld.data.run.track.CHECKPOINT_RADIUS_METERS
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackFabricator
import gh.shizkmoon.yawworld.data.run.track.TrackRecordsHealth
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.RunTrackStore
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.data.run.upload.RunFivePoint
import gh.shizkmoon.yawworld.data.run.upload.RunUploadQueue
import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.session.UserSession
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import gh.shizkmoon.yawworld.data.account.AccountDomain
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import java.time.LocalDateTime
import java.util.Random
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
    /** The signed-in account's `campusName` — the app bar's title, independent of any load. */
    val campusName: String? = null,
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
    /** The anchor has been outside the cached fence for long enough to offer 「使用当前位置」. */
    val outsideRunArea: Boolean = false,
    /** A refresh the runner asked for arrived before the cooldown: the request was not made. */
    val refreshBlockedUntilMillis: Long = 0L,
    val samples: List<TrackSample> = emptyList(),
    val savedRuns: List<SavedRun> = emptyList(),
    val lastRun: SavedRun? = null,
    /** Whether an upload queue is wired; false only in tests. */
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
     * The account's school road network, drawn as the campus road layer.
     *
     * Null while loading, and null forever for a school with no published network.
     */
    val schoolRoads: SchoolRoads? = null,
) {
}

/**
 * The run state machine.
 *
 * Distance comes from the device's own GNSS fixes, never from a simulated pace. A run is always
 * saved locally, then handed to the upload queue when one is configured; the FINISHED panel
 * mirrors that queue's state instead of claiming the record never leaves the device.
 */
class RunViewModel(
    /** 开跑时 mod 的 `meta.address` 字符串，铸进 [RunLaunch]；空串 = mod 没带或还没加载。 */
    private val modAddressCity: () -> String = { "" },
    private val trackStore: RunTrackStore,
    private val checkpointRepository: CheckpointRepository,
    private val locationProvider: DefaultLocationProvider,
    /** The semester's teacher binding, from the account domain (2026-12-06 账号域整改). */
    private val accountDomain: AccountDomain,
    /** Read-only here: the semester status line, never a start gate. */
    private val teacherRepository: TeacherRepository? = null,
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val nowDateTime: () -> LocalDateTime = { LocalDateTime.now() },
    private val checkpointRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
    /** The account's school network source; null (tests) disables the layer. */
    private val schoolRoadsRepository: SchoolRoadsRepository? = null,
    /** The signed-in account's `campusName`: selects the network and titles the page. */
    private val schoolName: () -> String? = { null },
    /**
     * The live session flow: [campusName] is written once in init from [schoolName], which can
     * run BEFORE the account domain has followed the server's spelling (2026-12-10 实机：标题
     * 停在登录时冻结的旧名一整场), so the title refreshes from the flow instead. Null in tests.
     */
    private val session: StateFlow<UserSession?>? = null,
    /** The app-scoped retry queue; absent only in tests. */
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
     * 判定引擎的入口。生产只有 `.so` 一份实现（[NativeRunCollector]）；测试注入替身，因为 JVM
     * 单测加载不了 native 库。只在 [sessionController] 为 null、需要自建控制器时用到。
     */
    engine: RunCollectorEngine = NativeRunCollector,
    /**
     * The campus-level standing configuration (fence/policy), served by [CampusRepository] — the
     * replacement of the retired per-answer run-zone cache (2026-12-06 校级合并). The checkpoint
     * points are never part of it: they are the server's per-request answer and are never cached.
     */
    private val campusRepository: CampusRepository? = null,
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
    /**
     * The process-wide board of the latest live checkpoint answer; null (tests) skips it.
     * Every successful chain publishes here so 模拟 inherits this page's points instead of
     * spending its own request.
     */
    private val checkpointBoard: CheckpointBoard? = null,
) : ViewModel() {

    val selectedTeacher = accountDomain.selectedTeacher

    /** The checkpoint set loaded for the current zone. Read-only outside the view model. */
    val checkpoints: CheckpointTracker get() = checkpointTracker

    private val _uiState = MutableStateFlow(RunUiState())
    val uiState: StateFlow<RunUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    /** The school network is asked for once per process; a tab switch must not re-fetch. */
    private var schoolRoadsRequested = false

    private var locationJob: Job? = null
    private var zoneJob: Job? = null
    private var cacheJob: Job? = null
    private var outsideJob: Job? = null

    private var checkpointTracker = CheckpointTracker.empty()

    /** The answer on screen; null until the chain or the campus document has answered. */
    private var shownZone: ShownZone? = null

    /** The fence/policy painted on screen, with the moment it was obtained. */
    private data class ShownZone(
        val zone: RunZoneData,
        val savedAtMillis: Long,
        val schoolDigest: String,
    ) {
        /** The fence ring of this answer, empty when the answer never got one. */
        val fence: List<GeoPoint>
            get() = zone.fence?.boundary ?: zone.zone?.boundary.orEmpty()

        /** The fence ring is a usable polygon (the outside-watcher and the swap offer need one). */
        val usable: Boolean get() = zone.policy.minDistance > 0 || fence.size >= 3

        /** Is the anchor inside this campus's fence? No ring covers anything (keeps the frame). */
        fun covers(point: GeoPoint?): Boolean {
            if (fence.size < 3) return true
            if (point == null || !point.isValid) return true
            return GeoMath.contains(point.asSystem(CoordinateSystem.GCJ02), fence)
        }
    }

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
        sensorRecorder = gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder.NONE,
        uploadSink = gh.shizkmoon.yawworld.data.run.session.RunUploadSink.NONE,
        clock = nowMillis,
        nowDateTime = nowDateTime,
        scope = viewModelScope,
        serviceControl = RunSessionServiceControl.NONE,
        checkpointRadiusMeters = checkpointRadiusMeters,
        engine = engine,
    )

    init {
        _uiState.update { it.copy(campusName = schoolName()) }
        // The init read above races the account domain's session sync; the flow wins.
        session?.let { flow ->
            viewModelScope.launch {
                flow.collect { s ->
                    val name = s?.school.orEmpty()
                    if (name.isNotBlank() && name != _uiState.value.campusName) {
                        _uiState.update { it.copy(campusName = name) }
                    }
                }
            }
        }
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
     * Loads the semester flags for the quit note ("本学期课程已退出（…）").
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
     * failure branch cleared `checkpointStates`, and the fence disappeared with it. Nothing here
     * is automatic except the first load — see [loadZoneFromCacheThenMaybeRefresh].
     *
     * A tap during the cooldown does not send anything: [refreshBlockedUntilMillis] is set and
     * the UI says when the server will accept another request.
     *
     * @param userInitiated true for the sheet's 「重新加载跑步范围」 and the strip's retry. Those
     * are the only paths allowed to replace a cached campus without the runner having left it.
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

    /** 「使用当前位置」: the runner confirmed they are somewhere else, so ask for the new campus. */
    fun switchRunArea() {
        if (isSessionLive()) return
        dismissedCampus = null
        _uiState.update { it.copy(outsideRunArea = false) }
        refreshZone(userInitiated = true)
    }

    /**
     * The cold-start path: paint the stored fence/policy, then always ask for a fresh point set.
     *
     * The campus document holds the campus's standing configuration — fence, policy, run-mode.
     * The checkpoint points are the server's per-request answer and are never cached (2026-12-06
     * 用户口径：打卡点不应该被缓存), so every entry into the page requests them: the stored
     * answer paints first (the map must never be empty while a request is in flight), then the
     * chain replaces the points when it lands. A refusal (a scoring window, a throttle) keeps
     * the stored fence on screen instead of a blank map.
     *
     * The 30-second outside-fence rule from [startOutsideWatcher] still guards the stored fence:
     * a single bad cell-tower fix must not swap the campus, so only a *sustained* absence offers
     * the swap.
     */
    private fun loadZoneFromCacheThenMaybeRefresh() {
        val repository = campusRepository
        if (repository == null) {
            refreshZone(userInitiated = false)
            return
        }
        cacheJob = viewModelScope.launch {
            val digest = schoolName()?.takeIf(String::isNotBlank)?.let(SchoolKey::digestOf).orEmpty()
            // The document is the campus's own file (digest-keyed), so no geometry match is needed
            // — the school string picks it, the way the overlay and the simulator both do.
            val document = repository.load(schoolName().orEmpty())
            val zone = storedZoneOf(document)
            if (zone != null && (document.fenceStamp == null || !stale(document.fenceStamp))) {
                shownZone = ShownZone(zone, document.fenceStamp?.at ?: document.savedAtMillis, digest)
                applyZone(zone, fromCache = true)
            }
            refreshZone(userInitiated = false)
        }
    }

    /** The stored (fence, policy) as a paintable [RunZoneData]; null when the document has neither. */
    private fun storedZoneOf(document: CampusDocument): RunZoneData? {
        val fence = document.toRunFence() ?: return null
        val policy = document.toRunPolicy(1) ?: return null
        if (policy.minDistance <= 0) return null
        return RunZoneData(
            zone = null,
            checkpoints = emptyList(),
            policy = policy,
            fence = fence,
        )
    }

    /** The fence stamp is older than the campus-level freshness rule. */
    private fun stale(stamp: CampusDocument.Stamp): Boolean =
        wallClock() - stamp.at >= CAMPUS_MAX_AGE_MILLIS

    /**
     * Watches the live anchor against the cached fence and offers 「使用当前位置」 after 30 s outside.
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
                if (shown.covers(fix) || wallClock() - shown.savedAtMillis < FRESH_ANSWER_MILLIS) {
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
                        val entry = ShownZone(
                            zone = data,
                            savedAtMillis = wallClock(),
                            schoolDigest = schoolName()?.takeIf(String::isNotBlank)
                                ?.let(SchoolKey::digestOf)
                                .orEmpty(),
                        )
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
                        // 模拟页继承本页的点位（2026-12-06 用户口径）：白板只收完整成功链——
                        // 失败链的 partial（只有围栏没有点位）不进，避免模拟页把空点位当成
                        // 本页的答案。anchor 一并落板，供模拟页预填起跑图钉。
                        checkpointBoard?.publish(data, entry.schoolDigest, entry.savedAtMillis, anchor)
                        // The live answer replaces the stored fence/policy in the campus document
                        // (the same segments, fresher stamps); points stay out of it.
                        campusRepository?.store(data, entry.schoolDigest, entry.savedAtMillis)
                        ensureSchoolRoads()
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
                        ensureSchoolRoads()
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
     * Puts the stored fence/policy on screen while the point request is in flight. The stored
     * entry carries no points (they are never cached), so this only frames the map; the live
     * answer replaces it the moment the chain lands.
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
     * The account's school road network, drawn as the campus road layer.
     *
     * Latched: a tab switch, a rotation or a zone refresh must not re-fetch. Failure is not an
     * error state — the map simply has no road layer.
     */
    fun ensureSchoolRoads() {
        val repository = schoolRoadsRepository ?: return
        if (schoolRoadsRequested) return
        schoolRoadsRequested = true
        viewModelScope.launch {
            repository.load(schoolName().orEmpty())
                .onSuccess { roads ->
                    DiagnosticsLog.i(RUN_TAG, "school network ${roads.label} for the run map")
                    _uiState.update { it.copy(schoolRoads = roads) }
                }
                .onFailure { error ->
                    DiagnosticsLog.w(RUN_TAG, "school network unavailable: ${error.message}")
                    // Deliberately silent on screen: the record page is where the network is the
                    // subject. Here it only decides which road lines are drawn.
                }
        }
    }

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
        // 精确位置是硬门槛（官方跑步入口同样只认 FINE）：只剩大致位置时 GPS provider 根本注册不上，
        // 网络点又全会被引擎判成 -1，整场拿不到一帧可用轨迹，而计时照走，服务端必拒。起跑前拦住，
        // 别让跑者跑完一场空。
        if (state.permission == LocationPermission.GRANTED_COARSE) {
            _events.tryEmit(COARSE_ONLY_MESSAGE)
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
        // `YawWorld` is on LogCollector's whitelist: this line is the fallback evidence on a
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
                gh.shizkmoon.yawworld.data.runarea.RunCheckpoint(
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
            selDistance = zone.policy.minDistance,
            selMinRunTimeSeconds = zone.policy.minRunTime,
            // `RunRuleModel.timeInterval`：决定上传各行 `queueNum` 的分段长度，随起跑进入会话。
            // 服务端没给就是 0（官方同样不启用分段），不猜 10。
            timeInterval = zone.policy.timeInterval,
            // 分析分段（上传信封 `segment_json` 与 `useMobilityTools`）要用的另外四个规则值，
            // 与 `timeInterval` 同一次 `runModePolicy` 响应、同一个 `runRuleModel`。
            unqualifiedRate = zone.policy.unqualifiedRate,
            stepBottom = zone.policy.stepBottom,
            intervalStepModel = zone.policy.intervalStepModel,
            speedStandard = zone.policy.speedStandard,
            speedTop = zone.policy.speedTop,
            stepTop = zone.policy.stepTop,
            policy = zone.policy.policy,
            runAreaId = zone.policy.runAreaId,
            freedomElectronicFence = zone.policy.freedomElectronicFence,
            geoFencesJson = zone.geoFencesJson,
            checkpoints = checkpoints,
            sequential = state.policyMode == RunMode.SEQUENCE,
            addressCity = modAddressCity(),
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
            _events.tryEmit("没有有效跑步范围，轨迹没能生成")
            return
        }

        // End the live session without writing its (empty) record: `abandon` is the only exit that
        // neither appends a row nor starts an upload, so the fabricated record below is the only
        // one this tap leaves in 跑步记录.
        if (controller.state.value.status == RunSessionStatus.RUNNING) controller.pause()
        if (controller.state.value.live) controller.abandon()

        val totalDistanceMeters = 8_000.0
        val totalDurationMillis = 3_360_000L
        val stopEpochMillis = System.currentTimeMillis()
        val startEpochMillis = stopEpochMillis - totalDurationMillis
        val endedAt = nowDateTime()
        val startedAt = endedAt.minusSeconds(totalDurationMillis / 1000L)

        // The walk lives in `TrackFabricator`: the record page reuses it when the Rust core cannot
        // generate a track, so the 5-second cadence, the lateral wander and the two 10-second row
        // arrays have one implementation instead of two that drift apart.
        val fabricated = TrackFabricator.fabricate(
            TrackFabricator.Plan(
                distanceMeters = totalDistanceMeters,
                durationMillis = totalDurationMillis,
                fenceRing = ring,
                startEpochMillis = startEpochMillis,
                stepFrequency = DEBUG_STEP_FREQUENCY,
                timeInterval = launch.timeInterval,
                random = Random(startEpochMillis),
            ),
        ).getOrElse { failure ->
            DiagnosticsLog.w(RUN_TAG, "debug-inject fabricate failed: ${failure.message}")
            _events.tryEmit("有效跑步范围太小，轨迹没能生成")
            return
        }
        val samples = fabricated.samples
        val stepRows = fabricated.stepsPerTenSec
        val speedRows = fabricated.speedPerTenSec
        val totalSteps = fabricated.totalSteps
        val perimeterMeters = fabricated.routeMeters

        // `launch.checkpoints` and the tracker are index-aligned (the tracker is built from that
        // list), which is also how the official `FivePoint.position` is read: the 0-based index
        // into its own list.
        val tracked = checkpointTracker.all
        val fivePoints = launch.checkpoints.mapIndexed { index, checkpoint ->
            RunFivePoint(
                id = checkpoint.id,
                pointName = checkpoint.name,
                gcj02 = checkpoint.gcj02,
                isFixed = checkpoint.isFixed,
                isPass = tracked.getOrNull(index)?.passed == true,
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
            checkpointsPassed = fivePoints.count { it.isPass },
            checkpointsTotal = fivePoints.size,
            coachName = launch.teacherName,
            zoneName = launch.zoneName,
            samples = samples,
            stepsPerTenSec = stepRows,
            speedPerTenSec = speedRows,
            totalSteps = totalSteps,
            unid = unid,
            ownerUid = session?.uid ?: -1,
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
                    timeInterval = launch.timeInterval,
                    unqualifiedRate = launch.unqualifiedRate,
                    stepBottom = launch.stepBottom,
                    intervalStepModel = launch.intervalStepModel,
                    speedStandard = launch.speedStandard,
                    speedTop = launch.speedTop,
                    stepTop = launch.stepTop,
                    teacherName = launch.teacherName,
                    unauthorized = uploadUnauthorized(),
                    addressCity = launch.addressCity,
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
                timeInterval = snapshot.timeInterval,
                unqualifiedRate = snapshot.unqualifiedRate,
                stepBottom = snapshot.stepBottom,
                intervalStepModel = snapshot.intervalStepModel,
                speedStandard = snapshot.speedStandard,
                speedTop = snapshot.speedTop,
                stepTop = snapshot.stepTop,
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
        FixStalled -> "熄屏后一直没收到定位，检查一下手机"
        is RunSessionEvent.EngineUnavailable ->
            "跑步判定不可用（$reason），这一跑起不来"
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
         * Steps per minute of the debug record: 204, i.e. 34 per 10-second window at the 7'00"
         * pace the fabricated 8 km is built on.
         */
        private const val DEBUG_STEP_FREQUENCY = 204

        /** Prefix of the manual-retry lines in DiagnosticsStore, so one grep finds them all. */
        const val RETRY_TAG = "RetryUpload"

        /**
         * Logcat tag for the run's own lifecycle lines (start/pause/resume/finish).
         *
         * `Log.*` is the raw channel [gh.shizkmoon.yawworld.data.diagnostics.LogCollector] mirrors
         * into its full log; the curated `DiagnosticsStore` ring only ever holds what the app
         * decided was worth a summary. Diagnostics only — no branch above depends on it.
         */
        const val RUN_TAG = "YawWorld"

        /** The server's own window: three point requests per five minutes. */
        const val COOLDOWN_MILLIS = 5L * 60L * 1000L

        /** A fix must be outside the cached fence this long before 「使用当前位置」 is offered. */
        const val OUTSIDE_GRACE_MILLIS = 30L * 1000L

        /** A cached answer this fresh is never replaced even if the anchor looks off-campus. */
        const val FRESH_ANSWER_MILLIS = 2L * 60L * 60L * 1000L

        /**
         * 一学期（约 4 个月）：fence/policy 是校区级准常量（2026-12-05 用户口径），campus 文档
         * 的段超过这个年龄才走官方链刷新。
         */
        const val CAMPUS_MAX_AGE_MILLIS = 120L * 24L * 60L * 60L * 1000L

        const val NO_PERMISSION_MESSAGE = "还没有定位权限，先允许定位再开始"

        /**
         * 只有大致位置时的说法。不叫「去允许」：权限已经给了，要给的是精确那一档，入口在系统设置，
         * 应用内弹窗改不了它。文案与 `SecondaryNotice.COARSE_ONLY` 是同一件事的两种长度。
         */
        const val COARSE_ONLY_MESSAGE =
            "现在只有大致位置，记不了跑步轨迹；去系统设置把定位改成「精确」再开始"
        const val SERVICE_DISABLED_MESSAGE = "系统定位已关闭，先打开系统定位再开始"
        const val NO_POINTS_MESSAGE = "暂时拿不到点位，先点「重试」再开始"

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
         * Why "开始" is off, in the runner's terms; the chain reasons come first.
         *
         * When the chain failed, the card shows the server's own sentence (`zoneError`): "不在有效
         * 跑步时间内" is a completely different problem from "the network is down", and replacing it
         * with the generic [NO_POINTS_MESSAGE] told the runner nothing they could act on.
         */
        fun noStartMessage(state: RunUiState): String = when {
            state.zoneLoading -> "正在加载打卡点…"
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
            // 只有大致位置时 GPS 注册不上、网络点全被判 -1：这不是「等定位成功」，是这一场根本起不来。
            if (state.permission.isCoarseOnly) return false
            if (state.locationState is LocationState.Active) return true
            return state.permission.granted && state.locationState != LocationState.ServiceDisabled
        }

        /** Why the start button is off, in the runner's terms rather than the state machine's. */
        fun noLocationMessage(state: RunUiState): String = when {
            state.permission.isCoarseOnly -> COARSE_ONLY_MESSAGE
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
                    accountDomain = container.accountDomain,
                    teacherRepository = container.teacherRepository,
                    schoolRoadsRepository = container.schoolRoadsRepository,
                    schoolName = { container.sessionStore.session.value?.school },
                    session = container.sessionStore.session,
                    uploadQueue = container.runUploadQueue,
                    uploadSession = { container.sessionStore.session.value },
                    uploadUnauthorized = { container.unauthorized },
                    campusRepository = container.campusRepository,
                    checkpointBoard = container.checkpointBoard,
                    sessionController = RunSessions.current(),
                    modAddressCity = { container.schoolModState.state.value.doc?.addressCity ?: "" },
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
