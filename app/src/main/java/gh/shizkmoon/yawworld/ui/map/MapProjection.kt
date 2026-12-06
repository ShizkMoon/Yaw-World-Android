package gh.shizkmoon.yawworld.ui.map

import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads

/**
 * World-to-screen projection for the campus map: one affine transform over a flat GCJ-02 plane.
 *
 * A campus is under 2 km across, so the earth's curvature is not visible at any zoom the map
 * allows; the projection is therefore a scale and an offset per axis, with the x axis pre-scaled by
 * the local metres-per-degree ratio so shapes are not stretched east-west. Every screen coordinate
 * and every inverse (a tap back to a [GeoPoint]) goes through here, which is what keeps the drawn
 * geometry, the projected labels and the tap targets in exact agreement — the agreement the map
 * engine used to provide through its own projection.
 *
 * The transform is built per frame from three numbers the gesture layer owns: the camera window
 * (world bounds), the canvas size (pixels), and a zoom multiplier. Nothing else may write to them.
 */
data class MapProjection(
    val window: MapWindow,
    /** Canvas width in px; an IntSize comes in as Int, widened once here. */
    val widthPx: Float,
    val heightPx: Float,
) {
    /**
     * The scale that fits the window into the canvas with a margin, in screen px per world unit
     * (world unit = the corrected degree: latitude degrees, longitude degrees shrunk by [lonAdj]).
     */
    private val scale: Float

    /** Horizontal offset in px, from the fitted window's left edge to the canvas. */
    private val offsetX: Float
    private val offsetY: Float

    /** Degrees of longitude behave like [lonAdj] degrees of latitude on the ground. */
    private val lonAdj: Double

    init {
        lonAdj = window.lonScaleFactor(window.centreLat)
        val worldW = window.lonSpan * lonAdj
        val worldH = window.latSpan
        val scaleW = if (worldW > 0) widthPx / worldW else Double.MAX_VALUE
        val scaleH = if (worldH > 0) heightPx / worldH else Double.MAX_VALUE
        scale = kotlin.math.min(scaleW, scaleH).toFloat()
        // Centre the fitted window in the canvas.
        val drawnW = (worldW * scale).toFloat()
        val drawnH = (worldH * scale).toFloat()
        offsetX = (widthPx - drawnW) / 2f
        offsetY = (heightPx - drawnH) / 2f
    }

    /** Longitude degrees → px on the x axis, including the aspect correction. */
    private fun dx(lon: Double): Float = ((lon - window.west) * lonAdj * scale).toFloat()

    /** Latitude degrees → px on the y axis (south is down). */
    private fun dy(lat: Double): Float = ((window.north - lat) * scale).toFloat()

    fun toScreen(point: GeoPoint): Offset2 =
        Offset2(offsetX + dx(point.longitude), offsetY + dy(point.latitude))

    /** The inverse: a screen tap back to the GCJ-02 point it stands on. */
    fun toWorld(x: Float, y: Float): GeoPoint {
        val lon = window.west + (x - offsetX) / (scale * lonAdj)
        val lat = window.north - (y - offsetY) / scale
        return GeoPoint(lat, lon, gh.shizkmoon.yawworld.data.geo.CoordinateSystem.GCJ02)
    }

    /** Screen px for [meters] on the ground at the window's centre. */
    fun metersToPixels(meters: Float): Float =
        (meters / MapWindow.LAT_METERS_PER_DEGREE * scale).toFloat()

    /** A plain xy pair, to keep Compose types out of this file's math. */
    data class Offset2(val x: Float, val y: Float)
}
