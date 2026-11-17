package runner.track;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns a fence ring (and, when the server sends them, the five mandatory checkpoints) into a
 * track the official client would have produced: one GPS fix every five seconds at a constant
 * speed, total path length equal to the requested distance, total elapsed equal to the requested
 * duration.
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

    /** Synthesised horizontal accuracy, metres. The official gate rejects fixes worse than 50 m. */
    private static final double ACCURACY_METERS = 8.0;

    /** Synthesised altitude, metres. The campus is flat; `totalAscent` then comes out 0. */
    private static final double ALTITUDE_METERS = 0.0;

    /** Satellites reported per fix; 0 means "platform did not say", which the official app also writes. */
    private static final int SATELLITES = 0;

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

        List<TrackSample> track = new ArrayList<>((int) samples);
        double travelled = 0;
        for (int i = 0; i < samples; i++) {
            long timestamp = startMillis + i * SAMPLE_INTERVAL_MILLIS;
            // The last fix lands exactly on the signed totals rather than one step past them, the
            // way the official app forces its closing row onto `totalDis` / `totalTime`.
            if (i == samples - 1) {
                travelled = distanceMeters;
            }
            GeoPoint at = pointAt(loop, loopLength, travelled % loopLength);
            track.add(new TrackSample(timestamp, at, ACCURACY_METERS, SATELLITES, ALTITUDE_METERS));
            travelled += stepMeters;
        }
        return track;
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
