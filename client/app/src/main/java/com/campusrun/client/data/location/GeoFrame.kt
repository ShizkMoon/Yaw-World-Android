package com.campusrun.client.data.location

import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.CoordinateSystem

/**
 * The bounding box of a campus, (south, west, north, east), in GCJ-02.
 *
 * It used to live on `CampusRoads` as the basemap's frame; the basemap is gone, and what remains
 * is the geometry the run chain and the school network are keyed by: the server's fence has one,
 * and `campus-nav` publishes one per school document.
 */
data class GeoFrame(val south: Double, val west: Double, val north: Double, val east: Double) {
    companion object {
        fun of(points: List<GeoPoint>): GeoFrame? {
            if (points.isEmpty()) return null
            return GeoFrame(
                south = points.minOf { it.latitude },
                west = points.minOf { it.longitude },
                north = points.maxOf { it.latitude },
                east = points.maxOf { it.longitude },
            )
        }

        /**
         * Two boxes are the same campus when either contains the other's centre, or when their
         * centres are within [SAME_CAMPUS_METERS].
         *
         * Identity, not similarity: a fence that moved by a street and a university outline that
         * encloses the run area are the same place. Two campuses in one city never satisfy it.
         */
        fun sameCampus(a: GeoFrame, b: GeoFrame): Boolean {
            fun centre(frame: GeoFrame) = GeoPoint(
                latitude = (frame.south + frame.north) / 2,
                longitude = (frame.west + frame.east) / 2,
                system = CoordinateSystem.GCJ02,
            )
            fun contains(frame: GeoFrame, point: GeoPoint): Boolean =
                point.latitude in frame.south..frame.north && point.longitude in frame.west..frame.east

            val centreA = centre(a)
            val centreB = centre(b)
            return contains(a, centreB) || contains(b, centreA) ||
                GeoMath.distanceMeters(centreA, centreB) <= SAME_CAMPUS_METERS
        }

        /** Centres closer than this are one campus even when neither box contains the other. */
        const val SAME_CAMPUS_METERS = 1_000.0
    }
}
