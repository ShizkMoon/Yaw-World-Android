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
 * GPS fix would have: `locType` 1 (GPS) on the fixes the receiver placed, the `count` distribution
 * of the real rows (median 48, band 6..82), `bdG` 1 (GPS_ACCURACY_GOOD) on a graded GPS fix, the
 * AMap radius floor 3.79 on most rows with a 3.8..10.2 band and a long tail above it, and a speed
 * derived from the actual hop. The numbers come from one `Random` seeded from the plan's start
 * time, so the same arguments always produce the same track. `PointFilter` encodes the filter those
 * values are scored by.
 *
 * Consecutive fixes are not collinear: a lateral offset (a slow per-lap drift, a sinusoid along
 * the path and a per-fix jitter) moves each fix off the ideal line by a few metres. The offset is
 * dropped whenever it would leave the inset ring it was generated in, so the wander can never push
 * a fix out of the fence. The legs between checkpoints are arcs rather than chords, and the per-fix
 * advance, the altitude and the step window all drift, because a recorded run carries none of the
 * constants a formula would.
 *
 * What this deliberately does not model: the client's rejection state machine (`type = -1` for
 * accuracy failures, `type = 7` for a hop under the pace gate, segment restarts). The row-shape
 * layer writes `type = -1` (network fill), `2` and `3` among the body rows; every other row is
 * `type = 0` between the start row (5) and the finish row (6), and only `type = 7` is still left
 * to the row writer, because it depends on hop sizes the generator cannot know in advance.
 */
public final class TrackGenerator {
    /** Sampling interval of the live recorder (``.agents/knowledge/run-session-contract.md``, `2026-11-02-sampling-interval-5s.md`). */
    public static final long SAMPLE_INTERVAL_MILLIS = 5000L;

    /** Official completion gate: a run shorter than this never reaches `save/record`. */
    public static final int MIN_DURATION_SECONDS = 30;

    /** Official completion gate: a run shorter than this never reaches `save/record`. */
    public static final double MIN_DISTANCE_METERS = 100.0;

    /** `AMapLocation.getLocationType()` for a fix the GPS produced; the filter's hard GPS gate. */
    public static final int LOCATION_TYPE_GPS = 1;

    /** `AMapLocation.getGpsAccuracyStatus()`: 1 = GPS_ACCURACY_GOOD, the 30-point tier. */
    public static final int GPS_ACCURACY_GOOD = 1;

    /** Below this satellite count a GPS fix carries no accuracy grade (row `bdG = 0`). */
    public static final int WEAK_FIX_SATELLITES = 4;

    /** Horizontal accuracy of a moving fix, metres. The official gate rejects fixes worse than 50 m. */
    /** 真机 `radius` 的分布：中位数与最小值都是 3.79，其余落在 3.8..10.2。 */
    private static final double GPS_RADIUS_FLOOR_METERS = 3.79;
    private static final double ACCURACY_MIN_METERS = 3.8;
    private static final double ACCURACY_MAX_METERS = 10.2;
    private static final double RADIUS_FLOOR_SHARE = 0.70;

    /**
     * The start fix is a good lock, not a jittered one: the app waits for a usable fix before it
     * starts a run, and the start row has no previous fix, so its `bdS` is 0 and it cannot earn the
     * 10 speed points. It still has to clear `PointFilter`, which needs the other three tiers at
     * full marks.
     */
    private static final double START_ACCURACY_METERS = GPS_RADIUS_FLOOR_METERS;
    private static final int START_SATELLITES = 48;

    /** Satellites used in the fix; a clear-sky campus fix sits above the 8- and 15-satellite steps. */
    /**
     * 真机 `count`：24 条整场 0..82、中位 48（12480 行）；同一版本里 1307621556 是 8..82、
     * 1302342824 是 11..81。旧上界 71 只到最初三条样本的最大值。
     */
    private static final int SATELLITES_MIN = 6;
    private static final int SATELLITES_MAX = 82;

