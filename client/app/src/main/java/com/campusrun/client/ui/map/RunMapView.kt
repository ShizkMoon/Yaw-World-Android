package com.campusrun.client.ui.map

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.map.OfflineMapStyle
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.ui.theme.MotionBudget
import com.campusrun.client.ui.theme.cameraDurationMs
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Offline MapLibre campus map with the run overlay on top.
 *
 * The renderer never touches the network: the style comes from `assets/map/campus-map-style.json`
 * and every source is inline GeoJSON built by [OfflineMapStyle]. There is no tile fallback, so a
 * fence without basemap data shows the run area and the checkpoints only.
 *
 * Camera: the first fix fits the fence (or the campus frame), then every later fix keeps the
 * runner centred at the current zoom. A fix outside the fence is still drawn but does not move the
 * camera, so a cold-start cell-tower fix cannot zoom the campus away.
 */
@Composable
fun RunMapView(
    state: RunMapState,
    modifier: Modifier = Modifier,
    /**
     * Called with the tapped point, already tagged GCJ-02, which is the datum the map draws in.
     *
     * Null (the default) leaves the map read-only: the listener is registered but returns false, so
     * a tap costs nothing and the run console's behaviour is unchanged.
     */
    onMapTap: ((GeoPoint) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val palette = if (dark) OfflineMapStyle.Palette.dark else OfflineMapStyle.Palette.light
    val template = remember(context) { readStyleTemplate(context) }

    // The MapView lives for the whole screen: it is created once and restyled in place when the
    // palette changes. Recreating it on a theme flip puts a fresh view into the AndroidView slot,
    // and the replacement paints over the Compose checkpoint-ordinal canvas.
    //
    // textureMode, not SurfaceView. A SurfaceView is its own compositing layer (its own surface,
    // its own window): no ancestor `graphicsLayer` alpha/translation/scale reaches it, so during a
    // tab fade-through or a shared-axis push the text and buttons dissolve while the map stays at
    // full opacity until the last frame, and during a camera follow the ordinals drawn by Compose
    // and the map drawn by the SurfaceView move on two different layers. A TextureView is part of
    // the view hierarchy and fades/slides with the page. It costs one texture copy per frame; on
    // the AOSP emulator's SwiftShader stack it also survives camera clamping (the blank edge in
    // docs/2026-10-31-task14-basemap.md §3 was the data boundary, not this renderer).
    // The A/B switch is `BuildConfig.MAP_TEXTURE_MODE` (app/build.gradle.kts): flip it to false and
    // rebuild to compare the renderers on a device. A system property cannot do this — `setprop`
    // writes `android.os.SystemProperties`, while `System.getProperty` reads the ART/JVM property
    // table, and Android offers no way to inject a `-D` into a running app's process.
    val forceTexture = BuildConfig.MAP_TEXTURE_MODE
    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        @Suppress("DEPRECATION") // createFromAttributes needs an AttributeSet; the builder is the plain path.
        val options = MapLibreMapOptions()
            .compassEnabled(false)
            .logoEnabled(false)
            .attributionEnabled(false)
            .textureMode(forceTexture)
        MapView(context, options).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    // The first fix fits the fence; every later camera change updates `lastCamera`, which is
    // re-applied after a restyle in case MapLibre resets the camera with the new style.
    var cameraReady by remember { mutableStateOf(false) }
    var lastCamera by remember { mutableStateOf<Pair<LatLng, Double>?>(null) }
    var cameraTick by remember { mutableIntStateOf(0) }
    // The first follow after a start is the one orchestrated camera move (900 ms); every follow
    // after it is the quiet 600 ms. `followedOnce` lives with the map view, so walking away and
    // back to the tab does not replay the slow move.
    var followedOnce by remember { mutableStateOf(false) }
    // The ordinals are Compose text projected through `mapLibre.projection`, while the map paints
    // on its own window layer. A free drag moves the two on different schedules, so a number would
    // slide off its point. They are therefore hidden while a finger is moving the map and faded
    // back in over 120 ms once `onCameraIdle` arrives — the idle callback fires after the renderer
    // has finished the move. Programmatic moves (the run's follow-ease) do not hide them: the
    // runner watches the ring during those, and one camera value drives both per frame.
    var cameraMoving by remember { mutableStateOf(false) }
    var cameraIdleToken by remember { mutableIntStateOf(0) }
    val labelAlpha = remember { Animatable(1f) }
    val latestState by rememberUpdatedState(state)
    val latestTap = rememberUpdatedState(onMapTap)

    // Keyed on the generation, not on the boolean: `cameraMoving` is already false when the idle
    // callback runs, so a `LaunchedEffect(cameraMoving)` would never fade back in.
    LaunchedEffect(cameraMoving, cameraIdleToken) {
        if (cameraMoving) {
            labelAlpha.snapTo(0f)
        } else {
            labelAlpha.animateTo(1f, CampusMotion.effects())
        }
    }

    // MapLibre's easing is native and does not respect the Compose duration scale, so "remove
    // animations" is read here by hand and turned into an instant jump. The value is re-read when
    // the system setting changes, not just at composition.
    val animatorScale = rememberAnimatorScale(context)

    DisposableEffect(lifecycleOwner, mapView) {
        var started = false
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    mapView.onStart()
                    started = true
                }
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> {
                    mapView.onStop()
                    started = false
                }
                Lifecycle.Event.ON_DESTROY -> {
                    mapView.onDestroy()
                    destroyed = true
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!destroyed) {
                if (started) mapView.onStop()
                mapView.onDestroy()
            }
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { mapLibre ->
            if (mapView.isDestroyed) return@getMapAsync
            map = mapLibre
            mapLibre.uiSettings.apply {
                isCompassEnabled = false
                isLogoEnabled = false
                // The ODbL credit is drawn by Compose below; the SDK's own attribution view opens
                // a dialog and is hidden so there is exactly one credit on screen.
                isAttributionEnabled = false
                isRotateGesturesEnabled = false
                isTiltGesturesEnabled = false
                isZoomGesturesEnabled = true
                isScrollGesturesEnabled = true
            }
            // A tap is "pick this point" only when the caller asked for taps. Returning true
            // consumes it, which is also what stops the camera from doing anything with it.
            mapLibre.addOnMapClickListener { latLng ->
                val onTap = latestTap.value
                if (onTap == null) {
                    false
                } else {
                    onTap(GeoPoint(latLng.latitude, latLng.longitude, CoordinateSystem.GCJ02))
                    true
                }
            }
            // Only a hand-driven move hides the ordinals: a run's follow-ease is a move too, and
            // hiding the numbers once a second during a run would remove exactly the label the
            // runner is looking for. Programmatic moves and the labels share one camera value per
            // frame, so they cannot drift apart the way a free drag can.
            mapLibre.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    cameraMoving = true
                }
            }
            mapLibre.addOnCameraIdleListener {
                cameraTick++
                cameraMoving = false
                cameraIdleToken++
                mapLibre.cameraPosition.target?.let { lastCamera = it to mapLibre.cameraPosition.zoom }
            }
        }
    }

    // Keep the camera over ground that is actually drawn. The basemap has no tile fallback, so a
    // long pan would park the camera on bare background and read as "the map disappeared"
    // (docs/2026-10-31-task14-basemap.md). The bound is the bounds of the geometry on screen, so a
    // pan stops at the edge of the data; the whole campus stays reachable both ways.
    //
    // It is re-applied whenever the screen comes back to the user, because MapLibre keeps the
    // bound in the `Style`: the restyle below (and any style reload) drops it, and the camera is
    // then free to drift onto bare background again.
    var reapplyTick by remember { mutableIntStateOf(0) }
    val bounds = cameraBounds(state)
    LaunchedEffect(map, bounds, style, reapplyTick) {
        val mapLibre = map ?: return@LaunchedEffect
        mapLibre.setLatLngBoundsForCameraTarget(bounds)
        if (bounds != null) mapLibre.cameraPosition.target?.let { target ->
            mapLibre.moveCamera(CameraUpdateFactory.newLatLngZoom(target, mapLibre.cameraPosition.zoom))
        }
    }
    val lifecycleForBounds = LocalLifecycleOwner.current
    DisposableEffect(lifecycleForBounds) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reapplyTick++
        }
        lifecycleForBounds.lifecycle.addObserver(observer)
        onDispose { lifecycleForBounds.lifecycle.removeObserver(observer) }
    }

    // Restyle in place when the palette changes. The style callback re-opens the layer effects and
    // re-applies the last camera: a style document carries its own camera, so a restyle would
    // otherwise drop the runner to the default zoom.
    LaunchedEffect(map, palette) {
        val mapLibre = map ?: return@LaunchedEffect
        val initial = OfflineMapStyle.buildDocument(
            template = template,
            roads = null,
            run = OfflineMapStyle.RunLayers(),
            palette = palette,
        )
        mapLibre.setStyle(Style.Builder().fromJson(initial)) { loaded ->
            if (!mapView.isDestroyed) {
                style = loaded
                lastCamera?.let { (target, zoom) ->
                    mapLibre.moveCamera(CameraUpdateFactory.newLatLngZoom(target, zoom))
                }
                cameraTick++
            }
        }
    }

    // Basemap changes rarely (asset / Overpass cache / fence moved), so it is pushed separately
    // from the runner's 5 s GPS updates (official `setInterval(5000L)`).
    //
    // `schoolRoads` is a key, not just data: the style drops the basemap's own `highway=*` lines
    // when the school network is present, so arriving at or losing the network changes what this
    // push must contain.
    LaunchedEffect(style, state.roads, state.fences, state.schoolRoads) {
        val loaded = style ?: return@LaunchedEffect
        val basemap = OfflineMapStyle.basemapFor(state.roads, state.fences)
        val features = OfflineMapStyle.sourceFeatures(
            basemap,
            OfflineMapStyle.RunLayers(schoolRoads = state.schoolRoads),
        )
        OfflineMapStyle.BASEMAP_SOURCE_IDS.forEach { id ->
            loaded.sourceOrNull(id)?.setGeoJson(features.getValue(id))
        }
    }

    // The school network is independent of the basemap (its own geometry, its own source group),
    // so it is pushed on its own key. A school with no published network leaves the four layers
    // empty and the map exactly as it was.
    LaunchedEffect(style, state.schoolRoads) {
        val loaded = style ?: return@LaunchedEffect
        val features = OfflineMapStyle.sourceFeatures(
            null,
            OfflineMapStyle.RunLayers(schoolRoads = state.schoolRoads),
        )
        OfflineMapStyle.SCHOOL_SOURCE_IDS.forEach { id ->
            loaded.sourceOrNull(id)?.setGeoJson(features.getValue(id))
        }
    }

    LaunchedEffect(
        style,
        state.runner,
        state.accuracyMeters,
        state.checkpoints,
        state.nextCheckpoint,
        state.track,
        state.fences,
        state.waypoints,
    ) {
        val loaded = style ?: return@LaunchedEffect
        val run = OfflineMapStyle.RunLayers(
            runner = state.runner,
            accuracyMeters = state.accuracyMeters,
            checkpoints = state.checkpoints,
            track = state.track,
            fences = state.fences,
            nextCheckpoint = state.nextCheckpoint,
            waypoints = state.waypoints,
        )
        val features = OfflineMapStyle.sourceFeatures(null, run)
        OfflineMapStyle.RUN_SOURCE_IDS.forEach { id ->
            loaded.sourceOrNull(id)?.setGeoJson(features.getValue(id))
        }
    }

    LaunchedEffect(
        style,
        cameraReady,
        state.fences,
        state.checkpoints.size,
        state.track.size,
        state.roads,
        state.schoolRoads,
        state.runner,
    ) {
        val mapLibre = map ?: return@LaunchedEffect
        if (style == null || cameraReady) return@LaunchedEffect
        val points = fitPoints(latestState)
        if (points.isEmpty()) return@LaunchedEffect
        val sameSpot = points.maxOf { it.latitude } - points.minOf { it.latitude } < 1e-7 &&
            points.maxOf { it.longitude } - points.minOf { it.longitude } < 1e-7
        if (points.size == 1 || sameSpot) {
            mapLibre.moveCamera(
                CameraUpdateFactory.newLatLngZoom(points.first().toLatLng(), 17.0),
            )
        } else {
            val bounds = LatLngBounds.Builder().includes(points.map(GeoPoint::toLatLng)).build()
            mapLibre.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 48))
        }
        cameraReady = true
    }

    LaunchedEffect(style, cameraReady, state.runner, animatorScale) {
        val mapLibre = map ?: return@LaunchedEffect
        val runner = state.runner ?: return@LaunchedEffect
        if (style == null || !cameraReady) return@LaunchedEffect
        if (!followsCamera(runner, state.fences)) return@LaunchedEffect
        val requested = if (followedOnce) {
            MotionBudget.MAP_FOLLOW_MS
        } else {
            MotionBudget.MAP_FIRST_FOLLOW_MS
        }
        val duration = cameraDurationMs(animatorScale, requested)
        if (duration <= 0) {
            // Reduce motion: the SDK rejects easeCamera(…, 0), and 20 ms is not "instant" enough
            // to call instant. A plain moveCamera is the same end state with no tween at all.
            mapLibre.moveCamera(CameraUpdateFactory.newLatLng(runner.toLatLng()))
        } else {
            mapLibre.easeCamera(
                CameraUpdateFactory.newLatLng(runner.toLatLng()),
                duration,
            )
        }
        followedOnce = true
    }

    val textMeasurer = rememberTextMeasurer()
    val labels = remember(cameraTick, state.checkpoints, map, style, palette) {
        val mapLibre = map ?: return@remember emptyList()
        state.checkpoints.mapNotNull { checkpoint ->
            val point = runCatching {
                mapLibre.projection.toScreenLocation(checkpoint.point.toLatLng())
            }.getOrNull() ?: return@mapNotNull null
            CheckpointLabel(
                offset = Offset(point.x, point.y),
                ordinal = checkpoint.order,
                passed = checkpoint.passed,
            )
        }
    }
    val ordinalColor = if (Color(palette.checkpointPending.parseColor()).luminance() > 0.5f) {
        MarkerInkOnLightMarker
    } else {
        MarkerInkOnDarkMarker
    }
    val tickColor = Color(palette.markerStroke.parseColor())
    // The picked points are numbered too, but by Compose: the style carries no `text-field`, so
    // MapLibre has no glyph cache to draw a digit with.
    val waypointLabels = remember(cameraTick, state.waypoints, map, style) {
        val mapLibre = map ?: return@remember emptyList()
        state.waypoints.mapIndexedNotNull { index, point ->
            val screen = runCatching {
                mapLibre.projection.toScreenLocation(point.toLatLng())
            }.getOrNull() ?: return@mapIndexedNotNull null
            WaypointLabel(offset = Offset(screen.x, screen.y), ordinal = index + 1)
        }
    }
    val waypointInk = if (Color(palette.waypointNode.parseColor()).luminance() > 0.5f) {
        MarkerInkOnLightMarker
    } else {
        MarkerInkOnDarkMarker
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("run_map"),
    ) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )

        // Checkpoint ordinals are Compose text: the style carries no `text-field`, so MapLibre never
        // needs a glyph cache or a font download.
        //
        // The draw lambda is remembered on the things that change when the camera or the point set
        // changes. The run screen recomposes once a second for the timer, and a fresh lambda every
        // second would invalidate this layer every second; `labelAlpha.value` is read inside the
        // draw phase, so the pan fade still repaints without a recomposition.
        val onDraw: DrawScope.() -> Unit = remember(
            labels,
            waypointLabels,
            tickColor,
            ordinalColor,
            waypointInk,
            textMeasurer,
        ) {
            {
                val alpha = labelAlpha.value
                if (alpha > 0f) {
                    labels.forEach { label ->
                        if (label.passed) {
                            drawTick(
                                label.offset,
                                tickColor.copy(alpha = alpha),
                                radius = 9.dp.toPx() * 0.45f,
                            )
                        } else if (label.ordinal > 0) {
                            val layout = textMeasurer.measure(
                                text = label.ordinal.toString(),
                                style = TextStyle(
                                    fontSize = 11.sp,
                                    color = ordinalColor.copy(alpha = alpha),
                                ),
                            )
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(
                                    label.offset.x - layout.size.width / 2f,
                                    label.offset.y - layout.size.height / 2f,
                                ),
                            )
                        }
                    }
                    waypointLabels.forEach { label ->
                        val layout = textMeasurer.measure(
                            text = label.ordinal.toString(),
                            style = TextStyle(
                                fontSize = 10.sp,
                                color = waypointInk.copy(alpha = alpha),
                            ),
                        )
                        drawText(
                            textLayoutResult = layout,
                            topLeft = Offset(
                                label.offset.x - layout.size.width / 2f,
                                label.offset.y - layout.size.height / 2f,
                            ),
                        )
                    }
                }
            }
        }
        Canvas(modifier = Modifier.fillMaxSize(), onDraw = onDraw)

        // OSM's ODbL requires the credit, so it stays — but as a 2 dp-padded pill in the corner,
        // not a 12 dp grey bar lying across the bottom of the route.
        Text(
            text = OfflineMapStyle.ATTRIBUTION,
            // 12 sp, not 11: the run page's main path allows nothing below the app's smallest
            // label. It is still the smallest text on the map, which is all attribution needs.
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .background(
                    // An opaque container: this plate carries text over a satellite tile, and a
                    // 55%-transparent one let the basemap read through the glyphs.
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                )
                .padding(horizontal = 6.dp, vertical = 1.dp)
                .testTag("map_attribution"),
        )
    }
}

