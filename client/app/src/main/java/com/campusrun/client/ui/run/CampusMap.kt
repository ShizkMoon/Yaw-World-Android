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
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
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
    // Basemap areas: buildings as a flat slab, water tinted, grounds a step lighter. Each layer
    // gets a hue of its own — the theme's primary is a green teal, so tinting water with it made
    // the lake and the lawns the same colour on device.
    val isDark = colors.surface.luminance() < 0.5f
    val buildingFill = if (isDark) Color(0xFFB9C4BE).copy(alpha = 0.55f) else Color(0xFFC8D0CA).copy(alpha = 0.85f)
    val waterFill = if (isDark) Color(0xFF2E6FA3).copy(alpha = 0.55f) else Color(0xFF5AA9D6).copy(alpha = 0.55f)
    val groundFill = colors.secondary.copy(alpha = if (isDark) 0.12f else 0.10f)
    /** Vegetation: a green the theme never uses elsewhere, so it reads as "trees", not as an accent. */
    val greenFill = if (isDark) Color(0xFF2F5D3A).copy(alpha = 0.45f) else Color(0xFF6FB271).copy(alpha = 0.55f)
    /** Roads are the reference a runner steers by: lighter than the building slabs, never grey-on-grey. */
    val roadColor = if (isDark) Color(0xFFDCE3DE) else Color(0xFF9AA7A0)
    val footColor = roadColor.copy(alpha = 0.75f)
    /** Off-limits areas: red hatch, drawn over everything except the run layers. */
    val restrictedColor = colors.error.copy(alpha = if (isDark) 0.45f else 0.35f)
    val campusStroke = colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.7f)
    val streamColor = colors.primary.copy(alpha = if (isDark) 0.45f else 0.38f)
    val areaLabelColor = colors.onSurfaceVariant.copy(alpha = 0.85f)
    // In a sequential run the first unpassed point is the only admissible arrival; it gets a ring.
    val activeId = if (sequential) checkpointStates.firstOrNull { !it.passed }?.id else null

    // The bundled basemap was generated for one campus. If the fence the server is serving now is
    // somewhere else, drawing this school's dormitories under it would look like a positioning
    // bug; show the run area alone instead. `zone.zone` is null while loading, in which case the
    // basemap is the only thing there is to draw and it is kept.
    val fenceBox = remember(zone.zone) {
        zone.zone?.boundary?.takeIf { it.isNotEmpty() }?.let { CampusRoads.Frame.of(it) }
    }
    val basemap = remember(roads, fenceBox) { roads.forFence(fenceBox) }

    // Re-fit only when the input set changes, not on every frame: the projection is cheap to
    // build but rebuilding it inside a draw pass would allocate on each animation tick.
    // The frame is the campus box, then the server's fence: roads only ever follow it, they never
    // widen it (the bundled extract carries a margin around the campus on purpose).
    val fitPoints = remember(zone, samples.size, current, basemap) {
        buildList {
            zone.zone?.boundary?.let(::addAll)
            zone.zone?.checkpoints?.forEach { add(it.point) }
            if (isEmpty()) {
                // No fence yet (loading, error, or demo): frame on the campus box itself.
                basemap.frame?.let {
                    add(GeoPoint(it.south, it.west, CoordinateSystem.GCJ02))
                    add(GeoPoint(it.north, it.east, CoordinateSystem.GCJ02))
                }
            }
            addAll(samples.map { it.point })
            // The live fix joins the fit only when it is inside the frame. On a cold start the
            // network provider can report a cell-tower fix a kilometre away; letting it into the
            // fit zoomed the map out until the campus became a smudge and the scale bar read 1 km.
            // A stray fix is still drawn — it is simply not allowed to define the view.
            current?.let { point ->
                val frame = basemap.frame
                val insideFrame = frame == null ||
                    (point.latitude in frame.south..frame.north && point.longitude in frame.west..frame.east)
                if (insideFrame || samples.isNotEmpty()) add(point)
            }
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
            run {
                drawMapBackground(colors.surfaceContainerLow)
                drawAreas(
                    roads = basemap,
                    projection = projection,
                    building = buildingFill,
                    water = waterFill,
                    green = greenFill,
                    ground = groundFill,
                )
                drawRoads(
                    roads = basemap,
                    projection = projection,
                    roadColor = roadColor,
                    footColor = footColor,
                )
                drawStreams(basemap, projection, streamColor)
            // "Not here" goes above the basemap so a path crossing it is visibly crossed out, but
            // below the fence/track/checkpoints: those are what the run itself is judged by.
            drawRestricted(basemap, projection, restrictedColor)
                // The OSM campus outline sits under the fence. Where the fence already covers it
                // the extra line is noise, so it is skipped — this is what makes the map read the
                // same on a campus whose fence is the whole university.
                drawCampusOutline(basemap, projection, zone.zone, campusStroke)
            }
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
                    outline = colors.surface,
                    // Passed points are dimmed: their ordinal is history, not an instruction.
                    alpha = if (state.passed) 0.38f else 1f,
                    highlighted = sequential && state.id == activeId,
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
            run {
                drawAttribution(
                    color = areaLabelColor,
                    // The frame's own name doubles as the ODbL attribution: OSM data has to be
                    // credited wherever it is drawn, and the map has no other line of text.
                    attribution = if (basemap.isEmpty) null else {
                        val credit = "© OpenStreetMap"
                        if (basemap.name.isBlank()) credit else "${basemap.name} · $credit"
                    },
                    textMeasurer = textMeasurer,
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
 * Basemap fill: OSM polygons (buildings, water, grounds), already GCJ-02.
 *
 * Drawn before the roads so a road edge stays visible against a building slab, and kept fairly
 * transparent because the run layers (fence, track, checkpoints) own the contrast budget.
 */
private fun DrawScope.drawAreas(
    roads: CampusRoads,
    projection: MapProjection,
    building: Color,
    water: Color,
    green: Color,
    ground: Color,
) {
    if (roads.areas.isEmpty()) return
    val box = roads.frame
    // Z-order by layer, not by file order. A nature reserve that encloses the whole campus is one
    // huge green ring; drawn last (as the OSM reply happens to list it) it tinted the lake, the
    // lawns and every building green. Vegetation is the ground the campus sits on, so it goes
    // underneath; water over it; buildings on top.
    val order = listOf("green", "ground", "water", "building")
    val sorted = roads.areas.indices.sortedBy { order.indexOf(roads.areas[it].kind).let { i -> if (i < 0) 1 else i } }
    sorted.forEach { index ->
        val area = roads.areas[index]
        if (box != null) {
            val b = roads.areaBounds[index]
            if (b[2] < box.south || b[0] > box.north || b[3] < box.west || b[1] > box.east) return@forEach
        }
        if (area.points.size < 3) return@forEach
        val path = area.toPath(projection) ?: return@forEach
        var fill = when (area.kind) {
            "building" -> building
            "water" -> water
            "green" -> green
            else -> ground
        }
        // A polygon far larger than the campus (a reserve, a district forest) is context, not a
        // place: at full strength it reads as "the whole campus is a lawn". Keep it a wash.
        if (box != null && area.kind == "green") {
            val b = roads.areaBounds[index]
            val frameArea = (box.north - box.south) * (box.east - box.west)
            val areaSize = (b[1] - b[0]) * (b[3] - b[2])
            if (frameArea > 0 && areaSize > frameArea * 3) fill = fill.copy(alpha = fill.alpha * 0.4f)
        }
        // Even-odd: an island in the lake, a courtyard in a building, stays unpainted.
        drawPath(path = path, color = fill)
    }
}

/**
 * An area's outline plus its holes, as one path.
 *
 * `PathFillType.EvenOdd` is what cuts the holes out: the inner rings are added as their own closed
 * subpaths, so the region they enclose is not filled by the outer ring either.
 */
private fun CampusRoads.Area.toPath(projection: MapProjection): Path? {
    if (points.size < 3) return null
    val path = Path()
    fun ring(ring: List<GeoPoint>) {
        ring.forEachIndexed { i, point ->
            val px = projection.toPixel(point).toOffset()
            if (i == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
        }
        path.close()
    }
    ring(points)
    holes.forEach(::ring)
    // Even-odd is what cuts the holes out: an inner ring is a separate closed subpath, so the
    // region it encloses is not filled by the outer ring either.
    path.fillType = PathFillType.EvenOdd
    return path
}

/**
 * Off-limits areas, as a red wash with diagonal hatch.
 *
 * Hatching rather than a flat fill: the streets and buildings underneath have to stay visible —
 * "this is blocked" is the message, not "here is a red rectangle". The hatch is clipped to the
 * polygon so it stops at the boundary.
 */
private fun DrawScope.drawRestricted(
    roads: CampusRoads,
    projection: MapProjection,
    color: Color,
) {
    if (roads.restricted.isEmpty()) return
    val box = roads.frame
    roads.restricted.forEach { area ->
        if (box != null) {
            val b = area.bounds()
            if (b[2] < box.south || b[0] > box.north || b[3] < box.west || b[1] > box.east) return@forEach
        }
        val path = area.toPath(projection) ?: return@forEach
        drawPath(path = path, color = color.copy(alpha = 0.10f))
        clipPath(path) {
            val step = 10f
            val diagonal = size.width + size.height
            var offset = -size.height
            while (offset < diagonal) {
                drawLine(
                    color = color,
                    start = Offset(offset, 0f),
                    end = Offset(offset + size.height, size.height),
                    strokeWidth = 1.2f,
                )
                offset += step
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.5f),
        )
    }
}

/**
 * Names on the basemap — dormitory numbers, canteens, the clinic.
 *
 * At a 260 dp canvas over ~700 m the buildings are 12–40 px wide, so text cannot fit *inside*
 * them; requiring that produced a clean but anonymous map. Instead the largest polygons are
 * The runner reads this map mid-stride: checkpoints are the only names that matter, and their
 * numbers are drawn on the points themselves. Building names were tried and removed — over a
 * 900 px campus they sat on the slabs they named and turned the map into a text field. What stays
 * is the ODbL credit, because the geometry is OSM's.
 */
private fun DrawScope.drawAttribution(
    color: Color,
    /** ODbL credit (and the campus name) drawn bottom-left; null when no basemap is shown. */
    attribution: String?,
    textMeasurer: TextMeasurer,
) {
    val credit = attribution?.let {
        textMeasurer.measure(
            it,
            TextStyle(color = color.copy(alpha = 0.55f), fontSize = 8.sp),
        )
    } ?: return
    // Bottom-left, clear of the scale bar (bottom-right) and of the buildings in the middle.
    drawText(credit, topLeft = Offset(6f, size.height - credit.size.height - 6f))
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

/**
 * The campus boundary OSM publishes (`amenity=university`), drawn only when there is no fence.
 *
 * A university polygon is usually much larger than the run area (it includes hills, lakes and
 * roads that are not runnable), and clipped to the canvas it turns into a dashed rectangle
 * crossing the buildings. The fence is the better boundary whenever the server has sent one.
 */
private fun DrawScope.drawCampusOutline(
    roads: CampusRoads,
    projection: MapProjection,
    fence: CampusZone?,
    color: Color,
) {
    // Once the server has drawn a fence, that ring *is* the campus boundary on this map. The OSM
    // outline is a much larger polygon (it includes hills and neighbouring hamlets), and clipped
    // to the canvas it reads as a stray dashed rectangle through the buildings.
    val fenceSize = fence?.boundary?.size ?: 0
    if (fenceSize >= 3) return
    val campus = roads.campus ?: return
    // Only draw an outline the canvas can actually show: an OSM polygon whose east edge merely
    // clips the frame (this campus: the university boundary mostly lies west of it) is noise.
    val frame = roads.frame ?: return
    val inside = campus.points.count {
        it.latitude in frame.south..frame.north && it.longitude in frame.west..frame.east
    }
    if (inside * 2 < campus.points.size) return
    val path = Path()
    campus.points.forEachIndexed { index, point ->
        val px = projection.toPixel(point).toOffset()
        if (index == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
    }
    path.close()
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))),
    )
}

/** Open water lines: thin, tinted, never as wide as a path — a stream is not a route. */
private fun DrawScope.drawStreams(roads: CampusRoads, projection: MapProjection, color: Color) {
    if (roads.streams.isEmpty()) return
    val box = roads.frame
    roads.streams.forEach { stream ->
        if (stream.points.size < 2) return@forEach
        if (box != null) {
            val b = stream.bounds()
            if (b[2] < box.south || b[0] > box.north || b[3] < box.west || b[1] > box.east) return@forEach
        }
        val path = Path()
        stream.points.forEachIndexed { index, point ->
            val px = projection.toPixel(point).toOffset()
            if (index == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 2.5f, cap = StrokeCap.Round),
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

/**
 * A checkpoint, as a numbered disc and nothing else.
 *
 * The map carries no names: a checkpoint is identified by its ordinal, and the point list below the
 * map is where its name (and distance) lives. On a photographic basemap a label would also be
 * unreadable without a chip, which is exactly the clutter the raster layer was chosen to avoid.
 */
private fun DrawScope.drawCheckpoint(
    state: CheckpointState,
    projection: MapProjection,
    fill: Color,
    /** Ring colour, so a marker stays a distinct dot on bright satellite imagery. */
    outline: Color,
    alpha: Float,
    highlighted: Boolean,
    textMeasurer: TextMeasurer,
) {
    val offset = projection.toPixel(state.point).toOffset()
    // White on the orange/teal accents, dark ink on the pale grey a dark theme uses for "pending":
    // the marker fill follows the theme, so the number has to follow it too.
    val ordinalColor = if (fill.luminance() > 0.5f) Color(0xFF141715) else Color.White
    // In dp, not raw px: the ordinal below is sized in sp, so circle and glyph must scale with the
    // same density (a hard-coded 7 px dot is 2.3 dp on a 3x device and could never hold a digit).
    val radius = 9.dp.toPx()
    val haloRadius = radius * 1.9f
    drawCircle(color = fill.copy(alpha = 0.18f * alpha), radius = haloRadius, center = offset)
    // The next point of a sequential run gets a ring, so "where do I go now" survives a thumbnail.
    if (highlighted) {
        drawCircle(
            color = fill,
            radius = haloRadius + radius * 0.35f,
            center = offset,
            style = Stroke(width = radius * 0.22f),
        )
    }
    drawCircle(color = fill.copy(alpha = alpha), radius = radius, center = offset)
    drawCircle(
        color = outline.copy(alpha = 0.9f * alpha),
        radius = radius,
        center = offset,
        style = Stroke(width = radius * 0.18f),
    )
    if (state.passed) {
        // A passed point shows a tick, never its ordinal: a number here would read as "go back to
        // this one", which is the misreading this marker exists to avoid.
        drawTick(
            offset = offset,
            color = ordinalColor.copy(alpha = (alpha + 0.25f).coerceAtMost(1f)),
            size = radius * 0.45f,
            width = radius * 0.18f,
        )
    } else {
        val ordinal = textMeasurer.measure(
            text = state.order.toString(),
            style = TextStyle(fontSize = 11.sp, color = ordinalColor.copy(alpha = alpha)),
        )
        drawText(
            textLayoutResult = ordinal,
            topLeft = Offset(
                offset.x - ordinal.size.width / 2f,
                offset.y - ordinal.size.height / 2f,
            ),
        )
    }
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
