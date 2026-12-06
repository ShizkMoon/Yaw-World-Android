package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads

/**
 * A rectangular patch of the GCJ-02 plane the renderer maps to screen coordinates with one affine
 * transform.
 *
 * [north] and [east] are inclusive maxima. At campus scale (under 2 km) latitude and longitude are
 * treated as flat axes: the metres-per-degree ratio is a constant per view, not a projection, and
 * [aspect] corrects the x axis so a shape drawn from the map reads as the same shape on the
 * ground.
 */
data class MapWindow(val south: Double, val west: Double, val north: Double, val east: Double) {

    /** Latitude span, guarded against a degenerate single point. */
    val latSpan: Double get() = (north - south).coerceAtLeast(MIN_SPAN)

    /** Longitude span, guarded the same way. */
    val lonSpan: Double get() = (east - west).coerceAtLeast(MIN_SPAN)

    /** Centre latitude, the pivot of every zoom. */
    val centreLat: Double get() = (south + north) / 2.0

    /** Centre longitude. */
    val centreLon: Double get() = (west + east) / 2.0

    /** Pixels per degree of latitude at scale 1. */
    val baseLatPixels: Double get() = BASE_VIEW_DP / latSpan

    /**
     * Meters covered by one degree of longitude at this latitude, used for the aspect correction.
     */
    fun lonMetersPerDegree(lat: Double): Double =
        LON_METERS_PER_DEGREE_EQ * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.1)

    /** Meters covered by one degree of latitude, treated as constant at campus scale. */
    fun latMetersPerDegree(lat: Double): Double =
        latSpanMeters / latSpan

    /** The window's width in meters, measured through the aspect correction. */
    val latSpanMeters: Double
        get() = latSpan * LAT_METERS_PER_DEGREE

    /**
     * Screen-space scale factor that makes one degree of longitude occupy the same screen
     * distance as one degree of latitude, so geometry is not stretched east-west.
     */
    fun lonScaleFactor(lat: Double): Double =
        lonMetersPerDegree(lat) / LAT_METERS_PER_DEGREE

    companion object {
        /** Degrees below which a window reads as one point and the map stops zooming in. */
        const val MIN_SPAN = 5e-5

        /** Screen dp the window spans at scale 1: the anchor between world and screen. */
        const val BASE_VIEW_DP = 512.0

        /** Metres in one degree of latitude, the constant the flat-earth approximation rests on. */
        const val LAT_METERS_PER_DEGREE = 110_540.0

        /** Metres in one degree of longitude at the equator. */
        const val LON_METERS_PER_DEGREE_EQ = 111_320.0
    }
}
