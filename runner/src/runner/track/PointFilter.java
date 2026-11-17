package runner.track;

/**
 * The official point filter, `SportJniUtils.isValidPoint` in `libswsport.so` (arm64 entry `0x10e84`),
 * as a pure function.
 *
 * The native code adds four weighted tiers and accepts the fix only when the total is **strictly
 * greater** than 65 (`cmp w8, 0x41` + `cset hi`), and only when the fix came from the GPS and is not
 * a byte-for-byte repeat of the previous one. The tiers, from
 * `analysis/findings/2026-11-02-native-point-filter.md` §3:
 *
 * | dimension | official source | value → points |
 * | --- | --- | --- |
 * | satellites `count` | `AMapLocation.getSatellites()` | `<3 / 3-4 / 5-7 / 8-14 / >=15` → `0 / 5 / 15 / 25 / 30` |
 * | GPS status `bdG` | `AMapLocation.getGpsAccuracyStatus()` | `1 / 2 / other` → `30 / 20 / 15` |
 * | accuracy `radius` | `AMapLocation.getAccuracy()` (m) | `<10 / [10,50) / [50,100) / >=100` → `30 / 20 / 10 / 0` |
 * | speed `bdS` | `AMapLocation.getSpeed()` (m/s) | `>0` → `10`, otherwise `0` |
 *
 * A NaN accuracy or speed scores 0 on its dimension, which is what the native float comparisons do:
 * every `fcmp` against NaN is false, so the value falls through to the last branch. Treating
 * "unknown" as "worst" is also the honest reading.
 *
 * The runner does not filter anything with this: the generated track has no fix the official app
 * would reject. It is here so the generator's own self-check scores every row the way the server's
 * copy of the filter will.
 */
public final class PointFilter {
    /** `0x10fe4 cmp w8, 0x41`: the total has to exceed 65, so a total of 65 is rejected. */
    public static final int ACCEPT_THRESHOLD = 65;

    /** `AMapLocation.getLocationType()` for a GPS fix; the filter's hard `isGPSLocation` gate. */
    public static final int LOCATION_TYPE_GPS = 1;

    private PointFilter() {
    }

    /** `0x10e88`: `<3` → 0, `<5` → 5, `<8` → 15, `<15` → 25, otherwise 30. */
    public static int satellitePoints(int satellites) {
        if (satellites < 3) {
            return 0;
        }
        if (satellites < 5) {
            return 5;
        }
        if (satellites < 8) {
            return 15;
        }
        if (satellites < 15) {
            return 25;
        }
        return 30;
    }

    /** `1` (GPS_ACCURACY_GOOD) → 30, `2` → 20, anything else (including -1 and 0) → 15. */
    public static int gpsStatusPoints(int gpsStatus) {
        if (gpsStatus == 1) {
            return 30;
        }
        return gpsStatus == 2 ? 20 : 15;
    }

    /** `<10` → 30, `[10,50)` → 20, `[50,100)` → 10, `>=100` or NaN → 0. */
    public static int accuracyPoints(double radiusMeters) {
        if (radiusMeters < 10) {
            return 30;
        }
        if (radiusMeters < 50) {
            return 20;
        }
        if (radiusMeters < 100) {
            return 10;
        }
        return 0;
    }

    /** `>0` → 10, otherwise 0 (zero, negative and NaN all score 0). */
    public static int speedPoints(double metersPerSecond) {
        return metersPerSecond > 0 ? 10 : 0;
    }

    /** The four tiers summed; the maximum, all tiers full, is 100. */
    public static int score(int gpsStatus, double speedMetersPerSecond, int satellites, double radiusMeters) {
        return gpsStatusPoints(gpsStatus)
                + satellitePoints(satellites)
                + accuracyPoints(radiusMeters)
                + speedPoints(speedMetersPerSecond);
    }

    /** The `isGPSLocation` half of the gate: the fix has to have come from the GPS. */
    public static boolean isGpsLocation(int locationType) {
        return locationType == LOCATION_TYPE_GPS;
    }

    /**
     * The whole gate: score above 65, GPS fix, and not the same coordinates as the previous fix.
     * [sameAsLast] is the caller's equality test against the previous row (`isEquals`, both the
     * latitude and the longitude identical).
     */
    public static boolean accepts(
            int gpsStatus,
            double speedMetersPerSecond,
            int satellites,
            double radiusMeters,
            int locationType,
            boolean sameAsLast) {
        return score(gpsStatus, speedMetersPerSecond, satellites, radiusMeters) > ACCEPT_THRESHOLD
                && isGpsLocation(locationType)
                && !sameAsLast;
    }
}
