package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.ServerClock;
import runner.session.Session;
import runner.signer.CoreRunPacket;
import runner.track.Fence;
import runner.track.GeoPoint;
import runner.track.RunBodyBuilder;
import runner.track.TrackGenerator;
import runner.track.TrackSample;
import runner.upload.ReverseGeocoder;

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
    /**
     * 官方 `core/ServerDate` 的同构。`startTime` 从它取；未同步过时它退回本机墙钟，
     * 也就是本工具在没有 `gmttime` 时的行为与改动前逐位相同。
     */
    private final ServerClock serverClock;
    /** `gmttime` 读不到（未登录/离线）时为 `null`，不是错误：官方 `onError` 也是空实现。 */
    private final Long serverMillis;
    /** `address` 的逆地理；`null` 时整场写空串，等于官方逆地理失败的那个值。 */
    private final ReverseGeocoder geocoder;
    /**
     * `geeToken` / `errorCode` 原值：官方只在 GeeGuard 回调 code==200 时把 `respondedGeeToken`
     * 和 200 写进去，其余情况是 `""` / -999（`RunSportUploadManger.java:72-73`）。
     */
    private final String geeToken;
    private final int errorCode;
    /** `--core`: build the same packet twice, once here and once in the Rust core, and compare. */
    private final boolean core;

    public GenRunCommand(
            Path pointsFile,
            Path outFile,
            Session session,
            RunBodyBuilder builder,
            double distanceMeters,
            long durationSeconds,
            Long startMillisOverride,
            String uuid,
            int runAreaIdOverride,
            ServerClock serverClock,
            Long serverMillis,
            ReverseGeocoder geocoder,
            String geeToken,
            int errorCode,
            boolean core) {
        this.pointsFile = pointsFile;
        this.outFile = outFile;
        this.session = session;
        this.builder = builder;
        this.distanceMeters = distanceMeters;
        this.durationSeconds = durationSeconds;
        this.startMillisOverride = startMillisOverride;
        this.uuid = uuid;
        this.runAreaIdOverride = runAreaIdOverride;
        this.serverClock = serverClock;
        this.serverMillis = serverMillis;
        this.geocoder = geocoder;
        this.geeToken = geeToken;
        this.errorCode = errorCode;
        this.core = core;
    }

    /** 上传的两个时间戳。`startTime` 在校时后的时间轴上，`stopTime` 是裸设备墙钟。 */
    public static final class UploadWindow {
        public final long startMillis;
        public final long stopMillis;

        UploadWindow(long startMillis, long stopMillis) {
            this.startMillis = startMillis;
            this.stopMillis = stopMillis;
        }
    }

    /**
     * `--core`: build the packet a second time in the Rust core and compare the two byte for byte.
     *
     * The core owns the format (it is what the client's JNI layer will call), so two hashes on one
     * run are the cheapest drift detector there is: same input, same numbers, or a printed
     * mismatch. The envelope is left out of the comparison because its bytes are gzip+Base64, whose
     * deflate output belongs to the runtime and not to the contract.
     */
    private void printCoreParity(RunBodyBuilder.Plan plan, List<TrackSample> samples,
            RunBodyBuilder.Report report) {
        JSONObject request = new JSONObject(true);
        request.put("rrid", "0");
        request.put("salt5", builder.salt5());
        request.put("input", coreInput(plan, samples));
        JSONObject answer;
        try {
            answer = JSON.parseObject(new CoreRunPacket().build(request.toJSONString()));
        } catch (RuntimeException | UnsatisfiedLinkError error) {
            System.out.println("core: unavailable (" + error.getMessage() + ")");
            return;
        }
        if (answer == null || answer.containsKey("error")) {
            System.out.println("core: rejected the input ("
                    + (answer == null ? "no answer" : answer.getString("error")) + ")");
            return;
        }
        String coreBody = answer.getString("body");
        System.out.println("core body keys=" + JSON.parseObject(coreBody).size()
                + " sha256=" + sha256(coreBody)
                + " bytes=" + coreBody.getBytes(StandardCharsets.UTF_8).length);
        List<String> differing = new ArrayList<>();
        compare(differing, "body", report.bodyJson, coreBody);
        compare(differing, "run_data", report.rows.toJSONString(), answer.getString("runData"));
        compare(differing, "objectKey", report.objectKey, answer.getString("objectKey"));
        compare(differing, "originalSign", report.originalSign, answer.getString("originalSign"));
        compare(differing, "signature", report.signature, answer.getString("signature"));
        System.out.println(differing.isEmpty()
                ? "core parity: body, run_data, objectKey and both signatures are identical"
                : "core parity: MISMATCH in " + differing);
    }

    /** The corpus' `input` shape (`ReportInput` in the core), filled from the plan. */
    private JSONObject coreInput(RunBodyBuilder.Plan plan, List<TrackSample> samples) {
        JSONObject input = new JSONObject(true);
        input.put("uuid", plan.uuid);
        input.put("uid", plan.uid);
        input.put("unid", plan.unid);
        input.put("startMillis", plan.startMillis);
        input.put("flagMillis", plan.flagMillis == null ? plan.startMillis : plan.flagMillis);
        input.put("stopMillis", plan.stopMillis);
        input.put("runDurationMillis", plan.durationSeconds * 1000L);
        input.put("samples", coreSamples(samples));
        input.put("distanceMeters", plan.distanceMeters);
        input.put("totalSteps", 0);
        input.put("address", plan.address == null ? "" : plan.address);
        input.put("fivePoints", coreFivePoints(plan.fivePoints));
        input.put("geoFencesJson", plan.geoFencesJson);
        input.put("runAreaId", plan.runAreaId);
        input.put("freedomElectronicFence", plan.freedomElectronicFence);
        input.put("selDistance", plan.selDistance);
        input.put("policy", plan.policy);
        input.put("selRunTime", plan.selRunTime);
        input.put("timeIntervalSeconds", plan.timeIntervalSeconds);
        input.put("complete", plan.complete);
        input.put("unCompleteReason", plan.unCompleteReason);
        input.put("unauthorized", plan.unauthorized);
        input.put("roomId", plan.roomId);
        input.put("themeId", plan.themeId);
        input.put("goalId", plan.goalId);
        input.put("sportType", plan.sportType);
        input.put("weightKg", plan.weightKg);
        input.put("male", plan.male);
        input.put("windows", builder.windowsJson(plan));
        input.put("unqualifiedRate", plan.unqualifiedRate);
        // The runner has no separate `isOpenTimeInterval` record field; the official predicate is
        // `timeInterval >= 10` (`SportRecord.java:263-265`), which is what the builder derives too.
        input.put("openTimeInterval", plan.timeIntervalSeconds >= 10);
        input.put("stepBottom", plan.stepBottom);
        input.put("intervalStepModel", plan.intervalStepModel);
        input.put("speedStandard", plan.speedStandard);
        input.put("speedTop", plan.speedTop);
        input.put("stepTop", plan.stepTop);
        return input;
    }

    private static JSONArray coreSamples(List<TrackSample> samples) {
        JSONArray rows = new JSONArray();
        for (TrackSample sample : samples) {
            JSONObject row = new JSONObject(true);
            row.put("lat", sample.point.latitude);
            row.put("lng", sample.point.longitude);
            row.put("timestampMillis", sample.timestampMillis);
            row.put("accuracyMeters", sample.accuracyMeters);
            row.put("altitudeMeters", sample.altitudeMeters);
            row.put("satellites", sample.satellites);
            // The generator's shape pass writes rejected (`-1`), sparse (`2`) and out-of-fence (`3`)
            // rows, and the core's row writer reads all of them: `rowType` decides which hops count
            // toward `totalDis`, `locType` decides `bdG` and the stored decimals, `rowState` and
            // `stepDistance` are copy-through columns. Writing `0`/`false` here made every blended
            // track report a different body on the core side than on the Java side.
            row.put("rowType", sample.rowType);
            // The runner has no resume rows: a pause ends one record and opens another, so no
            // sample starts a new segment.
            row.put("startsNewSegment", false);
            row.put("locType", sample.locationType);
            row.put("rowState", sample.rowState);
            row.put("stepDistance", sample.stepDistance);
            rows.add(row);
        }
        return rows;
    }

    private static JSONArray coreFivePoints(List<RunBodyBuilder.FivePoint> points) {
        JSONArray rows = new JSONArray();
        for (RunBodyBuilder.FivePoint point : points) {
            JSONObject row = new JSONObject(true);
            row.put("id", point.id);
            row.put("name", point.name);
            row.put("gcj02Lat", point.gcj02.latitude);
            row.put("gcj02Lng", point.gcj02.longitude);
            row.put("isFixed", point.fixed);
            row.put("passed", point.passed);
            row.put("position", point.position);
            rows.add(row);
        }
        return rows;
    }

    /** Records a differing text with the first offset that moved, not the whole packet. */
    private static void compare(List<String> differing, String label, String left, String right) {
        if (left == null ? right == null : left.equals(right)) {
            return;
        }
        if (left == null || right == null) {
            differing.add(label + " (one side null)");
            return;
        }
        int limit = Math.min(left.length(), right.length());
        int at = 0;
        while (at < limit && left.charAt(at) == right.charAt(at)) {
            at++;
        }
        int from = Math.max(0, at - 70);
        differing.add(label + " at " + at
                + " java ..." + left.substring(from, Math.min(left.length(), from + 150)) + "..."
                + " core ..." + right.substring(from, Math.min(right.length(), from + 150)) + "...");
    }

    /**
     * 官方两个独立的赋值点，不是一个量推出来的：
     *
     * <ul>
     *   <li>`startTime` = `SportRecord.createTime`，建记录时用 `ServerDate.OooO0o()`
     *       （`core/sport/OooOo.java:411-417`）。所以它是「服务器时间 + 之后走过的单调时间」；
     *       服务器时间在这里是本次 `gmttime` 的返回值，`clock.sync` 之后 `now()` 已含单调差。</li>
     *   <li>`stopTime` = `System.currentTimeMillis()`，结束那一瞬的裸设备墙钟
     *       （`OooOo.java:536`、`Oooo000.java:145`）。不校时，也不由 `startTime + duration` 推出来。</li>
     * </ul>
     *
     * 两个量之差不等于 `totalTime` 是官方的常态（设备钟偏快时 `stopTime` 会明显偏大），不要
     * 「修正」。
     *
     * @param serverMillis 本次 `gmttime` 的值，`null` = 没校时，退回本机墙钟（官方的 `OooO0O0 == 0` 分支）
     * @param deviceNowMillis 生成这一包时的手机墙钟，就是 `stopTime`
     */
    public static UploadWindow uploadWindow(
            ServerClock clock, Long serverMillis, long durationSeconds, long deviceNowMillis) {
        if (serverMillis != null) {
            clock.sync(serverMillis);
        }
        return new UploadWindow(clock.now() - durationSeconds * 1000L, deviceNowMillis);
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

        long deviceNow = System.currentTimeMillis();
        UploadWindow window;
        if (startMillisOverride != null) {
            // `--start` 是调用方钉死的时间轴：两个值都从它推，不碰服务器钟。
            window = new UploadWindow(startMillisOverride, startMillisOverride + durationSeconds * 1000L);
        } else {
            window = uploadWindow(serverClock, serverMillis, durationSeconds, deviceNow);
        }
        long start = window.startMillis;

        List<TrackSample> samples = TrackGenerator.generate(
                inset, checkpoints, distanceMeters, durationSeconds, start);

        String address = addressOf(samples);
        RunBodyBuilder.Plan plan = plan(state, samples, window, address, checkpoints.size());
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
        if (core) {
            printCoreParity(plan, samples, report);
        }
        System.out.println("totalDis=" + report.distance + " totalTime=" + report.duration
                + " totalSteps=" + report.steps + " calorie=" + report.calorie
                + " speed=" + report.speedStored + " objectKey=" + report.objectKey);
        System.out.println("startTime=" + plan.startMillis + " stopTime=" + plan.stopMillis
                + " gmttime=" + (serverMillis == null ? "none" : serverMillis.toString())
                + " address=\"" + plan.address + "\"");
        System.out.println("geeToken len=" + plan.geeToken.length()
                + " errorCode=" + plan.errorCode);
        return 0;
    }

    /**
     * 轨迹起点的逆地理，官方同样只在定位回调里拿一次「省+市+区」。没有轨迹、没有逆地理服务或
     * 任何失败都是空串，上传不因此停下（官方 `address` 为空是正常值）。
     */
    private String addressOf(List<TrackSample> samples) {
        if (geocoder == null || samples.isEmpty()) {
            return "";
        }
        GeoPoint start = samples.get(0).point;
        return geocoder.resolve(start.latitude, start.longitude);
    }

    /**
     * `flag` 列的取值：官方是 `SportRecord.timestamp`，与 `startTime` 是两个字段。
     *
     * 24 条真机记录全部比 `startTime` 早 2686..3664 ms（均值 −3180）；只看同一版本那 10 条是
     * 2859..3664。旧窗口是 start − 3450 ± 300，上沿只到 −3150，同一版本里 3 条（−3054、−2894、
     * −2859）和旧 14 条里一大半都落在外面。这里取 start − 3175 加 ±490 ms 的确定性抖动，覆盖
     * −3664..−2686（同一份计划重跑得到同一个值）。
     */
    public static long flagStamp(long startMillis) {
        long jitter = Math.floorMod((startMillis / 1000L) * 2_654_435_761L, 979L) - 489L;
        return startMillis - 3175L + jitter;
    }

    private RunBodyBuilder.Plan plan(
            JSONObject state,
            List<TrackSample> samples,
            UploadWindow window,
            String address,
            int checkpointCount) {
        RunBodyBuilder.Plan plan = new RunBodyBuilder.Plan();
        plan.uuid = uuid;
        plan.uid = session.uid;
        plan.unid = session.unid;
        plan.startMillis = window.startMillis;
        plan.flagMillis = flagStamp(window.startMillis);
        plan.stopMillis = window.stopMillis;
        plan.address = address;
        plan.geeToken = geeToken;
        plan.errorCode = errorCode;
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
        // `UploadFormatEntity.java:487-488` 拿它和「未达标段占比」比，决定 `useMobilityTools`
        // （=1 时正文与签名的 `status` 也变成 1）。规则里没有这个键时官方写法是 0。
        plan.unqualifiedRate = rules == null ? 0 : rules.getIntValue("unqualifiedRate");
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
            // 点号从 1 起：真机样本是 1-5 / 11-15 / 41-45，从不为 0。
            out.add(new RunBodyBuilder.FivePoint(
                    i + 1,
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
