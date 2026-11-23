package com.campusrun.client.ui.run

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.ui.map.RunMapState
import com.campusrun.client.ui.map.RunMapView
import com.campusrun.client.ui.run.components.AbandonRunDialog
import com.campusrun.client.ui.run.components.FinishRunDialog
import com.campusrun.client.ui.run.components.RunControls
import com.campusrun.client.ui.run.components.RunMetrics
import com.campusrun.client.ui.run.components.RunStatusSheet
import com.campusrun.client.ui.run.components.RunStatePill
import com.campusrun.client.ui.run.components.RunStatusStrip
import com.campusrun.client.ui.run.components.RunTopBar
import com.campusrun.client.ui.run.components.StripAction
import com.campusrun.client.ui.run.components.STATUS_STRIP_HEIGHT
import com.campusrun.client.ui.run.components.secondaryNotice
import com.campusrun.client.ui.run.components.statusStripModel
import com.campusrun.client.ui.run.components.stripIsVisible
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.ui.theme.MotionBudget
import com.campusrun.client.ui.theme.PAGE_GUTTER

/**
 * The live run console: an app bar with the campus, one card that is almost all map, and one bottom
 * panel holding the numbers, the button and at most one sentence. There is no scroll container; if
 * something does not fit it belongs in the status sheet.
 *
 * This is FitoTrack's RecordingScaffold arrangement — map takes the remaining height, the recording
 * controls live in a sheet tucked under it — minus that project's code: FitoTrack is GPL-3.0, so
 * only the structure and the interaction rules were taken (see docs/2026-10-31-motion-refactor.md).
 * The problem line and the 进行中 pill float over the map rather than stacking above it, which is
 * how the old header line, brand bar and red banner together left the map 29% of the screen.
 *
 * [displayName] is no longer rendered here — nothing on this page signs itself — but the parameter
 * stays so the shell's call site does not change with every layout tweak.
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
    // True when opening the finish dialog paused a running run. Only then does dismissing the
    // dialog resume it: a long press on an already-paused run must leave it paused.
    var resumeAfterFinishDialog by remember { mutableStateOf(false) }

    /**
     * The one way into the finish dialog, shared by the button's hold and the notification.
     *
     * The clock stops first so the dialog opens over a paused console with a frozen time; if the
     * runner backs out, [resumeAfterFinishDialog] says whether to restart it.
     */
    val openFinishDialog: () -> Unit = {
        val wasRunning = viewModel.uiState.value.status == RunStatus.RUNNING
        if (wasRunning) viewModel.pauseRun()
        resumeAfterFinishDialog = wasRunning
        showFinishDialog = true
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        // The runner's answer, recorded once per dialog: the gate card's own state is derived and
        // cannot say whether a denial was "not asked yet" or "asked and refused".
        DiagnosticsStore.append(
            if (fine || coarse) DiagnosticsStore.LEVEL_INFO else DiagnosticsStore.LEVEL_WARN,
            "Permission",
            "定位权限：" + when {
                fine -> "精确已授予"
                coarse -> "仅大致位置"
                else -> "已拒绝"
            },
        )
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

    // 结束 from the notification is the same two-step as the button's hold: the action only asks
    // the screen to open this dialog. Arriving here also means the process is alive and the console
    // is on screen, so the confirmation is always visible to the runner who asked for it.
    val finishRequests = LocalFinishRequest.current
    LaunchedEffect(finishRequests) {
        // Only a live run has anything to finish; the bus holds nothing back, so a request that
        // arrives while the console is idle (a stale notification tap) is dropped here.
        finishRequests.requests.collect {
            if (viewModel.uiState.value.status == RunStatus.RUNNING ||
                viewModel.uiState.value.status == RunStatus.PAUSED
            ) {
                openFinishDialog()
            }
        }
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
        // Only the permission gate and the location stream are re-armed here. Points are *not*
        // re-requested: the server allows three point requests per five minutes, and init + this
        // effect + a screen-off return used to be exactly three — the third got throttled, the
        // failure cleared the checkpoint list, and with it the fence the basemap is keyed by.
        viewModel.ensureLocationUpdates()
        onPauseOrDispose { }
    }

    val bundledRoads = remember(context) { CampusRoads.load(context) }
    val mapState = RunMapState(
        runner = (uiState.locationState as? LocationState.Active)?.fix?.gcj02,
        accuracyMeters = uiState.accuracyMeters,
        checkpoints = uiState.checkpointStates,
        nextCheckpoint = uiState.nextCheckpoint,
        // 被拒点（type = -1）照旧上传，但不画进折线：它们本来就不该被当成跑过的路，
        // 100 m 精度的点还会把线拽到隔壁街区。上传包由 `RunReportBuilder` 直接读 samples。
        track = uiState.samples.filter { it.rowType != TrackSample.TYPE_REJECTED }.map { it.point },
        fences = listOfNotNull(uiState.zone.fence?.boundary ?: uiState.zone.zone?.boundary)
            .filter { it.size >= 3 },
        roads = uiState.basemap ?: bundledRoads,
        // When the school's own network is loaded it replaces the basemap's OSM road lines; the
        // style drops those lines itself, so both can be passed without drawing two road systems.
        schoolRoads = uiState.schoolRoads,
    )

    val stripModel = statusStripModel(uiState)
    // One rule, shared with the strip itself: a healthy run and a blocker already stated under the
    // button both render 0 dp, so the map gets the height instead.
    val showStrip = stripIsVisible(stripModel, secondaryNotice(uiState, teacher))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("run_screen"),
    ) {
        RunTopBar(
            campusName = uiState.zone.zone?.name,
            onOpenStatus = { showStatusSheet = true },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // 12 dp of page colour under the app bar: the map's top edge is a card edge now,
                // and butting it against the title made it read as the page background clipped to
                // a radius.
                .padding(top = CARD_GAP, start = PAGE_GUTTER, end = PAGE_GUTTER),
        ) {
            // 1. The map card, inside the page gutter, and everything that floats over it. A
            //    Surface, not a clipped Box: the skin's card shadow is what separates the map from
            //    the page, and `clip` on a Box paints none. Its stack (the problem line, the pill)
            //    sits inside the Surface's content, so the map's height is what the column divides
            //    — a header above it would push the map down and duplicate the app bar's
            //    right-hand MoreVert. Until the status sheet merges with the anchored menu, the
            //    strip's chevron is the second way in.
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("campus_map"),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            ) {
                // The overlays need `BoxScope` to align against the map, so the card's single child
                // is the box that holds them.
                Box(modifier = Modifier.fillMaxSize()) {
                    RunMapView(
                        state = mapState,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // A paused or finished run dims the map so its state is legible at a glance.
                    // This is the only thing ever painted over the map: no border, no gradient.
                    MapVeil(status = uiState.status)
                    FloatingStatusStrip(
                        state = uiState,
                        visible = showStrip,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(MAP_OVERLAY_INSET),
                        onOpenSheet = { showStatusSheet = true },
                        onRetry = { action ->
                            when (action) {
                                StripAction.RETRY_ZONE -> viewModel.refreshZone()
                                StripAction.SWITCH_AREA -> viewModel.switchRunArea()
                                StripAction.REQUEST_PERMISSION -> requestPermission()
                                StripAction.OPEN_SETTINGS -> openLocationSettings()
                                StripAction.NONE -> Unit
                            }
                        },
                    )
                    // 进行中 / 已暂停, top-left. The attribution pill already owns bottom-end. The
                    // problem strip is a 320 dp card across the top center, so while it is up the
                    // state pill drops below it instead of sitting underneath its right edge. How
                    // far below is the strip's own height plus its inset, read from the strip
                    // rather than from a 60 dp somebody measured once.
                    RunStatePill(
                        status = uiState.status,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(
                                start = MAP_OVERLAY_INSET,
                                top = if (showStrip) {
                                    MAP_OVERLAY_INSET + STATUS_STRIP_HEIGHT
                                } else {
                                    MAP_OVERLAY_INSET
                                },
                            ),
                    )
                }
            }

            // 2. The bottom panel: the numbers, the one button, and at most one line. An
            //    `ElevatedCard`, the same control family as the map card above and the teacher
            //    bind bar on 我的老师: 12 dp of page colour to the map, `PANEL_FLOAT_GAP` under it,
            //    and `shapes.large` on all four corners. Scaffold has already reserved the
            //    gesture inset in its bottom bar slot, so nothing here claims it a second time.
            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CARD_GAP, bottom = PANEL_FLOAT_GAP),
                shape = MaterialTheme.shapes.large,
            ) {
                // No gesture inset here: `Scaffold` already reserves `navigationBars` in its
                // bottom bar slot while a run hides the tabs (see CampusRunApp). Padding by the
                // inset a second time would lift the panel by one gesture bar too much, and
                // `consumeWindowInsets` cannot tell the two claims apart — this is the one place
                // that knows whether the inset was already reserved, so it owns the decision.
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    RunMetrics(state = uiState)
                    RunControls(
                        state = uiState,
                        teacher = teacher,
                        onStart = viewModel::startRun,
                        onPause = viewModel::pauseRun,
                        onResume = viewModel::resumeRun,
                        // The hold already committed to ending the run: stop the clock first so
                        // the dialog opens over a paused console with a frozen time, then offer the
                        // two ways out. If the runner says 继续跑 the clock restarts where it
                        // stopped.
                        onFinish = { openFinishDialog() },
                        onReset = viewModel::resetToIdle,
                        onBindTeacher = onBindTeacher,
                        // The failure label says 点击重试 but has no room for the server's
                        // sentence; the sheet has both the sentence and the real retry button.
                        onOpenUploadSheet = { showStatusSheet = true },
                        onRequestPermission = requestPermission,
                        onOpenSettings = openLocationSettings,
                        modifier = Modifier.padding(top = CARD_GAP),
                    )
                }
            }
        }
    }

    if (showStatusSheet) {
        RunStatusSheet(
            state = uiState,
            onDismiss = { showStatusSheet = false },
            onRetryZone = viewModel::refreshZone,
            onReloadBasemap = viewModel::reloadBasemap,
            onSwitchArea = viewModel::switchRunArea,
            onRequestPermission = requestPermission,
            onOpenSettings = openLocationSettings,
            onRetryUpload = viewModel::retryUpload,
            onCreate = { showStatusSheet = false },
        )
    }

    if (showFinishDialog) {
        FinishRunDialog(
            state = uiState,
            onDismiss = {
                showFinishDialog = false
                // Backing out of the finish dialog puts the runner back where the hold found
                // them: running if they were running, stopped if they had already stopped.
                if (resumeAfterFinishDialog) {
                    resumeAfterFinishDialog = false
                    viewModel.resumeRun()
                }
            },
            onConfirm = {
                showFinishDialog = false
                resumeAfterFinishDialog = false
                // An empty track has nothing to save and nothing to upload: the view model then
                // fabricates a complete record so the live chain still gets exercised. A run that
                // did record fixes finishes normally.
                if (uiState.samples.isEmpty()) {
                    viewModel.debugInjectAndFinish()
                } else {
                    viewModel.finishRun()
                }
            },
            onAbandon = {
                showFinishDialog = false
                resumeAfterFinishDialog = false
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

/**
 * The gap between two cards on the console: the app bar to the map, the map to the panel.
 *
 * One number, because the two have to agree; 12 dp matches the list spacing on 我的 and 我的老师.
 */
internal val CARD_GAP = 12.dp

/**
 * How far the bottom panel floats above the bottom of the page.
 *
 * This sits on top of the gesture inset the shell reserves in the `Scaffold` bottom bar, so the
 * card clears the system pill by this much.
 */
internal val PANEL_FLOAT_GAP = 16.dp

/**
 * The inset between the map card's edge and anything floating on it.
 *
 * One number, because the strip and the state pill have to agree: the pill drops below the strip by
 * the strip's height plus this gap, and a second hardcoded 8 dp is how the two drifted apart.
 */
internal val MAP_OVERLAY_INSET = 8.dp

/**
 * The PAUSED / FINISHED veil over the map.
 *
 * `onSurface` ink at 5%/6%: dark ink over a light map, light ink over the dark one, which is the
 * only single colour that visibly changes both. This is a state echo, not a scrim — the route must
 * stay readable through it. The alpha rides `effects`, because a spring that overshoots alpha
 * flashes the whole map.
 */
@Composable
private fun MapVeil(status: RunStatus) {
    val target = when (status) {
        RunStatus.PAUSED -> MotionBudget.MAP_PAUSED_ALPHA
        RunStatus.FINISHED -> MotionBudget.MAP_FINISHED_ALPHA
        RunStatus.IDLE, RunStatus.RUNNING -> 0f
    }
    val alpha by animateFloatAsState(
        targetValue = target,
        animationSpec = CampusMotion.effects(),
        label = "map_veil",
    )
    if (alpha > 0f) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
                .testTag("map_veil"),
        )
    }
}

/**
 * The problem line as a card hanging over the top of the map.
 *
 * `BoxScope.AnimatedVisibility` rather than the `ColumnScope` overload: this composes inside the
 * map's Box, where an expand/shrink would otherwise resize the Box itself. Here the enter/exit only
 * affects the card's own height, and the map underneath does not move a pixel while a zone error
 * appears or clears.
 */
@Composable
private fun BoxScope.FloatingStatusStrip(
    state: RunUiState,
    visible: Boolean,
    modifier: Modifier = Modifier,
    onOpenSheet: () -> Unit,
    onRetry: (StripAction) -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = androidx.compose.animation.expandVertically(CampusMotion.slowSpatial()) +
            androidx.compose.animation.fadeIn(CampusMotion.effects()),
        exit = androidx.compose.animation.shrinkVertically(CampusMotion.slowSpatial()) +
            androidx.compose.animation.fadeOut(CampusMotion.fastEffects()),
    ) {
        RunStatusStrip(
            state = state,
            onOpenSheet = onOpenSheet,
            onRetry = onRetry,
        )
    }
}
