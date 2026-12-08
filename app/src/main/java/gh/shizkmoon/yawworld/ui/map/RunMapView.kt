package gh.shizkmoon.yawworld.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.ui.theme.YawMotion

/**
 * Pure-Compose campus map with the run overlay on top.
 *
 * There is no map engine and no network: the whole map is one Canvas that projects GCJ-02 geometry
 * through [MapProjection] and strokes it with the platform's own drawing calls. A campus is under
 * 2 km across, so a flat affine projection is exact enough at every zoom the camera allows, and
 * what the map needs — fills, strokes, circles, dashes — is a fraction of what a tile engine
 * ships for.
 *
 * Camera: the first frame fits the fence (or the campus frame, or the track on a history page —
 * see [MapCamera.fitted] for the subject order), then every later runner fix recentres the window
 * while the runner stays inside a fence. A fix outside every fence is drawn but does not move the
 * camera, so a cold-start cell-tower fix cannot zoom the campus away.
 *
 * Gestures: one finger pans, pinch zooms about the pinch centroid, a tap is offered to
 * [onMapTap]; rotation and tilt do not exist. The camera window is clamped so a drag cannot push
 * the drawn geometry off the canvas — the background is the only thing outside the data, and a
 * pan onto bare background reads as "the map disappeared".
 *
 * The checkpoints' and waypoints' ordinals are Compose text drawn over the map, projected through
 * the same [MapProjection] as the geometry: one transform drives both, so a label cannot drift
 * off its point the way two independent layers can. They fade out while a finger moves the map
 * and fade back in when the gesture ends.
 */
