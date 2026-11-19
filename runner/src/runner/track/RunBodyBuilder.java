package runner.track;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

/**
 * Builds the three artifacts of one upload from a generated track: the OBS envelope, the
 * `save/record` body (45 keys) and the two signatures over its 31 signed fields.
 *
 * Every constant and every formula here is copied from the client's `RunReportBuilder`, which was
 * reconciled key by key against the business dex in
 * `analysis/findings/2026-11-02-upload-body-parity.md`. The one thing that differs is the input:
 * that builder replays a real recording (rejected fixes, segment restarts, a step counter), while
 * this one replays a generated track, so the rejection branches are never taken and the step
 * counts are derived from distance rather than measured.
 */
public final class RunBodyBuilder {
    /** `UploadFormatEntity` fields the official live path never sets to anything else. */
    private static final int ERROR_CODE_UNCHECKED = -999;
    private static final int LIVE_RUN_STATUS = 0;
    private static final String COORD_TYPE_GCJ = "gcj02";
    private static final int SPORT_TYPE_SCORED = 1;
    private static final String OBJECT_PREFIX = "run_data";

    /** Metres per step at jogging pace; the step sensor is not available to the runner. */
    private static final double STRIDE_METERS = 0.70;

    /**
     * Cadence wobbles from window to window the way stride length does. The pedometer cannot be
     * read here, so the stride is drawn per window around `STRIDE_METERS`. Keeping the draw
     * independent of the window's distance stops the step series from being a copy of the pace
     * series; a real runner's cadence does not track pace one for one over ten seconds.
     */
    private static final double STRIDE_WOBBLE = 0.04;

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter GAIN_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(BEIJING);
    private static final DateTimeFormatter OBJECT_HOUR =
            DateTimeFormatter.ofPattern("yyyyMMddHH").withZone(BEIJING);

    private final String salt5;

    public RunBodyBuilder(String salt5) {
        this.salt5 = salt5;
    }

    /** Everything the builder needs that the server or the caller decides. */
    public static final class Plan {
        public String uuid;
        public int uid;
        public int unid;
        public long startMillis;
        public long stopMillis;
        public double distanceMeters;
        public long durationSeconds;
        public List<TrackSample> samples = List.of();
        public List<FivePoint> fivePoints = List.of();
        public String geoFencesJson = "";
        public int runAreaId = -1;
        public int selDistance;
        public int policy;
        public int selRunTime;
        public int themeId = -1;
        public int goalId;
        public int sportType = SPORT_TYPE_SCORED;
        public double weightKg;
        public boolean male;
        public boolean complete = true;
        public int unCompleteReason;
        /**
         * `SportRecord.unauthorized`: 0 only when the record was built with every permission the
         * official app asks for, 1 when any is missing (`OooOo.java:448`, the `^ 1` of a three-way
         * AND). The device this harness claims (`DeviceProfile.xiaomiM2012K11AC`) has
         * ACTIVITY_RECOGNITION but not MANAGE_EXTERNAL_STORAGE, so the official app on it writes 1;
         * see `analysis/findings/2026-11-02-remaining-gaps.md` Q1.
         */
        public int unauthorized = 1;
        public int roomId;
        public int timeIntervalSeconds;
    }

    /** One checkpoint as `pointsResModels[]` carried it, plus whether this run reached it. */
    public static final class FivePoint {
        public final int id;
        public final String name;
        public final GeoPoint gcj02;
        public final boolean fixed;
        public final boolean passed;
        public final int position;

        public FivePoint(int id, String name, GeoPoint gcj02, boolean fixed, boolean passed, int position) {
            this.id = id;
            this.name = name;
            this.gcj02 = gcj02;
            this.fixed = fixed;
            this.passed = passed;
            this.position = position;
        }
    }

    /** The finished packet, with the numbers both writers were given. */
    public static final class Report {
        public String bodyJson;
        public String envelopeJson;
        public String objectKey;
        public JSONObject signFields;
        public String originalSign;
        public String signature;
        public JSONArray rows;
        public int distance;
        public long duration;
        public int steps;
        public int calorie;
        public long speedStored;
    }

