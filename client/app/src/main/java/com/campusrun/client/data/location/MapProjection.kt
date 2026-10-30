package com.campusrun.client.data.location

import kotlin.math.cos
import kotlin.math.max

/**
 * Minimal equirectangular ("plate carrée") projection for the hand-drawn campus map.
 *
 * No map SDK is involved: at campus scale (a few hundred metres to a few kilometres) the
 * distortion of an equirectangular projection is far below GPS noise, and the only thing the
 * canvas needs is "put this GCJ-02 coordinate at this pixel".
 *
 * The world is projected as `x = lng * cos(lat0)`, `y = -lat`, with `lat0` the centre of the
 * visible box, so kilometres east and kilometres north share one scale.
 */
class MapProjection private constructor(
    val center: GeoPoint,
    /** Metres per one unit of y (i.e. per degree of latitude). */
    private val metersPerDegree: Double,
    private val cosLat0: Double,
    /** Canvas width in pixels. */
    val widthPx: Float,
    /** Canvas height in pixels. */
    val heightPx: Float,
    /** Pixels drawn per metre. */
    val pixelsPerMeter: Float,
) {
    private val centerX = center.longitude * cosLat0
    private val centerY = -center.latitude

    /**
     * Geographic box the canvas can show, as (south, west, north, east), inflated by
     * [paddingPx] so geometry that touches the edge is not clipped early.
     *
     * Used to skip road segments that cannot contribute a pixel — the bundled basemap carries a
     * margin around the fence and most of it is off-frame at any zoom.
     */
    fun visibleBox(paddingPx: Float = 0f): DoubleArray {
        val halfWidthM = metersForPixels(widthPx / 2f + paddingPx)
        val halfHeightM = metersForPixels(heightPx / 2f + paddingPx)
        val dLat = halfHeightM / metersPerDegree
        val dLon = halfWidthM / (metersPerDegree * cosLat0)
        return doubleArrayOf(
            center.latitude - dLat,
            center.longitude - dLon,
            center.latitude + dLat,
            center.longitude + dLon,
        )
    }

    fun toPixel(point: GeoPoint): Offset2D {
        val dxDegrees = point.longitude * cosLat0 - centerX
        val dyDegrees = -point.latitude - centerY
        val dxMeters = dxDegrees * metersPerDegree
        val dyMeters = dyDegrees * metersPerDegree
        return Offset2D(
            x = (widthPx / 2f + dxMeters * pixelsPerMeter).toFloat(),
            y = (heightPx / 2f + dyMeters * pixelsPerMeter).toFloat(),
        )
    }

    /** Metres represented by [pixels] on this canvas; used for the scale bar. */
    fun metersForPixels(pixels: Float): Double = (pixels / pixelsPerMeter).toDouble()

    /**
     * A round number of metres that fits in [maxPixels], plus the pixel width it occupies.
     * Steps follow 1-2-5 × 10ⁿ so the bar always reads "20 m" / "50 m" / "100 m".
     */
    fun scaleBar(maxPixels: Float): ScaleBar {
        val maxMeters = metersForPixels(maxPixels)
        val chosen = SCALE_STEPS.lastOrNull { it <= maxMeters } ?: SCALE_STEPS.first()
        return ScaleBar(
            meters = chosen,
            pixels = (chosen * pixelsPerMeter).toFloat(),
        )
    }

    data class Offset2D(val x: Float, val y: Float)

    data class ScaleBar(val meters: Double, val pixels: Float)

    companion object {
        private const val METERS_PER_DEGREE = 111_320.0

        /** 1-2-5 × 10ⁿ, in metres. */
        internal val SCALE_STEPS = listOf(
            1.0, 2.0, 5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0, 250.0,
            500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0,
        )

        /**
         * Builds a projection that fits [points] into a [widthPx] × [heightPx] canvas with
         * [paddingPx] on every side. Falls back to a ~300 m view around the first point when the
         * spread is degenerate (single point, or every point identical).
         */
        fun fit(
            points: List<GeoPoint>,
            widthPx: Float,
            heightPx: Float,
            paddingPx: Float = 24f,
            fallbackMetersPerSide: Double = 300.0,
        ): MapProjection {
            val valid = points.filter { it.isValid }
            if (valid.isEmpty() || widthPx <= 0f || heightPx <= 0f) {
                return around(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), widthPx, heightPx, fallbackMetersPerSide)
            }
            val lat0 = valid.sumOf { it.latitude } / valid.size
            val cosLat0 = cos(Math.toRadians(lat0)).coerceAtLeast(1e-6)
            val xs = valid.map { it.longitude * cosLat0 }
            val ys = valid.map { -it.latitude }
            val spanX = (xs.max() - xs.min()) * METERS_PER_DEGREE
            val spanY = (ys.max() - ys.min()) * METERS_PER_DEGREE

            val usableW = (widthPx - 2 * paddingPx).coerceAtLeast(1f)
            val usableH = (heightPx - 2 * paddingPx).coerceAtLeast(1f)

            val metersPerPx = if (spanX <= 0.5 && spanY <= 0.5) {
                fallbackMetersPerSide / usableW.coerceAtMost(usableH)
            } else {
                max(spanX / usableW, spanY / usableH).coerceAtLeast(0.05)
            }
            val ppx = (1.0 / metersPerPx).toFloat()
            val centerLat = valid.sumOf { it.latitude } / valid.size
            val centerLng = valid.sumOf { it.longitude } / valid.size
            return MapProjection(
                center = GeoPoint(centerLat, centerLng, CoordinateSystem.GCJ02),
                metersPerDegree = METERS_PER_DEGREE,
                cosLat0 = cosLat0,
                widthPx = widthPx,
                heightPx = heightPx,
                pixelsPerMeter = ppx,
            )
        }

        /** Fixed-scale view centred on [center], used before any points exist. */
        fun around(
            center: GeoPoint,
            widthPx: Float,
            heightPx: Float,
            metersPerSide: Double = 300.0,
        ): MapProjection {
            val usable = widthPx.coerceAtMost(heightPx).coerceAtLeast(1f)
            val metersPerPx = metersPerSide / usable
            return MapProjection(
                center = center,
                metersPerDegree = METERS_PER_DEGREE,
                cosLat0 = cos(Math.toRadians(center.latitude)).coerceAtLeast(1e-6),
                widthPx = widthPx,
                heightPx = heightPx,
                pixelsPerMeter = (1.0 / metersPerPx).toFloat(),
            )
        }
    }
}
