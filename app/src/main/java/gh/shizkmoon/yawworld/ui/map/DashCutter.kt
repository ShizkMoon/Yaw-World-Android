package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.GeoPoint

/**
 * Dashed-line geometry shared by the renderer's ring and gate layers.
 *
 * The dash pattern is cut along the polyline's arc in **metres** and converted to screen space at
 * draw time, so the same pattern works at every zoom without re-cutting: the segments are world
 * geometry, not screen decoration.
 *
 * [dash] and [gap] are fractions of the line's total length, so a short ring and a long fence get
 * the same *number* of dashes rather than the same absolute dash length — which is what the eye
 * expects from a boundary marker, and it bounds the vertex count whatever the line's size. A dash
 * shorter than [MIN_DASH_METERS] is not worth emitting: at that point the line reads as a dotted
 * blur, so the pattern is coarsened instead.
 */
object DashCutter {

    /** One dashed polyline: world segments ready for the renderer to project and stroke. */
    data class Dashed(val segments: List<List<GeoPoint>>)

    fun cut(
        points: List<GeoPoint>,
        dash: Double = 0.06,
        gap: Double = 0.04,
    ): Dashed? {
        val valid = points.filter { it.isValid }
        if (valid.size < 2) return null
        val total = pathLengthMeters(valid)
        if (total <= 0.0) return null
        val share = (dash + gap).coerceIn(0.02, 0.5)
        val stride = (total * share).coerceAtLeast(MIN_DASH_METERS)
        val dashLength = stride * (dash / (dash + gap))
        val segments = mutableListOf<List<GeoPoint>>()
        var start = 0.0
        while (start < total) {
            val end = (start + dashLength).coerceAtMost(total)
            if (end - start > 1e-9) {
                val run = runAlong(valid, start, end)
                if (run.size >= 2) segments.add(run)
            }
            start += stride
        }
        return if (segments.isEmpty()) null else Dashed(segments)
    }

    /** Shortest dash worth drawing; below this the pattern is coarsened instead of subdivided. */
    private const val MIN_DASH_METERS = 2.0

    /**
     * The polyline's vertices between arc positions [from] and [to], with a sampled point at each
     * end. Vertices strictly inside the run are kept, so a dash that spans a corner keeps the
     * corner instead of cutting across it.
     */
    private fun runAlong(points: List<GeoPoint>, from: Double, to: Double): List<GeoPoint> {
        val run = mutableListOf(pointAt(points, from))
        var walked = 0.0
        for (index in 1 until points.size) {
            walked += gh.shizkmoon.yawworld.data.geo.GeoMath.distanceMeters(points[index - 1], points[index])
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
            val hop = gh.shizkmoon.yawworld.data.geo.GeoMath.distanceMeters(points[index - 1], points[index])
            if (walked + hop >= along) {
                val fraction = if (hop <= 0.0) 0.0 else (along - walked) / hop
                return interpolate(points[index - 1], points[index], fraction)
            }
            walked += hop
        }
        return points.last()
    }

    private fun pathLengthMeters(points: List<GeoPoint>): Double {
        var total = 0.0
        for (index in 1 until points.size) {
            total += gh.shizkmoon.yawworld.data.geo.GeoMath.distanceMeters(points[index - 1], points[index])
        }
        return total
    }

    private fun interpolate(from: GeoPoint, to: GeoPoint, fraction: Double): GeoPoint = GeoPoint(
        from.latitude + (to.latitude - from.latitude) * fraction,
        from.longitude + (to.longitude - from.longitude) * fraction,
        gh.shizkmoon.yawworld.data.geo.CoordinateSystem.GCJ02,
    )
}
