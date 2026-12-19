package gh.shizkmoon.yawworld.data.run.session

import android.os.SystemClock
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.location.LocationFix
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorSummary
import gh.shizkmoon.yawworld.data.run.track.CHECKPOINT_RADIUS_METERS
import gh.shizkmoon.yawworld.data.run.track.CheckpointTracker
import gh.shizkmoon.yawworld.data.run.track.RunTrackStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.upload.RunCompletion
import gh.shizkmoon.yawworld.data.run.upload.RunFivePoint
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
 *
 * **终点跑（`policy == 2`，官方 `RunEndPImpl`）没有跑动中的过点事件。** `RunEndPImpl` 不重写
 * `updateLocation`，所以基类 `BaseRunPImpl.updateLocation` 里那条 25 m 过点判定（随机跑/顺序跑
 * 的规则）对终点跑不生效；它只在收尾那一刻判一次「人还在不在终点」：
 * `RunEndPImpl.java:75-90` 在 `mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime` 时把
 * `mFivePoints.get(0)` 置 `isPass = true`，而 `mIsAroundEnd` 来自 `isAroundEnd()`
 * （`RunEndPImpl.java:219-235`，只看第 0 个点、量 `RunLocationService.OooOO0(gLat, gLon)`）=
 * `core/sport/OooOO0.java:13-14` 的 `<= 25.0d`。所以终点跑的 `passed` 集合只能由 [finish] 决定，
 * 跑动中经过任何点都不许置 passed。
 */