    /**
     * 长尾 `radius`：24 条里 13 行超过 100 m，最大 260.45193。13/12480 不到 0.2%，抽到才写。
     */
    private static final double RADIUS_LONG_TAIL_CHANCE = 0.002;
    private static final double RADIUS_LONG_TAIL_MIN_METERS = 100.0;
    private static final double RADIUS_LONG_TAIL_MAX_METERS = 260.45;

    /**
     * 被拒行里的 GPS 定点：真机 115 个被拒行里 45 行 `locType = 1`（网络补点 70 行），其中 `count`
     * 只有 2、3 个的那部分接收机给不出精度档，行 `bdG = 0`（24 条共 8 行，同一版本 7 行）。
     */
    private static final double REJECTED_GPS_SHARE = 0.4;
    private static final double REJECTED_GPS_WEAK_SHARE = 0.2;
    /** 被拒 GPS 定点的 `count`：弱定点 2..3 颗（`bdG = 0`），其余 4..12 颗（`bdG = 1`）。 */
    public static final int REJECTED_GPS_SATELLITES_MIN = 2;
    public static final int REJECTED_GPS_SATELLITES_MAX = 12;
    private static final double REJECTED_GPS_RADIUS_MIN_METERS = 18.0;
    private static final double REJECTED_GPS_RADIUS_MAX_METERS = 36.0;

    /**
     * `type = 3` 行（`changeInArea(false)`，出了围栏）：同一版本 230/4877 = 4.7%，24 条里每条都
     * 有，1..96 行连成一段。生成器没有逐点围栏状态，所以把一段场内定的行标成 3，几何不动。
     * 占比直接生效，没有概率门：带门的时候只有六成轨迹有这一段，总体掉到 2.8%，与注释和真机都
     * 对不上。
     */
    private static final double TYPE_OUT_OF_FENCE_SHARE = 0.047;

    /**
     * 锁死的步距：24 条里两条整场锁成一个值（8.97610263824463 / 99.94087409973136），另 22 条全是
     * 0.0。这两个值跟里程、步数都不成比例（不是真步长），所以照观测幅度抽，不按步长算。
     */
    private static final double STEP_DISTANCE_CHANCE = 0.08;
    private static final double STEP_DISTANCE_MIN_METERS = 8.0;
    private static final double STEP_DISTANCE_MAX_METERS = 100.0;

    /**
     * 补点段的行数区间与总占比：真机是 1..6 行的整段，占 14/1241 = 1.13%。
     */
    private static final int REJECTED_BURST_MIN = 3;
    private static final int REJECTED_BURST_MAX = 6;
    private static final double REJECTED_ROW_SHARE = 0.011;

    /** `type = 2` 行的占比：真机 13/1241 = 1.05%。 */
    private static final double TYPE_TWO_SHARE = 0.010;

