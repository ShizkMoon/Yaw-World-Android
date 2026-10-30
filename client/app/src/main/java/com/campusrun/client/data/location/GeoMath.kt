package com.campusrun.client.data.location

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Sphere/plane helpers. Everything here is datum-agnostic: mix only points with one datum. */
object GeoMath {
    private const val EARTH_RADIUS_METERS = 6_371_008.8

    /** Rejects the classic "no fix yet" values as well as out-of-range input. */
    fun isPlausible(latitude: Double, longitude: Double): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (latitude < -90.0 || latitude > 90.0) return false
        if (longitude < -180.0 || longitude > 180.0) return false
        // (0, 0) is in the Gulf of Guinea and is what broken providers emit before a fix.
        if (latitude == 0.0 && longitude == 0.0) return false
        return true
    }

    /** Great-circle distance in metres (haversine). Accurate to ~0.5 % at campus scale. */
    fun distanceMeters(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLat = lat2 - lat1
        val dLng = Math.toRadians(to.longitude - from.longitude)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from [from] to [to], degrees clockwise from north in [0, 360). */
    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLng = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        return ((Math.toDegrees(atan2(y, x)) % 360.0) + 360.0) % 360.0
    }

    /** 8-point compass label, Chinese, for the "哪个方向" line in the UI. */
    fun compassLabel(bearingDegrees: Double): String {
        val labels = listOf("北", "东北", "东", "东南", "南", "西南", "西", "西北")
        val index = (((bearingDegrees % 360.0 + 360.0) % 360.0 + 22.5) / 45.0).toInt() % labels.size
        return labels[index]
    }

    /**
     * Path length of a polyline, skipping segments longer than [maxGapMeters] — a GPS jump across
     * a campus counts as noise, not as distance run.
     */
    fun pathLengthMeters(
        points: List<GeoPoint>,
        maxGapMeters: Double = 150.0,
    ): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (index in 1 until points.size) {
            val step = distanceMeters(points[index - 1], points[index])
            if (step <= maxGapMeters) total += step
        }
        return total
    }

    /** Vertex average. Good enough to centre a map preview; not an area centroid. */
    fun centroid(ring: List<GeoPoint>): GeoPoint {
        require(ring.isNotEmpty()) { "empty ring" }
        return GeoPoint(
            latitude = ring.sumOf { it.latitude } / ring.size,
            longitude = ring.sumOf { it.longitude } / ring.size,
            system = ring.first().system,
        )
    }

    /**
     * Even-odd ray casting on a local equirectangular projection. `ring` must not repeat its first
     * vertex; a repeated vertex is tolerated (it only adds a degenerate edge).
     */
    fun contains(point: GeoPoint, ring: List<GeoPoint>): Boolean {
        if (ring.size < 3) return false
        val lat0 = ring.first().latitude
        val cosLat = cos(Math.toRadians(lat0)).coerceAtLeast(1e-6)
        fun px(p: GeoPoint) = p.longitude * cosLat
        fun py(p: GeoPoint) = p.latitude
        val x = px(point)
        val y = py(point)
        var inside = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val xi = px(ring[i]); val yi = py(ring[i])
            val xj = px(ring[j]); val yj = py(ring[j])
            val intersects = ((yi > y) != (yj > y)) &&
                (x < (xj - xi) * (y - yi) / (yj - yi) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    /** Shortest distance from [point] to the ring, 0 inside. Vertex-or-segment minimum. */
    fun distanceToPolygonEdge(point: GeoPoint, ring: List<GeoPoint>): Double {
        if (ring.isEmpty()) return Double.NaN
        if (ring.size == 1) return distanceMeters(point, ring.first())
        if (contains(point, ring)) return 0.0
        var best = Double.MAX_VALUE
        var j = ring.lastIndex
        for (i in ring.indices) {
            best = minOf(best, distanceToSegmentMeters(point, ring[j], ring[i]))
            j = i
        }
        return best
    }

    /** Closest point on the ring to [point]; used to aim the "walk this way" arrow. */
    fun nearestPointOnPolygon(point: GeoPoint, ring: List<GeoPoint>): GeoPoint {
        require(ring.isNotEmpty()) { "empty ring" }
        if (ring.size == 1) return ring.first()
        var bestPoint = ring.first()
        var bestDistance = Double.MAX_VALUE
        var j = ring.lastIndex
        for (i in ring.indices) {
            val candidate = closestPointOnSegment(point, ring[j], ring[i])
            val distance = distanceMeters(point, candidate)
            if (distance < bestDistance) {
                bestDistance = distance
                bestPoint = candidate
            }
            j = i
        }
        return bestPoint
    }

    /** Distance from a point to a segment, in metres, via the local tangent plane. */
    fun distanceToSegmentMeters(point: GeoPoint, a: GeoPoint, b: GeoPoint): Double =
        distanceMeters(point, closestPointOnSegment(point, a, b))

    private fun closestPointOnSegment(point: GeoPoint, a: GeoPoint, b: GeoPoint): GeoPoint {
        val cosLat = cos(Math.toRadians(a.latitude)).coerceAtLeast(1e-6)
        val ax = a.longitude * cosLat; val ay = a.latitude
        val bx = b.longitude * cosLat; val by = b.latitude
        val px = point.longitude * cosLat; val py = point.latitude
        val dx = bx - ax; val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared < 1e-18) return a
        var t = ((px - ax) * dx + (py - ay) * dy) / lengthSquared
        t = t.coerceIn(0.0, 1.0)
        return GeoPoint(ay + t * dy, (ax + t * dx) / cosLat, a.system)
    }
}
