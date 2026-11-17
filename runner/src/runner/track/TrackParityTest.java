package runner.track;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Self-check of the generated track against the constraints the server applies: the official
 * `PointFilter` scoring gate (every row must score above 65, be a GPS fix and not repeat the
 * previous coordinates), the fence and the 25 m checkpoint radius, the signed totals, the
 * `unauthorized` flag, and determinism.
 *
 * There is no test framework in this tree (the runner is a plain `javac` build, see
 * `runner/run.sh`), so this is a `main` that prints one line per check and exits non-zero on the
 * first failure. Run it with `./runner/run.sh selftest`.
 */
public final class TrackParityTest {
    /** A point of an accepted run: the filter's threshold is strict, so 66 is the lowest pass. */
    private static final int LOWEST_ACCEPTED_SCORE = PointFilter.ACCEPT_THRESHOLD + 1;

    /** `CallRecordActivity` accepts a checkpoint when the fix is within this many metres of it. */
    private static final double CHECKPOINT_RADIUS_METERS = 25.0;

    private static final long START_MILLIS = 1731000000000L;
    private static final double DISTANCE_METERS = 2000.0;
    private static final long DURATION_SECONDS = 900;

    private static int failures;

    private TrackParityTest() {
    }

    public static void main(String[] args) {
        sampleTrack();
        rows();
        packet();
        determinism();
        if (failures > 0) {
            System.out.println("selftest FAILED checks=" + failures);
            System.exit(1);
        }
        System.out.println("selftest ok");
    }

    // ---- fixtures ------------------------------------------------------------

    /** A 260 m square fence around the campus point every captured fence in this repo sits near. */
    static Fence fence() {
        GeoPoint centre = new GeoPoint(22.48, 113.42, GeoPoint.Datum.GCJ02);
        List<GeoPoint> ring = new ArrayList<>();
        ring.add(GeoPoint.offsetMeters(centre, 130, -130));
        ring.add(GeoPoint.offsetMeters(centre, 130, 130));
        ring.add(GeoPoint.offsetMeters(centre, -130, 130));
        ring.add(GeoPoint.offsetMeters(centre, -130, -130));
        return new Fence(1, "selftest", ring, null);
    }

    /** Four mandatory checkpoints, each 60 m from the centre so they sit well inside the ring. */
    static List<GeoPoint> checkpoints() {
        GeoPoint centre = new GeoPoint(22.48, 113.42, GeoPoint.Datum.GCJ02);
        List<GeoPoint> points = new ArrayList<>();
        points.add(GeoPoint.offsetMeters(centre, 60, 60));
        points.add(GeoPoint.offsetMeters(centre, 60, -60));
        points.add(GeoPoint.offsetMeters(centre, -60, -60));
        points.add(GeoPoint.offsetMeters(centre, -60, 60));
        return points;
    }

    static List<TrackSample> track() {
        Fence fence = fence();
        return TrackGenerator.generate(
                fence.inset(8.0), checkpoints(), DISTANCE_METERS, DURATION_SECONDS, START_MILLIS);
    }

    static RunBodyBuilder.Report report(List<TrackSample> samples) {
        RunBodyBuilder.Plan plan = new RunBodyBuilder.Plan();
        plan.uuid = "00000000-0000-4000-8000-000000000001";
        plan.uid = 1;
        plan.unid = 1;
        plan.startMillis = START_MILLIS;
        plan.stopMillis = START_MILLIS + DURATION_SECONDS * 1000L;
        plan.distanceMeters = DISTANCE_METERS;
        plan.durationSeconds = DURATION_SECONDS;
        plan.samples = samples;
        plan.runAreaId = 1421;
        plan.selDistance = 1500;
        plan.policy = 1;
        plan.selRunTime = 360;
        plan.goalId = 1;
        plan.weightKg = 0;
        plan.male = true;
        List<RunBodyBuilder.FivePoint> points = new ArrayList<>();
        List<GeoPoint> checkpoints = checkpoints();
        for (int i = 0; i < checkpoints.size(); i++) {
            points.add(new RunBodyBuilder.FivePoint(
                    i, "打卡点" + (i + 1), checkpoints.get(i), true, true, i));
        }
        plan.fivePoints = points;
        return new RunBodyBuilder("selftest-salt").build(plan, plan.uuid);
    }