    public Report build(Plan plan, String rrid) {
        Report report = new Report();
        report.duration = plan.durationSeconds;
        report.rows = rows(plan);
        JSONObject locContainer = new JSONObject(true);
        locContainer.put("allLocJson", report.rows.toJSONString());
        locContainer.put("useZip", false);
        String locJson = locContainer.toJSONString();
        String fixedPointJson = fivePointContainer(plan);
        report.envelopeJson = envelope(plan, rrid, locJson, fixedPointJson);

        report.distance = (int) plan.distanceMeters;
        List<TenSecond> windows = tenSecondWindows(plan);
        report.steps = windows.stream().mapToInt(w -> w.stepsNum).sum();
        report.speedStored = storedSpeed(plan.distanceMeters, plan.durationSeconds);
        int ascent = totalAscent(plan.samples);
        report.calorie = calorie(windows, plan.weightKg, plan.male);
        int avgStepFreq = plan.durationSeconds > 0
                ? Math.round(report.steps * 60.0f / (float) plan.durationSeconds)
                : 0;
        int avgPower = avgPower(plan);

        report.signFields = signFields(plan, report, avgStepFreq, ascent, avgPower);
        report.originalSign = originalSign(report.signFields);
        report.signature = signature(report.signFields);
        report.bodyJson = body(plan, report, avgStepFreq, ascent, avgPower).toJSONString();
        report.objectKey = OBJECT_PREFIX + "/"
                + OBJECT_HOUR.format(Instant.ofEpochMilli(plan.startMillis))
                + "/" + plan.uuid + ".json";
        return report;
    }

    // ---- track rows ----------------------------------------------------------

    /**
     * `List<MyLocation>` in the entity's field-declaration order. The server has only ever seen
     * that order, and `allLocJson` is the text of exactly this array.
     */
    JSONArray rows(Plan plan) {
        List<TrackSample> samples = plan.samples;
        JSONArray rows = new JSONArray();
        if (samples.isEmpty()) {
            return rows;
        }
        double pathLength = TrackSample.pathLength(samples);
        long firstTs = samples.get(0).timestampMillis;
        long tsSpan = Math.max(0, samples.get(samples.size() - 1).timestampMillis - firstTs);
        int last = samples.size() - 1;

        double distanceSoFar = 0;
        for (int index = 0; index <= last; index++) {
            TrackSample sample = samples.get(index);
            TrackSample previous = index == 0 ? null : samples.get(index - 1);
            double hop = previous == null ? 0 : GeoPoint.distanceMeters(previous.point, sample.point);
            distanceSoFar += hop;
            long elapsed = Math.max(0, sample.timestampMillis - firstTs);

            double distanceShare = index == last ? 1.0
                    : pathLength > 0 ? Math.min(1.0, Math.max(0.0, distanceSoFar / pathLength))
                    : (double) index / last;
            double timeShare = index == last ? 1.0
                    : tsSpan > 0 ? (double) elapsed / tsSpan
                    : (double) index / last;

            long totalTime = index == 0 ? 0 : Math.round(plan.durationSeconds * timeShare);
            double totalDis = index == 0 ? 0 : plan.distanceMeters * distanceShare;

            long segmentMillis = previous == null
                    ? 0
                    : Math.max(0, sample.timestampMillis - previous.timestampMillis);
            double segmentPace = index == 0 ? 0 : rowPaceMinutesPerKm(hop, segmentMillis);

            JSONObject row = new JSONObject(true);
            // `bdG`, `count`, `locType` and `radius` are scored by the official `isValidPoint`
            // (`PointFilter`), so they come from the fix the generator produced rather than from a
            // constant: a row the official filter would reject is a row no real recording carries.
            row.put("avgSpeed", index == 0 ? 0.0 : dexRound2(rowAvgSpeedMetersPerSecond(segmentPace)));
            row.put("bdA", altitudeOf(sample));
            row.put("bdD", previous == null ? 0.0f : (float) GeoPoint.bearingDegrees(previous.point, sample.point));
            row.put("bdG", sample.gpsStatus);
            row.put("bdS", previous == null || segmentMillis <= 0
                    ? 0.0f
                    : (float) (hop * 1000.0 / segmentMillis));
            row.put("coorType", COORD_TYPE_GCJ);
            row.put("count", sample.satellites);
            row.put("dtr", 0.0);
            row.put("flag", plan.startMillis);
            row.put("gLat", sample.point.latitude);
            row.put("gLng", sample.point.longitude);
            row.put("gainTime", GAIN_TIME.format(Instant.ofEpochMilli(sample.timestampMillis)));
            row.put("id", index);
            row.put("im", "");
            row.put("lat", -1.0);
            row.put("lng", -1.0);
            row.put("locType", sample.locationType);
            row.put("locationId", "");
            row.put("mp", "");
            row.put("queueNum", analysisQueueNum(totalTime, plan.timeIntervalSeconds));
            row.put("ra", "");
            row.put("radius", sample.accuracyMeters);
            row.put("speed", index == 0 ? 0.0 : dexRound2(segmentPace));
            // Screen state, not pause state: 1 = screen on, which is what the official app writes
            // for a run it never saw the screen go dark during.
            row.put("state", 1);
            row.put("stepDistance", round2(distanceSoFar));
            row.put("totalDis", round2(totalDis));
            row.put("totalTime", totalTime);
            row.put("type", index == 0 ? 5 : index == last ? 6 : 0);
            row.put("validDis", round2(totalDis));
            row.put("validTime", totalTime);
            rows.add(row);
        }
        return rows;
    }