    /** `AMapLocation.getLocationType()` 的非 GPS 分档。 */
    public static final int LOCATION_TYPE_NETWORK = 4;
    public static final int LOCATION_TYPE_OFFLINE = 5;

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
                    : radiusMeters(random);
            // 真机 `count` 的分布是 min 6、p10 35、中位 48、p90 60、max 82：抽 48 附近的正态，
            // 夹到 6..82，而不是均匀撒满区间。
            int satellites = startFix
                    ? START_SATELLITES
                    : (int) Math.round(48 + random.nextGaussian() * 9);
            satellites = Math.max(SATELLITES_MIN, Math.min(SATELLITES_MAX, satellites));
            // 真机 GPS 行的 `bdG` 全是 1：`-1` 只出现在网络补点行上，由 `blendRowShape` 写。
            int gpsStatus = GPS_ACCURACY_GOOD;
            double altitude = altitudeMeters(
                    travelled, altitudeBase, altitudePhaseSwell, altitudePhaseRipple, random);
            track.add(new TrackSample(
                    timestamp, at, accuracy, satellites, altitude,
                    gpsStatus, LOCATION_TYPE_GPS));
            // `hops[i]` is the advance from fix i-1 to fix i, so fix i is followed by `hops[i + 1]`.
            travelled += i + 1 < samples ? hops[i + 1] : 0;
        }
        return blendRowShape(track, random);
    }

    /**
     * 行 `radius`：真机 70% 的行是 3.79（高德在 GPS 良好时的常数），其余 3.8..10.2。
     * 网络补点行的 30.0 由 {@link #blendRowShape} 写。
     */
    private static double radiusMeters(Random random) {
        if (random.nextDouble() < RADIUS_LONG_TAIL_CHANCE) {
            double tail = RADIUS_LONG_TAIL_MIN_METERS
                    + random.nextDouble() * (RADIUS_LONG_TAIL_MAX_METERS - RADIUS_LONG_TAIL_MIN_METERS);
            return Math.round(tail * 100.0) / 100.0;
        }
        if (random.nextDouble() < RADIUS_FLOOR_SHARE) {
            return GPS_RADIUS_FLOOR_METERS;
        }
        double drawn = ACCURACY_MIN_METERS
                + random.nextDouble() * (ACCURACY_MAX_METERS - ACCURACY_MIN_METERS);
        return Math.round(drawn * 100.0) / 100.0;
    }

    /**
     * 官方行形态的掺入：`type = -1` 的网络补点行、`type = 2` 的零星行，以及屏幕状态 1→2→3。
     *
     * 三条真机记录 1241 行的占比：`type` 0 = 97.18%、-1 = 1.13%、2 = 1.05%（其余是首末 5/6 与恢复
     * 8）；`locType` 1 = 99.19%、4 = 0.73%、5 = 0.08%；`state` 1 = 77.68%、3 = 18.21%、2 = 4.11%。
     *
     * 补点行不是新插的行，而是把一个已有时定点改成补点：官方那些行的坐标钉在上一个点上（里程
     * 因此不涨，`totalDis` 跟着冻结）、`count = 0`、`radius = 30.0`、`locType` 4 或 5，并且连着来
     * 3..6 行。改而不插，是因为轨迹几何与 10 秒窗口都按时间轴算，插行会把窗口相位推歪。
     *
     * `state` 是屏幕状态码（`plugin/OooO0O0.java` 的广播接收），官方一次跑步里单调
     * 1（亮屏）→2（息屏）→3（解锁），从不回退。
     */
    private static List<TrackSample> blendRowShape(List<TrackSample> track, Random random) {
        List<TrackSample> out = new ArrayList<>(track);
        int size = out.size();
        if (size < 12) {
            return out;
        }

        if (random.nextBoolean()) {
            int offAt = 1 + random.nextInt(Math.max(1, ((size - 2) * 4) / 5));
            int unlockAt = offAt + 2 + random.nextInt(40);
            for (int i = 0; i < size; i++) {
                int state = i < offAt ? 1 : i < unlockAt ? 2 : 3;
                out.set(i, out.get(i).withRowState(state));
            }
        }

        int target = Math.max(1, Math.round((float) (size * REJECTED_ROW_SHARE)));
        int covered = 0;
        int cursor = 1;
        while (covered < target && cursor < size - 1) {
            int span = REJECTED_BURST_MIN
                    + random.nextInt(REJECTED_BURST_MAX - REJECTED_BURST_MIN + 1);
            int end = Math.min(cursor + span, size - 1);
            if (end <= cursor) {
                break;
            }
            TrackSample pinned = out.get(cursor - 1);
            for (int i = cursor; i < end; i++) {
                out.set(i, random.nextDouble() < REJECTED_GPS_SHARE
                        ? rejectedGpsFix(out.get(i), random)
                        : out.get(i).asNetworkFix(pinned.point,
                                random.nextInt(4) == 0 ? LOCATION_TYPE_OFFLINE : LOCATION_TYPE_NETWORK));
                pinned = out.get(i);
                covered++;
            }
            // 两段之间至少隔几行正常点，免得整场都被补点吃掉。
            cursor = end + 1 + random.nextInt(8);
        }

        int typeTwoTarget = Math.max(1, Math.round((float) (size * TYPE_TWO_SHARE)));
        int marked = 0;
        for (int i = 1; i < size - 1 && marked < typeTwoTarget; i++) {
            if (out.get(i).rowType == 0) {
                out.set(i, out.get(i).withRowType(TrackSample.TYPE_TWO));
                marked++;
                i += 6 + random.nextInt(20);
            }
        }

        // `type = 3`：真机那些行确实在围栏外，生成的轨迹恒在场内（内缩是硬约束），所以这里只标
        // 列值不动几何。只标还没被别的规则占用的行；起点落在 `type = 0` 的行上，段内其他规则
        // 占用的行保持原类型，所以每条轨迹至少有这一行 `3`。
        int span = Math.max(1, Math.round((float) (size * TYPE_OUT_OF_FENCE_SHARE)));
        int spanFrom = 1 + random.nextInt(Math.max(1, size - span - 2));
        int spanEnd = Math.min(spanFrom + span, size - 1);
        int markedOut = 0;
        for (int i = spanFrom; i < spanEnd; i++) {
            if (out.get(i).rowType == TrackSample.TYPE_VALID) {
                out.set(i, out.get(i).withRowType(TrackSample.TYPE_OUT_OF_FENCE));
                markedOut++;
            }
        }
        if (markedOut == 0) {
            // 这段落在了别的规则占用的行上（被拒行占 1.1%、type 2 占 1%）；真机的 3 段也得有行。
            int fallback = -1;
            for (int i = spanFrom; i < size - 1 && fallback < 0; i++) {
                if (out.get(i).rowType == TrackSample.TYPE_VALID) {
                    fallback = i;
                }
            }
            for (int i = spanFrom - 1; i > 0 && fallback < 0; i--) {
                if (out.get(i).rowType == TrackSample.TYPE_VALID) {
                    fallback = i;
                }
            }
            if (fallback > 0) {
                out.set(fallback,
                        out.get(fallback).withRowType(TrackSample.TYPE_OUT_OF_FENCE));
            }
        }

        // 锁死的步距：真机两条从某一行起整段锁成一个值，另 22 条整场 0.0。
        if (random.nextDouble() < STEP_DISTANCE_CHANCE) {
            double value = Math.round((STEP_DISTANCE_MIN_METERS
                    + random.nextDouble() * (STEP_DISTANCE_MAX_METERS - STEP_DISTANCE_MIN_METERS))
                    * 100.0) / 100.0;
            int from = 2 + random.nextInt(size / 8 + 1);
            for (int i = from; i < size; i++) {
                out.set(i, out.get(i).withStepDistance(value));
            }
        }
        return out;
    }

    /**
     * A rejected GPS fix: the coordinates are the fix's own (not pinned to the previous one),
     * `radius` 18..36 m, speed zero. Two or three satellites and the receiver cannot grade the fix,
     * so the row carries `bdG = 0` instead of `GPS_ACCURACY_GOOD`.
     */
    private static TrackSample rejectedGpsFix(TrackSample fix, Random random) {
        boolean weak = random.nextDouble() < REJECTED_GPS_WEAK_SHARE;
        int satellites = weak
                ? REJECTED_GPS_SATELLITES_MIN
                        + random.nextInt(WEAK_FIX_SATELLITES - REJECTED_GPS_SATELLITES_MIN)
                : WEAK_FIX_SATELLITES
                        + random.nextInt(REJECTED_GPS_SATELLITES_MAX - WEAK_FIX_SATELLITES + 1);
        double accuracy = REJECTED_GPS_RADIUS_MIN_METERS
                + random.nextDouble() * (REJECTED_GPS_RADIUS_MAX_METERS - REJECTED_GPS_RADIUS_MIN_METERS);
        return new TrackSample(
                fix.timestampMillis,
                fix.point,
                accuracy,
                satellites,
                fix.altitudeMeters,
                satellites < WEAK_FIX_SATELLITES ? TrackSample.GPS_ACCURACY_WEAK : GPS_ACCURACY_GOOD,
                LOCATION_TYPE_GPS,
                fix.rowState,
                TrackSample.TYPE_REJECTED,
                fix.stepDistance);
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
