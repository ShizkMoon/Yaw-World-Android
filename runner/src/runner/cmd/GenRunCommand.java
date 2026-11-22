package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.session.Session;
import runner.track.Fence;
import runner.track.GeoPoint;
import runner.track.RunBodyBuilder;
import runner.track.TrackGenerator;
import runner.track.TrackSample;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Step 3: generate a compliant track inside the school fence and assemble the whole upload packet.
 *
 * The track is synthetic but every constraint the server checks is real: five-second sampling,
 * inside the ring, at least 30 s and 100 m (the official client refuses to upload anything shorter),
 * and checkpoints ordered so each one is approached in turn when the server sent them.
 *
 * Output is one file, `runner/state/run.json`, holding the OBS envelope, the 45-key body, the 31
 * signed fields and the two hashes, so `runner upload` needs no second pass over the geometry.
 */
public final class GenRunCommand {
    private final Path pointsFile;
    private final Path outFile;
    private final Session session;
    private final RunBodyBuilder builder;
    private final double distanceMeters;
    private final long durationSeconds;
    private final Long startMillisOverride;
    private final String uuid;
    private final int runAreaIdOverride;

    public GenRunCommand(
            Path pointsFile,
            Path outFile,
            Session session,
            RunBodyBuilder builder,
            double distanceMeters,
            long durationSeconds,
            Long startMillisOverride,
            String uuid,
            int runAreaIdOverride) {
        this.pointsFile = pointsFile;
        this.outFile = outFile;
        this.session = session;
        this.builder = builder;
        this.distanceMeters = distanceMeters;
        this.durationSeconds = durationSeconds;
        this.startMillisOverride = startMillisOverride;
        this.uuid = uuid;
        this.runAreaIdOverride = runAreaIdOverride;
    }

    public int run() {
        JSONObject state = read(pointsFile);
        JSONObject fenceData = state.getJSONObject("geofence");
        if (fenceData == null) {
            throw new IllegalStateException(
                    pointsFile + " has no geofence; run `runner fetch-points` first");
        }
        List<Fence> fences = Fence.parse(fenceData);
        if (fences.isEmpty()) {
            throw new IllegalStateException("fence response carried no usable ring");
        }
        Fence fence = fences.get(0);
        List<GeoPoint> inset = fence.inset(8.0);
        List<GeoPoint> checkpoints = checkpoints(state);

        long start = startMillisOverride != null
                ? startMillisOverride
                : System.currentTimeMillis() - durationSeconds * 1000L;
        long stop = start + durationSeconds * 1000L;

        List<TrackSample> samples = TrackGenerator.generate(
                inset, checkpoints, distanceMeters, durationSeconds, start);

        RunBodyBuilder.Plan plan = plan(state, samples, start, stop, checkpoints.size());
        RunBodyBuilder.Report report = builder.build(plan, uuid);

        JSONObject out = new JSONObject(true);
        out.put("uuid", plan.uuid);
        out.put("uid", plan.uid);
        out.put("unid", plan.unid);
        out.put("startMillis", plan.startMillis);
        out.put("stopMillis", plan.stopMillis);
        out.put("distanceMeters", plan.distanceMeters);
        out.put("durationSeconds", plan.durationSeconds);
        out.put("runAreaId", plan.runAreaId);
        out.put("objectKey", report.objectKey);
        out.put("originalSign", report.originalSign);
        out.put("signature", report.signature);
        out.put("signFields", report.signFields);
        out.put("bodyJson", report.bodyJson);
        out.put("envelopeJson", report.envelopeJson);
        out.put("body", JSON.parseObject(report.bodyJson));
        out.put("rows", report.rows.size());
        out.put("steps", report.steps);
        out.put("calorie", report.calorie);
        out.put("speed", report.speedStored);
        out.put("checkpoints", checkpoints.size());
        out.put("samples", samplesJson(samples));
        write(outFile, out.toJSONString());

        System.out.println("run=" + outFile);
        System.out.println("track samples=" + samples.size()
                + " path=" + Math.round(TrackSample.pathLength(samples)) + "m"
                + " window=" + durationSeconds + "s"
                + " checkpoints=" + checkpoints.size());
        System.out.println("body keys=" + JSON.parseObject(report.bodyJson).size()
                + " sha256=" + sha256(report.bodyJson)
                + " bytes=" + report.bodyJson.getBytes(StandardCharsets.UTF_8).length);
        System.out.println("totalDis=" + report.distance + " totalTime=" + report.duration
                + " totalSteps=" + report.steps + " calorie=" + report.calorie
                + " speed=" + report.speedStored + " objectKey=" + report.objectKey);
        return 0;
    }

