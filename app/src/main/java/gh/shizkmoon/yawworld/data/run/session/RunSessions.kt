package gh.shizkmoon.yawworld.data.run.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.location.AndroidLocationSource
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.location.RuntimePermissionGate
import gh.shizkmoon.yawworld.data.run.sensor.AndroidRunSensorRecorder
import gh.shizkmoon.yawworld.data.run.track.TrackStore
import gh.shizkmoon.yawworld.data.session.SessionStore

/**
 * The process-wide run session.
 *
 * There is exactly one live run per app, so exactly one controller. The activity installs it with
 * the real collaborators (shared `TrackStore`, shared location provider, sensor recorder, upload
 * queue) before the UI reads it; a service restarted after a process death builds the same thing
 * from the application context. `install` upgrades a controller that the service created first
 * instead of replacing it, so its in-memory run is not thrown away.
 */
/** 跑步域诊断日志的分类。控制器与服务写同一个 tag，诊断页才能按「这一跑」筛到两边的行。 */
internal const val RUN_SESSION_LOG_TAG = "RunSession"

object RunSessions {
    @Volatile
    private var instance: RunSessionController? = null

    fun current(): RunSessionController? = instance

    fun install(context: Context, container: AppContainer): RunSessionController {
        synchronized(this) {
            instance?.let { existing ->
                existing.attachDependencies(
                    trackStore = container.trackStore,
                    sensorRecorder = container.runSensorRecorder,
                    uploadSink = uploadSinkFor(container),
                )
                existing.adoptLocationProvider(container.locationProvider)
                existing.ensureServiceForRestoredRun()
                return existing
            }
            val created = RunSessionController(
                trackStore = container.trackStore,
                stateStore = PreferencesRunSessionStore(context),
                provider = container.locationProvider,
                sensorRecorder = container.runSensorRecorder,
                uploadSink = uploadSinkFor(container),
                serviceControl = AndroidRunSessionServiceControl(context),
                unidProvider = {
                    container.sessionStore.session.value?.unid?.toIntOrNull() ?: -1
                },
                // 落记录盖 uid 章（SavedRun.ownerUid）：重试时按记录自己的主人发，不跟当前会话。
                ownerUidProvider = { container.sessionStore.session.value?.uid ?: -1 },
                // 官方 `ServerDate.OooO00o()` 与开跑后的 `requestStartTime()` 都走 `gmttime`；
                // 一次校正失败由控制器退回手机钟，起跑照常。
                serverTimeSource = container.serverTimeSource,
            )
            instance = created
            created.ensureServiceForRestoredRun()
            return created
        }
    }

    /** Used by the service when it is recreated without the activity (process death). */
    fun obtain(context: Context): RunSessionController {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: buildDefault(context.applicationContext).also { instance = it }
        }
    }

    private fun uploadSinkFor(container: AppContainer): RunUploadSink {
        val queue = container.runUploadQueue
        return QueueRunUploadSink(
            queue = queue,
            sessionStore = container.sessionStore,
            // `SportRecord.unauthorized`：三个签名权限全授予为 0，否则 1（`OooOo.java:448`）。
            unauthorized = { container.unauthorized },
        )
    }

    private fun buildDefault(context: Context): RunSessionController {
        val sessionStore = SessionStore(context)
        return RunSessionController(
            trackStore = TrackStore(context),
            stateStore = PreferencesRunSessionStore(context),
            provider = DefaultLocationProvider(
                source = AndroidLocationSource(context),
                permissions = RuntimePermissionGate {
                    val fine = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                    val coarse = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                    fine to coarse
                },
            ),
            sensorRecorder = AndroidRunSensorRecorder(context),
            serviceControl = AndroidRunSessionServiceControl(context),
            unidProvider = { sessionStore.session.value?.unid?.toIntOrNull() ?: -1 },
        )
    }
}
