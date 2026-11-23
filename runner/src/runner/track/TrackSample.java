package runner.track;

import java.util.ArrayList;
import java.util.List;

/**
 * One GPS fix as the runner would have recorded it. Field names follow the client's `TrackSample`
 * only where they are used: the row writer reads coordinates, time, accuracy, satellites, altitude,
 * and the two AMap status fields the official filter scores.
 *
 * `gpsStatus` is `AMapLocation.getGpsAccuracyStatus()` (`bdG` in the row), and `locationType` is
 * `AMapLocation.getLocationType()` (`locType` in the row, 1 = GPS). Both are per-fix values on the
 * real device, so they live on the fix rather than being constants in the row writer.
 *
 * `stepDistance` is `MyLocation.stepDistance`: the receiver's step distance at that fix. Twenty-two
 * of the twenty-four device records carry `0.0` on every row, the other two latch one value for the
 * rest of the run, so it is a per-fix field and not a row-writer constant.
 */
public final class TrackSample {
    public final long timestampMillis;
    public final GeoPoint point;
    public final double accuracyMeters;
    public final int satellites;
    public final double altitudeMeters;
    public final int gpsStatus;
    public final int locationType;
    /** Screen-state code the row carries: 1 = screen on, 2 = screen off, 3 = unlocked. */
    public final int rowState;
    /** Row type: 0 accepted, -1 rejected fix, 2 the sparse type, 3 out of the fence. */
    public final int rowType;
    /** `MyLocation.stepDistance`; `0.0` on every row of 22 of the 24 device records. */
    public final double stepDistance;

    /** `bdG` on a row the receiver did not place: `GPS_ACCURACY_UNKNOWN`. */
    public static final int GPS_ACCURACY_UNKNOWN = -1;

    /** `bdG` on a GPS fix too weak to grade: the AMap `GPS_ACCURACY_UNKNOWN` value of 0. */
    public static final int GPS_ACCURACY_WEAK = 0;

    /** `radius` on a network fallback row: the official rows all carry 30.0. */
    public static final float NETWORK_RADIUS_METERS = 30.0f;

    /** `type` of an ordinary counted row (the official `0`): neither rejected nor sparse. */
    public static final int TYPE_VALID = 0;
    /** `type` of a rejected fix (the official `-1`). */
    public static final int TYPE_REJECTED = -1;
    /** `type` of the sparse interior rows (the official `2`): shape is a normal row. */
    public static final int TYPE_TWO = 2;
    /** `type` of a fix outside the run area (`changeInArea(false)`): 4.7 % of the 2026-05 rows. */
    public static final int TYPE_OUT_OF_FENCE = 3;
    /**
     * `type` of an accepted row whose hop was faster than 30 km/h: the row keeps its place and its
     * baseline, but the hop counts nothing toward `totalDis`. The row writer derives it from the
     * measured hop, the same rule as `core/src/report/rows.rs` and Kotlin `RunReportBuilder`.
     */
    public static final int TYPE_TOO_FAST = 7;

    public TrackSample(
            long timestampMillis,
            GeoPoint point,
            double accuracyMeters,
            int satellites,
            double altitudeMeters,
            int gpsStatus,
            int locationType) {
        this(timestampMillis, point, accuracyMeters, satellites, altitudeMeters, gpsStatus,
                locationType, 1, 0);
    }

    public TrackSample(
            long timestampMillis,
            GeoPoint point,
            double accuracyMeters,
            int satellites,
            double altitudeMeters,
            int gpsStatus,
            int locationType,
            int rowState,
            int rowType) {
        this(timestampMillis, point, accuracyMeters, satellites, altitudeMeters, gpsStatus,
                locationType, rowState, rowType, 0.0);
    }

    public TrackSample(
            long timestampMillis,
            GeoPoint point,
            double accuracyMeters,
            int satellites,
            double altitudeMeters,
            int gpsStatus,
            int locationType,
            int rowState,
            int rowType,
            double stepDistance) {
        this.timestampMillis = timestampMillis;
        this.point = point;
        this.accuracyMeters = accuracyMeters;
        this.satellites = satellites;
        this.altitudeMeters = altitudeMeters;
        this.gpsStatus = gpsStatus;
        this.locationType = locationType;
        this.rowState = rowState;
        this.rowType = rowType;
        this.stepDistance = stepDistance;
    }

    /** Same fix, different screen-state code. */
    public TrackSample withRowState(int state) {
        return new TrackSample(timestampMillis, point, accuracyMeters, satellites, altitudeMeters,
                gpsStatus, locationType, state, rowType, stepDistance);
    }

    /** Same fix, different row type. */
    public TrackSample withRowType(int type) {
        return new TrackSample(timestampMillis, point, accuracyMeters, satellites, altitudeMeters,
                gpsStatus, locationType, rowState, type, stepDistance);
    }

    /** Same fix, different step distance. */
    public TrackSample withStepDistance(double metres) {
        return new TrackSample(timestampMillis, point, accuracyMeters, satellites, altitudeMeters,
                gpsStatus, locationType, rowState, rowType, metres);
    }


    /**
     * The row the official recorder writes when the GNSS fix was rejected and the stored fix is the
     * network one: coordinates pinned on the last accepted fix, `count = 0`, `radius = 30.0`,
     * `bdG = -1`, `locType` 4 or 5, speed zero and `type = -1`.
     */
    public TrackSample asNetworkFix(GeoPoint anchored, int reason) {
        return new TrackSample(timestampMillis, anchored, NETWORK_RADIUS_METERS, 0,
                altitudeMeters, GPS_ACCURACY_UNKNOWN, reason, rowState, TYPE_REJECTED,
                stepDistance);
    }

    /** Cumulative distance from the first sample, for the generator's own bookkeeping. */
    public static double pathLength(List<TrackSample> samples) {
        double total = 0;
        for (int i = 1; i < samples.size(); i++) {
            total += GeoPoint.distanceMeters(samples.get(i - 1).point, samples.get(i).point);
        }
        return total;
    }

    /** Drops the closing duplicate so a ring is treated as an open polyline. */
    public static List<GeoPoint> openRing(List<GeoPoint> ring) {
        List<GeoPoint> out = new ArrayList<>(ring);
        if (out.size() > 1
                && GeoPoint.distanceMeters(out.get(0), out.get(out.size() - 1)) < 0.5) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    /** True when every per-fix field of the two samples is the same, used by the determinism check. */
    public boolean sameFix(TrackSample other) {
        return timestampMillis == other.timestampMillis
                && point.latitude == other.point.latitude
                && point.longitude == other.point.longitude
                && accuracyMeters == other.accuracyMeters
                && satellites == other.satellites
                && altitudeMeters == other.altitudeMeters
                && gpsStatus == other.gpsStatus
                && locationType == other.locationType
                && stepDistance == other.stepDistance;
    }
}
