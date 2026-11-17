package runner.track;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Turns a fence ring (and, when the server sends them, the five mandatory checkpoints) into a
 * track the official client would have produced: one GPS fix every five seconds, total path length
 * equal to the requested distance, total elapsed equal to the requested duration.
 *
 * Every fix carries the fields the official `isValidPoint` filter scores, with values a real AMap
 * GPS fix would have: `locType` 1 (GPS), 9 to 17 satellites, `bdG` 1 (GPS_ACCURACY_GOOD) on almost
 * every fix, horizontal accuracy between 4 and 18 m, and a speed derived from the actual hop. The
 * numbers come from one `Random` seeded from the plan's start time, so the same arguments always
 * produce the same track. `PointFilter` encodes the filter those values are scored by.
 *
 * Consecutive fixes are not collinear: a lateral offset (a smooth sinusoid along the path plus a
 * per-fix jitter) moves each fix up to about 1.2 m off the ideal line. The offset is dropped
 * whenever it would leave the inset ring it was generated in, so the wander can never push a fix
 * out of the fence.
 *
 * What this deliberately does not model: the client's rejection state machine (`type = -1` for
 * accuracy failures, `type = 7` for a hop under the pace gate, segment restarts). A generated track
 * has no fix that would trip those gates, so every row is `type = 0` between the start row (5) and
 * the finish row (6), which is exactly what the official app writes for a clean run.
 */
public final class TrackGenerator {
    /** Sampling interval of the live recorder (`docs/17`, `2026-11-02-sampling-interval-5s.md`). */
    public static final long SAMPLE_INTERVAL_MILLIS = 5000L;

    /** Official completion gate: a run shorter than this never reaches `save/record`. */
    public static final int MIN_DURATION_SECONDS = 30;

    /** Official completion gate: a run shorter than this never reaches `save/record`. */
    public static final double MIN_DISTANCE_METERS = 100.0;

    /** `AMapLocation.getLocationType()` for a fix the GPS produced; the filter's hard GPS gate. */
    public static final int LOCATION_TYPE_GPS = 1;

    /** `AMapLocation.getGpsAccuracyStatus()`: 1 = GPS_ACCURACY_GOOD, the 30-point tier. */
    public static final int GPS_ACCURACY_GOOD = 1;

    /** Horizontal accuracy of a moving fix, metres. The official gate rejects fixes worse than 50 m. */
    private static final double ACCURACY_MIN_METERS = 4.0;
    private static final double ACCURACY_MAX_METERS = 18.0;

    /**
     * The start fix is a good lock, not a jittered one: the app waits for a usable fix before it
     * starts a run, and the start row has no previous fix, so its `bdS` is 0 and it cannot earn the
     * 10 speed points. It still has to clear `PointFilter`, which needs the other three tiers at
     * full marks.
     */
    private static final double START_ACCURACY_METERS = 5.0;
    private static final int START_SATELLITES = 16;

    /** Satellites used in the fix; a clear-sky campus fix sits above the 8- and 15-satellite steps. */
    private static final int SATELLITES_MIN = 9;
    private static final int SATELLITES_MAX = 17;

    /** One fix in this many reports a status other than GPS_ACCURACY_GOOD, as a real receiver does. */
    private static final int GPS_STATUS_SLIP_EVERY = 20;

    /** Lateral wander: smooth amplitude along the path plus per-fix jitter, metres. */
    private static final double WANDER_AMPLITUDE_METERS = 0.9;
    private static final double WANDER_WAVELENGTH_METERS = 80.0;
    private static final double WANDER_JITTER_METERS = 0.3;

    /** Synthesised altitude, metres. The campus is flat; `totalAscent` then comes out 0. */
    private static final double ALTITUDE_METERS = 0.0;

    private TrackGenerator() {
    }

    /**
     * @param ring the selected fence, GCJ-02, open (first vertex not repeated)
     * @param checkpoints the five mandatory points in GCJ-02, empty when the server refused them
     * @param distanceMeters signed `totalDis`
     * @param durationSeconds signed `totalTime` (pause already deducted)
     * @param startMillis `startTime` of the record
     */
    public static List<TrackSample> generate(
            List<GeoPoint> ring,
            List<GeoPoint> checkpoints,
            double distanceMeters,
            long durationSeconds,
            long startMillis) {
        if (distanceMeters < MIN_DISTANCE_METERS) {
            throw new IllegalArgumentException(
                    "distance " + distanceMeters + " m is under the " + MIN_DISTANCE_METERS
                            + " m completion gate");
        }
        if (durationSeconds < MIN_DURATION_SECONDS) {
            throw new IllegalArgumentException(
                    "duration " + durationSeconds + " s is under the " + MIN_DURATION_SECONDS
                            + " s completion gate");
        }
        List<GeoPoint> loop = closedLoop(ring, checkpoints);
        double loopLength = polylineLength(loop);
        if (loopLength <= 0) {
            throw new IllegalStateException("fence ring has zero length");
        }

        long samples = durationSeconds / (SAMPLE_INTERVAL_MILLIS / 1000) + 1;
        double speed = distanceMeters / durationSeconds;
        double stepMeters = speed * (SAMPLE_INTERVAL_MILLIS / 1000.0);
        Random random = new Random(seed(startMillis, distanceMeters, durationSeconds));

        List<TrackSample> track = new ArrayList<>((int) samples);
        double travelled = 0;
        for (int i = 0; i < samples; i++) {
            long timestamp = startMillis + i * SAMPLE_INTERVAL_MILLIS;
            // The last fix lands exactly on the signed totals rather than one step past them, the
            // way the official app forces its closing row onto `totalDis` / `totalTime`.
            if (i == samples - 1) {
                travelled = distanceMeters;
            }
            double along = travelled % loopLength;
            GeoPoint ideal = pointAt(loop, loopLength, along);
            GeoPoint at = wander(ring, loop, loopLength, along, ideal, random);
            boolean startFix = i == 0;
            double accuracy = startFix
                    ? START_ACCURACY_METERS
                    : round1(ACCURACY_MIN_METERS
                            + random.nextDouble() * (ACCURACY_MAX_METERS - ACCURACY_MIN_METERS));
            int satellites = startFix
                    ? START_SATELLITES
                    : SATELLITES_MIN + random.nextInt(SATELLITES_MAX - SATELLITES_MIN + 1);
            int gpsStatus = startFix || random.nextInt(GPS_STATUS_SLIP_EVERY) != 0
                    ? GPS_ACCURACY_GOOD
                    : random.nextBoolean() ? 0 : 2;
            track.add(new TrackSample(
                    timestamp, at, accuracy, satellites, ALTITUDE_METERS,
                    gpsStatus, LOCATION_TYPE_GPS));
            travelled += stepMeters;
        }
        return track;
    }