    private RunBodyBuilder.Plan plan(
            JSONObject state, List<TrackSample> samples, long start, long stop, int checkpointCount) {
        RunBodyBuilder.Plan plan = new RunBodyBuilder.Plan();
        plan.uuid = uuid;
        plan.uid = session.uid;
        plan.unid = session.unid;
        plan.startMillis = start;
        plan.stopMillis = stop;
        plan.distanceMeters = distanceMeters;
        plan.durationSeconds = durationSeconds;
        plan.samples = samples;

        JSONObject policy = state.getJSONObject("policy");
        JSONObject rules = policy == null ? null : policy.getJSONObject("runRuleModel");
        plan.policy = policy == null ? 0 : policy.getIntValue("policy");
        plan.selDistance = rules == null ? (int) distanceMeters : rules.getIntValue("minDistance");
        plan.selRunTime = rules == null ? 0 : rules.getIntValue("minRunTime");
        plan.timeIntervalSeconds = rules == null ? 0 : rules.getIntValue("timeInterval");
        // The segment rows' `state` bits are computed from these three plus `stepTop`, and two of
        // them are also written into every segment row (`OooO00o.java:54-62, 77-78`).
        plan.speedTop = rules == null ? 0.0 : rules.getDoubleValue("speedTop");
        plan.speedBottom = rules == null ? 0.0 : rules.getDoubleValue("speedBottom");
        plan.stepTop = rules == null ? 0 : rules.getIntValue("stepTop");
        plan.stepBottom = rules == null ? 0 : rules.getIntValue("stepBottom");
        plan.speedStandard = rules == null ? 0 : rules.getIntValue("speedStandard");
        plan.intervalStepModel = rules == null ? 0 : rules.getIntValue("intervalStepModel");
        // `RunUploadHelper.java:311`: the live path copies `freedomElectronicFence == 1` into
        // `PointJsonEntity.freedomShowFence` instead of the 4-argument constructor's constant false.
        plan.freedomElectronicFence = rules != null && rules.getIntValue("freedomElectronicFence") == 1;
        plan.runAreaId = runAreaIdOverride >= 0 ? runAreaIdOverride : firstAreaId(policy);
        // `fetch-points` writes this from the parsed rings; a hand-made points file may omit it and
        // the container still needs the key present, so it falls back to the empty string.
        String geoFencesJson = state.getString("geoFencesJson");
        plan.geoFencesJson = geoFencesJson == null ? "" : geoFencesJson;
        plan.fivePoints = fivePoints(state);
        // The official record is only `complete` when every mandatory checkpoint was reached; with
        // no checkpoint set there is nothing to fail, and the status machine ends at 1.
        plan.complete = plan.fivePoints.isEmpty() || plan.fivePoints.stream().allMatch(p -> p.passed);
        plan.unCompleteReason = plan.complete ? 0 : unCompleteReason(plan);
        // Body weight drives `calorie` and `avgPower`; the profile is not readable from here, so
        // the dex's own fallback (67 kg male) applies.
        plan.weightKg = 0;
        plan.male = true;
        System.out.println("checkpoints in packet=" + checkpointCount
                + " complete=" + plan.complete + " policy=" + plan.policy
                + " selDistance=" + plan.selDistance + " selRunTime=" + plan.selRunTime);
        return plan;
    }

    private static int unCompleteReason(RunBodyBuilder.Plan plan) {
        // `RunRandomPImpl` code for "not all points reached" is 1; the exact code table is in
        // `2026-11-02-upload-body-parity.md` §4.3. Only reachable when a checkpoint set exists and
        // one of them was not passed, which the generator cannot produce today.
        return 1;
    }

    private static int firstAreaId(JSONObject policy) {
        JSONArray areas = policy == null ? null : policy.getJSONArray("runAreaModels");
        if (areas == null || areas.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < areas.size(); i++) {
            JSONObject area = areas.getJSONObject(i);
            if (area.getBooleanValue("select")) {
                return area.getIntValue("id");
            }
        }
        return areas.getJSONObject(0).getIntValue("id");
    }

    /** `pointsResModels[]` when `fetch-points` got an answer, in nearest-neighbour order. */
    private static List<RunBodyBuilder.FivePoint> fivePoints(JSONObject state) {
        JSONObject points = state.getJSONObject("fivePoints");
        Object data = points == null ? null : points.get("data");
        JSONArray models = data instanceof JSONObject
                ? ((JSONObject) data).getJSONArray("pointsResModels")
                : null;
        List<RunBodyBuilder.FivePoint> out = new ArrayList<>();
        if (models == null) {
            return out;
        }
        for (int i = 0; i < models.size(); i++) {
            JSONObject model = models.getJSONObject(i);
            double glat = model.containsKey("glat") ? model.getDoubleValue("glat") : model.getDoubleValue("lat");
            double glon = model.containsKey("glon") ? model.getDoubleValue("glon") : model.getDoubleValue("lon");
            out.add(new RunBodyBuilder.FivePoint(
                    i,
                    model.getString("pointName") == null ? "打卡点" : model.getString("pointName"),
                    new GeoPoint(glat, glon, GeoPoint.Datum.GCJ02),
                    model.getIntValue("isFixed") == 1,
                    // The generated loop visits every checkpoint, so every one of them is passed.
                    true,
                    i));
        }
        return out;
    }

    private static List<GeoPoint> checkpoints(JSONObject state) {
        List<GeoPoint> out = new ArrayList<>();
        for (RunBodyBuilder.FivePoint point : fivePoints(state)) {
            out.add(point.gcj02);
        }
        return out;
    }

    private static JSONArray samplesJson(List<TrackSample> samples) {
        JSONArray out = new JSONArray();
        for (TrackSample sample : samples) {
            JSONObject row = new JSONObject(true);
            row.put("t", sample.timestampMillis);
            row.put("lat", sample.point.latitude);
            row.put("lon", sample.point.longitude);
            out.add(row);
        }
        return out;
    }

    private static JSONObject read(Path file) {
        try {
            return JSON.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file + "; run `runner fetch-points` first", e);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    static String sha256(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** New record id; the official client mints a uuid4 at the start of every run. */
    public static String newUuid() {
        return UUID.randomUUID().toString();
    }
}
