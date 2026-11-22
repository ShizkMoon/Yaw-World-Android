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
        envelopes();
        segmentCadenceState();
        tenSecondQueueNum();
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

    static RunBodyBuilder.Plan plan(List<TrackSample> samples) {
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
        // The rule model the live gateway returned (`runner/state/points.json` -> policy.runRuleModel):
        // 30 s segments, pace ceiling 2.17 min/km, cadence floor 60 steps/min.
        plan.timeIntervalSeconds = 30;
        plan.speedTop = 2.17;
        plan.speedBottom = 10.0;
        plan.stepTop = 300;
        plan.stepBottom = 60;
        plan.speedStandard = 900;
        plan.intervalStepModel = 0;
        List<RunBodyBuilder.FivePoint> points = new ArrayList<>();
        List<GeoPoint> checkpoints = checkpoints();
        for (int i = 0; i < checkpoints.size(); i++) {
            points.add(new RunBodyBuilder.FivePoint(
                    i, "打卡点" + (i + 1), checkpoints.get(i), true, true, i));
        }
        plan.fivePoints = points;
        return plan;
    }

    static RunBodyBuilder.Report report(List<TrackSample> samples) {
        RunBodyBuilder.Plan plan = plan(samples);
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
        int stepDistanceMoved = 0;
        int stepDistanceCloned = 0;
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
            // `MyLocation.stepDistance` is the accumulator that only takes the part of a hop the
            // distance total rejected (`OooOOO0.java:570-604`), so a forward hop leaves it at 0.0.
            // It is its own total, never `totalDis` rounded.
            if (row.getDoubleValue("stepDistance") != 0.0) {
                stepDistanceMoved++;
            }
            if (row.getDoubleValue("totalDis") >= 1.0
                    && row.getDoubleValue("stepDistance")
                            == RunBodyBuilder.round2(row.getDoubleValue("totalDis"))) {
                stepDistanceCloned++;
            }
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
        check("rows: stepDistance is the official accumulator, not totalDis",
                stepDistanceMoved == 0 && stepDistanceCloned == 0,
                stepDistanceMoved + " moved, " + stepDistanceCloned + " equal to totalDis");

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
        check("body: unauthorized is 0", body.getIntValue("unauthorized") == 0,
                "unauthorized " + body.getIntValue("unauthorized"));
        check("signFields: unauthorized is 0",
                "0".equals(report.signFields.getString("unauthorized")),
                "unauthorized " + report.signFields.getString("unauthorized"));
        check("envelope: 11 keys", JSON.parseObject(report.envelopeJson).size() == 11,
                "keys " + JSON.parseObject(report.envelopeJson).size());
    }

    /** The two series the official client never leaves empty on a finished run. */
    static void envelopes() {
        RunBodyBuilder.Report report = report(track());
        JSONObject envelope = JSON.parseObject(report.envelopeJson);

        String lapsText = gunzip(envelope.getString("laps_json"));
        JSONArray laps = JSON.parseArray(lapsText);
        check("laps_json: not empty", laps != null && !laps.isEmpty(), lapsText.isEmpty() ? "empty" : "rows " + laps.size());
        checkLapKeys(lapsText);
        double lapDistance = 0;
        int fullLaps = 0;
        int outOfOrder = 0;
        int badPace = 0;
        int badCadence = 0;
        int badStride = 0;
        for (int i = 0; i < laps.size(); i++) {
            JSONObject lap = laps.getJSONObject(i);
            lapDistance += lap.getDoubleValue("distance");
            if (lap.getBooleanValue("isFullLap")) {
                fullLaps++;
                if (lap.getDoubleValue("distance") != 1000.0) {
                    badPace++;
                }
            }
            if (lap.getIntValue("lapIndex") != i + 1 || lap.getLongValue("id") != i + 1) {
                outOfOrder++;
            }
            // Min/km of a human run, not m/s: a 1 km lap at 12 km/h is 5.0.
            double pace = lap.getDoubleValue("avgPace");
            if (lap.getLongValue("duration") > 0 && (pace < 3.0 || pace > 15.0)) {
                badPace++;
            }
            double cadence = lap.getDoubleValue("avgCadence");
            if (lap.getIntValue("step") > 0 && (cadence < 90.0 || cadence > 230.0)) {
                badCadence++;
            }
            double stride = lap.getDoubleValue("avgStride");
            if (lap.getIntValue("step") > 0 && (stride < 50.0 || stride > 250.0)) {
                badStride++;
            }
        }
        check("laps_json: two full laps for 2 km", fullLaps == 2, fullLaps + " full laps");
        check("laps_json: the closing row is a residual lap",
                !laps.getJSONObject(laps.size() - 1).getBooleanValue("isFullLap"),
                "last isFullLap " + laps.getJSONObject(laps.size() - 1).getBooleanValue("isFullLap"));
        check("laps_json: distance sums to the run", Math.abs(lapDistance - DISTANCE_METERS) < 1.0,
                String.format(java.util.Locale.ROOT, "sum %.1f m", lapDistance));
        check("laps_json: lapIndex and id ascend from 1", outOfOrder == 0, outOfOrder + " out of order");
        check("laps_json: full-lap pace in min/km", badPace == 0, badPace + " laps out of range");
        check("laps_json: avgCadence in steps/min", badCadence == 0, badCadence + " laps out of range");
        check("laps_json: avgStride in cm/step", badStride == 0, badStride + " laps out of range");

        String segmentsText = gunzip(envelope.getString("segment_json"));
        JSONArray segments = segmentsText.isEmpty() ? new JSONArray() : JSON.parseArray(segmentsText);
        check("segment_json: not empty", !segments.isEmpty(), segmentsText.isEmpty() ? "empty" : "rows " + segments.size());
        check("segment_json: one row per 30 s segment", segments.size() == DURATION_SECONDS / 30,
                "rows " + segments.size());
        checkSegmentKeys(segmentsText);
        int badSpeed = 0;
        int badStep = 0;
        int unsorted = 0;
        for (int i = 0; i < segments.size(); i++) {
            JSONObject segment = segments.getJSONObject(i);
            if (segment.getIntValue("id") != i + 1) {
                unsorted++;
            }
            // Min/km: a 30 s segment over ~70 m is about 7, which is nowhere near m/s (14).
            double speed = segment.getDoubleValue("avgSpeed");
            if (speed < 2.0 || speed > 20.0) {
                badSpeed++;
            }
            int step = segment.getIntValue("avgStep");
            if (step < 40 || step > 300) {
                badStep++;
            }
            if (segment.getIntValue("originAvgStep") != step) {
                badStep++;
            }
        }
        check("segment_json: ids ascend from 1", unsorted == 0, unsorted + " unsorted");
        check("segment_json: avgSpeed in min/km", badSpeed == 0, badSpeed + " rows out of range");
        check("segment_json: avgStep in steps/min", badStep == 0, badStep + " rows out of range");
    }

    /**
     * The 131072 bit compares the segment's cadence in steps per minute, not its step count
     * (`OooO00o.java:160,169-176`). The fixture's rule is rebuilt with a 120 steps/min floor while a
     * 30 s segment holds about 95 steps: an implementation that compared the count would flag every
     * row, an implementation that compares the rate flags none. Both numbers are read off the rows
     * themselves, so the check fails whichever side moves first.
     */
    static void segmentCadenceState() {
        RunBodyBuilder.Plan plan = plan(track());
        plan.stepBottom = 120;
        RunBodyBuilder.Report report = new RunBodyBuilder("selftest-salt").build(plan, plan.uuid);
        JSONArray segments = JSON.parseArray(
                gunzip(JSON.parseObject(report.envelopeJson).getString("segment_json")));
        int flagged = 0;
        int countWouldFlag = 0;
        for (int i = 0; i < segments.size(); i++) {
            JSONObject segment = segments.getJSONObject(i);
            if ((segment.getIntValue("state") & 131072) != 0) {
                flagged++;
            }
            // A 30 s segment holds `avgStep * 30 / 60` steps, i.e. half the cadence.
            long rawSteps = (long) segment.getIntValue("avgStep") * plan.timeIntervalSeconds / 60L;
            if (rawSteps < plan.stepBottom) {
                countWouldFlag++;
            }
        }
        check("segment_json: cadence bit uses steps/min, not the step count",
                flagged == 0 && countWouldFlag > 0,
                flagged + " rows flagged, " + countWouldFlag + " rows whose count is below the floor");
    }

    /**
     * `steps_record` and `speed_record` carry the segment counter as it stands when the row is
     * written (`OooOOO.java:669` passes `this.Oooo0O0` as the last constructor argument), not
     * `floor(runningSeconds / timeInterval)`. The fixture leaves a fix every 7 s against a 10 s
     * interval, so the counter turns over at 14 s and 28 s and the two rules disagree on all three
     * window ends: the rows must read `[0, 1, 2]` where the floor rule gives `[1, 2, 3]`.
     */
    static void tenSecondQueueNum() {
        long[] seconds = {0, 7, 14, 21, 28, 35};
        GeoPoint centre = new GeoPoint(22.48, 113.42, GeoPoint.Datum.GCJ02);
        List<TrackSample> samples = new ArrayList<>();
        for (long second : seconds) {
            samples.add(new TrackSample(
                    START_MILLIS + second * 1000L,
                    GeoPoint.offsetMeters(centre, 0.4 * second, 0.0),
                    4.0,
                    12,
                    10.0,
                    0,
                    TrackGenerator.LOCATION_TYPE_GPS));
        }
        RunBodyBuilder.Plan plan = plan(samples);
        plan.timeIntervalSeconds = 10;
        plan.distanceMeters = 40.0;
        plan.durationSeconds = 35;
        plan.stopMillis = START_MILLIS + 35_000L;
        JSONObject envelope = JSON.parseObject(
                new RunBodyBuilder("selftest-salt").build(plan, plan.uuid).envelopeJson);
        JSONArray steps = JSON.parseArray(gunzip(envelope.getString("step_freq_json")));
        JSONArray speeds = JSON.parseArray(gunzip(envelope.getString("speed_json")));
        List<Integer> stepNums = new ArrayList<>();
        List<Integer> speedNums = new ArrayList<>();
        int floorAgrees = 0;
        for (int i = 0; i < steps.size(); i++) {
            JSONObject row = steps.getJSONObject(i);
            stepNums.add(row.getIntValue("queueNum"));
            speedNums.add(speeds.getJSONObject(i).getIntValue("queueNum"));
            long runningSeconds = (row.getLongValue("endTime") - START_MILLIS) / 1000L;
            if (runningSeconds / plan.timeIntervalSeconds == row.getIntValue("queueNum")) {
                floorAgrees++;
            }
        }
        check("steps_record: queueNum is the counter, not floor(seconds / interval)",
                stepNums.equals(List.of(0, 1, 2)) && floorAgrees == 0,
                "counter " + stepNums + ", " + floorAgrees + " of " + steps.size()
                        + " rows agree with the floor rule");
        check("speed_record: queueNum matches steps_record", speedNums.equals(stepNums),
                "steps " + stepNums + ", speed " + speedNums);
    }

    /** `LapsBean` field order, 14 keys, no more and no fewer. */
    private static void checkLapKeys(String text) {
        String[] keys = {
            "avgCadence", "avgPace", "avgStride", "cumulativeDuration", "distance", "duration",
            "elevationGain", "endAltAbs", "endAltRel", "flag", "id", "isFullLap", "lapIndex", "step"};
        JSONObject row = JSON.parseArray(text).getJSONObject(0);
        check("laps_json: 14 keys", row.size() == keys.length, "keys " + row.keySet());
        checkKeyOrder("laps_json", text, keys);
    }

    /** `AnalysisStateDB` field order, 11 keys. */
    private static void checkSegmentKeys(String text) {
        String[] keys = {
            "avgSpeed", "avgStep", "distance", "endTime", "flag", "id", "intervalStepModel",
            "originAvgStep", "speedStandard", "startTime", "state"};
        JSONObject row = JSON.parseArray(text).getJSONObject(0);
        check("segment_json: 11 keys", row.size() == keys.length, "keys " + row.keySet());
        checkKeyOrder("segment_json", text, keys);
    }

    private static void checkKeyOrder(String label, String text, String[] keys) {
        int previous = -1;
        boolean ordered = true;
        for (String key : keys) {
            int at = text.indexOf("\"" + key + "\":", previous + 1);
            if (at < 0) {
                ordered = false;
                break;
            }
            previous = at;
        }
        check(label + ": keys in entity order", ordered, ordered ? "" : text.substring(0, Math.min(160, text.length())));
    }

    static String gunzip(String base64) {
        try {
            byte[] packed = java.util.Base64.getDecoder().decode(base64);
            try (java.util.zip.GZIPInputStream gzip = new java.util.zip.GZIPInputStream(
                    new java.io.ByteArrayInputStream(packed))) {
                return new String(gzip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("gunzip failed", e);
        }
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
