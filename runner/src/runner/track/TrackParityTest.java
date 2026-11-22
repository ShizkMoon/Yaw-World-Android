package runner.track;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.ServerClock;
import runner.cmd.GenRunCommand;
import runner.upload.ReverseGeocoder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        tenSecondStates();
        useMobilityToolsRule();
        tenSecondQueueNum();
        stepDiffs();
        uploadWindow();
        address();
        determinism();
        corpusParity();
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
        // `RunnerMain` 从同一个 `runRuleModel` 读它（`GenRunCommand` 的 `plan.unqualifiedRate`）。
        plan.unqualifiedRate = 30;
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
        // `bdG` is the GNSS signal grade, which Android has no API for; the client writes -1 on
        // every row it builds, so a recorded packet can only carry -1.
        check("rows: bdG is the client's -1 on every row",
                gpsStatuses.size() == 1 && gpsStatuses.contains(RunBodyBuilder.BDG_UNKNOWN),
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
     * 10 秒行的 `state`：段不合格时只有 `speed_json` 的行变成 2，`step_freq_json` 的行恒 0，
     * 正文 `totalSteps` 一个字节也不变。
     *
     * 证据：`OooO00o.java:133-144` 的两个循环，配速行写 `z ? 0 : 2`，步骤行整表写 0；而
     * `entity/database/StepsPerTenSec.java:127-137` 的构造器把 `state` 硬编码成 0，
     * `totalSteps`（`BaseDueRunPImpl.java:1228-1236`）又只认步骤行的 `state == 0`。
     * 2026-11-22 的审计报告说步骤行也写 0/2、不合格段整段剔出步数，与这两处矛盾。
     */
    static void tenSecondStates() {
        RunBodyBuilder.Plan clean = plan(track());
        RunBodyBuilder.Report qualified = new RunBodyBuilder("selftest-salt").build(clean, clean.uuid);

        RunBodyBuilder.Plan flagged = plan(track());
        // The fixture's cadence is about 190 steps/min; a 400 floor flags every segment with 131072.
        flagged.stepBottom = 400;
        RunBodyBuilder.Report rejected = new RunBodyBuilder("selftest-salt").build(flagged, flagged.uuid);

        JSONArray qualifiedSpeeds = JSON.parseArray(
                gunzip(JSON.parseObject(qualified.envelopeJson).getString("speed_json")));
        JSONArray rejectedSpeeds = JSON.parseArray(
                gunzip(JSON.parseObject(rejected.envelopeJson).getString("speed_json")));
        JSONArray rejectedSteps = JSON.parseArray(
                gunzip(JSON.parseObject(rejected.envelopeJson).getString("step_freq_json")));

        int qualifiedMarked = 0;
        for (int i = 0; i < qualifiedSpeeds.size(); i++) {
            if (qualifiedSpeeds.getJSONObject(i).getIntValue("state") != 0) {
                qualifiedMarked++;
            }
        }
        int rejectedMarked = 0;
        int rejectedPending = 0;
        for (int i = 0; i < rejectedSpeeds.size(); i++) {
            int state = rejectedSpeeds.getJSONObject(i).getIntValue("state");
            if (state == 2) {
                rejectedMarked++;
            } else if (state == 1) {
                rejectedPending++;
            }
        }
        int stepsMarked = 0;
        for (int i = 0; i < rejectedSteps.size(); i++) {
            if (rejectedSteps.getJSONObject(i).getIntValue("state") != 0) {
                stepsMarked++;
            }
        }

        check("speed_json: qualified segments leave every row at 0",
                !qualifiedSpeeds.isEmpty() && qualifiedMarked == 0,
                qualifiedMarked + " marked of " + qualifiedSpeeds.size());
        check("speed_json: a disqualified segment marks its rows 2",
                rejectedMarked > 0 && rejectedMarked + rejectedPending == rejectedSpeeds.size(),
                rejectedMarked + " rows at 2, " + rejectedPending + " still pending of "
                        + rejectedSpeeds.size());
        check("step_freq_json: state stays 0 on every row",
                !rejectedSteps.isEmpty() && stepsMarked == 0,
                stepsMarked + " marked of " + rejectedSteps.size());

        JSONObject qualifiedBody = JSON.parseObject(qualified.bodyJson);
        JSONObject rejectedBody = JSON.parseObject(rejected.bodyJson);
        check("totalSteps: a disqualified segment does not remove steps",
                rejectedBody.getIntValue("totalSteps") == qualifiedBody.getIntValue("totalSteps")
                        && rejectedBody.getIntValue("totalSteps") == rejected.steps,
                "rejected " + rejectedBody.getIntValue("totalSteps")
                        + " qualified " + qualifiedBody.getIntValue("totalSteps")
                        + " window sum " + rejected.steps);
        check("status: 1 exactly when useMobilityTools is 1",
                rejectedBody.getIntValue("useMobilityTools") == 1
                        && rejectedBody.getIntValue("status") == 1
                        && "1".equals(rejected.signFields.getString("status"))
                        && qualifiedBody.getIntValue("useMobilityTools") == 0
                        && qualifiedBody.getIntValue("status") == 0
                        && "0".equals(qualified.signFields.getString("status")),
                "rejected " + rejectedBody.getIntValue("useMobilityTools") + "/"
                        + rejectedBody.getIntValue("status") + " qualified "
                        + qualifiedBody.getIntValue("useMobilityTools") + "/"
                        + qualifiedBody.getIntValue("status"));
    }

    /**
     * `useMobilityTools` 的公式与 client 逐字一致：同一组输入、同一个期望值。这里的两个用例就是
     * `AnalysisSegmentsTest.halfTheSegmentsUnqualifiedAtRateFiftyStaysOff` 与
     * `allTheSegmentsUnqualifiedAtRateFiftyTurnsItOn` 的数字（`2/4` 在官方 int 除法下是 **0%**，
     * `4/4` 才是 100%），两条路径任何一边改了除法都会在这里对不上。
     */
    static void useMobilityToolsRule() {
        List<JSONObject> half = new ArrayList<>();
        half.add(segmentRow(256, 1));
        half.add(segmentRow(256, 1));
        half.add(segmentRow(0, 0));
        half.add(segmentRow(0, 0));
        List<JSONObject> all = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            all.add(segmentRow(256, 1));
        }
        check("useMobilityTools: 2 of 4 unqualified at rate 50 stays 0",
                RunBodyBuilder.useMobilityTools(half, 50, true) == 0,
                Integer.toString(RunBodyBuilder.useMobilityTools(half, 50, true)));
        check("useMobilityTools: 4 of 4 unqualified at rate 50 turns 1",
                RunBodyBuilder.useMobilityTools(all, 50, true) == 1,
                Integer.toString(RunBodyBuilder.useMobilityTools(all, 50, true)));
        check("useMobilityTools: interval closed always 0",
                RunBodyBuilder.useMobilityTools(all, 0, false) == 0,
                Integer.toString(RunBodyBuilder.useMobilityTools(all, 0, false)));
    }

    /** A segment row carrying only the columns {@link RunBodyBuilder#useMobilityTools} reads. */
    private static JSONObject segmentRow(int state, int intervalStepModel) {
        JSONObject row = new JSONObject(true);
        row.put("state", state);
        row.put("intervalStepModel", intervalStepModel);
        row.put("avgSpeed", 5.0);
        row.put("speedStandard", 900);
        return row;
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

    /**
     * `step_freq_json` 的 `maxDiff / minDiff / avgDiff`：官方 `OooOOO.OooooO0(float)`
     * （`OooOOO.java:688-700`）的逐步间隔统计。窗口步数在 runner 里由距离/步长推出（步频传感器
     * 读不到），所以间隔样本只能由步数反推：均间隔 = 10000/n 毫秒，逐样本 ±8% 抖动，三值再按
     * 官方的 max/min/sum÷count 累计（min 初值 1000，avg 只算 f > 0.01 的样本）。
     */
    static void stepDiffs() {
        RunBodyBuilder.Plan plan = plan(track());
        RunBodyBuilder builder = new RunBodyBuilder("selftest-salt");
        RunBodyBuilder.Report report = builder.build(plan, plan.uuid);
        JSONArray rows = JSON.parseArray(gunzip(
                JSON.parseObject(report.envelopeJson).getString("step_freq_json")));

        int emptyWindows = 0;
        int unordered = 0;
        int outOfBand = 0;
        Set<Float> avgs = new HashSet<>();
        String worst = "";
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            int steps = row.getIntValue("stepsNum");
            float max = row.getFloatValue("maxDiff");
            float min = row.getFloatValue("minDiff");
            float avg = row.getFloatValue("avgDiff");
            if (steps == 0) {
                if (max == 0.0f && min == 1000.0f && avg == 0.0f) {
                    emptyWindows++;
                } else {
                    outOfBand++;
                    worst = "empty window wrote " + max + "/" + min + "/" + avg;
                }
                continue;
            }
            avgs.add(avg);
            double mean = 10_000.0 / steps;
            // 单步窗口的 min 停在初值 1000 是官方的字面行为（min = Math.min(f, 1000)），
            // 多步窗口才保证 min <= avg <= max。
            if (steps > 1 && !(min <= avg && avg <= max)) {
                unordered++;
            }
            if (!(max <= mean * (1.0 + 0.08) + 1e-3)
                    || !(min >= mean * (1.0 - 0.08) - 1e-3 || min == 1000.0f)
                    || !(avg >= mean * (1.0 - 0.08) - 1e-3 && avg <= mean * (1.0 + 0.08) + 1e-3)) {
                outOfBand++;
                worst = "steps=" + steps + " mean=" + mean + " got " + max + "/" + min + "/" + avg;
            }
        }
        check("step_freq: every window carries the three interval stats",
                !rows.isEmpty() && outOfBand == 0 && unordered == 0,
                rows.size() + " windows, " + outOfBand + " out of band, " + unordered
                        + " unordered, " + emptyWindows + " empty" + (worst.isEmpty() ? "" : "; " + worst));
        check("step_freq: avgDiff follows the window's step count",
                avgs.size() > 5, avgs.size() + " distinct avgDiff values");

        // 无样本窗口的哨兵：官方构造器的初值，一步也没走的窗口就发这三个数。
        RunBodyBuilder.StepDiffs none = RunBodyBuilder.stepDiffs(START_MILLIS, 0, 0);
        check("step_freq: a window without steps writes 0 / 1000 / 0",
                none.maxDiff == 0.0f && none.minDiff == 1000.0f && none.avgDiff == 0.0f,
                none.maxDiff + "/" + none.minDiff + "/" + none.avgDiff);
        // 同一个（起跑时刻, 窗口号, 步数）必须给出同一组值，重启重算不变。
        RunBodyBuilder.StepDiffs again = RunBodyBuilder.stepDiffs(START_MILLIS, 0, 47);
        RunBodyBuilder.StepDiffs first = RunBodyBuilder.stepDiffs(START_MILLIS, 0, 47);
        check("step_freq: the draw is deterministic in (start, window, steps)",
                first.maxDiff == again.maxDiff && first.minDiff == again.minDiff
                        && first.avgDiff == again.avgDiff,
                first.maxDiff + "/" + first.minDiff + "/" + first.avgDiff);
        check("step_freq: a faster cadence gives a shorter interval",
                RunBodyBuilder.stepDiffs(START_MILLIS, 0, 50).avgDiff
                        < RunBodyBuilder.stepDiffs(START_MILLIS, 0, 25).avgDiff,
                "50 steps " + RunBodyBuilder.stepDiffs(START_MILLIS, 0, 50).avgDiff
                        + " ms, 25 steps " + RunBodyBuilder.stepDiffs(START_MILLIS, 0, 25).avgDiff + " ms");
    }

    /**
     * `startTime` 用服务器校时（`core/ServerDate.OooO0o()`），`stopTime` 是裸设备墙钟
     * （`OooOo.java:536`）。两个量互不推导：设备钟与服务器差 90 秒时，只允许 `startTime` 移过去。
     */
    static void uploadWindow() {
        long deviceNow = START_MILLIS;
        long serverNow = deviceNow - 90_000L;
        long[] wall = {deviceNow};
        long[] elapsed = {50_000L};
        ServerClock clock = new ServerClock(() -> wall[0], () -> elapsed[0]);

        GenRunCommand.UploadWindow synced =
                GenRunCommand.uploadWindow(clock, serverNow, DURATION_SECONDS, deviceNow);
        check("startTime: gmttime 基准（服务器时间减时长）",
                synced.startMillis == serverNow - DURATION_SECONDS * 1000L,
                "startMillis=" + synced.startMillis + " expected=" + (serverNow - DURATION_SECONDS * 1000L));
        check("stopTime: 裸设备墙钟，不跟 startTime 校时",
                synced.stopMillis == deviceNow,
                "stopMillis=" + synced.stopMillis + " deviceNow=" + deviceNow);

        // 同步之后按单调钟走：设备墙钟被改不影响，单调钟过 5 秒服务器时间也过 5 秒。
        wall[0] = deviceNow + 3_600_000L;
        elapsed[0] = 55_000L;
        check("startTime: 同步后随单调钟前进，不跟设备墙钟跳变",
                clock.now() == serverNow + 5_000L,
                "now=" + clock.now() + " expected=" + (serverNow + 5_000L));

        // 拿不到 gmttime：退回本机墙钟，与改动前的取值逐位相同（官方 OooO0O0 == 0 分支）。
        long[] steadyWall = {deviceNow};
        long[] steadyElapsed = {50_000L};
        GenRunCommand.UploadWindow fallback = GenRunCommand.uploadWindow(
                new ServerClock(() -> steadyWall[0], () -> steadyElapsed[0]),
                null, DURATION_SECONDS, deviceNow);
        check("startTime: 没有 gmttime 时退回本机墙钟",
                fallback.startMillis == deviceNow - DURATION_SECONDS * 1000L,
                "startMillis=" + fallback.startMillis);
    }

    /**
     * `address`：官方是高德逆地理回掉的 `province + city + district`（`map/gaode/OooO.java:19-29`），
     * 失败写空串。两个来源的响应解析在这里用固定报文验证；无 key 的真实网络请求不在自检里跑
     * （离线也要能过），但两个解析器都不抛异常这一点必须验到；配了 `AMAP_WEB_KEY` 的机器上额外
     * 跑一次真实请求，把 key 有效、网络可达这两件事也从自检里罚住。
     */
    static void address() {
        JSONObject amap = JSON.parseObject("{\"status\":\"1\",\"regeocode\":{\"addressComponent\":"
                + "{\"province\":\"广东省\",\"city\":\"深圳市\",\"district\":\"南山区\"}}}");
        check("address: 高德省份三段直接拼接",
                ReverseGeocoder.addressFromAmap(amap).equals("广东省深圳市南山区"),
                ReverseGeocoder.addressFromAmap(amap));
        // 直辖市两个字段同值，官方也是原样拼接，不去重。
        JSONObject municipality = JSON.parseObject("{\"status\":\"1\",\"regeocode\":{\"addressComponent\":"
                + "{\"province\":\"北京市\",\"city\":\"北京市\",\"district\":\"海淀区\"}}}");
        check("address: 高德直辖市字段按官方原样拼接",
                ReverseGeocoder.addressFromAmap(municipality).equals("北京市北京市海淀区"),
                ReverseGeocoder.addressFromAmap(municipality));
        check("address: 高德失败（status != 1）写空串",
                ReverseGeocoder.addressFromAmap(JSON.parseObject(
                        "{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\"}")).isEmpty()
                        && ReverseGeocoder.addressFromAmap(JSON.parseObject("{}")).isEmpty()
                        && ReverseGeocoder.addressFromAmap(null).isEmpty(),
                "failure -> empty");

        JSONObject nominatim = JSON.parseObject("{\"address\":{\"state\":\"广东省\",\"city\":\"深圳市\","
                + "\"county\":\"南山区\",\"country\":\"中国\"}}");
        check("address: Nominatim state/city/county 拼成省市区",
                ReverseGeocoder.addressFromNominatim(nominatim).equals("广东省深圳市南山区"),
                ReverseGeocoder.addressFromNominatim(nominatim));
        JSONObject nominatimMunicipality = JSON.parseObject("{\"address\":{\"state\":\"北京市\","
                + "\"city\":\"北京市\",\"district\":\"海淀区\"}}");
        check("address: Nominatim 相邻重复段只保留一段",
                ReverseGeocoder.addressFromNominatim(nominatimMunicipality).equals("北京市海淀区"),
                ReverseGeocoder.addressFromNominatim(nominatimMunicipality));
        check("address: Nominatim 缺 city 时县当市、镇当区",
                ReverseGeocoder.addressFromNominatim(JSON.parseObject("{\"address\":{\"state\":\"广东省\","
                        + "\"county\":\"英德市\",\"town\":\"浛洸镇\"}}"))
                        .equals("广东省英德市浛洸镇"),
                ReverseGeocoder.addressFromNominatim(JSON.parseObject("{\"address\":{\"state\":\"广东省\","
                        + "\"county\":\"英德市\",\"town\":\"浛洸镇\"}}")));
        check("address: Nominatim 缺字段/缺响应时退 display_name 或空串",
                ReverseGeocoder.addressFromNominatim(JSON.parseObject(
                        "{\"display_name\":\"海淀区, 北京市, 中国\"}")).isEmpty()
                        && ReverseGeocoder.addressFromNominatim(JSON.parseObject("{\"address\":{}}")).isEmpty()
                        && ReverseGeocoder.addressFromNominatim(null).isEmpty(),
                "no address block -> empty");

        // 坐标门限（官方 lat > 1 && lng > 1）：不合法就直接空串，不发请求、不抛。
        ReverseGeocoder geocoder = new ReverseGeocoder("");
        check("address: 非法坐标返回空串且不抛",
                geocoder.resolve(0.5, 0.5).isEmpty() && geocoder.resolve(31.2, 0.0).isEmpty(),
                "coordinates below the gate");

        // 配了 key 的机器上顺带跑一次真实请求：非空才说明 key 与网络都对。没 key 就跳过，
        // 否则离线自检会变成一次必然失败的网络超时。
        String amapKey = ReverseGeocoder.configuredAmapKey();
        if (!amapKey.isEmpty()) {
            String live = new ReverseGeocoder(amapKey).resolve(22.479294, 113.416801);
            check("address: 配了 AMAP_WEB_KEY 时真实逆地理返回非空",
                    !live.isEmpty(), "live=\"" + live + "\"");
        }

        // 正文与签名同一个值：两处都是 plan.address，不是一处硬编码的空串。
        RunBodyBuilder.Plan plan = plan(track());
        plan.address = "广东省深圳市南山区";
        RunBodyBuilder.Report report = new RunBodyBuilder("selftest-salt").build(plan, plan.uuid);
        check("address: 正文与 31 个签名字段发同一个值",
                plan.address.equals(JSON.parseObject(report.bodyJson).getString("address"))
                        && plan.address.equals(report.signFields.getString("address")),
                "body=" + JSON.parseObject(report.bodyJson).getString("address")
                        + " signed=" + report.signFields.getString("address"));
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

    // ---- three-way corpus parity --------------------------------------------

    /**
     * `core/fixtures/run_report_corpus.json` holds five recorded runs together with the exact texts
     * the client produces for them. Building the same plan here has to reproduce every byte, which
     * is what pins the runner to the client without a phone in the loop. The Rust core is the third
     * reader: its own test regenerates that file, so a change on either side breaks a build.
     */
    private static void corpusParity() {
        String text;
        try {
            text = Files.readString(Path.of("core", "fixtures", "run_report_corpus.json"),
                    StandardCharsets.UTF_8);
        } catch (IOException error) {
            check("corpus: the fixture is readable", false, error.toString());
            return;
        }
        JSONObject document = JSON.parseObject(text);
        check("corpus: version", document.getIntValue("version") == 1,
                "version " + document.getIntValue("version"));
        String salt5 = document.getString("salt5");
        JSONArray cases = document.getJSONArray("cases");
        check("corpus: five cases", cases.size() == 5, cases.size() + " cases");

        for (int index = 0; index < cases.size(); index++) {
            JSONObject entry = cases.getJSONObject(index);
            String name = entry.getString("name");
            RunBodyBuilder.Plan plan = corpusPlan(entry.getJSONObject("input"));
            RunBodyBuilder builder = new RunBodyBuilder(salt5);
            RunBodyBuilder.Report report = builder.build(plan, entry.getString("rrid"));
            RunBodyBuilder.SegmentTable table = builder.segmentTable(plan, builder.rowPoints(plan));
            JSONObject expected = entry.getJSONObject("expected");

            compareText(name + ": run_data", expected.getString("runData"), report.rows.toJSONString());
            compareText(name + ": step_freq_json", expected.getString("stepsPerTenSec"),
                    builder.stepsPerTenSec(plan).toJSONString());
            compareText(name + ": speed_json", expected.getString("speedPerTenSec"),
                    builder.speedPerTenSec(plan, table.tenSecondStates).toJSONString());
            compareText(name + ": laps_json", expected.getString("laps"),
                    JSON.toJSONString(builder.lapRows(plan)));
            compareText(name + ": segment_json", expected.getString("segments"),
                    JSON.toJSONString(table.rows));
            compareText(name + ": fivePointJson", expected.getString("fivePointJson"),
                    builder.fivePointContainer(plan));
            compareText(name + ": body", expected.getString("body"), report.bodyJson);
            compareText(name + ": objectKey", expected.getString("objectKey"), report.objectKey);
            compareText(name + ": originalSign", expected.getString("originalSign"), report.originalSign);
            compareText(name + ": signature", expected.getString("signature"), report.signature);
            compareText(name + ": distance", Integer.toString(expected.getIntValue("distanceMeters")),
                    Integer.toString(report.distance));
            compareText(name + ": steps", Integer.toString(expected.getIntValue("steps")),
                    Integer.toString(report.steps));
            compareText(name + ": calorie", Integer.toString(expected.getIntValue("calorie")),
                    Integer.toString(report.calorie));
            compareText(name + ": speed", Long.toString(expected.getLongValue("speed")),
                    Long.toString(report.speedStored));

            JSONObject wanted = expected.getJSONObject("signFields");
            int differing = 0;
            String first = "";
            for (String key : wanted.keySet()) {
                String want = wanted.getString(key);
                String got = report.signFields.getString(key);
                if (!want.equals(got)) {
                    if (differing == 0) {
                        first = key + ": expected " + want + ", got " + got;
                    }
                    differing++;
                }
            }
            check(name + ": 31 signed fields",
                    differing == 0 && report.signFields.size() == wanted.size(),
                    differing + " differ, " + first);
        }
    }

    /** The corpus `input` block as the builder's own input type. */
    static RunBodyBuilder.Plan corpusPlan(JSONObject input) {
        RunBodyBuilder.Plan plan = new RunBodyBuilder.Plan();
        plan.uuid = input.getString("uuid");
        plan.uid = input.getIntValue("uid");
        plan.unid = input.getIntValue("unid");
        plan.startMillis = input.getLongValue("startMillis");
        plan.stopMillis = input.getLongValue("stopMillis");
        long runMillis = input.getLongValue("runDurationMillis");
        plan.durationSeconds = runMillis > 0
                ? runMillis / 1000
                : Math.max(0, plan.stopMillis - plan.startMillis) / 1000;
        plan.flagMillis = input.containsKey("flagMillis")
                ? Long.valueOf(input.getLongValue("flagMillis"))
                : null;
        plan.distanceMeters = input.getDoubleValue("distanceMeters");
        plan.address = input.getString("address");
        plan.geoFencesJson = input.getString("geoFencesJson");
        plan.runAreaId = input.getIntValue("runAreaId");
        plan.freedomElectronicFence = input.getBooleanValue("freedomElectronicFence");
        plan.selDistance = input.getIntValue("selDistance");
        plan.policy = input.getIntValue("policy");
        plan.selRunTime = input.getIntValue("selRunTime");
        plan.timeIntervalSeconds = input.getIntValue("timeIntervalSeconds");
        plan.complete = input.getBooleanValue("complete");
        plan.unCompleteReason = input.getIntValue("unCompleteReason");
        plan.unauthorized = input.getIntValue("unauthorized");
        plan.roomId = input.getIntValue("roomId");
        plan.themeId = input.getIntValue("themeId");
        plan.goalId = input.getIntValue("goalId");
        plan.sportType = input.getIntValue("sportType");
        plan.weightKg = input.getDoubleValue("weightKg");
        plan.male = input.getBooleanValue("male");
        plan.unqualifiedRate = input.getIntValue("unqualifiedRate");
        plan.stepBottom = (int) input.getDoubleValue("stepBottom");
        plan.intervalStepModel = input.getIntValue("intervalStepModel");
        plan.speedStandard = input.getIntValue("speedStandard");
        plan.speedTop = input.getDoubleValue("speedTop");
        plan.stepTop = input.getIntValue("stepTop");
        plan.samples = corpusSamples(input.getJSONArray("samples"));
        plan.windows = corpusWindows(input.getJSONArray("windows"));
        plan.fivePoints = corpusFivePoints(input.getJSONArray("fivePoints"));
        return plan;
    }

    static List<TrackSample> corpusSamples(JSONArray array) {
        List<TrackSample> samples = new ArrayList<>();
        for (int index = 0; index < array.size(); index++) {
            JSONObject row = array.getJSONObject(index);
            samples.add(new TrackSample(
                    row.getLongValue("timestampMillis"),
                    new GeoPoint(row.getDoubleValue("lat"), row.getDoubleValue("lng"),
                            GeoPoint.Datum.GCJ02),
                    row.getDoubleValue("accuracyMeters"),
                    row.getIntValue("satellites"),
                    row.getDoubleValue("altitudeMeters"),
                    RunBodyBuilder.BDG_UNKNOWN,
                    1));
        }
        return samples;
    }

    static List<RunBodyBuilder.TenSecond> corpusWindows(JSONArray array) {
        List<RunBodyBuilder.TenSecond> windows = new ArrayList<>();
        for (int index = 0; index < array.size(); index++) {
            JSONObject row = array.getJSONObject(index);
            RunBodyBuilder.TenSecond window = new RunBodyBuilder.TenSecond();
            window.distance = row.getDoubleValue("distance");
            window.stepsNum = row.getIntValue("stepsNum");
            window.beginTime = row.getLongValue("beginTime");
            window.endTime = row.getLongValue("endTime");
            window.id = index;
            windows.add(window);
        }
        return windows;
    }

    static List<RunBodyBuilder.FivePoint> corpusFivePoints(JSONArray array) {
        List<RunBodyBuilder.FivePoint> points = new ArrayList<>();
        for (int index = 0; index < array.size(); index++) {
            JSONObject row = array.getJSONObject(index);
            points.add(new RunBodyBuilder.FivePoint(
                    row.getIntValue("id"),
                    row.getString("name"),
                    new GeoPoint(row.getDoubleValue("gcj02Lat"), row.getDoubleValue("gcj02Lng"),
                            GeoPoint.Datum.GCJ02),
                    row.getBooleanValue("isFixed"),
                    row.getBooleanValue("passed"),
                    row.getIntValue("position")));
        }
        return points;
    }

    /** Byte comparison that reports the first differing offset instead of two 50 KB strings. */
    private static void compareText(String label, String expected, String actual) {
        if (expected.equals(actual)) {
            check(label, true, "");
            return;
        }
        int limit = Math.min(expected.length(), actual.length());
        int at = 0;
        while (at < limit && expected.charAt(at) == actual.charAt(at)) {
            at++;
        }
        int from = Math.max(0, at - 60);
        check(label, false, "differs at " + at + " of " + expected.length() + "/" + actual.length()
                + " expected ..." + slice(expected, from) + "... got ..." + slice(actual, from) + "...");
    }

    private static String slice(String text, int from) {
        return text.substring(from, Math.min(text.length(), from + 140));
    }

    private static void check(String label, boolean ok, String detail) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok   " : "FAIL ") + label + (detail.isEmpty() ? "" : " (" + detail + ")"));
    }
}