@Composable
fun RunMapView(
    state: RunMapState,
    modifier: Modifier = Modifier,
    /**
     * Called with the tapped point, already tagged GCJ-02, which is the datum the map draws in.
     *
     * Null (the default) leaves the map read-only: the tap detector still runs, but without a
     * listener a tap costs nothing and the run console's behaviour is unchanged.
     */
    onMapTap: ((GeoPoint) -> Unit)? = null,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val palette = if (dark) MapPalette.dark else MapPalette.light

    // The camera outlives recompositions: the run screen rebuilds RunMapState once a second, and
    // a camera held in composition would reset the view every tick.
    var camera by remember { mutableStateOf<MapCamera?>(null) }
    var cameraReady by remember { mutableStateOf(false) }
    // True while a finger is on the map; drives the label fade. Programmatic follow moves do not
    // hide the labels: the runner watches the ring during those.
    var gesturing by remember { mutableStateOf(false) }
    val labelAlpha = remember { Animatable(1f) }
    val latestState by rememberUpdatedState(state)
    val latestTap = rememberUpdatedState(onMapTap)

    LaunchedEffect(gesturing) {
        if (gesturing) {
            labelAlpha.snapTo(0f)
        } else {
            labelAlpha.animateTo(1f, YawMotion.effects())
        }
    }

    // Follow: when a new fix lands and the runner is inside a fence, slide the window so the
    // runner sits at the canvas centre. The jump is per-fix (one a second at most), which reads
    // as the ground moving under a stationary dot.
    LaunchedEffect(state.runner) {
        val runner = state.runner ?: return@LaunchedEffect
        val current = camera ?: return@LaunchedEffect
        if (!MapCamera.followsCamera(runner, state.fences)) return@LaunchedEffect
        if (!cameraReady) return@LaunchedEffect
        camera = current.centredOn(runner)
    }

    // The first fit: wait until the state carries something to fit on.
    LaunchedEffect(state.fences, state.schoolRoads, state.track) {
        if (cameraReady) return@LaunchedEffect
        val fit = fitPoints(latestState)
        if (fit.isEmpty()) return@LaunchedEffect
        camera = MapCamera.fitted(fit, MapCamera.fallbackFrame(latestState.schoolRoads))
        cameraReady = true
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("run_map"),
    ) {
        val textMeasurer = rememberTextMeasurer()
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // The transform detector below consumes events and never returns until this
                    // pointerInput scope is cancelled, so "a finger is down" is observed here in
                    // a parallel pass: any pressed pointer hides the ordinals, all-up fades them
                    // back in. A separate pass sees every event even when the other consumed it.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        gesturing = true
                        var anyPressed = true
                        while (anyPressed) {
                            val event = awaitPointerEvent()
                            anyPressed = event.changes.any { it.pressed }
                        }
                        gesturing = false
                    }
                }
                .pointerInput(Unit) {
                    // Pan + pinch. Rotation and tilt do not exist on this map.
                    detectTransformGestures { centroid, pan, zoomScale, _ ->
                        val current = camera ?: return@detectTransformGestures
                        if (size.width == 0 || size.height == 0) return@detectTransformGestures
                        val zoomed = current.zoomed(current.zoom * zoomScale.toDouble())
                        val moved = zoomed.pannedScreen(pan, centroid, size.width.toFloat(), size.height.toFloat())
                        camera = clampCamera(moved, latestState)
                    }
                }
                .pointerInput(latestTap) {
                    detectTapGestures { position ->
                        val current = camera ?: return@detectTapGestures
                        if (size.width == 0 || size.height == 0) return@detectTapGestures
                        val projection = MapProjection(
                            current.window,
                            size.width.toFloat(),
                            size.height.toFloat(),
                        )
                        val onTap = latestTap.value ?: return@detectTapGestures
                        onTap(projection.toWorld(position.x, position.y))
                    }
                },
            onDraw = {
                val current = camera
                drawRect(MapPalette.colorOf(palette.background))
                if (current == null) return@Canvas
                val projection = MapProjection(current.window, size.width * 1f, size.height * 1f)
                val s = latestState
                drawSchool(s.schoolRoads, projection, palette)
                drawFences(s.fences, projection, palette)
                drawAccuracy(s.runner, s.accuracyMeters, projection, palette)
                drawTrack(s.track, projection, palette)
                drawWaypoints(s.waypoints, projection, palette)
                drawCheckpoints(s.checkpoints, s.nextCheckpoint, projection, palette)
                drawRunner(s.runner, projection, palette)
                // Ordinals ride the same projection as the geometry, in the same frame: one
                // camera value drives both, so a label cannot drift off its point.
                drawOrdinals(s, projection, palette, labelAlpha.value, textMeasurer)
            },
        )
    }
}

/**
 * The fit subject list, in the order the camera opens on: a track-fit page fits the run alone,
 * the run console fits the fence, and everything else is reference.
 */
private fun fitPoints(state: RunMapState): List<GeoPoint> {
    // The history detail page fits the run itself: adding the road network's frame to the fit
    // points would zoom the campus out and shrink the recorded track into a few pixels.
    if (state.fitToTrack) return state.track
    return buildList {
        val fencePoints = state.fences.flatten().filter { it.isValid }
        if (fencePoints.isNotEmpty()) {
            addAll(fencePoints)
        } else {
            state.checkpoints.forEach { add(it.point) }
            addAll(state.track)
            addAll(state.waypoints)
            state.schoolRoads?.frame?.let {
                add(GeoPoint(it.south, it.west, gh.shizkmoon.yawworld.data.geo.CoordinateSystem.GCJ02))
                add(GeoPoint(it.north, it.east, gh.shizkmoon.yawworld.data.geo.CoordinateSystem.GCJ02))
            }
        }
    }
}

/**
 * Keep the drawn geometry on screen: a pan may not move the window's edge past the data's far
 * side, and the zoom ceiling is the camera's own. The data bounds are the fence when there is
 * one, else the school network's frame.
 */
