package com.campusrun.client.data.map

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * GeoJSON shapes from the app's [GeoPoint] lists — the only place the axis order is handled.
 *
 * GeoJSON is `[lon, lat]`; [GeoPoint] is latitude-first, and every feature the style emits goes
 * through here. A swap would put the whole campus in the wrong hemisphere without failing anywhere,
 * so the conversion is kept in one file rather than repeated per layer group (basemap, school
 * network, run) — which is exactly what it was before this split: three copies of the same four
 * helpers, one per group, all needing to agree.
 *
 * Datum is not touched: every point is already GCJ-02, and the renderer treats what it is given as
 * ordinary lat/lon.
 */
internal object GeoJsonFeatures {

    fun feature(type: String, coordinates: com.google.gson.JsonElement, properties: JsonObject): JsonObject =
        JsonObject().apply {
            addProperty("type", "Feature")
            add("geometry", JsonObject().apply {
                addProperty("type", type)
                add("coordinates", coordinates)
            })
            add("properties", properties)
        }

    fun collection(features: List<JsonObject>): String =
        JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", JsonArray().apply { features.forEach { add(it) } })
        }.toString()

    fun line(points: List<GeoPoint>, properties: JsonObject): JsonObject? {
        val valid = points.filter { it.isValid }
        if (valid.size < 2) return null
        return feature("LineString", coordinates(valid), properties)
    }

    /**
     * [points] as one `MultiLineString` whose segments alternate on/off along the path — a dashed
     * line built out of geometry.
     *
     * **Why not `line-dasharray`.** This build of MapLibre (11.13.0) drops any layer that carries
     * that property: measured on the emulator, a layer drawing 21 841 pixels of road disappeared
     * to 0 the moment a `line-dasharray` was added to its paint, and the school network's ring and
     * gate layers — the two dashed ones — never drew at all while the solid road layer beside them
     * did. The dash array is not honoured and the whole layer is rejected with it, so a dashed
     * line has to be emitted as separate segments.
     *
     * [dash] and [gap] are fractions of the line's total length, so a short ring and a long fence
     * get the same *number* of dashes rather than the same absolute dash length — which is what the
     * eye expects from a boundary marker, and it bounds the vertex count whatever the line's size.
     *
     * A dash that would be shorter than a pixel is not worth emitting: at that point the line reads
     * as a dotted blur, so the pattern is coarsened instead. That is the only place the fractions
     * are overridden, and it is why [MIN_DASH_METERS] exists.
     */
    fun dashedLine(
        points: List<GeoPoint>,
        properties: JsonObject,
        dash: Double = 0.06,
        gap: Double = 0.04,
    ): JsonObject? {
        val valid = points.filter { it.isValid }
        if (valid.size < 2) return null
        val total = pathLengthMeters(valid)
        if (total <= 0.0) return null
        // Fractions of the total, so the dash count is a property of the *pattern* and not of the
        // line's length. `MIN_DASH_METERS` is the floor: below it the dashes stop reading as
        // dashes, so the pattern is coarsened rather than multiplied into thousands of segments.
        val share = (dash + gap).coerceIn(0.02, 0.5)
        val stride = (total * share).coerceAtLeast(MIN_DASH_METERS)
        val dashLength = stride * (dash / (dash + gap))
        // The dashes are the runs `[0, dash]`, `[stride, stride + dash]`, … along the arc. Emitting
        // each run as its own LineString is the whole algorithm; there is no per-hop phase state to
        // get wrong because every run is resolved by absolute arc position.
        val segments = JsonArray()
        var start = 0.0
        while (start < total) {
            val end = (start + dashLength).coerceAtMost(total)
            if (end - start > 1e-9) {
                val run = runAlong(valid, start, end)
                if (run.size >= 2) segments.add(coordinates(run))
            }
            start += stride
        }
        if (segments.size() == 0) return null
        return feature("MultiLineString", segments, properties)
    }

    /** Shortest dash worth drawing; below this the pattern is coarsened instead of subdivided. */
    private const val MIN_DASH_METERS = 2.0

    /**
     * The polyline's vertices between arc positions [from] and [to], with a sampled point at each
     * end.
     *
     * Vertices strictly inside the run are kept, so a dash that spans a corner keeps the corner
     * instead of cutting across it.
     */
    private fun runAlong(points: List<GeoPoint>, from: Double, to: Double): List<GeoPoint> {
        val run = mutableListOf(pointAt(points, from))
        var walked = 0.0
        for (index in 1 until points.size) {
            walked += distanceMeters(points[index - 1], points[index])
            if (walked > from + 1e-9 && walked < to - 1e-9) {
                run.add(points[index])
            }
            if (walked >= to) break
        }
        run.add(pointAt(points, to))
        return run
    }

    /** The point [along] metres down the polyline. */
    private fun pointAt(points: List<GeoPoint>, along: Double): GeoPoint {
        if (along <= 0.0) return points.first()
        var walked = 0.0
        for (index in 1 until points.size) {
            val hop = distanceMeters(points[index - 1], points[index])
            if (walked + hop >= along) {
                val fraction = if (hop <= 0.0) 0.0 else (along - walked) / hop
                return interpolate(points[index - 1], points[index], fraction)
            }
            walked += hop
        }
        return points.last()
    }

    /** Total length of a polyline in metres. */
    private fun pathLengthMeters(points: List<GeoPoint>): Double {
        var total = 0.0
        for (index in 1 until points.size) {
            total += distanceMeters(points[index - 1], points[index])
        }
        return total
    }

    /** Haversine on the same sphere as `GeoMath.distanceMeters`. */
    private fun distanceMeters(from: GeoPoint, to: GeoPoint): Double =
        com.campusrun.client.data.location.GeoMath.distanceMeters(from, to)

    /** The point [fraction] of the way from [from] to [to], on a straight lat/lng interpolation. */
    private fun interpolate(from: GeoPoint, to: GeoPoint, fraction: Double): GeoPoint = GeoPoint(
        from.latitude + (to.latitude - from.latitude) * fraction,
        from.longitude + (to.longitude - from.longitude) * fraction,
        CoordinateSystem.GCJ02,
    )

    fun polygon(
        ring: List<GeoPoint>,
        holes: List<List<GeoPoint>>,
        properties: JsonObject,
    ): JsonObject? {
        val outer = closedRing(ring) ?: return null
        val coordinates = JsonArray()
        coordinates.add(coordinates(outer))
        holes.forEach { hole ->
            closedRing(hole)?.let { coordinates.add(coordinates(it)) }
        }
        return feature("Polygon", coordinates, properties)
    }

    fun point(point: GeoPoint): JsonObject? {
        if (!point.isValid) return null
        return feature("Point", position(point), JsonObject())
    }

    fun coordinates(points: List<GeoPoint>): JsonArray = JsonArray().apply {
        points.forEach { add(position(it)) }
    }

    fun position(point: GeoPoint): JsonArray = JsonArray().apply {
        add(point.longitude)
        add(point.latitude)
    }

    /**
     * [ring] as a GeoJSON closed ring, or null when it cannot form a polygon.
     *
     * GeoJSON wants a repeated first position; the app stores open GCJ-02 rings. The closing vertex
     * is added here, once.
     */
    fun closedRing(ring: List<GeoPoint>): List<GeoPoint>? {
        val valid = ring.filter { it.isValid }
        if (valid.size < 3) return null
        val closed = if (valid.first() == valid.last()) valid else valid + valid.first()
        return closed.takeIf { it.size >= 4 }
    }
}