private data class CheckpointLabel(
    val offset: Offset,
    val ordinal: Int,
    val passed: Boolean,
)

/** One picked point's ordinal, projected to screen space for the Compose text layer. */
private data class WaypointLabel(
    val offset: Offset,
    val ordinal: Int,
)

/**
 * `Settings.Global.ANIMATOR_DURATION_SCALE`, kept current.
 *
 * The default is 1f (the system default) whenever the setting is missing or unreadable, so a
 * device that never exposed it still glides. A `ContentObserver` on the same URI means flipping
 * "Remove animations" while the app is open takes effect on the next camera move.
 */
@Composable
private fun rememberAnimatorScale(context: Context): Float {
    var scale by remember { mutableFloatStateOf(readAnimatorScale(context.contentResolver)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scale = readAnimatorScale(resolver)
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return scale
}

private fun readAnimatorScale(resolver: ContentResolver): Float = runCatching {
    Settings.Global.getFloat(
        resolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
}.getOrDefault(1f)

/**
 * A source on a *loaded* style, or null while a newer style is still loading or the document has
 * none under that id.
 *
 * MapLibre 11.13 throws `IllegalStateException("Calling getSourceAs when a newer style is
 * loading/has loaded.")` when a `Style` handle from a previous palette outlives its replacement.
 * The restyle effect hands out a fresh handle, but a source-update effect that was already running
 * can still hold the old one, so every source write goes through this guard instead of trusting
 * the reference to be current.
 */
private fun Style.sourceOrNull(id: String): GeoJsonSource? =
    runCatching { getSourceAs<GeoJsonSource>(id) }.getOrNull()

private fun readStyleTemplate(context: Context): String = runCatching {
    context.assets.open(OfflineMapStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() }
}.getOrDefault("")

private fun GeoPoint.toLatLng(): LatLng = LatLng(latitude, longitude)

/**
 * The campus the camera may stay centred on: the fence's bounds, else the basemap's own frame.
 *
 * Not the full geometry bounds: a footpath clipped 500 m out reaches further than the campus, and
 * bounding the camera by that would still let a pan leave the drawn core on screen.
 */
private fun cameraBounds(state: RunMapState): LatLngBounds? {
    val fence = state.fences.flatten().filter { it.isValid }
    val frame = if (fence.isNotEmpty()) {
        CampusRoads.Frame.of(fence)
    } else {
        state.roads?.frame ?: state.schoolRoads?.frame
    } ?: return null
    return LatLngBounds.from(frame.north, frame.east, frame.south, frame.west)
}

private fun fitPoints(state: RunMapState): List<GeoPoint> = buildList {
    val fencePoints = state.fences.flatten().filter { it.isValid }
    if (fencePoints.isNotEmpty()) {
        addAll(fencePoints)
    } else {
        state.checkpoints.forEach { add(it.point) }
        addAll(state.track)
        state.runner?.takeIf { followsCamera(it, state.fences) }?.let(::add)
        val frame = state.roads?.frame ?: state.schoolRoads?.frame
        frame?.let {
            add(GeoPoint(it.south, it.west))
            add(GeoPoint(it.north, it.east))
        }
    }
}

/** Empty fence list means offline/demo: there is nothing to be outside of, so the runner leads. */
private fun followsCamera(point: GeoPoint, fences: List<List<GeoPoint>>): Boolean =
    fences.isEmpty() || fences.any { GeoMath.contains(point, it) }

private fun String.parseColor(): Int = runCatching { android.graphics.Color.parseColor(this) }
    .getOrDefault(android.graphics.Color.WHITE)

/**
 * Ink for a checkpoint number printed on a pale marker.
 *
 * A marker has no theme role: it is drawn over a basemap, not on the app's surface, so the number
 * needs one of two inks that survive satellite imagery. Near-black rather than pure black, because
 * a 2 dp marker stroke reads better against a soft dark than against a hole.
 */
private val MarkerInkOnLightMarker = Color(0xFF141715)

/** White on a dark marker, for the same reason: the marker's fill comes from the map palette. */
private val MarkerInkOnDarkMarker = Color.White

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTick(
    center: Offset,
    color: Color,
    radius: Float,
) {
    val path = Path().apply {
        moveTo(center.x - radius, center.y + radius * 0.15f)
        lineTo(center.x - radius * 0.3f, center.y + radius * 0.75f)
        lineTo(center.x + radius, center.y - radius * 0.75f)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = radius * 0.36f, cap = StrokeCap.Round),
    )
}