    /** One 10-second window of the generated track, the input of both series and of `calorie`. */
    static final class TenSecond {
        double distance;
        int stepsNum;
        long beginTime;
        long endTime;
        int id;
    }

    /**
     * The official recorder closes a window every ten running seconds and stores the window's own
     * increment, not a cumulative value (`BaseRunPImpl` 10-second loop). The runner has no step
     * sensor, so `stepsNum` is distance divided by a fixed stride; the windows themselves are the
     * real thing.
     */
    List<TenSecond> tenSecondWindows(Plan plan) {
        List<TenSecond> windows = new ArrayList<>();
        if (plan.samples.isEmpty()) {
            return windows;
        }
        int windows10s = (int) (plan.durationSeconds / 10);
        for (int i = 0; i < windows10s; i++) {
            long from = plan.samples.get(0).timestampMillis + i * 10_000L;
            long to = from + 10_000L;
            double distance = distanceBetween(plan.samples, from, to);
            TenSecond window = new TenSecond();
            window.distance = distance;
            window.stepsNum = (int) Math.round(distance / strideMeters(plan.startMillis, i));
            window.beginTime = from;
            window.endTime = to;
            window.id = i;
            windows.add(window);
        }
        return windows;
    }

    /**
     * Stride length for one ten-second window, uniform within ±`STRIDE_WOBBLE` of the nominal and
     * deterministic in the run's start time and the window index.
     */
    static double strideMeters(long startMillis, int window) {
        long h = startMillis * 0x9E3779B97F4A7C15L + (long) window * 0xBF58476D1CE4E5B9L;
        h ^= h >>> 30;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 27;
        h *= 0x94D049BB133111EBL;
        h ^= h >>> 31;
        double unit = (h >>> 11) * 0x1.0p-53;
        return STRIDE_METERS * (1.0 + STRIDE_WOBBLE * (unit * 2 - 1));
    }

    /** Path length covered inside [from, to), interpolated at both ends. */
    private static double distanceBetween(List<TrackSample> samples, long from, long to) {
        double total = 0;
        for (int i = 1; i < samples.size(); i++) {
            TrackSample a = samples.get(i - 1);
            TrackSample b = samples.get(i);
            if (b.timestampMillis <= from || a.timestampMillis >= to) {
                continue;
            }
            double leg = GeoPoint.distanceMeters(a.point, b.point);
            double span = b.timestampMillis - a.timestampMillis;
            if (span <= 0) {
                continue;
            }
            double overlapFrom = Math.max(a.timestampMillis, from);
            double overlapTo = Math.min(b.timestampMillis, to);
            total += leg * Math.max(0, overlapTo - overlapFrom) / span;
        }
        return total;
    }

