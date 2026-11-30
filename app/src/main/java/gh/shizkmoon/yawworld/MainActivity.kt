package gh.shizkmoon.yawworld

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.run.session.RunSessions
import gh.shizkmoon.yawworld.data.run.sensor.SensorPermission
import gh.shizkmoon.yawworld.data.run.sensor.sensorPermissionsToRequest
import gh.shizkmoon.yawworld.ui.YawWorldApp
import gh.shizkmoon.yawworld.ui.auth.AuthViewModel
import gh.shizkmoon.yawworld.ui.run.FinishRequestBus
import gh.shizkmoon.yawworld.ui.run.LocalFinishRequest
import gh.shizkmoon.yawworld.ui.theme.YawWorldTheme

class MainActivity : ComponentActivity() {
    private val container by lazy { AppContainer(applicationContext) }

    /**
     * The notification's 结束… action lands here.
     *
     * Held as a state flow rather than an extra read once: the intent arrives on a cold start
     * (`onCreate`) and on a tap that reuses the running activity (`onNewIntent`), and the console
     * may not be composed yet in either case. The flag is cleared by the console once it has opened
     * the dialog, so a recreation does not reopen it.
     */
    private val finishRequest = FinishRequestBus()
    /**
     * The process-wide run session, installed before the UI can ask for it.
     *
     * Creating it here (rather than inside a view model) is what lets a process death mid-run be
     * restored before the first frame, and what lets the service and the screen share one clock,
     * one location subscription and one store.
     */
    private val runSession by lazy { RunSessions.install(applicationContext, container) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runSession
        enableEdgeToEdge()
        consumeFinishRequest(intent)

        setContent {
            val authViewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(container),
            )
            val runPermissions = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions(),
            ) { result ->
                // Which of notification / activity recognition / heart rate the runner allowed.
                // A denial does not block the run, so nothing else records it.
                val granted = result.filterValues { it }.keys
                DiagnosticsStore.append(
                    DiagnosticsStore.LEVEL_INFO,
                    "Permission",
                    "跑步相关权限：允许 ${if (granted.isEmpty()) "无" else granted.joinToString(",") { it.substringAfterLast('.') }}",
                )
            }
            // Asked once, the first time a run goes live (not at app launch): notification (13+),
            // steps (10+) and heart rate (13+, only on devices that have the sensor). A denial
            // does not block the run; the recorder then reports the sensors as unavailable.
            val permissionsAsked = remember { booleanArrayOf(false) }
            LaunchedEffect(runSession) {
                runSession.state.collect { state ->
                    if (!state.live || permissionsAsked[0]) return@collect
                    val requested = permissionRequest()
                    if (requested.isEmpty()) return@collect
                    permissionsAsked[0] = true
                    runPermissions.launch(requested)
                }
            }
            YawWorldTheme {
                CompositionLocalProvider(LocalFinishRequest provides finishRequest) {
                    YawWorldApp(
                        container = container,
                        authViewModel = authViewModel,
                    )
                }
            }
        }
    }

    /**
     * `onNewIntent` rather than a new activity: the notification fires on top of a live console,
     * and a second activity would show a second copy of the same run behind the dialog.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeFinishRequest(intent)
    }

    private fun consumeFinishRequest(intent: Intent?) {
        if (intent?.action != ACTION_REQUEST_FINISH) return
        // Clear the action so a configuration change that re-delivers the intent is not a second
        // request. The bus is conflated, so a duplicate would only ever add one dialog anyway.
        intent.action = null
        finishRequest.request()
    }

    /**
     * Permissions a live run still needs, in prompt order.
     *
     * The two sensor permissions come from [sensorPermissionsToRequest] so the API-level matrix
     * is unit-tested; notification is added right here because it belongs to the foreground
     * service, not to the sensor layer.
     */
    private fun permissionRequest(): Array<String> {
        val requested = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !isGranted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            requested += Manifest.permission.POST_NOTIFICATIONS
        }
        val sensorManager = getSystemService(SensorManager::class.java)
        sensorPermissionsToRequest(
            sdkInt = Build.VERSION.SDK_INT,
            heartRateSensorPresent =
            sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE) != null,
            activityRecognitionGranted = isGranted(Manifest.permission.ACTIVITY_RECOGNITION),
            bodySensorsGranted = isGranted(Manifest.permission.BODY_SENSORS),
        ).forEach { permission ->
            requested += when (permission) {
                SensorPermission.ACTIVITY_RECOGNITION ->
                    Manifest.permission.ACTIVITY_RECOGNITION
                SensorPermission.BODY_SENSORS ->
                    Manifest.permission.BODY_SENSORS
            }
        }
        return requested.toTypedArray()
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** Set by the notification's 结束… action; carries no data, the run is the process's. */
        const val ACTION_REQUEST_FINISH = "gh.shizkmoon.yawworld.action.REQUEST_FINISH"
    }
}
