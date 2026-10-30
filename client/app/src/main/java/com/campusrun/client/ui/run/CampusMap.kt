package com.campusrun.client.ui.run

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CampusZone
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.MapProjection
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.TrackSample

/**
 * Hand-drawn campus map: a polygon, checkpoints, the live position and the track so far.
 *
 * Deliberately not AMap/Baidu: those need an API key and a proprietary SDK, and this client's
 * whole point is that it carries no third-party map. An equirectangular projection is exact
 * enough at campus scale and is unit-tested in GeoMath/MapProjection tests.
 */
@Composable
fun CampusMap(
    zone: RunZoneData,
    samples: List<TrackSample>,
    current: GeoPoint?,
    checkpointStates: List<CheckpointState>,
    accuracyMeters: Float?,
    /** `policy=1`: the ordinals are a visiting order, and only the first unpassed point is "next". */
    sequential: Boolean = false,
    /** OSM campus roads, already GCJ-02. Empty = no basemap, the map still works. */
    roads: CampusRoads = CampusRoads(emptyList()),
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val trackColor = colors.primary
    val zoneStroke = colors.outline
    val zoneFill = colors.tertiary
    /** Random run: every unpassed point looks the same; its ordinal is just the listing order. */
    val randomColor = colors.secondary
    /** Sequential run, not reached yet: neutral grey, not an invitation to run there now. */
    val pendingColor = colors.onSurfaceVariant
    /** Sequential run, the one point that is next: the accent the "下一个" row already uses. */
    val activeColor = colors.primary
    val passedColor = colors.primary
    val currentColor = colors.tertiary
    val labelColor = colors.onSurface
    // In a sequential run the first unpassed point is the only admissible arrival; it gets a ring.
    val activeId = if (sequential) checkpointStates.firstOrNull { !it.passed }?.id else null

    // Re-fit only when the input set changes, not on every frame: the projection is cheap to
    // build but rebuilding it inside a draw pass would allocate on each animation tick.
    // The frame is the campus box, then the server's fence: roads only ever follow it, they never
    // widen it (the bundled extract carries a margin around the campus on purpose).
    val fitPoints = remember(zone, samples.size, current, roads) {
        buildList {
            zone.zone?.boundary?.let(::addAll)
            zone.zone?.checkpoints?.forEach { add(it.point) }
            if (isEmpty()) {
                // No fence yet (loading, error, or demo): frame on the campus box itself.
                roads.frame?.let {
                    add(GeoPoint(it.south, it.west, CoordinateSystem.GCJ02))
                    add(GeoPoint(it.north, it.east, CoordinateSystem.GCJ02))
                }
            }
            addAll(samples.map { it.point })
            current?.let { add(it) }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(260.dp)
            .testTag("campus_map"),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val projection = MapProjection.fit(fitPoints, size.width, size.height, paddingPx = 28f)
            drawMapBackground(colors.surfaceContainerLow)
            drawRoads(
                roads = roads,
                projection = projection,
                roadColor = colors.outlineVariant,
                footColor = colors.outlineVariant.copy(alpha = 0.6f),
            )
            zone.zone?.let { drawZone(it, projection, fill = zoneFill, stroke = zoneStroke) }
            drawTrack(samples, projection, trackColor)
            checkpointStates.forEach { state ->
                val fill = when {
                    state.passed -> passedColor
                    !sequential -> randomColor
                    state.id == activeId -> activeColor
                    else -> pendingColor
                }
                drawCheckpoint(
                    state = state,
                    projection = projection,
                    fill = fill,
                    // Passed points are dimmed: their ordinal is history, not an instruction.
                    alpha = if (state.passed) 0.38f else 1f,
                    highlighted = sequential && state.id == activeId,
                    labelColor = labelColor,
                    textMeasurer = textMeasurer,
                )
            }
            current?.let { point ->
                drawCurrentPosition(
                    point = point,
                    projection = projection,
                    color = currentColor,
                    accuracy = accuracyMeters,
                )
            }
            drawScaleBar(projection, colors.onSurfaceVariant, colors.outline, textMeasurer)
        }
        if (zone.isDemo) {
            Text(
                text = "演示校园区",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .testTag("campus_map_demo_badge"),
            )
        }
    }
}