private fun clampCamera(camera: MapCamera, state: RunMapState): MapCamera {
    val frame: GeoFrame = GeoFrame.of(state.fences.flatten().filter { it.isValid })
        ?: state.schoolRoads?.frame
        ?: return camera
    val w = camera.window
    val lat = w.latSpan
    val lon = w.lonSpan
    // Window centre: stay within the frame shrunk by half the window, so no window edge shows
    // bare background on the far side of the data.
    val centreLatMax = frame.north - lat / 2
    val centreLatMin = frame.south + lat / 2
    val centreLonMax = frame.east - lon / 2
    val centreLonMin = frame.west + lon / 2
    val cLat = w.centreLat.coerceIn(centreLatMin, maxOf(centreLatMin, centreLatMax))
    val cLon = w.centreLon.coerceIn(centreLonMin, maxOf(centreLonMin, centreLonMax))
    val halfLat = lat / 2
    val halfLon = lon / 2
    return camera.copy(
        window = MapWindow(
            south = cLat - halfLat,
            west = cLon - halfLon,
            north = cLat + halfLat,
            east = cLon + halfLon,
        ),
    )
}

// -------------------------------------------------------------------------------------------
// Layer drawing, bottom to top: school network, fences, accuracy, track, plan, checkpoints,
// runner. One function per layer, each reading only what it draws.
// -------------------------------------------------------------------------------------------

private fun DrawScope.pathFor(points: List<GeoPoint>, projection: MapProjection): Path {
    val path = Path()
    var started = false
    points.forEach { point ->
        if (!point.isValid) return@forEach
        val screen = projection.toScreen(point)
        if (!started) {
            path.moveTo(screen.x, screen.y)
            started = true
        } else {
            path.lineTo(screen.x, screen.y)
        }
    }
    return path
}

private fun DrawScope.closedPathFor(ring: List<GeoPoint>, projection: MapProjection): Path? {
    val valid = ring.filter { it.isValid }
    if (valid.size < 3) return null
    val path = Path()
    valid.forEachIndexed { index, point ->
        val screen = projection.toScreen(point)
        if (index == 0) path.moveTo(screen.x, screen.y) else path.lineTo(screen.x, screen.y)
    }
    path.close()
    return path
}

private fun DrawScope.drawSchool(
    schoolRoads: SchoolRoads?,
    projection: MapProjection,
    palette: MapPalette,
) {
    if (schoolRoads == null) return
    // Areas first: a faint wash so the plaza reads as a surface under the lines.
    schoolRoads.areas.forEach { area ->
        val path = closedPathFor(area.points, projection) ?: return@forEach
        drawPath(
            path,
            MapPalette.colorOf(palette.schoolArea).copy(alpha = 0.22f),
        )
        drawPath(
            path,
            MapPalette.colorOf(palette.schoolAreaOutline).copy(alpha = 0.4f),
            style = Stroke(width = 1.dp.toPx()),
        )
    }
    schoolRoads.roads.filterNot { it.excluded }.forEach { way ->
        drawWayLine(way.points, projection, MapPalette.colorOf(palette.schoolRoad), 2.6f.dp.toPx(), 0.85f)
    }
    schoolRoads.rings.forEach { way ->
        drawDashedWay(way.points, projection, MapPalette.colorOf(palette.schoolRing), 3f.dp.toPx(), 0.95f)
    }
    schoolRoads.roads.filter { it.excluded }.forEach { way ->
        drawDashedWay(way.points, projection, MapPalette.colorOf(palette.schoolGate), 1.8f.dp.toPx(), 0.7f)
    }
}

