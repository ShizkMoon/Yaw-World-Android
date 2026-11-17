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
 */
public final class TrackSample {
    public final long timestampMillis;
    public final GeoPoint point;
    public final double accuracyMeters;
    public final int satellites;
    public final double altitudeMeters;
    public final int gpsStatus;
    public final int locationType;

    public TrackSample(
            long timestampMillis,
            GeoPoint point,
            double accuracyMeters,
            int satellites,
            double altitudeMeters,
            int gpsStatus,
            int locationType) {
        this.timestampMillis = timestampMillis;
        this.point = point;
        this.accuracyMeters = accuracyMeters;
        this.satellites = satellites;
        this.altitudeMeters = altitudeMeters;
        this.gpsStatus = gpsStatus;
        this.locationType = locationType;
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
                && locationType == other.locationType;
    }
}
