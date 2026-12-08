package gh.shizkmoon.yawworld.data.run.session

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore

/** The four actions the service understands: start (implicit), pause, resume, finish. */
object RunSessionCommands {
    const val ACTION_START = "gh.shizkmoon.yawworld.run.action.START"
    const val ACTION_PAUSE = "gh.shizkmoon.yawworld.run.action.PAUSE"
    const val ACTION_RESUME = "gh.shizkmoon.yawworld.run.action.RESUME"
    const val ACTION_FINISH = "gh.shizkmoon.yawworld.run.action.FINISH"

    /**
     * Apply a notification action to the controller.
     *
     * Kept out of the service so JVM tests exercise the exact path a notification tap takes; both
     * buttons and the in-app controls end in the same [RunSessionController] calls.
     */
    fun execute(controller: RunSessionController, action: String?) {
        when (action) {
            ACTION_PAUSE -> controller.pause()
            ACTION_RESUME -> controller.resume()
            ACTION_FINISH -> controller.finish()
        }
    }
}

/**
 * Records a live run in the foreground so a backgrounded screen keeps the clock and the track.
 *
 * The service owns nothing itself: it binds to the process-wide [RunSessionController] and mirrors
 * its state into the ongoing notification. Started only when a run starts (never at app launch)
 * and only from the visible app, which is what Android 14+ requires for a `location` service.
 *
 * `START_STICKY` is returned while a run is live so a process kill restarts the service; on restart
 * the controller restores from disk and the notification reappears.
 */
class RunSessionService : Service(), RunSessionHost {
    private lateinit var controller: RunSessionController

    /**
     * Keeps the CPU awake while a run is live.
     *
     * The foreground service alone does not do this: it raises the process priority and shows the
     * notification, but with the screen off the device still dozes and GNSS updates stop, which
     * is exactly the "it recorded nothing for three minutes" report. A `PARTIAL_WAKE_LOCK` is the
     * narrowest thing that fixes it — no screen, no CPU scaling, just "do not suspend".
     */
    private var wakeLock: PowerManager.WakeLock? = null

    /** 屏幕亮/灭的运行时接收器；`onDestroy` 注销（没注册成功时是 null）。 */
    private var screenReceiver: BroadcastReceiver? = null

    /** Set in [onCreate]; null only on a platform without `PowerManager`. */
    private val powerManager: PowerManager? by lazy {
        applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }

    override fun onCreate() {
        super.onCreate()
        controller = RunSessions.obtain(applicationContext)
        controller.bindHost(this)
        controller.markServiceActive(true)
        registerScreenReceiver()
    }

    /**
     * 屏幕亮/灭转给控制器（行里的 `rowState`：1 亮 / 2 息 / 3 息屏超过 60 秒）。
     *
     * 用运行时注册而不是清单声明：`ACTION_SCREEN_ON` / `ACTION_SCREEN_OFF` 是只能动态注册的系统
     * 广播。注册在服务上而不是 Activity 上，是因为跑步期间屏幕本来就应该是灭的，Activity 那时
     * 已经不在前台。
     *
     * 广播只在**变化**时来，所以注册完必须自己读一次当前状态补上：进程被杀后 `START_STICKY`
     * 把服务拉回来时屏幕通常已经灭了，没有这一次 seed，控制器就按亮屏起采集器，计数器用
     * `SENSOR_DELAY_NORMAL` 注册，息屏提速在最需要它的场景不生效。
     */
    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> controller.onScreenState(screenOff = false)
                    Intent.ACTION_SCREEN_OFF -> controller.onScreenState(screenOff = true)
                }
            }
        }
        screenReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching { registerReceiver(receiver, filter) }
            .onFailure { error ->
                DiagnosticsStore.append(
                    DiagnosticsStore.LEVEL_WARN,
                    RUN_SESSION_LOG_TAG,
                    "屏幕广播注册失败：${error.message ?: error.javaClass.simpleName}",
                )
            }
        // 注册成败都补这一拍：注册失败时当下状态照样要告诉控制器，以后的变化只是收不到。
        val screenOff = powerManager?.let { manager ->
            runCatching { !manager.isInteractive }.getOrDefault(false)
        } ?: false
        runCatching { controller.onScreenState(screenOff = screenOff) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        RunSessionCommands.execute(controller, intent?.action)
        if (!controller.state.value.live) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground(controller.state.value)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onSessionState(state: RunSessionState) {
        if (!state.live) return
        // RUNNING holds it, PAUSED releases it: a paused run is not moving, and nothing about a
        // paused run is worth a kept-awake CPU.
        if (state.status == RunSessionStatus.RUNNING) acquireWakeLock() else releaseWakeLock()
        val notification = RunNotification.build(this, state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                RunNotification.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } else {
            startForeground(RunNotification.NOTIFICATION_ID, notification)
        }
    }

    override fun onSessionFinished() {
        releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    /**
     * A live run whose service is going away has no legal background location subscription left.
     * Persist, freeze the clock and say so rather than recording a run that silently stopped.
     */
    override fun onDestroy() {
        // Released first and unconditionally: every exit path (finish, abandon, process teardown,
        // a thrown exception inside a state callback) lands here, and a leaked wake lock drains
        // the battery long after the run is over.
        try {
            releaseWakeLock()
        } finally {
            screenReceiver?.let { receiver ->
                runCatching { unregisterReceiver(receiver) }
            }
            screenReceiver = null
            // Unbind after the release: pausing publishes a state, and the service must not
            // re-post a notification from inside its own destruction.
            controller.unbindHost(this)
            controller.onServiceDestroyed()
            controller.markServiceActive(false)
            super.onDestroy()
        }
    }

    private fun acquireWakeLock() {
        val manager = powerManager ?: return
        val lock = wakeLock ?: runCatching {
            manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false) }
        }.getOrNull()?.also { wakeLock = it } ?: return
        runCatching { if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MILLIS) }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        runCatching { if (lock.isHeld) lock.release() }
    }

    private fun startInForeground(state: RunSessionState) {
        val notification = RunNotification.build(this, state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                RunNotification.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } else {
            startForeground(RunNotification.NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val WAKE_LOCK_TAG = "YawWorld:run"

        /**
         * A hard ceiling so a crash that skips [releaseWakeLock] cannot pin the CPU forever.
         * Longer runs re-arm on the next RUNNING state tick, which is why it is not the whole run.
         */
        const val WAKE_LOCK_TIMEOUT_MILLIS = 2L * 60L * 60L * 1000L
    }
}

/** Starts/stops [RunSessionService] on behalf of the controller. */
class AndroidRunSessionServiceControl(private val context: Context) : RunSessionServiceControl {
    private val appContext = context.applicationContext

    override fun ensureStarted() {
        ContextCompat.startForegroundService(
            appContext,
            Intent(appContext, RunSessionService::class.java)
                .setAction(RunSessionCommands.ACTION_START),
        )
    }

    override fun stop() {
        runCatching { appContext.stopService(Intent(appContext, RunSessionService::class.java)) }
    }
}
