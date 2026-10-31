package com.campusrun.client.data.run.session

import android.os.SystemClock
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.run.sensor.RunSensorRecorder
import com.campusrun.client.data.run.sensor.RunSensorSummary
import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS
import com.campusrun.client.data.run.track.RunTrackStore
import com.campusrun.client.data.run.track.SampleRejection
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.upload.RunFivePoint
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the live run: clock, location subscription, checkpoint progress and persistence.
 *
 * One process-wide instance, created by the activity (with the app's real `TrackStore`, sensor
 * recorder and upload queue) and driven by both the run screen and [RunSessionService]. Because
 * the state machine and the store are separate from the `ViewModel`, a rotation keeps the same
 * controller, and a process death is recovered from [RunSessionStateStore] on the next
 * construction — the screen then shows RUNNING with the elapsed time continuing.
 *
 * All methods run on the main thread; [scope] exists for the ticker and the provider bridge.
 */
class RunSessionController(
    private var trackStore: RunTrackStore,
    private val stateStore: RunSessionStateStore,
    provider: DefaultLocationProvider,
    private var sensorRecorder: RunSensorRecorder = RunSensorRecorder.NONE,
    private var uploadSink: RunUploadSink = RunUploadSink.NONE,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowDateTime: () -> LocalDateTime = { LocalDateTime.now() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val serviceControl: RunSessionServiceControl = RunSessionServiceControl.NONE,
    /** `selectedUnid`: the campus the run belongs to. -1 when the account does not say. */
    private val unidProvider: () -> Int = { -1 },
    private val tickIntervalMillis: Long = 1_000L,
    private val persistIntervalMillis: Long = 5_000L,
    private val idFactory: () -> String = { "local-${System.currentTimeMillis()}" },
    checkpointRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
) {
    private val machine = RunSessionMachine(checkpointRadiusMeters)

    private val _state = MutableStateFlow(RunSessionState.IDLE)
    val state: StateFlow<RunSessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RunSessionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<RunSessionEvent> = _events.asSharedFlow()

    private var provider: DefaultLocationProvider = provider
    private var bridgeJob: Job? = null
    private var tickerJob: Job? = null
    private var host: RunSessionHost? = null
    private var lastPersistAt = Long.MIN_VALUE / 2
    private var locationWasActive = false
    private var locationLossNotified = false

    init {
        restoreStoredSession()
        bridgeTo(provider)
    }

    // ---- lifecycle --------------------------------------------------------

    /**
     * Begin a run. Returns false when one is already live.
     *
     * The service is started only here — never from application start — and only after the caller
     * has checked the location permission (the screen does that before calling). A service start
     * that the platform refuses (background start restrictions) does not stop the run: recording
     * continues while the app is visible and the reason is surfaced as an event.
     */
    fun start(launch: RunLaunch): Boolean {
        if (machine.state.live) return false
        // The foreground-service rule this task exists for: no location grant, no service.
        // (The screen checks first and shows the gate card; this is the last line of defence for
        // any other caller.)
        if (!provider.hasPermission()) {
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "起跑被拒：没有定位权限")
            _events.tryEmit(RunSessionEvent.PermissionMissing)
            return false
        }
        val resolved = launch.copy(unid = launch.unid.takeIf { it >= 0 } ?: unidProvider())
        machine.start(resolved, clock(), epochMillisOf(nowDateTime()))
        lastPersistAt = Long.MIN_VALUE / 2
        locationWasActive = false
        locationLossNotified = false
        runCatching { sensorRecorder.start(machine.state.startedAtEpochMillis) }
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "起跑 过点=${machine.state.checkpointsTotal} 点标=${resolved.checkpoints.size} unid=${resolved.unid}",
        )
        publish(machine.state, persist = true)
        startTicker()
        startLocation()
        val serviceStart = runCatching { serviceControl.ensureStarted() }
        if (serviceStart.isFailure) {
            val reason = serviceStart.exceptionOrNull()?.message ?: "无法启动前台服务"
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "前台服务启动失败：$reason")
            publish(machine.state.copy(serviceActive = false), persist = true)
            _events.tryEmit(RunSessionEvent.ServiceUnavailable(reason))
        }
        return true
    }

    fun pause(): Boolean {
        if (machine.state.status != RunSessionStatus.RUNNING) return false
        machine.pause(clock())
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "暂停 ${machine.state.distanceMeters.roundToInt()}m 采样=${machine.state.samples.size}",
        )
        publish(machine.state, persist = true)
        return true
    }

    fun resume(): Boolean {
        if (machine.state.status != RunSessionStatus.PAUSED) return false
        machine.resume(clock())
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "继续 ${machine.state.distanceMeters.roundToInt()}m 采样=${machine.state.samples.size}",
        )
        publish(machine.state, persist = true)
        startTicker()
        startLocation()
        return true
    }

    /**
     * End the run and write it through [RunTrackStore].
     *
     * The same code path serves the in-app finish button and the notification's 结束 action. The
     * record is built and saved even when the run has no fixes; the screen explains a 0.00 km
     * result instead of silently dropping it. A save failure is returned, not thrown.
     */
    fun finish(): RunSessionFinish {
        val current = machine.state
        if (!current.live) {
            return RunSessionFinish(current.status, run = null, error = null)
        }
        val final = machine.finish(clock()) ?: current
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()

        val run = buildSavedRun(final)
        val error = runCatching { trackStore.append(run) }.exceptionOrNull()
            ?.let { it.message ?: "记录保存失败" }
        if (error == null) {
            // The record's fate is the one thing every field report asks: saved where, sent when.
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                NOTE_TAG,
                "结束并保存 ${run.distanceMeters}m 采样=${run.samples.size} 过点=${run.checkpointsPassed}/${run.checkpointsTotal} id=${run.id.take(24)}",
            )
            val queued = runCatching { uploadSink.enqueue(run, final.launch) }
            if (queued.isFailure) {
                val reason = queued.exceptionOrNull()?.message ?: "未知原因"
                DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "上传入队失败：$reason")
            }
        } else {
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_ERROR, NOTE_TAG, "保存记录失败：$error")
        }
        stateStore.clear()
        publish(final, persist = false)
        serviceControl.stop()
        host?.onSessionFinished()
        return RunSessionFinish(RunSessionStatus.FINISHED, run = run, error = error)
    }

    /** Throw a paused run away without writing anything. RUNNING is refused, like the screen. */
    fun abandon(): Boolean {
        if (machine.state.status != RunSessionStatus.PAUSED) return false
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()
        runCatching { sensorRecorder.stop() }
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "放弃本次 ${machine.state.distanceMeters.roundToInt()}m 采样=${machine.state.samples.size}",
        )
        machine.abandon()
        stateStore.clear()
        publish(machine.state, persist = false)
        serviceControl.stop()
        host?.onSessionFinished()
        return true
    }

    /** Clear a finished session. The saved record is untouched. */
    fun reset(): Boolean {
        if (!machine.reset()) return false
        publish(machine.state, persist = false)
        return true
    }

    /**
     * The service is being destroyed under a live run (task swipe, system kill).
     *
     * There is no legal way to keep a background location subscription without a foreground
     * service on modern Android, so the honest move is to freeze the clock, flush it, and say so —
     * the runner can continue the run from the in-app button. Returns true when it paused.
     */
    fun onServiceDestroyed(): Boolean {
        if (machine.state.status != RunSessionStatus.RUNNING) return false
        machine.pause(clock())
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "前台服务被系统终止，跑步自动暂停")
        publish(machine.state, persist = true)
        _events.tryEmit(RunSessionEvent.ServiceStopped)
        return true
    }

    // ---- location ---------------------------------------------------------

    /** Re-read permission and the system location toggle without dropping the subscription. */
    fun recheckLocation() {
        provider.recheck()
    }

    /**
     * Swap in the app's shared provider (a service restored before the activity created the
     * container built its own). A live run keeps recording on the new instance.
     */
    fun adoptLocationProvider(newProvider: DefaultLocationProvider) {
        if (newProvider === provider) return
        val running = machine.state.status == RunSessionStatus.RUNNING
        provider.stop()
        provider = newProvider
        bridgeTo(newProvider)
        if (running) newProvider.start()
    }

    /** Give a controller that was restored without the container its real collaborators. */
    fun attachDependencies(
        trackStore: RunTrackStore,
        sensorRecorder: RunSensorRecorder,
        uploadSink: RunUploadSink,
    ) {
        this.trackStore = trackStore
        this.sensorRecorder = sensorRecorder
        this.uploadSink = uploadSink
    }

    /**
     * Bring the foreground service back for a run restored from disk.
     *
     * Called from the activity (a foreground context, which is what Android 14+ requires), never
     * from application start: it is a no-op unless a live run was actually restored and no service
     * is already hosting it.
     */
    fun ensureServiceForRestoredRun() {
        if (!machine.state.live || host != null) return
        val result = runCatching { serviceControl.ensureStarted() }
        result.exceptionOrNull()?.let { error ->
            _events.tryEmit(
                RunSessionEvent.ServiceUnavailable(error.message ?: "无法启动前台服务"),
            )
        }
    }

    private fun startLocation() {
        provider.start()
    }

    private fun bridgeTo(target: DefaultLocationProvider) {
        bridgeJob?.cancel()
        bridgeJob = scope.launch {
            target.state.collect { locationState -> onLocationState(locationState) }
        }
    }

    private fun onLocationState(locationState: LocationState) {
        val running = machine.state.status == RunSessionStatus.RUNNING
        if (locationState is LocationState.Active) {
            locationWasActive = true
            locationLossNotified = false
            if (running) handleFix(locationState.fix)
            return
        }
        if (locationWasActive && running && !locationLossNotified) {
            locationLossNotified = true
            machine.clearAccuracy()
            publish(machine.state, persist = true)
            _events.tryEmit(RunSessionEvent.LocationLost(locationState))
        }
        locationWasActive = false
    }

    private fun handleFix(fix: LocationFix) {
        val outcome = machine.ingest(fix, clock()) ?: return
        outcome.newlyPassed.forEach { passed ->
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                NOTE_TAG,
                "过点 ${machine.state.checkpointsPassed}/${machine.state.checkpointsTotal} ${passed.name}",
            )
            _events.tryEmit(RunSessionEvent.CheckpointPassed(passed.name))
        }
        if (!outcome.appended && outcome.rejection == SampleRejection.LOW_ACCURACY) {
            _events.tryEmit(RunSessionEvent.LowAccuracy)
        }
        publish(machine.state, persist = true)
    }

    // ---- ticker / persistence --------------------------------------------

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                delay(tickIntervalMillis)
                if (machine.state.status != RunSessionStatus.RUNNING) break
                machine.tick(clock())
                publish(machine.state, persist = true)
            }
        }
    }

    private fun publish(next: RunSessionState, persist: Boolean) {
        _state.value = next
        if (persist) {
            val now = clock()
            val due = now - lastPersistAt >= persistIntervalMillis ||
                next.status != RunSessionStatus.RUNNING
            if (due) {
                lastPersistAt = now
                // A failed write must not take the run down; the next one retries.
                runCatching { stateStore.save(next.copy(savedAtElapsedMillis = now)) }
            }
        }
        host?.onSessionState(next)
    }

    private fun restoreStoredSession() {
        val stored = runCatching { stateStore.load() }.getOrNull() ?: return
        if (!stored.live) {
            stateStore.clear()
            return
        }
        machine.restore(stored, clock())
        lastPersistAt = Long.MIN_VALUE / 2
        _state.value = machine.state
        if (machine.state.status == RunSessionStatus.RUNNING) {
            runCatching { sensorRecorder.start(machine.state.startedAtEpochMillis) }
            startTicker()
            startLocation()
        }
    }

    // ---- service ----------------------------------------------------------

    fun bindHost(newHost: RunSessionHost) {
        host = newHost
    }

    fun unbindHost(oldHost: RunSessionHost) {
        if (host === oldHost) host = null
    }

    /** The service is now in the foreground; the screen can report that backgrounding is safe. */
    fun markServiceActive(active: Boolean) {
        if (machine.state.serviceActive == active) return
        publish(machine.state.copy(serviceActive = active), persist = false)
    }

    // ---- record -----------------------------------------------------------

    private fun buildSavedRun(final: RunSessionState): SavedRun {
        val summary = runCatching { sensorRecorder.stop() }.getOrDefault(RunSensorSummary.NONE)
        val passedById = final.checkpoints.associate { it.id to it.passed }
        return SavedRun(
            id = idFactory(),
            startedAt = localDateTime(final.startedAtEpochMillis),
            endedAt = nowDateTime(),
            durationMillis = final.accumulatedMillis,
            distanceMeters = final.distanceMeters.roundToInt(),
            checkpointsPassed = final.checkpointsPassed,
            checkpointsTotal = final.checkpointsTotal,
            coachName = final.launch.teacherName,
            zoneName = final.launch.zoneName,
            samples = final.samples.toList(),
            unid = final.launch.unid,
            fivePoints = final.launch.checkpoints.mapIndexed { index, checkpoint ->
                RunFivePoint(
                    id = checkpoint.id,
                    name = checkpoint.name,
                    gcj02 = checkpoint.gcj02,
                    isFixed = checkpoint.isFixed,
                    passed = passedById[checkpoint.id] == true,
                    position = index + 1,
                )
            },
            geoFencesJson = final.launch.geoFencesJson,
            runAreaId = final.launch.runAreaId,
            freedomElectronicFence = final.launch.freedomElectronicFence,
        ).withSensors(summary)
    }

    private companion object {
        /** Tag for the curated ring; distinct from `CampusRun` so the summary can be filtered. */
        const val NOTE_TAG = "RunSession"
    }

    private fun localDateTime(epochMillis: Long): LocalDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()

    private fun epochMillisOf(dateTime: LocalDateTime): Long =
        dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
