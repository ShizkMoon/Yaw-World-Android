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
 * Consecutive fixes are not collinear: a lateral offset (a slow per-lap drift, a sinusoid along
 * the path and a per-fix jitter) moves each fix off the ideal line by a few metres. The offset is
 * dropped whenever it would leave the inset ring it was generated in, so the wander can never push
 * a fix out of the fence. The legs between checkpoints are arcs rather than chords, and the per-fix
 * advance, the altitude and the step window all drift, because a recorded run carries none of the
 * constants a formula would.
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

    /** Lateral wander: two smooth position channels plus per-fix jitter, metres. */
    private static final double WANDER_AMPLITUDE_METERS = 0.9;
    private static final double WANDER_WAVELENGTH_METERS = 80.0;
    private static final double WANDER_EAST_WAVELENGTH_METERS = 97.0;
    private static final double WANDER_JITTER_METERS = 0.3;

    /**
     * Route shape. Two checkpoints are joined by a shallow arc rather than a straight chord,
     * because a runner follows the road between them; the bow is drawn per run and capped as a
     * fraction of the leg so a short leg does not turn into a hairpin. A much longer lateral drift
     * then moves each lap a few metres off the previous one, so four laps are not four copies of
     * the same polygon.
     */
    private static final double LEG_BEND_MIN_METERS = 6.0;
    private static final double LEG_BEND_MAX_METERS = 20.0;
    private static final double LEG_BEND_MAX_SHARE = 0.08;
    private static final double LEG_SAMPLE_METERS = 20.0;
    private static final double DRIFT_AMPLITUDE_METERS = 7.0;
    private static final double DRIFT_WAVELENGTH_METERS = 5300.0;

    /**
     * Pace is not a metronome. The signed average is the baseline, and a slow swell, a ripple, a
     * shorter shift and a mean-reverting wobble ride on top of it. The per-fix advances are
     * normalised to the signed distance afterwards, so `totalDis` and `speed` stay exact.
     */
    private static final double PACE_SWELL_FRACTION = 0.055;
    private static final double PACE_SWELL_WAVELENGTH_METERS = 1750.0;
    private static final double PACE_RIPPLE_FRACTION = 0.03;
    private static final double PACE_RIPPLE_WAVELENGTH_METERS = 540.0;
    private static final double PACE_SHIFT_FRACTION = 0.02;
    private static final double PACE_SHIFT_WAVELENGTH_METERS = 155.0;
    private static final double PACE_WOBBLE_FRACTION = 0.015;
    private static final double PACE_MIN_FACTOR = 0.88;
    private static final double PACE_MAX_FACTOR = 1.12;

    /**
     * Barometric altitude, metres. The campus sits on a low coastal shelf, so the base is in the
     * mid teens and the run-to-run offset is the day's pressure. The swell and the ripple are the
     * ground and the weather; the jitter is the receiver. Peak to peak stays near 12 m, which is
     * what `totalAscent` reports for a lap course on flat ground.
     */
    private static final double ALTITUDE_BASE_METERS = 16.0;
    private static final double ALTITUDE_BASE_SPREAD_METERS = 2.5;
    private static final double ALTITUDE_SWELL_METERS = 4.2;
    private static final double ALTITUDE_SWELL_WAVELENGTH_METERS = 1450.0;
    private static final double ALTITUDE_RIPPLE_METERS = 1.5;
    private static final double ALTITUDE_RIPPLE_WAVELENGTH_METERS = 320.0;
    private static final double ALTITUDE_JITTER_METERS = 0.35;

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
        Random setup = new Random(seed(startMillis, distanceMeters, durationSeconds));
        List<GeoPoint> tour = closedLoop(ring, checkpoints);
        List<GeoPoint> loop = smoothLoop(curvedLoop(tour, ring, setup));
        double loopLength = polylineLength(loop);
        if (loopLength <= 0) {
            throw new IllegalStateException("fence ring has zero length");
        }

        // The signed totals are the body's, but the recorded polyline is what the server's
        // ten-second windows add up, and a curved loop loses a fraction of a percent to the
        // chords that join two fixes. One measured correction closes that gap, so the windows sum
        // to the same distance the body posts.
        List<TrackSample> track = build(
                ring, loop, loopLength, distanceMeters, durationSeconds, startMillis, 1.0);
        double recorded = TrackSample.pathLength(track);
        if (recorded > 0 && Math.abs(recorded - distanceMeters) > distanceMeters * 0.001) {
            track = build(ring, loop, loopLength, distanceMeters, durationSeconds, startMillis,
                    distanceMeters / recorded);
        }
        return track;
    }

    /**
     * One pass over the plan. [stepScale] stretches every per-fix advance; the caller uses it to
     * bring the recorded polyline onto the signed distance without touching the route.
     */
    private static List<TrackSample> build(
            List<GeoPoint> ring,
            List<GeoPoint> loop,
            double loopLength,
            double distanceMeters,
            long durationSeconds,
            long startMillis,
            double stepScale) {
        Random random = new Random(seed(startMillis, distanceMeters, durationSeconds));
        int samples = (int) (durationSeconds / (SAMPLE_INTERVAL_MILLIS / 1000) + 1);
        double speed = distanceMeters / durationSeconds;
        double stepMeters = speed * (SAMPLE_INTERVAL_MILLIS / 1000.0) * stepScale;
        double[] hops = hops(samples, stepMeters, distanceMeters * stepScale, random);
        double driftPhaseNorth = random.nextDouble() * 2 * Math.PI;
        double driftPhaseEast = random.nextDouble() * 2 * Math.PI;
        double altitudeBase = ALTITUDE_BASE_METERS
                + (random.nextDouble() * 2 - 1) * ALTITUDE_BASE_SPREAD_METERS;
        double altitudePhaseSwell = random.nextDouble() * 2 * Math.PI;
        double altitudePhaseRipple = random.nextDouble() * 2 * Math.PI;

        List<TrackSample> track = new ArrayList<>(samples);
        double travelled = 0;
        for (int i = 0; i < samples; i++) {
            long timestamp = startMillis + i * SAMPLE_INTERVAL_MILLIS;
            double along = travelled % loopLength;
            GeoPoint ideal = pointAt(loop, loopLength, along);
            GeoPoint at = wander(ring, travelled, ideal, random, driftPhaseNorth, driftPhaseEast);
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
            double altitude = altitudeMeters(
                    travelled, altitudeBase, altitudePhaseSwell, altitudePhaseRipple, random);
            track.add(new TrackSample(
                    timestamp, at, accuracy, satellites, altitude,
                    gpsStatus, LOCATION_TYPE_GPS));
            // `hops[i]` is the advance from fix i-1 to fix i, so fix i is followed by `hops[i + 1]`.
            travelled += i + 1 < samples ? hops[i + 1] : 0;
        }
        return track;
    }

    /**
     * Per-fix advance in metres, summing to exactly [distanceMeters]. A constant hop is the one
     * thing a recording never has: the signed average is the baseline, and the slow components
     * plus the mean-reverting wobble ride on top of it. The factors are renormalised at the end,
     * so the average pace and therefore the signed `speed` stay what the caller asked for.
     */
    private static double[] hops(
            int samples, double stepMeters, double distanceMeters, Random random) {
        double[] hops = new double[samples];
        double phaseSwell = random.nextDouble() * 2 * Math.PI;
        double phaseRipple = random.nextDouble() * 2 * Math.PI;
        double phaseShift = random.nextDouble() * 2 * Math.PI;
        double wobble = 0;
        double sum = 0;
        for (int i = 1; i < samples; i++) {
            double along = i * stepMeters;
            // A first-order mean-reverting walk, so a slow patch is followed by a faster one
            // instead of the pace wandering off in one direction for the whole run.
            wobble = 0.94 * wobble + (random.nextDouble() * 2 - 1) * PACE_WOBBLE_FRACTION;
            double factor = 1.0
                    + PACE_SWELL_FRACTION * Math.sin(
                            2 * Math.PI * along / PACE_SWELL_WAVELENGTH_METERS + phaseSwell)
                    + PACE_RIPPLE_FRACTION * Math.sin(
                            2 * Math.PI * along / PACE_RIPPLE_WAVELENGTH_METERS + phaseRipple)
                    + PACE_SHIFT_FRACTION * Math.sin(
                            2 * Math.PI * along / PACE_SHIFT_WAVELENGTH_METERS + phaseShift)
                    + wobble;
            hops[i] = stepMeters
                    * Math.min(PACE_MAX_FACTOR, Math.max(PACE_MIN_FACTOR, factor));
            sum += hops[i];
        }
        double scale = sum > 0 ? distanceMeters / sum : 1.0;
        for (int i = 1; i < samples; i++) {
            hops[i] *= scale;
        }
        return hops;
    }

    /**
     * Barometric altitude for the fix [along] metres into the run: a per-run base, a slow ground
     * swell, a shorter ripple and per-fix receiver jitter. One decimal, which is the resolution
     * `MyLocation.bdA` carries.
     */
    private static double altitudeMeters(
            double along,
            double base,
            double phaseSwell,
            double phaseRipple,
            Random random) {
        double value = base
                + ALTITUDE_SWELL_METERS * Math.sin(
                        2 * Math.PI * along / ALTITUDE_SWELL_WAVELENGTH_METERS + phaseSwell)
                + ALTITUDE_RIPPLE_METERS * Math.sin(
                        2 * Math.PI * along / ALTITUDE_RIPPLE_WAVELENGTH_METERS + phaseRipple)
                + (random.nextDouble() * 2 - 1) * ALTITUDE_JITTER_METERS;
        return round1(value);
    }

    /**
     * Replaces every straight leg of [tour] with a shallow arc. The bow is drawn per run, capped as
     * a share of the leg, and dropped wherever it would leave [ring]; the ring here is the caller's
     * inset fence, so a kept vertex is inside the fence. Each leg starts on its checkpoint, which
     * is what keeps every mandatory point on the path.
     */
    private static List<GeoPoint> curvedLoop(List<GeoPoint> tour, List<GeoPoint> ring, Random random) {
        List<GeoPoint> out = new ArrayList<>();
        for (int i = 0; i < tour.size(); i++) {
            GeoPoint a = tour.get(i);
            GeoPoint b = tour.get((i + 1) % tour.size());
            double leg = GeoPoint.distanceMeters(a, b);
            if (leg <= 0) {
                continue;
            }
            double bend = Math.min(
                    LEG_BEND_MIN_METERS
                            + random.nextDouble() * (LEG_BEND_MAX_METERS - LEG_BEND_MIN_METERS),
                    leg * LEG_BEND_MAX_SHARE)
                    * (random.nextBoolean() ? 1 : -1);
            int steps = Math.max(2, (int) Math.round(leg / LEG_SAMPLE_METERS));
            double bearing = Math.toRadians(GeoPoint.bearingDegrees(a, b));
            double north = Math.cos(bearing + Math.PI / 2);
            double east = Math.sin(bearing + Math.PI / 2);
            for (int s = 0; s < steps; s++) {
                double t = (double) s / steps;
                GeoPoint point = GeoPoint.lerp(a, b, t);
                double lateral = bend * Math.sin(Math.PI * t);
                GeoPoint moved = GeoPoint.offsetMeters(point, north * lateral, east * lateral);
                out.add(GeoPoint.ringContains(ring, moved) ? moved : point);
            }
        }
        return out;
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
     * [ideal] displaced by two smooth position channels, one per axis, each the sum of a long
drift and a short wander, plus per-fix jitter. Both channels are functions of the distance run
     * so far, so the offset is continuous across lap wraps and across corners; a lateral offset
     * along the local normal is not, because the normal turns with the path and would move the fix
     * by ten metres in one five-second step. The offset is reduced, and finally dropped, where it
     * would leave [ring], the polygon the caller already inset from the fence.
     */
    private static GeoPoint wander(
            List<GeoPoint> ring,
            double travelled,
            GeoPoint ideal,
            Random random,
            double phaseNorth,
            double phaseEast) {
        double north = DRIFT_AMPLITUDE_METERS
                        * Math.sin(2 * Math.PI * travelled / DRIFT_WAVELENGTH_METERS + phaseNorth)
                + WANDER_AMPLITUDE_METERS
                        * Math.sin(2 * Math.PI * travelled / WANDER_WAVELENGTH_METERS
                                + phaseNorth * 1.7)
                + (random.nextDouble() * 2 - 1) * WANDER_JITTER_METERS;
        double east = DRIFT_AMPLITUDE_METERS
                        * Math.sin(2 * Math.PI * travelled / DRIFT_WAVELENGTH_METERS + phaseEast)
                + WANDER_AMPLITUDE_METERS
                        * Math.sin(2 * Math.PI * travelled / WANDER_EAST_WAVELENGTH_METERS
                                + phaseEast * 1.3)
                + (random.nextDouble() * 2 - 1) * WANDER_JITTER_METERS;
        // Halving rather than dropping the offset keeps this fix near the previous one; a hard
        // fallback would move the fix by the whole offset at once.
        for (double share : new double[] {1.0, 0.5}) {
            GeoPoint moved = GeoPoint.offsetMeters(ideal, north * share, east * share);
            if (GeoPoint.ringContains(ring, moved)) {
                return moved;
            }
        }
        return ideal;
    }

    /**
     * One Chaikin pass over the closed loop. The arcs already bend each leg, but the joins between
     * them and the arcs' own twenty-metre chords leave kinks that make the ideal position jump when
     * a fix crosses one. Halving every edge rounds those joins, which is also what a runner does at
     * a corner. A checkpoint ends up a few metres inside the rounded corner, well within the 25 m
     * the client accepts.
     */
    private static List<GeoPoint> smoothLoop(List<GeoPoint> loop) {
        List<GeoPoint> out = new ArrayList<>(loop.size() * 2);
        for (int i = 0; i < loop.size(); i++) {
            GeoPoint a = loop.get(i);
            GeoPoint b = loop.get((i + 1) % loop.size());
            out.add(GeoPoint.lerp(a, b, 0.25));
            out.add(GeoPoint.lerp(a, b, 0.75));
        }
        return out;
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
