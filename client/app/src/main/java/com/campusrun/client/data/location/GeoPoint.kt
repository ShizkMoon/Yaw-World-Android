package com.campusrun.client.data.location

/**
 * A WGS-84 or GCJ-02 coordinate pair, tagged so a value can never be silently treated as the
 * wrong datum. Android's Location API and GNSS hardware report WGS-84; Chinese map providers and
 * the campus-run backend speak GCJ-02, and the two differ by roughly 300–700 m in the mainland.
 */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
    val system: CoordinateSystem = CoordinateSystem.WGS84,
    /**
     * Height above the WGS-84 ellipsoid, in metres, exactly as the platform reported it (Android
     * documents `Location.getAltitude()` as "meters above the WGS 84 reference ellipsoid"). Not
     * orthometric height and not pressure altitude. [Double.NaN] when the provider did not supply
     * one — the official app's 高德 callback fills the same value into `MyLocation.bdA`, which is
     * what `totalAscent` is computed from, so a missing altitude there is a missing altitude here
     * too rather than a fabricated zero.
     *
     * Datum shifts leave it untouched: GCJ-02/BD-09 are planar offsets with no vertical component.
     */
    val altitudeMeters: Double = Double.NaN,
) {
    val isValid: Boolean
        get() = GeoMath.isPlausible(latitude, longitude)

    /** Same position, re-tagged. Only call this when the datum is genuinely known. */
    fun asSystem(target: CoordinateSystem): GeoPoint =
        if (system == target) this else copy(system = target)

    override fun toString(): String = "GeoPoint($latitude, $longitude, $system)"
}

enum class CoordinateSystem {
    /** GPS / GNSS native output. What [android.location.Location] hands back. */
    WGS84,

    /** 国测局坐标。高德、腾讯、以及本项目服务端的轨迹字段。 */
    GCJ02,

    /** 百度坐标。仅在确认接入百度 SDK 时使用。 */
    BD09,
}