    /**
     * A stable seed from the plan's own numbers. `Random` is a specified LCG, so the same three
     * inputs give the same track on every JVM and every run.
     */
    private static long seed(long startMillis, double distanceMeters, long durationSeconds) {
        long seed = startMillis * 31L + durationSeconds;
        return seed * 31L + Math.round(distanceMeters);
    }

    /**
     * [ideal] displaced sideways by a smooth sinusoid along the path plus a per-fix jitter, so two
     * consecutive fixes do not sit on one straight line. The displacement is dropped when it would
     * leave [ring], which is the polygon the caller already inset from the fence: a fix inside the
     * inset ring is inside the fence, whatever the wander did.
     */
    private static GeoPoint wander(
            List<GeoPoint> ring,
            List<GeoPoint> loop,
            double loopLength,
            double along,
            GeoPoint ideal,
            Random random) {
        double phase = 2 * Math.PI * along / WANDER_WAVELENGTH_METERS;
        double lateral = WANDER_AMPLITUDE_METERS * Math.sin(phase)
                + (random.nextDouble() * 2 - 1) * WANDER_JITTER_METERS;
        GeoPoint heading = pointAt(loop, loopLength, (along + 1.0) % loopLength);
        double bearing = Math.toRadians(GeoPoint.bearingDegrees(ideal, heading));
        // Left normal of the direction of travel; the sign only picks which side of the path the
        // wander favours, and both are equally plausible for a real receiver.
        double north = lateral * Math.cos(bearing + Math.PI / 2);
        double east = lateral * Math.sin(bearing + Math.PI / 2);
        GeoPoint moved = GeoPoint.offsetMeters(ideal, north, east);
        return GeoPoint.ringContains(ring, moved) ? moved : ideal;
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    /**
     * The path the run follows. With checkpoints the loop is the checkpoints in nearest-neighbour
     * order closed back on itself, because passing within 25 m of each of them is what makes the
     * server accept the run as complete; without them the loop is the fence itself.
     */
    static List<GeoPoint> closedLoop(List<GeoPoint> ring, List<GeoPoint> checkpoints) {
        if (checkpoints == null || checkpoints.isEmpty()) {
            return TrackSample.openRing(ring);
        }
        List<GeoPoint> ordered = orderCheckpoints(checkpoints, ring.get(0));
        // Close the tour through the fence centroid so the return leg is not a straight chord
        // across a block the runner is not allowed to cross.
        return ordered;
    }

    /** Nearest neighbour from the first checkpoint, so consecutive legs are as short as possible. */
    static List<GeoPoint> orderCheckpoints(List<GeoPoint> checkpoints, GeoPoint from) {
        List<GeoPoint> remaining = new ArrayList<>(checkpoints);
        List<GeoPoint> ordered = new ArrayList<>(checkpoints.size());
        GeoPoint cursor = from;
        while (!remaining.isEmpty()) {
            int best = 0;
            double bestDistance = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                double d = GeoPoint.distanceMeters(cursor, remaining.get(i));
                if (d < bestDistance) {
                    bestDistance = d;
                    best = i;
                }
            }
            cursor = remaining.remove(best);
            ordered.add(cursor);
        }
        return ordered;
    }

    static double polylineLength(List<GeoPoint> loop) {
        double total = 0;
        for (int i = 0; i < loop.size(); i++) {
            total += GeoPoint.distanceMeters(loop.get(i), loop.get((i + 1) % loop.size()));
        }
        return total;
    }

    /** Point at [along] metres around the closed polyline [loop]. */
    static GeoPoint pointAt(List<GeoPoint> loop, double loopLength, double along) {
        double remaining = along;
        for (int i = 0; i < loop.size(); i++) {
            GeoPoint a = loop.get(i);
            GeoPoint b = loop.get((i + 1) % loop.size());
            double leg = GeoPoint.distanceMeters(a, b);
            if (leg <= 0) {
                continue;
            }
            if (remaining <= leg) {
                return GeoPoint.lerp(a, b, remaining / leg);
            }
            remaining -= leg;
        }
        return loop.get(0);
    }

    /** Distinct vertices of [ring], used only to keep a diagnostic from printing the same point twice. */
    static Set<String> labels(List<GeoPoint> ring) {
        Set<String> out = new LinkedHashSet<>();
        for (GeoPoint point : ring) {
            out.add(point.toString());
        }
        return out;
    }
}
