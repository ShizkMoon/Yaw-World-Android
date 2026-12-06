package gh.shizkmoon.yawworld.ui.map

import androidx.compose.ui.geometry.Offset
import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.geo.GeoMath
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.run.track.CheckpointState

/**
 * The camera the renderer pans and zooms: a window of the GCJ-02 plane plus the fit logic that
 * decides what the first view shows.
 *
 * Fit subject order: the fence wins when there is one (the run console's
 * subject is the area the runner must stay inside), otherwise the school network's frame; a track
 * page ([RunMapState.fitToTrack]) fits the run alone with everything else as reference. A fix
 * outside every fence is drawn but does not move the camera, so a cold-start cell-tower fix cannot
 * pull the campus away.
 */
data class MapCamera(
    val window: MapWindow,
    /** Zoom multiplier on top of the fitted window: 1 is the fit, larger is zoomed in. */
    val zoom: Double = 1.0,
) {
    /** The window shrunk around its centre by 1/zoom. */
    fun zoomed(zoom: Double): MapCamera {
        val clamped = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (clamped == this.zoom) return this
        val shrink = this.zoom / clamped
        val w = window
        val cLat = w.centreLat
        val cLon = w.centreLon
        val halfLat = w.latSpan * shrink / 2.0
        val halfLon = w.lonSpan * shrink / 2.0
        return copy(
            window = MapWindow(
                south = cLat - halfLat,
                west = cLon - halfLon,
                north = cLat + halfLat,
                east = cLon + halfLon,
            ),
            zoom = clamped,
        )
    }

    /** The window translated by a screen-space drag, converted back through the window's own scale. */
    fun pannedBy(latDegrees: Double, lonDegrees: Double): MapCamera {
        val w = window
        val shifted = MapWindow(
            south = w.south + latDegrees,
            west = w.west + lonDegrees,
            north = w.north + latDegrees,
            east = w.east + lonDegrees,
        )
        return copy(window = shifted)
    }

    /**
     * The window shifted so [point] sits at the canvas centre: the run follow. The degrees-per-
     * pixel conversion uses the window's own spans, so the shift is exact at any zoom.
     */
    fun centredOn(point: GeoPoint): MapCamera {
        val w = window
        val dLat = point.latitude - w.centreLat
        val dLon = point.longitude - w.centreLon
        return pannedBy(dLat, dLon)
    }

    /**
     * The window panned by a screen-space [pan] drag: a gesture where the ground follows the
     * finger. A pixel on screen is always the same fraction of the window, so the conversion is
     * window-span / canvas-size, independent of the projection's margin.
     */
    fun pannedScreen(pan: Offset, centroid: Offset, widthPx: Float, heightPx: Float): MapCamera {
        val w = window
        // Screen y grows downward while latitude grows northward, so +pan.y already mirrors into
        // the correct +lat shift. Screen x and longitude grow the same way, so the x shift must
        // negate: dragging right moves the window west for the ground to follow the finger.
        val dLat = pan.y / heightPx * w.latSpan
        val dLon = -pan.x / widthPx * w.lonSpan / w.lonScaleFactor(w.centreLat)
        return pannedBy(dLat, dLon)
    }

    companion object {
        /** The fit never zooms the campus smaller than this fraction of its natural size. */
        const val MIN_ZOOM = 0.5

        /** Zoom-in ceiling: one street block still fills the screen, but degrees stop shrinking. */
        const val MAX_ZOOM = 64.0

        /**
         * The window a camera opens on, fit to [fitPoints] — or [frame] when the points cannot
         * define a view (empty, or a single spot).
         */
        fun fitted(points: List<GeoPoint>, frame: GeoFrame?): MapCamera {
            val valid = points.filter { it.isValid }
            if (valid.isEmpty()) {
                return frame?.let(::fromFrame) ?: MapCamera(MapWindow(0.0, 0.0, 1.0, 1.0))
            }
            val f = GeoFrame.of(valid)
            return fromFrame(f ?: frame ?: return MapCamera(MapWindow(0.0, 0.0, 1.0, 1.0)))
        }

        /** A camera whose window is [frame] padded by one quarter so edges have breathing room. */
        fun fromFrame(frame: GeoFrame): MapCamera {
            val padLat = (frame.north - frame.south) * 0.25 + MIN_SPAN_PAD
            val padLon = (frame.east - frame.west) * 0.25 + MIN_SPAN_PAD
            return MapCamera(
                window = MapWindow(
                    south = frame.south - padLat,
                    west = frame.west - padLon,
                    north = frame.north + padLat,
                    east = frame.east + padLon,
                ),
            )
        }

        private const val MIN_SPAN_PAD = 1e-4

        /** The frame a map with no fence should fall back to: the school network's. */
        fun fallbackFrame(schoolRoads: SchoolRoads?): GeoFrame? = schoolRoads?.frame

        /** Whether [point] lies inside any of [fences] (open rings); empty fences mean "always". */
        fun followsCamera(point: GeoPoint, fences: List<List<GeoPoint>>): Boolean =
            fences.isEmpty() || fences.any { GeoMath.contains(point, it) }
    }
}
