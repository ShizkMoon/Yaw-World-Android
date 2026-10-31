package com.campusrun.client.data.run.session

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/** The four actions the service understands: start (implicit), pause, resume, finish. */
object RunSessionCommands {
    const val ACTION_START = "com.campusrun.client.run.action.START"
    const val ACTION_PAUSE = "com.campusrun.client.run.action.PAUSE"
    const val ACTION_RESUME = "com.campusrun.client.run.action.RESUME"
    const val ACTION_FINISH = "com.campusrun.client.run.action.FINISH"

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

    override fun onCreate() {
        super.onCreate()
        controller = RunSessions.obtain(applicationContext)
        controller.bindHost(this)
        controller.markServiceActive(true)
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
        // Unbind first: pausing publishes a state, and the service must not re-post a
        // notification from inside its own destruction.
        controller.unbindHost(this)
        controller.onServiceDestroyed()
        controller.markServiceActive(false)
        super.onDestroy()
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