private fun DrawScope.drawWayLine(
    points: List<GeoPoint>,
    projection: MapProjection,
    color: Color,
    widthPx: Float,
    alpha: Float,
) {
    val valid = points.filter { it.isValid }
    if (valid.size < 2) return
    drawPath(
        pathFor(valid, projection),
        color.copy(alpha = alpha),
        style = Stroke(width = widthPx, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
    )
}

private fun DrawScope.drawDashedWay(
    points: List<GeoPoint>,
    projection: MapProjection,
    color: Color,
    widthPx: Float,
    alpha: Float,
) {
    val dashed = DashCutter.cut(points) ?: return
    dashed.segments.forEach { segment ->
        drawWayLine(segment, projection, color, widthPx, alpha)
    }
}

private fun DrawScope.drawFences(
    fences: List<List<GeoPoint>>,
    projection: MapProjection,
    palette: MapPalette,
) {
    fences.forEach { ring ->
        val path = closedPathFor(ring, projection) ?: return@forEach
        drawPath(path, MapPalette.colorOf(palette.fenceFill).copy(alpha = 0.10f))
        // The fence's edge at full opacity: a 10% wash alone disappears into the background
        // wherever the ring borders it, so the boundary gets its own line.
        drawPath(path, MapPalette.colorOf(palette.fenceStroke), style = Stroke(width = 1.6f.dp.toPx()))
    }
}

private fun DrawScope.drawAccuracy(
    runner: GeoPoint?,
    accuracyMeters: Float?,
    projection: MapProjection,
    palette: MapPalette,
) {
    val runner = runner?.takeIf { it.isValid } ?: return
    val accuracy = accuracyMeters?.takeIf { it.isFinite() && it > 0f } ?: return
    val centre = projection.toScreen(runner)
    val radiusPx = projection.metersToPixels(accuracy)
    if (radiusPx <= 0f) return
    drawCircle(
        MapPalette.colorOf(palette.accuracyFill).copy(alpha = 0.16f),
        radius = radiusPx,
        center = Offset(centre.x, centre.y),
    )
    drawCircle(
        MapPalette.colorOf(palette.accuracyStroke).copy(alpha = 0.6f),
        radius = radiusPx,
        center = Offset(centre.x, centre.y),
        style = Stroke(width = 1.dp.toPx()),
    )
}

private fun DrawScope.drawTrack(
    track: List<GeoPoint>,
    projection: MapProjection,
    palette: MapPalette,
) {
    drawWayLine(track, projection, MapPalette.colorOf(palette.track), 4.5f.dp.toPx(), 1f)
}

private fun DrawScope.drawWaypoints(
    waypoints: List<GeoPoint>,
    projection: MapProjection,
    palette: MapPalette,
) {
    // The picked route is a plan, not a recorded path: thinner than the live track and in its
    // own colour, so a glance cannot mistake one for the other.
    drawWayLine(waypoints, projection, MapPalette.colorOf(palette.waypointLine), 3f.dp.toPx(), 0.9f)
    waypoints.filter { it.isValid }.forEach { point ->
        val screen = projection.toScreen(point)
        drawCircle(MapPalette.colorOf(palette.waypointNode), 9.dp.toPx(), Offset(screen.x, screen.y))
        drawCircle(
            MapPalette.colorOf(palette.markerStroke),
            9.dp.toPx(),
            Offset(screen.x, screen.y),
            style = Stroke(width = 2.dp.toPx()),
        )
    }
}

private fun DrawScope.drawCheckpoints(
    checkpoints: List<CheckpointState>,
    nextCheckpoint: CheckpointState?,
    projection: MapProjection,
    palette: MapPalette,
) {
    checkpoints.forEach { checkpoint ->
        if (!checkpoint.point.isValid) return@forEach
        val screen = projection.toScreen(checkpoint.point)
        val color = if (checkpoint.passed) palette.checkpointPassed else palette.checkpointPending
        drawCircle(
            MapPalette.colorOf(color).copy(alpha = if (checkpoint.passed) 0.4f else 1f),
            9.dp.toPx(),
            Offset(screen.x, screen.y),
        )
        drawCircle(
            MapPalette.colorOf(palette.markerStroke),
            9.dp.toPx(),
            Offset(screen.x, screen.y),
            style = Stroke(width = 2.dp.toPx()),
        )
        // 必经点 (`isFixed`): a ring outside the dot, in the dot's own colour. Form carries the
        // difference because every checkpoint colour already means something — passed, pending,
        // and the 15 dp ring's "go here next". A passed 必经 point rings at the same faint alpha
        // as its fill.
        if (checkpoint.isFixed) {
            drawCircle(
                MapPalette.colorOf(color).copy(alpha = if (checkpoint.passed) 0.4f else 1f),
                12.dp.toPx(),
                Offset(screen.x, screen.y),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
    // The "go here" ring sits on top of every marker: stroke-only, no fill, so the pending dot
    // stays visible inside it.
    nextCheckpoint?.takeIf { !it.passed && it.point.isValid }?.let { next ->
        val screen = projection.toScreen(next.point)
        drawCircle(
            MapPalette.colorOf(palette.checkpointNext),
            15.dp.toPx(),
            Offset(screen.x, screen.y),
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}

private fun DrawScope.drawRunner(
    runner: GeoPoint?,
    projection: MapProjection,
    palette: MapPalette,
) {
    val runner = runner?.takeIf { it.isValid } ?: return
    val screen = projection.toScreen(runner)
    drawCircle(MapPalette.colorOf(palette.runnerFill), 9.dp.toPx(), Offset(screen.x, screen.y))
    drawCircle(
        MapPalette.colorOf(palette.runnerStroke),
        9.dp.toPx(),
        Offset(screen.x, screen.y),
        style = Stroke(width = 2.dp.toPx()),
    )
}

/**
 * Checkpoint and waypoint ordinals: Compose text through the same projection as the geometry.
 *
 * A passed checkpoint gets a tick instead of a number, matching the marker colour it sits on.
 */
private fun DrawScope.drawOrdinals(
    state: RunMapState,
    projection: MapProjection,
    palette: MapPalette,
    alpha: Float,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
) {
    if (alpha <= 0f) return
    val ordinalColor = MapPalette.colorOf(palette.checkpointPending).let {
        if (it.luminance() > 0.5f) MarkerInkOnLightMarker else MarkerInkOnDarkMarker
    }
    val tickColor = MapPalette.colorOf(palette.markerStroke)
    val waypointInk = MapPalette.colorOf(palette.waypointNode).let {
        if (it.luminance() > 0.5f) MarkerInkOnLightMarker else MarkerInkOnDarkMarker
    }
    state.checkpoints.forEach { checkpoint ->
        if (!checkpoint.point.isValid) return@forEach
        val screen = projection.toScreen(checkpoint.point)
        if (checkpoint.passed) {
            drawTick(Offset(screen.x, screen.y), tickColor.copy(alpha = alpha), radius = 9.dp.toPx() * 0.45f)
        } else if (checkpoint.order > 0) {
            drawCentredOrdinal(screen, checkpoint.order.toString(), textMeasurer, ordinalColor.copy(alpha = alpha), 11)
        }
    }
    state.waypoints.filter { it.isValid }.forEachIndexed { index, point ->
        val screen = projection.toScreen(point)
        drawCentredOrdinal(screen, (index + 1).toString(), textMeasurer, waypointInk.copy(alpha = alpha), 10)
    }
}

private fun DrawScope.drawCentredOrdinal(
    screen: ProjectedPoint,
    text: String,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
    color: Color,
    fontSizeSp: Int,
) {
    val layout = textMeasurer.measure(
        text = text,
        style = TextStyle(fontSize = fontSizeSp.sp, color = color),
    )
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(
            screen.x - layout.size.width / 2f,
            screen.y - layout.size.height / 2f,
        ),
    )
}

/** A projected point, named to keep the draw code readable at the call sites. */
private typealias ProjectedPoint = MapProjection.Offset2

/** Ink for an ordinal printed on a pale marker. */
private val MarkerInkOnLightMarker = Color(0xFF141715)

/** White on a dark marker: the marker's fill comes from the map palette. */
private val MarkerInkOnDarkMarker = Color.White

private fun DrawScope.drawTick(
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
