package com.campusrun.client.ui.map

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.map.OfflineMapStyle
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
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val palette = if (dark) OfflineMapStyle.Palette.dark else OfflineMapStyle.Palette.light
    val template = remember(context) { readStyleTemplate(context) }

    // The MapView lives for the whole screen: it is created once and restyled in place when the
    // palette changes. Recreating it on a theme flip puts a fresh SurfaceView into the AndroidView
    // slot, and the replacement paints over the Compose checkpoint-ordinal canvas.
    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        val options = MapLibreMapOptions()
            .compassEnabled(false)
            .logoEnabled(false)
            .attributionEnabled(false)
        MapView(context, options).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    // The first fix fits the fence; every later camera change updates `lastCamera`, which is
    // re-applied after a restyle in case MapLibre resets the camera with the new style.
    var cameraReady by remember { mutableStateOf(false) }
    var lastCamera by remember { mutableStateOf<Pair<LatLng, Double>?>(null) }
    var cameraTick by remember { mutableIntStateOf(0) }
    val latestState by rememberUpdatedState(state)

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
            mapLibre.addOnCameraMoveListener { cameraTick++ }
            mapLibre.addOnCameraIdleListener {
                cameraTick++
                mapLibre.cameraPosition.target?.let { lastCamera = it to mapLibre.cameraPosition.zoom }
            }
        }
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
    // from the 1 Hz runner updates.
    LaunchedEffect(style, state.roads, state.fences) {
        val loaded = style ?: return@LaunchedEffect
        val basemap = OfflineMapStyle.basemapFor(state.roads, state.fences)
        val features = OfflineMapStyle.sourceFeatures(basemap, OfflineMapStyle.RunLayers())
        OfflineMapStyle.BASEMAP_SOURCE_IDS.forEach { id ->
            loaded.getSourceAs<GeoJsonSource>(id)?.setGeoJson(features.getValue(id))
        }
    }

    LaunchedEffect(
        style,
        state.runner,
        state.accuracyMeters,
        state.checkpoints,
        state.track,
        state.fences,
    ) {
        val loaded = style ?: return@LaunchedEffect
        val run = OfflineMapStyle.RunLayers(
            runner = state.runner,
            accuracyMeters = state.accuracyMeters,
            checkpoints = state.checkpoints,
            track = state.track,
            fences = state.fences,
        )
        val features = OfflineMapStyle.sourceFeatures(null, run)
        OfflineMapStyle.RUN_SOURCE_IDS.forEach { id ->
            loaded.getSourceAs<GeoJsonSource>(id)?.setGeoJson(features.getValue(id))
        }
    }

    LaunchedEffect(
        style,
        cameraReady,
        state.fences,
        state.checkpoints.size,
        state.track.size,
        state.roads,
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

    LaunchedEffect(style, cameraReady, state.runner) {
        val mapLibre = map ?: return@LaunchedEffect
        val runner = state.runner ?: return@LaunchedEffect
        if (style == null || !cameraReady) return@LaunchedEffect
        if (!followsCamera(runner, state.fences)) return@LaunchedEffect
        mapLibre.easeCamera(CameraUpdateFactory.newLatLng(runner.toLatLng()), 600)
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
        Color(0xFF141715)
    } else {
        Color.White
    }
    val tickColor = Color(palette.markerStroke.parseColor())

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
        Canvas(modifier = Modifier.fillMaxSize()) {
            labels.forEach { label ->
                if (label.passed) {
                    drawTick(label.offset, tickColor, radius = 9.dp.toPx() * 0.45f)
                } else if (label.ordinal > 0) {
                    val layout = textMeasurer.measure(
                        text = label.ordinal.toString(),
                        style = TextStyle(fontSize = 11.sp, color = ordinalColor),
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

        Text(
            text = OfflineMapStyle.ATTRIBUTION,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .background(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

private data class CheckpointLabel(
    val offset: Offset,
    val ordinal: Int,
    val passed: Boolean,
)

private fun readStyleTemplate(context: Context): String = runCatching {
    context.assets.open(OfflineMapStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() }
}.getOrDefault("")

private fun GeoPoint.toLatLng(): LatLng = LatLng(latitude, longitude)

private fun fitPoints(state: RunMapState): List<GeoPoint> = buildList {
    val fencePoints = state.fences.flatten().filter { it.isValid }
    if (fencePoints.isNotEmpty()) {
        addAll(fencePoints)
    } else {
        state.checkpoints.forEach { add(it.point) }
        addAll(state.track)
        state.runner?.takeIf { followsCamera(it, state.fences) }?.let(::add)
        state.roads?.frame?.let { frame ->
            add(GeoPoint(frame.south, frame.west))
            add(GeoPoint(frame.north, frame.east))
        }
    }
}

/** Empty fence list means offline/demo: there is nothing to be outside of, so the runner leads. */
private fun followsCamera(point: GeoPoint, fences: List<List<GeoPoint>>): Boolean =
    fences.isEmpty() || fences.any { GeoMath.contains(point, it) }

private fun String.parseColor(): Int = runCatching { android.graphics.Color.parseColor(this) }
    .getOrDefault(android.graphics.Color.WHITE)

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