    // ---- checkpoint container ------------------------------------------------

    /**
     * `PointJsonEntity` in its field order. `fivePointJson` is a JSON *string* holding the
     * container, which is what the real-time path posts (not a bare array).
     */
    String fivePointContainer(Plan plan) {
        JSONObject container = new JSONObject(true);
        container.put("fivePointJson", fivePointsJson(plan));
        container.put("freedomShowFence", false);
        container.put("geoFencesJson", plan.geoFencesJson);
        container.put("runAreaId", plan.runAreaId);
        container.put("useZip", false);
        return container.toJSONString();
    }

    private String fivePointsJson(Plan plan) {
        JSONArray points = new JSONArray();
        for (FivePoint point : plan.fivePoints) {
            GeoPoint bd09 = GeoPoint.gcj02ToBd09(point.gcj02);
            JSONObject obj = new JSONObject(true);
            obj.put("id", point.id);
            obj.put("lat", bd09.latitude);
            obj.put("lon", bd09.longitude);
            obj.put("glat", point.gcj02.latitude);
            obj.put("glon", point.gcj02.longitude);
            obj.put("pointName", point.name);
            obj.put("isFixed", point.fixed ? 1 : 0);
            obj.put("isPass", point.passed);
            obj.put("flag", plan.startMillis);
            obj.put("position", point.position);
            obj.put("state", 0);
            points.add(obj);
        }
        return points.toJSONString();
    }

    // ---- signed entity -------------------------------------------------------

    /** The 31 non-null fields of `UploadSignEntity`, stringified in declaration order. */
    JSONObject signFields(Plan plan, Report report, int avgStepFreq, int ascent, int avgPower) {
        JSONObject fields = new JSONObject(true);
        fields.put("address", "");
        fields.put("avgPower", Integer.toString(avgPower));
        fields.put("avgStepFreq", Integer.toString(avgStepFreq));
        fields.put("calorie", Integer.toString(report.calorie));
        fields.put("complete", Boolean.toString(plan.complete));
        fields.put("errorCode", Integer.toString(ERROR_CODE_UNCHECKED));
        fields.put("faceCheck", "0");
        fields.put("geeToken", "");
        fields.put("getPrize", "false");
        fields.put("goalId", Integer.toString(plan.goalId));
        fields.put("policy", Integer.toString(plan.policy));
        fields.put("selDistance", Integer.toString(plan.selDistance));
        fields.put("selRunTime", Integer.toString(plan.selRunTime));
        fields.put("selectedUnid", Integer.toString(plan.unid));
        fields.put("speed", Long.toString(report.speedStored));
        fields.put("sportType", Integer.toString(plan.sportType));
        fields.put("startTime", Long.toString(plan.startMillis));
        fields.put("status", Integer.toString(LIVE_RUN_STATUS));
        fields.put("stopTime", Long.toString(plan.stopMillis));
        fields.put("themeId", Integer.toString(plan.themeId));
        fields.put("totalAscent", Integer.toString(ascent));
        fields.put("totalDis", Integer.toString(report.distance));
        fields.put("totalSteps", Integer.toString(report.steps));
        fields.put("totalTime", Long.toString(report.duration));
        fields.put("uid", Integer.toString(plan.uid));
        fields.put("unCompleteReason", Integer.toString(plan.unCompleteReason));
        fields.put("unauthorized", Integer.toString(plan.unauthorized));
        fields.put("useMobilityTools", "0");
        fields.put("uuid", plan.uuid);
        fields.put("validDis", Integer.toString(report.distance));
        fields.put("validTime", Long.toString(report.duration));
        return fields;
    }

    /**
     * `originalSign` = md5 of `k=v&…` over the natural key order; `signature` = md5 of the same
     * string in case-insensitive key order with salt5 appended verbatim. Neither covers `roomId`.
     */
    String originalSign(JSONObject fields) {
        return md5(join(fields, String::compareTo));
    }

    String signature(JSONObject fields) {
        return md5(join(fields, String.CASE_INSENSITIVE_ORDER) + salt5);
    }

