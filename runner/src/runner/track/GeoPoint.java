package runner.track;

/**
 * One coordinate pair with the datum it is expressed in.
 *
 * The run fence arrives with both datums per vertex (`glon/glat` GCJ-02, `lon/lat` BD-09), the
 * track rows are written in GCJ-02 (`coorType: "gcj02"`), and `fivePointJson` carries BD-09 in
 * `lat/lon` next to GCJ-02 in `glat/glon`. Keeping the datum on the value stops the two from being
 * swapped silently, which is the one error this project has already made once
 * (`analysis/findings/2026-10-30-coordinate-pair-glon-lat.md`).
 */
public final class GeoPoint {
    /** Mean Earth radius used by the official client's haversine. */
    public static final double EARTH_RADIUS_METERS = 6371008.8;

    private static final double X_PI = Math.PI * 3000.0 / 180.0;

    public enum Datum {
        GCJ02,
        BD09
    }

    public final double latitude;
    public final double longitude;
    public final Datum datum;

    public GeoPoint(double latitude, double longitude, Datum datum) {
        this.latitude = latitude;
        this.longitude = longitude;
        this.datum = datum;
    }

    /** Haversine distance, metres. */
    public static double distanceMeters(GeoPoint from, GeoPoint to) {
        double lat1 = Math.toRadians(from.latitude);
        double lat2 = Math.toRadians(to.latitude);
        double dLat = lat2 - lat1;
        double dLng = Math.toRadians(to.longitude - from.longitude);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1.0, Math.max(0.0, h))));
    }

    /** Initial bearing, degrees clockwise from north in [0, 360). */
    public static double bearingDegrees(GeoPoint from, GeoPoint to) {
        double lat1 = Math.toRadians(from.latitude);
        double lat2 = Math.toRadians(to.latitude);
        double dLng = Math.toRadians(to.longitude - from.longitude);
        double y = Math.sin(dLng) * Math.cos(lat2);
        double x = Math.cos(lat1) * Math.sin(lat2) - Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLng);
        return ((Math.toDegrees(Math.atan2(y, x)) % 360.0) + 360.0) % 360.0;
    }

    /** GCJ-02 to BD-09, the same arithmetic as `CoordinateTransforms.gcj02ToBd09`. */
    public static GeoPoint gcj02ToBd09(GeoPoint point) {
        if (point.datum != Datum.GCJ02) {
            return point;
        }
        double z = Math.sqrt(point.longitude * point.longitude + point.latitude * point.latitude)
                + 0.00002 * Math.sin(point.latitude * X_PI);
        double theta = Math.atan2(point.latitude, point.longitude)
                + 0.000003 * Math.cos(point.longitude * X_PI);
        return new GeoPoint(z * Math.sin(theta) + 0.006, z * Math.cos(theta) + 0.0065, Datum.BD09);
    }

    /** Interpolates along the straight line between two GCJ-02 points; fine at fence scale. */
    public static GeoPoint lerp(GeoPoint from, GeoPoint to, double t) {
        return new GeoPoint(
                from.latitude + (to.latitude - from.latitude) * t,
                from.longitude + (to.longitude - from.longitude) * t,
                from.datum);
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "%.6f,%.6f(%s)", latitude, longitude, datum);
    }
}