private fun DrawScope.drawMapBackground(color: Color) {
    drawRoundRect(
        color = color,
        size = size,
        cornerRadius = CornerRadius(12f, 12f),
    )
}

/**
 * Basemap: OSM ways, already in GCJ-02 so they land in the same frame as the fence and the fixes.
 * Vehicular roads get a wider stroke than footways; both stay under the checkpoint layer so a road
 * never hides a point.
 */
private fun DrawScope.drawRoads(
    roads: CampusRoads,
    projection: MapProjection,
    roadColor: Color,
    footColor: Color,
) {
    if (roads.isEmpty) return
    val box = roads.frame
    roads.roads.forEachIndexed { index, road ->
        if (box != null) {
            val b = roads.roadBounds[index]
            // A way whose whole extent is outside the campus box cannot show inside the frame.
            if (b[2] < box.south || b[0] > box.north || b[3] < box.west || b[1] > box.east) return@forEachIndexed
        }
        if (road.points.size < 2) return@forEachIndexed
        val path = Path()
        road.points.forEachIndexed { index, point ->
            val px = projection.toPixel(point).toOffset()
            if (index == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
        }
        drawPath(
            path = path,
            color = if (road.isFoot) footColor else roadColor,
            style = Stroke(
                width = if (road.isFoot) 3f else 6f,
                cap = StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round,
            ),
        )
    }
}

private fun DrawScope.drawZone(
    zone: CampusZone,
    projection: MapProjection,
    fill: Color,
    stroke: Color,
) {
    if (zone.boundary.size < 3) return
    val path = Path()
    zone.boundary.forEachIndexed { index, point ->
        val px = projection.toPixel(point).toOffset()
        if (index == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
    }
    path.close()
    drawPath(path = path, color = fill.copy(alpha = 0.08f))
    drawPath(
        path = path,
        color = stroke.copy(alpha = 0.55f),
        style = Stroke(
            width = 2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
        ),
    )
}

private fun DrawScope.drawTrack(
    samples: List<TrackSample>,
    projection: MapProjection,
    color: Color,
) {
    if (samples.size < 2) return
    val path = Path()
    samples.forEachIndexed { index, sample ->
        val px = projection.toPixel(sample.point).toOffset()
        if (index == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = 5f, cap = StrokeCap.Round),
    )
    val start = projection.toPixel(samples.first().point).toOffset()
    drawCircle(color = color.copy(alpha = 0.35f), radius = 7f, center = start)
}

private fun DrawScope.drawCheckpoint(
    state: CheckpointState,
    projection: MapProjection,
    fill: Color,
    alpha: Float,
    highlighted: Boolean,
    labelColor: Color,
    textMeasurer: TextMeasurer,
) {
    val offset = projection.toPixel(state.point).toOffset()
    // White on the orange/teal accents, dark ink on the pale grey a dark theme uses for "pending":
    // the marker fill follows the theme, so the number has to follow it too.
    val ordinalColor = if (fill.luminance() > 0.5f) Color(0xFF141715) else Color.White
    // In dp, not raw px: the ordinal below is sized in sp, so circle and glyph must scale with the
    // same density (a hard-coded 7 px dot is 2.3 dp on a 3x device and could never hold a digit).
    val radius = 5.5.dp.toPx()
    val haloRadius = radius * 2f
    drawCircle(color = fill.copy(alpha = 0.18f * alpha), radius = haloRadius, center = offset)
    // The next point of a sequential run gets a ring, so "where do I go now" survives a thumbnail.
    if (highlighted) {
        drawCircle(
            color = fill,
            radius = haloRadius + radius * 0.3f,
            center = offset,
            style = Stroke(width = radius * 0.22f),
        )
    }
    drawCircle(color = fill.copy(alpha = alpha), radius = radius, center = offset)
    if (state.passed) {
        // A passed point shows a tick, never its ordinal: a number here would read as "go back to
        // this one", which is the misreading this marker exists to avoid.
        drawTick(
            offset = offset,
            color = ordinalColor.copy(alpha = (alpha + 0.25f).coerceAtMost(1f)),
            size = radius * 0.5f,
            width = radius * 0.2f,
        )
    } else {
        val ordinal = textMeasurer.measure(
            text = state.order.toString(),
            style = TextStyle(fontSize = 8.sp, color = ordinalColor.copy(alpha = alpha)),
        )
        drawText(
            textLayoutResult = ordinal,
            topLeft = Offset(
                offset.x - ordinal.size.width / 2f,
                offset.y - ordinal.size.height / 2f,
            ),
        )
    }
    val label = textMeasurer.measure(
        text = state.name,
        style = TextStyle(fontSize = 10.sp, color = labelColor.copy(alpha = (0.45f + 0.55f * alpha))),
    )
    // Draw the label just under the marker; clipping near the bottom is acceptable and cheaper
    // than a full label-placement pass.
    drawText(
        textLayoutResult = label,
        topLeft = Offset(
            x = (offset.x - label.size.width / 2f).coerceIn(4f, size.width - label.size.width - 4f),
            y = (offset.y + haloRadius + 2f).coerceAtMost(size.height - label.size.height - 4f),
        ),
    )
}

/**
 * A two-stroke check mark centred on [offset]. [size] is the half-width of the mark in px, so the
 * caller passes something proportional to the marker radius instead of a fixed pixel guess.
 */
private fun DrawScope.drawTick(offset: Offset, color: Color, size: Float, width: Float) {
    val path = Path().apply {
        moveTo(offset.x - size, offset.y + size * 0.15f)
        lineTo(offset.x - size * 0.3f, offset.y + size * 0.75f)
        lineTo(offset.x + size, offset.y - size * 0.75f)
    }
    drawPath(path = path, color = color, style = Stroke(width = width, cap = StrokeCap.Round))
}

private fun DrawScope.drawCurrentPosition(
    point: GeoPoint,
    projection: MapProjection,
    color: Color,
    accuracy: Float?,
) {
    val offset = projection.toPixel(point).toOffset()
    if (accuracy != null && !accuracy.isNaN() && accuracy > 0f) {
        val radiusPx = (accuracy.toDouble() * projection.pixelsPerMeter).toFloat().coerceIn(6f, 120f)
        drawCircle(color = color.copy(alpha = 0.14f), radius = radiusPx, center = offset)
    }
    drawCircle(color = Color.White, radius = 9f, center = offset)
    drawCircle(color = color, radius = 6f, center = offset)
}

private fun DrawScope.drawScaleBar(
    projection: MapProjection,
    textColor: Color,
    lineColor: Color,
    textMeasurer: TextMeasurer,
) {
    val bar = projection.scaleBar(maxPixels = size.width * 0.28f)
    if (bar.pixels <= 0f) return
    val left = size.width - bar.pixels - 16f
    val baseline = size.height - 18f
    drawLine(
        color = lineColor,
        start = Offset(left, baseline),
        end = Offset(left + bar.pixels, baseline),
        strokeWidth = 3f,
        cap = StrokeCap.Round,
    )
    drawLine(lineColor, Offset(left, baseline - 5f), Offset(left, baseline + 5f), strokeWidth = 3f)
    drawLine(
        lineColor,
        Offset(left + bar.pixels, baseline - 5f),
        Offset(left + bar.pixels, baseline + 5f),
        strokeWidth = 3f,
    )
    val label = textMeasurer.measure(
        text = formatScaleMeters(bar.meters),
        style = TextStyle(fontSize = 10.sp, color = textColor),
    )
    drawText(
        textLayoutResult = label,
        topLeft = Offset(
            x = left + bar.pixels / 2f - label.size.width / 2f,
            y = baseline - label.size.height - 6f,
        ),
    )
}

/** Bridges the framework-free [MapProjection.Offset2D] to a Compose draw offset. */
private fun MapProjection.Offset2D.toOffset(): Offset = Offset(x, y)

internal fun formatScaleMeters(meters: Double): String =
    if (meters >= 1000.0) "${(meters / 1000.0).toInt()} km" else "${meters.toInt()} m"