    private static String join(JSONObject fields, java.util.Comparator<String> order) {
        TreeMap<String, String> sorted = new TreeMap<>(order);
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            if (entry.getValue() == null || entry.getKey().equalsIgnoreCase("signature")) {
                continue;
            }
            sorted.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return out.toString();
    }

    static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    // ---- body ----------------------------------------------------------------

    JSONObject body(Plan plan, Report report, int avgStepFreq, int ascent, int avgPower) {
        JSONObject body = new JSONObject(true);
        body.put("address", "");
        body.put("allLocJson", "");
        body.put("avgPower", avgPower);
        body.put("avgStepFreq", avgStepFreq);
        body.put("calorie", report.calorie);
        body.put("complete", plan.complete);
        body.put("errorCode", ERROR_CODE_UNCHECKED);
        body.put("faceCheck", 0);
        body.put("fivePointJson", fivePointContainer(plan));
        body.put("geeToken", "");
        body.put("getPrize", false);
        body.put("goalId", plan.goalId);
        body.put("isUpload", false);
        body.put("latitude", 0.0);
        body.put("longitude", 0.0);
        body.put("maxRunTime", 0);
        body.put("minSteps", 0);
        body.put("more", true);
        body.put("originalSign", report.originalSign);
        body.put("policy", plan.policy);
        body.put("roomId", plan.roomId);
        body.put("selDistance", plan.selDistance);
        body.put("selRunTime", plan.selRunTime);
        body.put("selectedUnid", plan.unid);
        // `setSegmentJson` clears the field unconditionally after using its argument, and the
        // real-time path never calls it, so the official live body always carries "".
        body.put("segmentJson", "");
        body.put("signature", report.signature);
        body.put("speed", report.speedStored);
        // Both series are empty in the record body on the direct-upload path
        // (`BaseRunPImpl:1484-1485`, `RunReportBuilder.kt:1217`/`:1221`); the ten-second rows travel
        // in the OBS envelope's `speed_json`/`step_freq_json` instead. Non-empty here would be a
        // shape no official client sends.
        body.put("speedPerTenSec", new JSONArray());
        body.put("sportType", plan.sportType);
        body.put("startTime", plan.startMillis);
        body.put("status", LIVE_RUN_STATUS);
        body.put("stepsPerTenSec", new JSONArray());
        body.put("stopTime", plan.stopMillis);
        body.put("themeId", plan.themeId);
        body.put("totalAscent", ascent);
        body.put("totalDis", report.distance);
        body.put("totalSteps", report.steps);
        body.put("totalTime", report.duration);
        body.put("uid", plan.uid);
        body.put("unCompleteReason", plan.unCompleteReason);
        body.put("unauthorized", plan.unauthorized);
        body.put("useMobilityTools", 0);
        body.put("uuid", plan.uuid);
        body.put("validDis", report.distance);
        body.put("validTime", report.duration);
        return body;
    }

    private JSONArray speedPerTenSec(Plan plan) {
        JSONArray rows = new JSONArray();
        for (TenSecond window : tenSecondWindows(plan)) {
            JSONObject row = new JSONObject(true);
            row.put("distance", window.distance);
            row.put("beginTime", window.beginTime);
            row.put("endTime", window.endTime);
            row.put("flag", plan.startMillis);
            row.put("state", 0);
            row.put("queueNum", analysisQueueNum(
                    (window.endTime - plan.startMillis) / 1000, plan.timeIntervalSeconds));
            row.put("id", window.id);
            rows.add(row);
        }
        return rows;
    }

    private JSONArray stepsPerTenSec(Plan plan) {
        JSONArray rows = new JSONArray();
        for (TenSecond window : tenSecondWindows(plan)) {
            JSONObject row = new JSONObject(true);
            row.put("stepsNum", window.stepsNum);
            row.put("beginTime", window.beginTime);
            row.put("endTime", window.endTime);
            row.put("flag", plan.startMillis);
            // Per-step interval statistics come from the pedometer, which the runner does not have.
            // The entity's own defaults are written rather than invented measurements.
            row.put("maxDiff", 0.0f);
            row.put("minDiff", 1000.0f);
            row.put("avgDiff", 0.0f);
            row.put("state", 0);
            row.put("queueNum", analysisQueueNum(
                    (window.endTime - plan.startMillis) / 1000, plan.timeIntervalSeconds));
            row.put("id", window.id);
            rows.add(row);
        }
        return rows;
    }

