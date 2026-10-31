package com.campusrun.client.ui.run

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.ui.map.RunMapState
import com.campusrun.client.ui.map.RunMapView
import com.campusrun.client.ui.run.components.AbandonRunDialog
import com.campusrun.client.ui.run.components.FinishRunDialog
import com.campusrun.client.ui.run.components.RunControls
import com.campusrun.client.ui.run.components.RunHeader
import com.campusrun.client.ui.run.components.RunMetrics
import com.campusrun.client.ui.run.components.RunStatusSheet
import com.campusrun.client.ui.run.components.RunStatusStrip
import com.campusrun.client.ui.run.components.StripAction
import com.campusrun.client.ui.run.components.campusOf
import com.campusrun.client.ui.run.components.teacherHeadline

/**
 * The live run console. A fixed column: header, one-line status, flexible map, four metrics, one
 * primary control and a quiet secondary row. There is deliberately no scroll container here; if
 * something does not fit it belongs in the status sheet.
 *
 * [displayName] is the signed-in runner's name. It is no longer rendered here — the header shows
 * the coach and the campus, and the product name belongs to the app bar — but the parameter stays
 * so the shell's call site does not change with every header tweak.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun RunScreen(
    viewModel: RunViewModel,
    displayName: String,
    onBindTeacher: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val teacher by viewModel.selectedTeacher.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showStatusSheet by remember { mutableStateOf(false) }
    var showFinishDialog by remember { mutableStateOf(false) }
    var showAbandonDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.DENIED
            },
        )
    }

    val requestPermission = {
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }
    val openLocationSettings = {
        context.startActivity(
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { onMessage(it) }
    }

    // Permission may have changed while the app was backgrounded, and the system toggle moves
    // independently of the in-app dialog. Both are re-read on every resume.
    LifecycleResumeEffect(viewModel) {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.NOT_REQUESTED
            },
        )
        viewModel.ensureLocationUpdates()
        viewModel.refreshZone()
        onPauseOrDispose { }
    }

    val bundledRoads = remember(context) { CampusRoads.load(context) }
    val mapState = RunMapState(
        runner = (uiState.locationState as? LocationState.Active)?.fix?.gcj02,
        accuracyMeters = uiState.accuracyMeters,
        checkpoints = uiState.checkpointStates,
        track = uiState.samples.map { it.point },
        fences = listOfNotNull(uiState.zone.fence?.boundary ?: uiState.zone.zone?.boundary)
            .filter { it.size >= 3 },
        roads = uiState.basemap ?: bundledRoads,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(top = 2.dp, bottom = 4.dp)
            .testTag("run_screen"),
    ) {
        RunHeader(
            status = uiState.status,
            teacherName = teacherHeadline(teacher?.name),
            campusName = campusOf(uiState.zone.zone?.name),
            modifier = Modifier.height(40.dp),
        )
        Spacer(Modifier.height(6.dp))
        RunStatusStrip(
            state = uiState,
            onOpenSheet = { showStatusSheet = true },
            onRetry = { action ->
                when (action) {
                    StripAction.RETRY_ZONE -> viewModel.refreshZone()
                    StripAction.REQUEST_PERMISSION -> requestPermission()
                    StripAction.OPEN_SETTINGS -> openLocationSettings()
                    StripAction.NONE -> Unit
                }
            },
        )
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .testTag("campus_map"),
        ) {
            RunMapView(
                state = mapState,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(6.dp))
        RunMetrics(uiState)
        Spacer(Modifier.height(8.dp))
        RunControls(
            state = uiState,
            teacher = teacher,
            onStart = viewModel::startRun,
            onPause = viewModel::pauseRun,
            onResume = viewModel::resumeRun,
            onFinish = { showFinishDialog = true },
            onAbandon = { showAbandonDialog = true },
            onReset = viewModel::resetToIdle,
            onBindTeacher = onBindTeacher,
            onRetryUpload = viewModel::retryUpload,
            // The failed label says 点击重试 but has no room for the server's sentence; the sheet
            // has both the sentence and the real retry button.
            onOpenUploadSheet = { showStatusSheet = true },
        )
    }

    if (showStatusSheet) {
        RunStatusSheet(
            state = uiState,
            onDismiss = { showStatusSheet = false },
            onRetryZone = viewModel::refreshZone,
            onRequestPermission = requestPermission,
            onOpenSettings = openLocationSettings,
            onRetryUpload = viewModel::retryUpload,
            onCreate = { showStatusSheet = false },
        )
    }

    if (showFinishDialog) {
        FinishRunDialog(
            state = uiState,
            onDismiss = { showFinishDialog = false },
            onConfirm = {
                showFinishDialog = false
                viewModel.finishRun()
            },
            onAbandon = {
                showFinishDialog = false
                showAbandonDialog = true
            },
        )
    }

    if (showAbandonDialog) {
        AbandonRunDialog(
            onDismiss = { showAbandonDialog = false },
            onConfirm = {
                showAbandonDialog = false
                viewModel.abandonRun()
            },
        )
    }
}