class RunSessionController(
    private var trackStore: RunTrackStore,
    private val stateStore: RunSessionStateStore,
    provider: DefaultLocationProvider,
    private var sensorRecorder: RunSensorRecorder = RunSensorRecorder.NONE,
    private var uploadSink: RunUploadSink = RunUploadSink.NONE,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowDateTime: () -> LocalDateTime = { LocalDateTime.now() },
    /**
     * 服务器钟（官方 `ServerDate`）。起跑的 `startTime` 从它取；没同步过时它退回手机墙钟。
     * 进程内一个实例即可，与官方 `ServerDate.OooO00o` 单例对应。
     */
    private val serverClock: ServerClock = ServerClock(),
    /**
     * 一次 `gmttime` 校正（官方 `ServerDate.OooO00o()` 与开跑后的 `requestStartTime()`）。
     * `null` = 没拿到（网络失败/未登录），此时继续用手机钟起跑，绝不因此拒绝上传。
     */
    private var serverTimeSource: suspend () -> Long? = { null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val serviceControl: RunSessionServiceControl = RunSessionServiceControl.NONE,
    /** `selectedUnid`: the campus the run belongs to. -1 when the account does not say. */
    private val unidProvider: () -> Int = { -1 },
    /**
     * The uid the run is made under, stamped onto the record at finish time (`SavedRun.ownerUid`).
     * -1 when there is no session — such a row falls back to the retry-time session, the same way
     * rows written before the field did.
     */
    private val ownerUidProvider: () -> Int = { -1 },
    private val tickIntervalMillis: Long = 1_000L,
    private val persistIntervalMillis: Long = 5_000L,
    private val idFactory: () -> String = { "local-${System.currentTimeMillis()}" },
    private val checkpointRadiusMeters: Double = CHECKPOINT_RADIUS_METERS,
    /**
     * 判定层：默认是 Rust 引擎（`yaw-world-core/protocol/src/collect/mod.rs`）。JVM 单测注入脚本化实现，因为
     * `System.loadLibrary` 在测试 JVM 上不成立，而判定本身的正确性钉在
     * `yaw-world-core/protocol/src/collect/` 的单测里。
     */
    private val engine: RunCollectorEngine = NativeRunCollector,
) {
    /**
     * 发布中的这一跑。
     *
     * 引擎持有跑步钟、轨迹和 10 秒行；这个类只持有引擎不管的东西：启动事实（`launch`）、
     * 打卡点、服务器钟校准、谁在托管这一跑。两边的交界就是 [RunSessionState]：引擎答一份快照，
     * 控制器把它合并进来再发布/落盘。
     */
    private var run: RunSessionState = RunSessionState.IDLE

    private var tracker = CheckpointTracker(emptyList(), checkpointRadiusMeters, false)

    private val _state = MutableStateFlow(RunSessionState.IDLE)
    val state: StateFlow<RunSessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RunSessionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<RunSessionEvent> = _events.asSharedFlow()

    private var provider: DefaultLocationProvider = provider
    private var bridgeJob: Job? = null
    private var tickerJob: Job? = null

    /** 本场开跑后的 `gmttime` 校正；`finish()` 会取消它，迟到的结果不许改已收尾的记录。 */
    private var startTimeJob: Job? = null
    private var host: RunSessionHost? = null
    private var lastPersistAt = Long.MIN_VALUE / 2
    private var locationWasActive = false
    private var locationLossNotified = false

    /** 最近一次收到定位的时刻（[clock] 轴）；null = 这一跑还没收到过 fix。冻结检测的输入。 */
    private var lastFixAtMillis: Long? = null

    /** 屏幕是否息屏。引擎那一列 `rowState` 只进不退，冻结检测要的是当下的亮灭。 */
    private var screenOff = false

    /** 连续第几拍「息屏且 30 秒没有新定位」。来新 fix、亮屏或不再 RUNNING 都归零。 */
    private var fixStallTicks = 0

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
        if (run.live) return false
        // The foreground-service rule this task exists for: no location grant, no service.
        // (The screen checks first and shows the gate card; this is the last line of defence for
        // any other caller.)
        if (!provider.hasPermission()) {
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "起跑被拒：没有定位权限")
            _events.tryEmit(RunSessionEvent.PermissionMissing)
            return false
        }
        val resolved = launch.copy(unid = launch.unid.takeIf { it >= 0 } ?: unidProvider())
        // 开跑时刻 = `ServerDate.OooO0o()`：同步过就是服务器钟，没同步过就是手机墙钟。官方在
        // `OooOo.java:412-418` 用它同时写 `timestamp`（每行 `flag` 的基准）与 `createTime`。
        val startElapsed = clock()
        val requestedStartWall = serverClock.now()
        // 判定在 Rust：`.so` 装不上或没给出状态就不起跑，不留一个只有 Kotlin 半边状态的话事人。
        var engineError: String? = null
        val snapshot = runCatching {
            engine.begin(
                CollectorJson.begin(
                    nowElapsedMillis = startElapsed,
                    nowWallMillis = requestedStartWall,
                    timeInterval = resolved.timeInterval,
                    fence = CollectorJson.fenceRing(resolved.geoFencesJson),
                ),
            )
        }.fold(
            onSuccess = { CollectorJson.snapshot(it) },
            onFailure = { error ->
                engineError = error.describe()
                null
            },
        )
        if (snapshot == null) {
            val reason = engineError ?: "判定引擎没有回应起跑"
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_ERROR, NOTE_TAG, "起跑被拒：$reason")
            _events.tryEmit(RunSessionEvent.EngineUnavailable(reason))
            return false
        }
        tracker = CheckpointTracker(resolved.checkpoints, checkpointRadiusMeters, resolved.sequential)
        run = RunSessionState(
            status = snapshot.status,
            startedAtEpochMillis = requestedStartWall,
            accumulatedMillis = snapshot.accumulatedMillis,
            runningSinceMillis = startElapsed,
            savedAtElapsedMillis = startElapsed,
            elapsedMillis = snapshot.elapsedMillis,
            distanceMeters = snapshot.distanceMeters,
            rowState = snapshot.rowState,
            checkpoints = tracker.all,
            sequential = resolved.sequential,
            launch = resolved,
        )
        lastPersistAt = Long.MIN_VALUE / 2
        locationWasActive = false
        locationLossNotified = false
        lastFixAtMillis = null
        fixStallTicks = 0
        runCatching { sensorRecorder.start(run.startedAtEpochMillis) }
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "起跑 过点=${run.checkpointsTotal} 点标=${resolved.checkpoints.size} unid=${resolved.unid}",
        )
        publish(run, persist = true)
        startTicker()
        startLocation()
        requestStartTime(startElapsed)
        val serviceStart = runCatching { serviceControl.ensureStarted() }
        if (serviceStart.isFailure) {
            val reason = serviceStart.exceptionOrNull()?.message ?: "无法启动前台服务"
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "前台服务启动失败：$reason")
            publish(run.copy(serviceActive = false), persist = true)
            _events.tryEmit(RunSessionEvent.ServiceUnavailable(reason))
        }
        return true
    }

    /**
     * 官方 `requestStartTime()`：倒计时结束后异步要一次 `gmttime`，成功就 `setCreateTime(j)`
     * （`OutdoorRunViewModel$OooO00o.onSuccess` → `OooOo.Oooo0o(long)`）。
     *
     * 不阻塞起跑：调用方已经用当时的 [ServerClock] 值起了跑，这里只是把同一时刻换成服务器口径。
     * 失败/超时静默——官方 `onError` 也是空方法，没校准的 `createTime` 就是起跑时手机钟。
     *
     * [startElapsed] 是起跑时的 `elapsedRealtime`，用来把「起跑那一刻」重新投影到新的钟上：
     * `ServerClock.sync` 换了锚点后，`now()` 与起跑之间的单调差不变，所以
     * `syncedNow - (clock() - startElapsed)` 恰好是起跑瞬间的服务器时间。
     *
     * 只有当这一跑还没被 `finish()`/`abandon()` 收尾时才允许改；改完立刻落盘，进程重建也留得住。
     */
    private fun requestStartTime(startElapsed: Long) {
        // 上一场的迟到回调必须作废，否则会把上一场的时间写进这一场。
        startTimeJob?.cancel()
        // `Main.immediate` 上的 `launch` 会**同步**跑到第一个挂起点。若起跑本来就在主线程，
        // 用 `scope.launch { … }` 在这里直接请求 `gmttime`，网络快时 `gmttime` 在 `start()`
        // 返回之前就回来了，校准就变成同步的；测试里 `runTest` 的虚拟调度器更会直接
        // `advanceUntilIdle` 把 ticker 一起跑起来。官方是异步的，所以这里显式 `start = LAZY`
        // 并 `start()`：请求在 `start()` 返回之后才发出，不阻塞起跑。
        startTimeJob = scope.launch(start = CoroutineStart.LAZY) {
            val serverMillis = runCatching { serverTimeSource() }.getOrNull() ?: return@launch
            serverClock.sync(serverMillis)
            val calibrated = serverClock.now() - (clock() - startElapsed).coerceAtLeast(0L)
            val current = run
            // 只在这一次 `start()` 的会话上生效：被 `finish()`/`abandon()` 收尾后状态已不是 live，
            // 迟到的回调不能把开跑时刻改回来。
            if (!current.live) return@launch
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                NOTE_TAG,
                "开跑时刻已按服务器钟校准 Δ=${calibrated - current.startedAtEpochMillis}ms",
            )
            val next = current.copy(calibratedStartMillis = calibrated)
            run = next
            _state.value = next
            // 落盘不经过 `publish` 的节流：`publish` 会给非 RUNNING 的会话直接写一次，而这里
            // 状态仍是 RUNNING，靠 `lastPersistAt` 判会拖到下一次 tick。校准值必须立刻上盘。
            runCatching { stateStore.save(next.copy(savedAtElapsedMillis = clock())) }
            host?.onSessionState(next)
        }.also { it.start() }
    }

    fun pause(): Boolean {
        if (run.status != RunSessionStatus.RUNNING) return false
        if (clockCommand(engine::pause, clock(), runningSinceMillis = 0L) == null) {
            // 引擎没答：钟必须合法地停下（后台服务已经不在，继续“跑”就是假数），
            // 所以冻结在最后一次已知的跑步钟上，并把失败记成错误。
            run = run.copy(status = RunSessionStatus.PAUSED, runningSinceMillis = 0L)
        }
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "暂停 ${run.distanceMeters.roundToInt()}m 采样=${run.samples.size}",
        )
        publish(run, persist = true)
        return true
    }

    fun resume(): Boolean {
        if (run.status != RunSessionStatus.PAUSED) return false
        val now = clock()
        if (clockCommand(engine::resume, now, runningSinceMillis = now) == null) {
            run = run.copy(status = RunSessionStatus.RUNNING, runningSinceMillis = now)
        }
        // 恢复出来的 PAUSED 会话从没 start 过采集器（[restoreStoredSession] 只为 RUNNING 起），
        // 续跑补一次，否则这一跑的步数恒为 0。
        if (!sensorRecorder.isActive) {
            runCatching { sensorRecorder.start(run.startedAtEpochMillis) }
        }
        // 暂停不撤传感器，三路累计值一直在涨；把这段攒下的增量丢掉，续跑第一拍才不漏那 8 步。
        runCatching { sensorRecorder.discardPendingSteps() }
        // 10 秒窗口不在「继续」这一刻结算：引擎只在自己的 `tick` 里结窗口，而跑步钟在暂停
        // 期间不动，恢复后的第一拍会给出与旧 Kotlin 采样器同样的那一行。
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "继续 ${run.distanceMeters.roundToInt()}m 采样=${run.samples.size}",
        )
        publish(run, persist = true)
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
        val current = run
        if (!current.live) {
            return RunSessionFinish(current.status, run = null, error = null)
        }
        // 收尾是把钟停在一个确定的数上；引擎没答时宁可停在最后一次已知值，也不能把跑者
        // 按下的「结束」变成「丢弃」。
        if (clockCommand(engine::finish, clock(), runningSinceMillis = 0L) == null) {
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_ERROR,
                NOTE_TAG,
                "判定引擎没有回应收尾，记录按最后一次已知状态落库",
            )
            run = current.copy(status = RunSessionStatus.FINISHED, runningSinceMillis = 0L)
        }
        val final = run.copy(lastAccuracyMeters = null)
        tickerJob?.cancel()
        tickerJob = null
        // 结束之后迟到的 `gmttime` 不能再改这一跑的 startTime；`stopTime` 已在此刻定下。
        startTimeJob?.cancel()
        startTimeJob = null
        provider.stop()

        // 终点跑（`policy == 2`）的打卡只在这里判一次，代替跑动中的累计：官方
        // `RunEndPImpl.finishSport`（`RunEndPImpl.java:75-90`）在收尾时按
        // `mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime` 给第 0 个点置
        // `isPass = true`，其它点不动；`isAroundEnd()`（`:219-235`）量的是最后一帧到
        // `mFivePoints.get(0)` 的距离，闸门是 `core/sport/OooOO0.java:13-14` 的 `<= 25.0d`。
        // 落盘前的状态因此要换成「收尾判定的 passed 集合」，记录与上传都从这里取数。
        val judged = applyDestinationCheckin(final)
        val run = buildSavedRun(judged)
        val error = runCatching { trackStore.append(run) }.exceptionOrNull()
            ?.let { it.message ?: "记录保存失败" }
        if (error == null) {
            // The record's fate is the one thing every field report asks: saved where, sent when.
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                NOTE_TAG,
                "结束并保存 ${run.distanceMeters}m 采样=${run.samples.size} 过点=${run.checkpointsPassed}/${run.checkpointsTotal} " +
                    "完赛=${run.complete}/${run.unCompleteReason} id=${run.id.take(24)}",
            )
            // `OutdoorRunViewModel.finishRun` gives up before building any packet when the run is
            // ≤30 s or <100 m. Sending one anyway is what put a 289 m field run in front of a
            // server that answered -10000; the record is still stored and retryable by hand.
            if (RunCompletion.isUploadable(run.durationMillis / 1000, run.distanceMeters.toDouble())) {
                val queued = runCatching { uploadSink.enqueue(run, judged.launch) }
                if (queued.isFailure) {
                    val reason = queued.exceptionOrNull()?.message ?: "未知原因"
                    DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, "上传入队失败：$reason")
                }
            } else {
                DiagnosticsStore.append(
                    DiagnosticsStore.LEVEL_INFO,
                    NOTE_TAG,
                    "太短不上传 ${run.durationMillis / 1000}s ${run.distanceMeters}m（官方界值 30s/100m）",
                )
            }
        } else {
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_ERROR, NOTE_TAG, "保存记录失败：$error")
        }
        stateStore.clear()
        // 发出去的状态带收尾判定后的点数，屏幕最后那一屏的「通过 x/y」才不会和落盘记录打架。
        publish(judged, persist = false)
        serviceControl.stop()
        host?.onSessionFinished()
        return RunSessionFinish(RunSessionStatus.FINISHED, run = run, error = error)
    }

    /** Throw a paused run away without writing anything. RUNNING is refused, like the screen. */
    fun abandon(): Boolean {
        if (run.status != RunSessionStatus.PAUSED) return false
        dropSession("放弃本次")
        return true
    }

    /**
     * Drop a live run without writing a record (2026-12-20 用户口径：退出登录或账号切换时丢弃
     * 进行中会话). Unlike [abandon] this accepts RUNNING too, because the account the record would
     * belong to is going away. Saved records in [trackStore] are untouched.
     */
    fun discard(): Boolean {
        if (!run.live) return false
        dropSession("登出丢弃")
        return true
    }

    private fun dropSession(reason: String) {
        tickerJob?.cancel()
        tickerJob = null
        startTimeJob?.cancel()
        startTimeJob = null
        provider.stop()
        runCatching { sensorRecorder.stop() }
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            NOTE_TAG,
            "$reason ${run.distanceMeters.roundToInt()}m 采样=${run.samples.size}",
        )
        // 引擎没有“丢弃”入口：收尾到 FINISHED 只是让它不再持有一个可写的活会话，答案被丢掉；
        // 卡盘那一行由 [stateStore.clear] 负责，记录仓库一行不写。
        clockCommand(engine::finish, clock(), runningSinceMillis = 0L)
        run = RunSessionState.IDLE
        tracker = CheckpointTracker(emptyList(), checkpointRadiusMeters, false)
        stateStore.clear()
        publish(run, persist = false)
        serviceControl.stop()
        host?.onSessionFinished()
    }

    /** Clear a finished session. The saved record is untouched. */
    fun reset(): Boolean {
        if (run.status != RunSessionStatus.FINISHED) return false
        run = RunSessionState.IDLE
        tracker = CheckpointTracker(emptyList(), checkpointRadiusMeters, false)
        publish(run, persist = false)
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
        if (run.status != RunSessionStatus.RUNNING) return false
        pauseForLostService("前台服务被系统终止，跑步自动暂停")
        _events.tryEmit(RunSessionEvent.ServiceStopped)
        return true
    }

    /**
     * 服务不在以后这一跑没法诚实地继续：没有前台服务就没有合法的后台定位，钟接着走只会记下一段
     * 必然被服务端退回的空轨迹。冻结跑步钟、停订阅、立刻落盘。
     *
     * [reason] 只进诊断环（为什么停）；跑者看到的那句话由调用方按自己的事件发。
     */
    private fun pauseForLostService(reason: String) {
        if (clockCommand(engine::pause, clock(), runningSinceMillis = 0L) == null) {
            run = run.copy(status = RunSessionStatus.PAUSED, runningSinceMillis = 0L)
        }
        tickerJob?.cancel()
        tickerJob = null
        provider.stop()
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, NOTE_TAG, reason)
        publish(run, persist = true)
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
        val running = run.status == RunSessionStatus.RUNNING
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
        /** `gmttime` 来源；null 保持原值（测试不传）。 */
        serverTimeSource: (suspend () -> Long?)? = null,
    ) {
        this.trackStore = trackStore
        this.sensorRecorder = sensorRecorder
        this.uploadSink = uploadSink
        if (serverTimeSource != null) this.serverTimeSource = serverTimeSource
    }

    /**
     * Bring the foreground service back for a run restored from disk.
     *
     * Called from the activity (a foreground context, which is what Android 14+ requires), never
     * from application start: it is a no-op unless a live run was actually restored and no service
     * is already hosting it.
     */
    fun ensureServiceForRestoredRun() {
        if (!run.live || host != null) return
        val error = runCatching { serviceControl.ensureStarted() }.exceptionOrNull() ?: return
        val reason = error.message ?: "无法启动前台服务"
        // 起跑那一次失败（[start]）仍只发事件：那时屏幕就在跑者面前，记录还能在前台继续。恢复出来的
        // 会话不一样——它一睁眼就落在「没有服务」里，接着计时就是记一段没有轨迹的时间，所以走
        // [onServiceDestroyed] 的诚实暂停。事件用 ServiceStopped：`ServiceUnavailable` 的文案说
        // 「切到后台可能停止记录」，而这里已经停了。
        if (run.status != RunSessionStatus.RUNNING) {
            _events.tryEmit(RunSessionEvent.ServiceUnavailable(reason))
            return
        }
        pauseForLostService("会话恢复后前台服务没能起来，跑步自动暂停：$reason")
        _events.tryEmit(RunSessionEvent.ServiceStopped)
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
        val running = run.status == RunSessionStatus.RUNNING
        if (locationState is LocationState.Active) {
            locationWasActive = true
            locationLossNotified = false
            if (running) handleFix(locationState.fix)
            return
        }
        if (locationWasActive && running && !locationLossNotified) {
            locationLossNotified = true
            run = run.copy(lastAccuracyMeters = null)
            publish(run, persist = true)
            _events.tryEmit(RunSessionEvent.LocationLost(locationState))
        }
        locationWasActive = false
    }

    private fun handleFix(fix: LocationFix) {
        // 收到了定位就算天线活着：冻结检测只问有没有点进来，与收点判定（可能仍然拒收）无关。
        lastFixAtMillis = clock()
        fixStallTicks = 0
        val answer = runCatching { engine.fix(CollectorJson.fix(clock(), fix)) }
            .onFailure { noteEngineFailure(it) }
            .getOrNull()
            ?.let { CollectorJson.fixAnswer(it, fix) }
            ?: return
        // 过点是控制器自己的判定（引擎不管打卡点），顺序仍与旧状态机一致：先问引擎，再刷 tracker。
        val newlyPassed = tracker.update(fix.gcj02)
        run = merged(
            answer.snapshot,
            samples = answer.row?.let { run.samples + it } ?: run.samples,
            runningSinceMillis = run.runningSinceMillis,
        ).copy(
            checkpoints = tracker.all,
            lastAccuracyMeters = fix.accuracyMeters.takeIf { it.isFinite() },
            lastFixMock = fix.isMock,
            usedMockFix = run.usedMockFix || fix.isMock,
        )
        newlyPassed.forEach { passed ->
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                NOTE_TAG,
                "过点 ${run.checkpointsPassed}/${run.checkpointsTotal} ${passed.name}",
            )
            _events.tryEmit(RunSessionEvent.CheckpointPassed(passed.name))
        }
        // 收点判定是官方的打分制，「被拒」没有单一原因（星数、精度、速度、非 GPS 都算），
        // 所以事件名与文案都不能再说「精度不足」。时机不变：仍然只在被拒时发一次。
        if (!answer.appended && answer.rejection == REJECTION_SIGNAL) {
            _events.tryEmit(RunSessionEvent.WeakSignal)
        }
        publish(run, persist = true)
    }

    /**
     * 屏幕亮/灭广播（适配层转进来）。行里的 `rowState` 只进不退：1 亮屏 / 2 息屏 / 3 息屏超过 60 秒。
     *
     * 立刻落盘：列是会话状态的一部分，而最后一行可能比最后一次广播更早，不落盘就会在进程重建时
     * 退回 1。
     */
    fun onScreenState(screenOff: Boolean) {
        this.screenOff = screenOff
        // 传感器那边拿它调采样率：息屏后步数计数器会被系统压到更低甚至停发。没在跑也要转：
        // 采集器把这个状态留到下一次 `start`，这样「先补屏幕状态、后起跑」那条路上，计数器第一次
        // 注册就用对速率（那时屏幕一直灭着，不会再有下一次广播把它纠正过来）。
        runCatching { sensorRecorder.onScreenState(screenOff) }
        if (!run.live) return
        val answer = runCatching { engine.screenState(CollectorJson.screen(screenOff, wallClockNow())) }
            .onFailure { noteEngineFailure(it) }
            .getOrNull()
            ?: return
        val snapshot = CollectorJson.snapshot(answer) ?: return
        run = merged(snapshot, runningSinceMillis = run.runningSinceMillis)
        publish(run, persist = true)
    }

    // ---- ticker / persistence --------------------------------------------

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                delay(tickIntervalMillis)
                if (run.status != RunSessionStatus.RUNNING) break
                tick(clock())
                publish(run, persist = true)
            }
        }
    }

    /**
     * 跑步计时的一拍：推进跑步钟，并在满 10 个跑步秒时结一个窗口。
     *
     * 窗口逻辑（边界、差值、`queueNum`、一次跳多个边界只结一行）全在引擎里
     * （`yaw-world-core/protocol/src/collect/sampler.rs`）；控制器只把这一拍的累计步数递进去、把结出来的行接上。
     * 计时轴是 [RunSessionState.elapsedMillis]（暂停不推进的跑步钟），不是墙钟。
     */
    private fun tick(nowElapsedMillis: Long) {
        val answer = runCatching {
            engine.tick(
                CollectorJson.tick(
                    nowElapsedMillis = nowElapsedMillis,
                    nowWallMillis = wallClockNow(),
                    stepsSoFar = sensorRecorder.currentSteps,
                    timeInterval = run.launch.timeInterval,
                ),
            )
        }.onFailure { noteEngineFailure(it) }.getOrNull()
            ?.let { CollectorJson.tickAnswer(it) }
            ?: return
        val window = answer.row
        run = merged(
            answer.snapshot,
            steps = window?.steps?.let { run.stepsPerTenSec + it } ?: run.stepsPerTenSec,
            speeds = window?.speeds?.let { run.speedPerTenSec + it } ?: run.speedPerTenSec,
        )
        detectFixStall(nowElapsedMillis)
    }

    /**
     * 冻结检测（对应官方 `FreezeDetectionPlugin`）：息屏且距上一帧定位超过 30 秒时每秒记一次，第 3 次
     * 仍如此就提示跑者看一眼手机。
     *
     * 只数连续的拍子：亮屏、来一帧新定位、或者这一跑不再 RUNNING，计数都归零。提示只发一次，计数停在
     * 3——每秒一条会盖掉屏幕上真正要紧的那句话。还没收到过任何定位时不计：那会儿连「上次定位」都
     * 没有，等待定位是正常状态，`LocationLost` 有它自己的说法。
     */
    private fun detectFixStall(nowElapsedMillis: Long) {
        val last = lastFixAtMillis
        if (last == null || run.status != RunSessionStatus.RUNNING || !screenOff ||
            nowElapsedMillis - last < FIX_STALL_MILLIS
        ) {
            fixStallTicks = 0
            return
        }
        if (fixStallTicks >= FIX_STALL_NOTICE_TICKS) return
        fixStallTicks++
        if (fixStallTicks < FIX_STALL_NOTICE_TICKS) return
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_WARN,
            NOTE_TAG,
            "息屏 ${(nowElapsedMillis - last) / 1000} 秒没有新定位，提示跑者检查手机",
        )
        _events.tryEmit(FixStalled)
    }

    private fun wallClockNow(): Long = epochMillisOf(nowDateTime())

    /**
     * 引擎快照是跑步时间轴、轨迹与 10 秒行的唯一来源；其余字段（启动事实、打卡点、校准值、服务
     * 标记）是控制器自己的，合并时原样保留。
     *
     * [base] 默认是当前发布的会话；恢复时传磁盘上的那一份，因为此时引擎答的快照要以它为基础套。
     */
    private fun merged(
        snapshot: CollectorSnapshot,
        base: RunSessionState = run,
        samples: List<TrackSample> = base.samples,
        steps: List<StepsPerTenSec> = base.stepsPerTenSec,
        speeds: List<SpeedPerTenSec> = base.speedPerTenSec,
        runningSinceMillis: Long = base.runningSinceMillis,
    ): RunSessionState = base.copy(
        status = snapshot.status,
        elapsedMillis = snapshot.elapsedMillis,
        accumulatedMillis = snapshot.accumulatedMillis,
        distanceMeters = snapshot.distanceMeters,
        rowState = snapshot.rowState,
        samples = samples,
        stepsPerTenSec = steps,
        speedPerTenSec = speeds,
        runningSinceMillis = runningSinceMillis,
    )

    /** 时钟类入口（pause / resume / finish）：引擎答一份快照，[run] 跟着它走。 */
    private fun clockCommand(
        command: (String) -> String,
        nowElapsedMillis: Long,
        runningSinceMillis: Long,
    ): CollectorSnapshot? {
        val answer = runCatching { command(CollectorJson.now(nowElapsedMillis)) }
            .onFailure { noteEngineFailure(it) }
            .getOrNull()
            ?: return null
        val snapshot = CollectorJson.snapshot(answer) ?: return null
        run = merged(snapshot, runningSinceMillis = runningSinceMillis)
        return snapshot
    }

    private fun noteEngineFailure(error: Throwable) {
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_ERROR, NOTE_TAG, "判定引擎调用失败：${error.describe()}")
    }

    private fun Throwable.describe(): String = message ?: javaClass.simpleName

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
        val now = clock()
        val snapshot = runCatching { engine.restore(CollectorJson.restore(stored, now, wallClockNow())) }
            .onFailure { noteEngineFailure(it) }
            .getOrNull()
            ?.let { CollectorJson.snapshot(it) }
        if (snapshot == null) {
            // 引擎没答就不能假装接着跑：会话语义在引擎里，Kotlin 这边没有另一半可以独自维持。
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_ERROR, NOTE_TAG, "恢复失败：判定引擎没有回状态，会话已丢弃")
            stateStore.clear()
            return
        }
        // 打卡点由控制器重建：跑动中过点的判定不在引擎里，恢复时按存下的行重放一遍 tracker，
        // 与官方「重放接受过的点」同形（`CheckpointTracker` 自带距离与顺序规则）。
        tracker = CheckpointTracker(stored.launch.checkpoints, checkpointRadiusMeters, stored.launch.sequential)
        stored.samples.forEach { tracker.update(it.point) }
        run = merged(
            snapshot,
            base = stored,
            runningSinceMillis = if (snapshot.status == RunSessionStatus.RUNNING) now else 0L,
        ).copy(savedAtElapsedMillis = now, checkpoints = tracker.all)
        lastPersistAt = Long.MIN_VALUE / 2
        _state.value = run
        if (run.status == RunSessionStatus.RUNNING) {
            runCatching { sensorRecorder.start(run.startedAtEpochMillis) }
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
        if (run.serviceActive == active) return
        run = run.copy(serviceActive = active)
        publish(run, persist = false)
    }

    // ---- record -----------------------------------------------------------

    /**
     * 终点跑（`policy == 2`）的收尾打卡：把「人还在不在终点」这一判定的结果写进
     * `state.checkpoints` 的 `passed`。
     *
     * 官方只有这一个写点（`RunEndPImpl.java:75-90`）：三条件成立才 `mFivePoints.get(0)
     * .setIsPass(true)`，且只写第 0 个；没有成立就一个都不写（`setEndPointNonPass`
     * `:277-291` 只清第 0 个，但它在 dex 里没有调用者，所以不做「先置 true 再撤回」）。终点跑
     * 里 tracker 的实时过点没有来源：`RunEndPImpl` 不重写 `passPointAndBackType`，基类
     * `BaseRunPImpl.java:1988-1990` 直接 `return 0`；随机跑 `RunRandomPImpl.java:338-360` 的
     * 逐个点置 `isPass` 只属于随机跑。所以这里**整体覆盖**而非叠加：判定成立 → 只有第 0 个
     * true；不成立 → 全 false。
     *
     * 距离与半径的算式只有一处，在 [buildSavedRun] 的 `destinationDistanceMeters`：轨迹里最后
     * 一个被接受的采样量到 `launch.checkpoints[0]`，与 `isAroundEnd()` 量「最后一次定位到
     * `mFivePoints.get(0)`」同义；半径 `<= 25.0d` 来自 `core/sport/OooOO0.java:13-14`（与
     * `CHECKPOINT_RADIUS_METERS` 同值，收尾判定走 `RunCompletion` 的同一个常量）。
     *
     * 这里先判一次，是为了让 `finish()` 落盘前的 [RunSessionState] 和记录本身同源。
     *
     * `policy != 2` 的路径原样返回，跑动中积累的 `passed` 不动。
     */
    private fun applyDestinationCheckin(final: RunSessionState): RunSessionState {
        if (final.launch.policy != RunCompletion.POLICY_DESTINATION) return final
        val finishPassed = RunCompletion.outcomeOf(
            durationSeconds = final.accumulatedMillis / 1000,
            distanceMeters = final.distanceMeters,
            selDistanceMeters = final.launch.selDistance,
            selRunTimeSeconds = final.launch.selMinRunTimeSeconds,
            // 终点分支不读 passed（见 `buildSavedRun` 里同一处说明）：判定的输入只剩时长、里程和
            // 终点距离三项。列表本身必须传，空列表 = 「没有终点」，`isAroundEnd()` 会一直是 false。
            checkpoints = final.launch.checkpoints.mapIndexed { index, checkpoint ->
                RunFivePoint(
                    id = checkpoint.id,
                    pointName = checkpoint.name,
                    gcj02 = checkpoint.gcj02,
                    isFixed = checkpoint.isFixed,
                    isPass = false,
                    position = index,
                )
            },
            policy = final.launch.policy,
            destinationDistanceMeters = destinationDistanceMeters(final),
        ).complete
        return final.copy(
            checkpoints = final.checkpoints.mapIndexed { index, checkpoint ->
                checkpoint.copy(passed = finishPassed && index == 0)
            },
        )
    }

    /**
     * 「结束时离终点多远」：轨迹里最后一个被接受的采样 → `launch.checkpoints[0]`。
     *
     * 官方 `isAroundEnd()` 量的是最后一次定位到 `mFivePoints.get(0)`（`RunEndPImpl.java:219-235`），
     * 距离式在 `core/sport/OooOO0.java:13-14`（`<= 25.0d`）。不用
     * `CheckpointState.distanceMeters`：tracker 只在收到 fix 时刷新它，结束时若没有新 fix
     * （比如正好在暂停），它可能停在更早的一帧。任一侧缺失 → NaN，判定侧当成「不在终点」。
     */
    private fun destinationDistanceMeters(state: RunSessionState): Double =
        state.samples.lastOrNull()?.point?.let { last ->
            state.launch.checkpoints.firstOrNull()?.let { finish ->
                GeoMath.distanceMeters(
                    last.asSystem(CoordinateSystem.GCJ02),
                    finish.gcj02.asSystem(CoordinateSystem.GCJ02),
                )
            }
        } ?: Double.NaN

    private fun buildSavedRun(final: RunSessionState): SavedRun {
        val summary = runCatching { sensorRecorder.stop() }.getOrDefault(RunSensorSummary.NONE)
        // `final.checkpoints[0]` 与 `launch.checkpoints[0]` 是同一个点：tracker 按
        // `launch.checkpoints` 的顺序建列表（`CheckpointTracker` 的 `checkpoints.mapIndexed`），
        // 官方 `mFivePoints.get(0)` 也是同一个顺序。所以按下标取，不按 id 关联。
        val fivePoints = final.launch.checkpoints.mapIndexed { index, checkpoint ->
            RunFivePoint(
                id = checkpoint.id,
                pointName = checkpoint.name,
                gcj02 = checkpoint.gcj02,
                isFixed = checkpoint.isFixed,
                isPass = final.checkpoints.getOrNull(index)?.passed == true,
                // The official `FivePoint.position` is the index into its own `List<FivePoint>`,
                // not a 1-based ordinal. `RunSequencePImpl.passFivePoint(fivePoint.getPosition())`
                // is called with the entity's own field (RunSequencePImpl.java:206, caller :201-206)
                // and immediately does `this.mFivePoints.get(i)` (:172). It is also used as
                // `this.mPointSize = fivePoint.getPosition() + 1` (:50), which only yields the point
                // count for a 0-based value. A 1-based position would inflate `mPointSize` by one.
                // The entity's default 999 (FivePoint.java:46) is the "no fence" sentinel, so the
                // live range is 0..n-1.
                position = index,
            )
        }
        // 与 `applyDestinationCheckin` 用的是同一个算式（[destinationDistanceMeters]），终点取
        // `launch.checkpoints[0]`：那正是官方 `mFivePoints.get(0)` 与收尾判定用到的点。
        val destinationDistanceMeters = destinationDistanceMeters(final)
        // The verdict the server will read, computed where the run's own numbers are: the run
        // screen's clock excludes pauses, so this is `mTotalTime`, not the wall-clock gap.
        //
        // 顺序：官方先 `finishSport` 把终点补写成 `isPass = true`（`RunEndPImpl.java:75-90`），
        // 再 `getTipMsgAndSetStatus` 定 `mStatus`（`:160-162`），最后还是 `finishSport` 里的
        // `addEntity` / `saveSportRecord`（`:106-109`）才拿着补写后的点数去打包。所以「补写」的闸门不能是
        // `outcome.complete`——那正是补写之后才算出来的结果，会绕成自证。这里的 `policyVerdict`
        // 用**补写前**的点数，名对名地对应官方补写那一刻的 `mIsAroundEnd && mDisEnough &&
        // mTotalTime >= mSelMinRunTime`。
        //
        // 终点分支不读 `checkpoints.passed`（它只看时长/里程/终点距离），但会读列表是否为空：
        // 空表在 `RunCompletion.destinationOutcome` 里等于「这次跑没有终点」，永远判不成完赛。
        // 所以这里传全 false 的点表——集合本身不参与判定；顺序跑/随机跑的判定完全建立在
        // `passed` 上，仍拿真实点数。
        val policyVerdict = RunCompletion.outcomeOf(
            durationSeconds = final.accumulatedMillis / 1000,
            distanceMeters = final.distanceMeters,
            selDistanceMeters = final.launch.selDistance,
            selRunTimeSeconds = final.launch.selMinRunTimeSeconds,
            checkpoints = if (final.launch.policy == RunCompletion.POLICY_DESTINATION) {
                fivePoints.map { it.copy(isPass = false) }
            } else {
                fivePoints
            },
            // `policy` 决定官方用哪台状态机（0 随机 / 1 顺序 / 2 终点跑）。`sequential` 只是
            // `RunLaunch` 为收点逻辑存的旧字段，终点跑里它是 false，不能拿来猜判定分支。
            policy = final.launch.policy,
            destinationDistanceMeters = destinationDistanceMeters,
        )
        // 终点跑的 `passed` 集合只有这一种来源：收尾判定成立时第 0 个点 true、其余一律 false。
        //
        // 官方的依据是 `RunEndPImpl.finishSport`（`RunEndPImpl.java:75-90`）：三条件成立才
        // `mFivePoints.get(0).setIsPass(true)` + `saveOrUpdate`，**只动第 0 个**，其它点一个
        // 都不碰；而且 `RunEndPImpl` 没有重写 `passPointAndBackType`，基类实现是空的
        // （`BaseRunPImpl.java:1988-1990` `return 0`）——随机跑（`RunRandomPImpl.java:338-360`）
        // 与顺序跑（`RunSequencePImpl.java:196-215`）的跑动中过点不适用于终点跑。所以终点跑
        // 跑动中经过任何点都不会、也不该给它们置 passed。半径取自 `isAroundEnd()`
        // （`RunEndPImpl.java:219-235`）→ `core/sport/OooOO0.java:13-14` 的 `<= 25.0d`，换算在
        // `destinationDistanceMeters`（与 `RunCompletion` 用同一个常量）。
        val reportedFivePoints = if (final.launch.policy == RunCompletion.POLICY_DESTINATION) {
            val finishPassed = policyVerdict.complete
            fivePoints.mapIndexed { index, point -> point.copy(isPass = finishPassed && index == 0) }
        } else {
            fivePoints
        }
        // 落盘的 `(complete, unCompleteReason)` 就是上面那一份判定。终点跑里 `checkpointsPassed`
        // 与 `complete` 现在同源：只有本次收尾判定成立，第 0 个点才落 `passed = true`。
        val outcome = policyVerdict
        // `stopTime` = 结束那一瞬的手机墙钟毫秒（官方 `OooOo.java:537`）。在 `buildSavedRun`
        // 里取一次，不经 `endedAt` 的 `ISO_LOCAL_DATE_TIME`（那条路径丢毫秒）。
        val stoppedAt = System.currentTimeMillis()
        return SavedRun(
            id = idFactory(),
            startedAt = localDateTime(final.startedAtEpochMillis),
            endedAt = nowDateTime(),
            startedAtEpochMillis = final.startedAtEpochMillis,
            calibratedStartEpochMillis = final.calibratedStartMillis ?: 0L,
            stoppedAtEpochMillis = stoppedAt,
            durationMillis = final.accumulatedMillis,
            distanceMeters = final.distanceMeters.roundToInt(),
            checkpointsPassed = if (final.launch.policy == RunCompletion.POLICY_DESTINATION) {
                // 终点跑：跑动中不给点打勾（见 `reportedFivePoints`），计数直接取落盘集合，
                // 不能再从 `final.checkpoints` 数 tracker 的记录；否则 `fivePoints` 全 false、计数却是 1。
                reportedFivePoints.count { it.isPass }
            } else {
                final.checkpointsPassed
            },
            checkpointsTotal = final.checkpointsTotal,
            coachName = final.launch.teacherName,
            zoneName = final.launch.zoneName,
            samples = final.samples.toList(),
            stepsPerTenSec = final.stepsPerTenSec.toList(),
            speedPerTenSec = final.speedPerTenSec.toList(),
            unid = final.launch.unid,
            ownerUid = ownerUidProvider(),
            fivePoints = reportedFivePoints,
            geoFencesJson = final.launch.geoFencesJson,
            runAreaId = final.launch.runAreaId,
            freedomElectronicFence = final.launch.freedomElectronicFence,
            sequential = final.launch.sequential,
            complete = outcome.complete,
            unCompleteReason = outcome.unCompleteReason,
        ).withSensors(summary)
    }

    private companion object {
        /** Tag for the curated ring; distinct from `YawWorld` so the summary can be filtered. */
        const val NOTE_TAG = RUN_SESSION_LOG_TAG

        /** 官方 `FreezeDetectionPlugin` 的门槛：距上一帧定位超过这么多秒就算「卡住」。 */
        const val FIX_STALL_MILLIS = 30_000L

        /** 连续第几拍仍然卡住才提示。前两拍留给系统补一帧。 */
        const val FIX_STALL_NOTICE_TICKS = 3
    }

    private fun localDateTime(epochMillis: Long): LocalDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()

    private fun epochMillisOf(dateTime: LocalDateTime): Long =
        dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

/**
 * 息屏后 30 秒没有新定位，连续第 3 拍还是如此：手机可能被系统压住了 GNSS，跑者该看一眼。
 *
 * `RunSessionEvent` 是 sealed interface，同包同模块的声明同样算它的实现，所以这条事件写在它的唯一
 * 来源（控制器）旁边，不去改 `RunSessionState.kt` 里的事件族。
 */
data object FixStalled : RunSessionEvent