    // ---- OBS envelope --------------------------------------------------------

    /** The 11-key JSON the `PUT` body carries; every value is gzip+Base64 of its plaintext. */
    String envelope(Plan plan, String rrid, String locJson, String fixedPointJson) {
        JSONObject envelope = new JSONObject(true);
        envelope.put("rrid", gzipBase64(rrid));
        envelope.put("uid", gzipBase64(Integer.toString(plan.uid)));
        envelope.put("uuid", gzipBase64(plan.uuid));
        envelope.put("run_data", gzipBase64(locJson));
        envelope.put("step_freq_json", gzipBase64(stepsPerTenSec(plan).toJSONString()));
        envelope.put("speed_json", gzipBase64(speedPerTenSec(plan).toJSONString()));
        // No analysis segments: the official client writes "" here when its segment list is empty.
        envelope.put("segment_json", gzipBase64(""));
        envelope.put("fixed_point_json", gzipBase64(fixedPointJson));
        envelope.put("runFaceCheck", gzipBase64(""));
        envelope.put("extension_json", gzipBase64(""));
        // `laps_json` goes through a length gate that turns "[]" into gzip("") too, so a run with
        // no laps always carries the compressed empty string.
        envelope.put("laps_json", gzipBase64(""));
        return envelope.toJSONString();
    }

