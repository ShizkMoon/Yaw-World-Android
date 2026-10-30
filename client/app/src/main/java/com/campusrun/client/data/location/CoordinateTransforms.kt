package com.campusrun.client.data.location

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GCJ-02 ("火星坐标") ↔ WGS-84 conversion, the de-facto algorithm every Chinese map SDK ships.
 *
 * The transforms are deliberately not invertible in closed form: [wgs84ToGcj02] is the exact
 * forward routine, and [gcj02ToWgs84] is its standard iterative approximation (three passes,
 * sub-metre at campus scale). Outside China both directions are the identity — that matches the
 * behaviour of AMap/Baidu SDKs, which skip the offset abroad.
 */
object CoordinateTransforms {
    private const val PI = Math.PI
    private const val A = 6378245.0                    // Krasovsky 1940 semi-major axis
    private const val EE = 0.00669342162296594323      // eccentricity squared
    private const val X_PI = PI * 3000.0 / 180.0       // BD-09 magic constant

    fun wgs84ToGcj02(point: GeoPoint): GeoPoint {
        if (point.system == CoordinateSystem.GCJ02) return point
        if (!isInChina(point.latitude, point.longitude)) {
            return point.copy(system = CoordinateSystem.GCJ02)
        }
        val (lat, lng) = forward(point.latitude, point.longitude)
        return GeoPoint(lat, lng, CoordinateSystem.GCJ02)
    }

    fun gcj02ToWgs84(point: GeoPoint): GeoPoint {
        if (point.system == CoordinateSystem.WGS84) return point
        if (!isInChina(point.latitude, point.longitude)) {
            return point.copy(system = CoordinateSystem.WGS84)
        }
        var lat = point.latitude
        var lng = point.longitude
        repeat(3) {
            val (gLat, gLng) = forward(lat, lng)
            lat -= gLat - point.latitude
            lng -= gLng - point.longitude
        }
        return GeoPoint(lat, lng, CoordinateSystem.WGS84)
    }

    fun gcj02ToBd09(point: GeoPoint): GeoPoint {
        if (point.system != CoordinateSystem.GCJ02) return point
        val z = sqrt(point.longitude * point.longitude + point.latitude * point.latitude) +
            0.00002 * sin(point.latitude * X_PI)
        val theta = atan2(point.latitude, point.longitude) + 0.000003 * cos(point.longitude * X_PI)
        return GeoPoint(
            latitude = z * sin(theta) + 0.006,
            longitude = z * cos(theta) + 0.0065,
            system = CoordinateSystem.BD09,
        )
    }

    fun bd09ToGcj02(point: GeoPoint): GeoPoint {
        if (point.system != CoordinateSystem.BD09) return point
        val x = point.longitude - 0.0065
        val y = point.latitude - 0.006
        val z = sqrt(x * x + y * y) - 0.00002 * sin(y * X_PI)
        val theta = atan2(y, x) - 0.000003 * cos(x * X_PI)
        return GeoPoint(
            latitude = z * sin(theta),
            longitude = z * cos(theta),
            system = CoordinateSystem.GCJ02,
        )
    }

    /**
     * Coarse "inside China" test. The rectangle is the one used by every public implementation;
     * it is intentionally generous because the exact border does not matter for datum selection.
     */
    fun isInChina(latitude: Double, longitude: Double): Boolean =
        longitude in 73.66..135.05 && latitude in 3.86..53.55

    private fun forward(lat: Double, lng: Double): Pair<Double, Double> {
        val dLat = transformLat(lng - 105.0, lat - 35.0)
        val dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val outLat = lat + (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        val outLng = lng + (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return outLat to outLng
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(kotlin.math.abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(kotlin.math.abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