/**
 * One `campus-nav` way as a line, tagged with what it is.
 *
 * [kind] is `road`, `ring` or `gate` — the gate roads are the ones the server marks
 * `random_exclude` and never picks, which is why they are a layer of their own rather than being
 * folded into the roads.
 *
 * **Rings and gates are emitted as dashes.** Their layers are the two the style used to mark with
 * `line-dasharray`, which this MapLibre build rejects outright (see [GeoJsonFeatures.dashedLine]),
 * so the dash is geometry here. Roads stay solid: they are the network the plan follows, and a
 * dashed road would read as "not usable".
 */
internal fun schoolWayFeature(
    way: com.campusrun.client.data.location.SchoolRoads.Way,
    kind: String,
): JsonObject? {
    val properties = JsonObject().apply {
        addProperty("name", way.name)
        addProperty("kind", kind)
        addProperty("excluded", way.excluded)
    }
    return if (kind == "road") {
        GeoJsonFeatures.line(way.points, properties)
    } else {
        // A ring is a boundary and a gate is a road the generator never picks: both are "context,
        // not path", and both were dashed before this build stopped honouring the property.
        GeoJsonFeatures.dashedLine(way.points, properties)
    }
}

/**
 * A circle of [radiusMeters] around [center], as a polygon so it renders in one fill layer.
 *
 * Used for the GPS accuracy disc; it lives here because it is geometry, not style.
 */
internal fun accuracyRing(center: GeoPoint, radiusMeters: Float): JsonObject? {
    if (!center.isValid) return null
    val lat = center.latitude
    val dLat = radiusMeters / 110_540.0
    val dLon = radiusMeters / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(1e-6))
    val ring = (0 until 32).map { step ->
        val angle = 2.0 * kotlin.math.PI * step / 32.0
        GeoPoint(
            lat + dLat * kotlin.math.sin(angle),
            center.longitude + dLon * kotlin.math.cos(angle),
            CoordinateSystem.GCJ02,
        )
    }
    return GeoJsonFeatures.polygon(ring, emptyList(), JsonObject())
}