    static String gzipBase64(String text) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(buffer)) {
                gzip.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(buffer.toByteArray());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("gzip failed", e);
        }
    }

    // ---- maths copied from the client ---------------------------------------

    /** `(duration / ceil2(distance)) * 50 / 3`, minutes per kilometre. */
    static double paceMinutesPerKm(double distanceMeters, long durationSeconds) {
        if (distanceMeters <= 0 || durationSeconds <= 0) {
            return 0;
        }
        double metres = Math.ceil(distanceMeters * 100.0) / 100.0;
        if (metres <= 0) {
            return 0;
        }
        return (durationSeconds / metres) * 50.0 / 3.0;
    }

    /** `UploadFormatEntity.setSpeed`: two-decimal pace times 1000, truncated. */
    static long storedSpeed(double distanceMeters, long durationSeconds) {
        double pace = paceMinutesPerKm(distanceMeters, durationSeconds);
        if (pace <= 0) {
            return 0;
        }
        BigDecimal rounded = new BigDecimal(Double.toString(pace)).setScale(2, RoundingMode.HALF_UP);
        return (long) (rounded.doubleValue() * 1000.0);
    }

    /** Per-row pace: the segment's own distance over its own wall-clock gap. */
    static double rowPaceMinutesPerKm(double distanceMeters, long durationMillis) {
        if (distanceMeters <= 0 || durationMillis <= 0) {
            return 0;
        }
        double metres = Math.ceil(distanceMeters * 100.0) / 100.0;
        if (metres <= 0) {
            return 0;
        }
        return ((durationMillis / 1000.0) / metres) * 50.0 / 3.0;
    }

    static double rowAvgSpeedMetersPerSecond(double minutesPerKilometre) {
        return minutesPerKilometre <= 0 ? 0 : 50.0 / (minutesPerKilometre * 3.0);
    }

    /** `Utils.OooOO0`: two decimals with the dex's own epsilon. */
    static double dexRound2(double value) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        return new BigDecimal(Double.toString(value + 1e-4)).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    static double round2(double value) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        return new BigDecimal(Double.toString(value)).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /** `RunRuleModel.timeInterval_minValue`; below it the official client never advances the number. */
    private static final int MIN_ANALYSIS_SEGMENT_SECONDS = 10;

    static int analysisQueueNum(long runningSeconds, int timeIntervalSeconds) {
        // `timeInterval` below ten seconds switches analysis segmentation off entirely
        // (`RunRuleModel.timeInterval_minValue = 10`), so the number stays zero whatever the clock says.
        if (timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS || runningSeconds <= 0) {
            return 0;
        }
        return (int) (runningSeconds / timeIntervalSeconds);
    }

    static double altitudeOf(TrackSample sample) {
        return Double.isFinite(sample.altitudeMeters) ? sample.altitudeMeters : 0.0;
    }

    /** Median of three, the envelope `o0000oo` smooths altitudes with. */
    static double median3(double a, double b, double c) {
        return Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
    }

    /** `(int) max(envelope) - min(envelope)`, truncated toward zero. */
    static int totalAscent(List<TrackSample> samples) {
        if (samples.size() < 2) {
            return 0;
        }
        List<Double> altitudes = new ArrayList<>(samples.size());
        for (TrackSample sample : samples) {
            altitudes.add(altitudeOf(sample));
        }
        double max = Double.NEGATIVE_INFINITY;
        double min = Double.POSITIVE_INFINITY;
        for (int i = 0; i < altitudes.size(); i++) {
            double previous = altitudes.get(Math.max(0, i - 1));
            double next = altitudes.get(Math.min(altitudes.size() - 1, i + 1));
            double envelope = median3(previous, altitudes.get(i), next);
            max = Math.max(max, envelope);
            min = Math.min(min, envelope);
        }
        return (int) Math.max(0, max - min);
    }

    /**
     * The official live `calorie`: every full ten running seconds contributes one segment's worth,
     * using the cumulative time and distance at that moment, and the sum is truncated once at the
     * end. A whole-run average is not the same number (the MET curve is convex), so this is not
     * simplified to one call.
     */
    static int calorie(List<TenSecond> windows, double profileWeightKg, boolean male) {
        double weight = weightOf(profileWeightKg, male);
        double totalKcal = 0;
        long lastConsumptionTime = 0;
        double cumulativeDis = 0;
        for (TenSecond window : windows) {
            cumulativeDis += window.distance;
            lastConsumptionTime += 10;
            totalKcal += kilocaloriesForSegment(lastConsumptionTime, cumulativeDis, 10, weight);
        }
        return (int) totalKcal;
    }

    private static double kilocaloriesForSegment(
            long cumulativeSeconds, double cumulativeDis, long segmentSeconds, double weight) {
        double kilometres = cumulativeDis / 1000.0;
        double pace = kilometres <= 0 || cumulativeDis < 10 ? 12.0 : (cumulativeSeconds / 60.0) / kilometres;
        return metForPace(pace) * weight * (segmentSeconds / 3600.0);
    }

    /** Three-branch piecewise MET curve, rounded half to even to one decimal. */
    static double metForPace(double paceMinutesPerKm) {
        if (paceMinutesPerKm <= 0) {
            return 1.0;
        }
        double met;
        if (paceMinutesPerKm >= 12.0) {
            met = 1.0 + 33.6 / paceMinutesPerKm;
        } else if (paceMinutesPerKm >= 10.0) {
            met = 102.0 / paceMinutesPerKm - 3.7;
        } else {
            met = 33.0 / paceMinutesPerKm + 4.1;
        }
        return Math.rint(met * 10.0) / 10.0;
    }

    /** Profile weight, or the dex's 67 kg (male) / 54 kg fallback. */
    static double weightOf(double profileWeightKg, boolean male) {
        if (profileWeightKg > 0) {
            return profileWeightKg;
        }
        return male ? 67.0 : 54.0;
    }

    /** `(int) ((weight * 1.1 * 60) / pace / 3.6)` on the raw pace. */
    static int avgPower(Plan plan) {
        double pace = paceMinutesPerKm(plan.distanceMeters, plan.durationSeconds);
        if (pace <= 0) {
            return 0;
        }
        double weight = weightOf(plan.weightKg, plan.male);
        return (int) (((weight * 1.1 * 60.0) / pace) / 3.6);
    }

    /** Diagnostics: the sign material in insertion order, for a finding or a log line. */
    public static String signMaterial(JSONObject fields) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(entry.getKey()).append('=').append(entry.getValue() == null ? "" : entry.getValue());
        }
        return out.toString();
    }
}