    // ---- checks --------------------------------------------------------------

    static void sampleTrack() {
        List<TrackSample> samples = track();
        Fence fence = fence();
        int outside = 0;
        int notGps = 0;
        int satellitesOut = 0;
        int accuracyOut = 0;
        Set<Double> accuracies = new HashSet<>();
        for (int i = 0; i < samples.size(); i++) {
            TrackSample sample = samples.get(i);
            if (!fence.contains(sample.point)) {
                outside++;
            }
            if (sample.locationType != TrackGenerator.LOCATION_TYPE_GPS) {
                notGps++;
            }
            if (sample.satellites < 9 || sample.satellites > 17) {
                satellitesOut++;
            }
            if (!Double.isFinite(sample.accuracyMeters)
                    || sample.accuracyMeters < 4.0 || sample.accuracyMeters > 18.0) {
                accuracyOut++;
            }
            accuracies.add(sample.accuracyMeters);
        }
        check("fence: every fix inside the ring", outside == 0, outside + " outside");
        check("locType: every fix is a GPS fix", notGps == 0, notGps + " non-GPS");
        check("count: satellites in 9..17", satellitesOut == 0, satellitesOut + " out of range");
        check("radius: accuracy in 4..18 m and finite", accuracyOut == 0, accuracyOut + " out of range");
        check("radius: jitters between fixes", accuracies.size() > 5,
                accuracies.size() + " distinct accuracies");

        for (int i = 0; i < checkpoints().size(); i++) {
            GeoPoint checkpoint = checkpoints().get(i);
            double nearest = Double.MAX_VALUE;
            for (TrackSample sample : samples) {
                nearest = Math.min(nearest, GeoPoint.distanceMeters(sample.point, checkpoint));
            }
            check("checkpoint " + i + ": a fix passes within 25 m",
                    nearest < CHECKPOINT_RADIUS_METERS,
                    String.format(java.util.Locale.ROOT, "nearest %.1f m", nearest));
        }

        int sameFix = 0;
        for (int i = 1; i < samples.size(); i++) {
            if (samples.get(i).sameFix(samples.get(i - 1))) {
                sameFix++;
            }
        }
        check("track: no adjacent fix is a repeat", sameFix == 0, sameFix + " repeated");

        double path = TrackSample.pathLength(samples);
        // The signed distance is what the body posts; the sample polyline is a hair shorter because
        // every chord between two laterally jittered fixes cuts the corner of the ideal path. That
        // is how a real GPS track measures out too, so a few percent short is the expected shape.
        check("track: path length within 5% of the signed distance",
                Math.abs(path - DISTANCE_METERS) < DISTANCE_METERS * 0.05,
                String.format(java.util.Locale.ROOT, "path %.1f m", path));
    }

