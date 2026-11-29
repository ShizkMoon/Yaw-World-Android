package gh.shizkmoon.yawworld.data.run.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import gh.shizkmoon.yawworld.MainActivity
import gh.shizkmoon.yawworld.R
import gh.shizkmoon.yawworld.util.formatTimer
import java.util.Locale

/**
 * The ongoing notification for a live run: `跑步中 · mm:ss · 0.00 km`, with 暂停/继续 and 结束.
 *
 * Low importance and silent on purpose — a run lasts half an hour and must never buzz or peek.
 * 结束… does not finish anything: it opens the app and asks the console for its confirmation
 * dialog, so the notification cannot end a run in one tap (see [askToFinish]).
 */
object RunNotification {
    const val CHANNEL_ID = "run_session"
    const val NOTIFICATION_ID = 42_001

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.run_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.run_notification_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    fun build(context: Context, state: RunSessionState): Notification {
        ensureChannel(context)
        val distance = String.format(Locale.ROOT, "%.2f km", state.distanceMeters / 1000.0)
        val lead = if (state.status == RunSessionStatus.PAUSED) "已暂停" else "跑步中"
        val title = "$lead · ${formatTimer(state.elapsedMillis)} · $distance"
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleLabel = if (state.status == RunSessionStatus.PAUSED) "继续" else "暂停"
        val toggleAction = if (state.status == RunSessionStatus.PAUSED) {
            RunSessionCommands.ACTION_RESUME
        } else {
            RunSessionCommands.ACTION_PAUSE
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title)
            .setContentText("云云世界正在记录本次跑步")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, toggleLabel, serviceAction(context, toggleAction, REQUEST_TOGGLE))
            // 「结束…」 opens the app's confirmation instead of writing the record. One tap on a
            // lock-screen notification used to be the whole gesture, which is exactly what the
            // in-app two-step (hold → confirm) exists to prevent.
            .addAction(0, "结束…", askToFinish(context))
            .build()
    }

    private fun serviceAction(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            context,
            requestCode,
            Intent(context, RunSessionService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * Brings the console forward and asks it to open the finish dialog.
     *
     * The intent is delivered through `onNewIntent`, so the activity must be single-top and must
     * not be recreated for a tap that only means "show me the dialog".
     */
    private fun askToFinish(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_FINISH,
            Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_REQUEST_FINISH
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private const val REQUEST_OPEN = 1
    private const val REQUEST_TOGGLE = 2
    private const val REQUEST_FINISH = 3
}
