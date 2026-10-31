package com.campusrun.client

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.run.session.RunSessions
import com.campusrun.client.data.run.sensor.SensorPermission
import com.campusrun.client.data.run.sensor.sensorPermissionsToRequest
import com.campusrun.client.ui.CampusRunApp
import com.campusrun.client.ui.auth.AuthViewModel
import com.campusrun.client.ui.theme.CampusRunTheme

class MainActivity : ComponentActivity() {
    private val container by lazy { AppContainer(applicationContext) }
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

        setContent {
            val authViewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(container),
            )
            val runPermissions = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions(),
            ) { }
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
            CampusRunTheme {
                CampusRunApp(
                    container = container,
                    authViewModel = authViewModel,
                )
            }
        }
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
}