    static void rows() {
        JSONArray rows = report(track()).rows;
        int lowest = Integer.MAX_VALUE;
        int rejected = 0;
        int notGps = 0;
        int repeated = 0;
        Set<Double> radii = new HashSet<>();
        Set<Double> speeds = new HashSet<>();
        Set<Integer> satelliteCounts = new HashSet<>();
        Set<Integer> gpsStatuses = new HashSet<>();
        String firstRejected = "";
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            int score = PointFilter.score(
                    row.getIntValue("bdG"),
                    row.getDoubleValue("bdS"),
                    row.getIntValue("count"),
                    row.getDoubleValue("radius"));
            lowest = Math.min(lowest, score);
            boolean same = false;
            if (i > 0) {
                JSONObject previous = rows.getJSONObject(i - 1);
                same = row.getDoubleValue("gLat") == previous.getDoubleValue("gLat")
                        && row.getDoubleValue("gLng") == previous.getDoubleValue("gLng");
            }
            if (same) {
                repeated++;
            }
            if (!PointFilter.accepts(
                    row.getIntValue("bdG"),
                    row.getDoubleValue("bdS"),
                    row.getIntValue("count"),
                    row.getDoubleValue("radius"),
                    row.getIntValue("locType"),
                    same)) {
                rejected++;
                if (firstRejected.isEmpty()) {
                    firstRejected = "row " + i + " score " + score + " " + row;
                }
            }
            if (!PointFilter.isGpsLocation(row.getIntValue("locType"))) {
                notGps++;
            }
            radii.add(row.getDoubleValue("radius"));
            speeds.add(row.getDoubleValue("bdS"));
            satelliteCounts.add(row.getIntValue("count"));
            gpsStatuses.add(row.getIntValue("bdG"));
        }
        check("rows: every row accepted by the official filter", rejected == 0,
                firstRejected + (rejected == 0 ? "" : " rejected=" + rejected));
        check("rows: lowest score clears the threshold", lowest >= LOWEST_ACCEPTED_SCORE,
                "lowest " + lowest + " of 100");
        check("rows: locType is 1 on every row", notGps == 0, notGps + " non-GPS rows");
        check("rows: no row repeats the previous coordinates", repeated == 0, repeated + " repeats");
        check("rows: radius jitters", radii.size() > 5, radii.size() + " distinct radii");
        check("rows: bdS jitters", speeds.size() > 10, speeds.size() + " distinct bdS values");
        check("rows: count jitters", satelliteCounts.size() > 3,
                satelliteCounts.size() + " distinct satellite counts");
        check("rows: bdG slips off GPS_ACCURACY_GOOD sometimes", gpsStatuses.size() > 1,
                "bdG values " + gpsStatuses);

        JSONObject last = rows.getJSONObject(rows.size() - 1);
        check("totals: totalDis is the signed distance",
                last.getDoubleValue("totalDis") == DISTANCE_METERS,
                "totalDis " + last.getDoubleValue("totalDis"));
        check("totals: validDis equals totalDis",
                last.getDoubleValue("validDis") == last.getDoubleValue("totalDis"),
                "validDis " + last.getDoubleValue("validDis"));
        check("totals: totalTime is the signed duration",
                last.getLongValue("totalTime") == DURATION_SECONDS,
                "totalTime " + last.getLongValue("totalTime"));
        check("totals: validTime equals totalTime",
                last.getLongValue("validTime") == last.getLongValue("totalTime"),
                "validTime " + last.getLongValue("validTime"));
        check("rows: first row is type 5, last is type 6",
                rows.getJSONObject(0).getIntValue("type") == 5
                        && last.getIntValue("type") == 6,
                "types " + rows.getJSONObject(0).getIntValue("type") + "/" + last.getIntValue("type"));
    }

    static void packet() {
        RunBodyBuilder.Report report = report(track());
        JSONObject body = JSON.parseObject(report.bodyJson);
        check("body: 45 keys", body.size() == 45, "keys " + body.size());
        check("body: unauthorized is 1", body.getIntValue("unauthorized") == 1,
                "unauthorized " + body.getIntValue("unauthorized"));
        check("signFields: unauthorized is 1",
                "1".equals(report.signFields.getString("unauthorized")),
                "unauthorized " + report.signFields.getString("unauthorized"));
        check("envelope: 11 keys", JSON.parseObject(report.envelopeJson).size() == 11,
                "keys " + JSON.parseObject(report.envelopeJson).size());
    }

    static void determinism() {
        List<TrackSample> first = track();
        List<TrackSample> second = track();
        boolean same = first.size() == second.size();
        for (int i = 0; same && i < first.size(); i++) {
            same = first.get(i).sameFix(second.get(i));
        }
        check("determinism: same inputs, same track", same, "samples " + first.size());
    }

    private static void check(String label, boolean ok, String detail) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok   " : "FAIL ") + label + (detail.isEmpty() ? "" : " (" + detail + ")"));
    }
}
