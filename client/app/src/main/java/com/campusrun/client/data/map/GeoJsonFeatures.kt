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
 */
internal fun schoolWayFeature(
    way: com.campusrun.client.data.location.SchoolRoads.Way,
    kind: String,
): JsonObject? = GeoJsonFeatures.line(
    way.points,
    JsonObject().apply {
        addProperty("name", way.name)
        addProperty("kind", kind)
        addProperty("excluded", way.excluded)
    },
)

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
