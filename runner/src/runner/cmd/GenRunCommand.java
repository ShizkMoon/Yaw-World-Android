package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.CoreGateway;
import runner.api.HttpDump;
import runner.api.ServerClock;
import runner.session.Session;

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
 * Both halves run in the Rust core, reached through {@link CoreGateway}:
 *
 * - the fixes come from `campus_gen_track` (`core/src/track.rs`): five-second sampling inside the
 *   inset ring, real GPS frame fields on every fix, deterministic in `--start`;
 * - the packet comes from `campus_build_run_packet` (`core/src/report/`): the 45-key body, the OBS
 *   envelope and the two signatures. The core takes the ten-second windows as input, because only
 *   a step sensor knows the steps; the runner has none, so {@link #tenSecondWindows} invents them
 *   from the fixes' distances and a stride draw — the one piece of this step that stays in Java.
 *
 * Output is one file, `runner/state/run.json`, holding the OBS envelope, the body and the two
 * hashes, so `runner upload` needs no second pass over the geometry.
 */
public final class GenRunCommand {
    /** 每一步的距离，米。真机 `stepsNum` 是 0..33、均值 20.1，对应约 1.15 m 的步长。 */
    private static final double STRIDE_METERS = 1.15;
    /** 步长在 ±8% 内按窗口抖动：步数列与 GPS 距离只是近似对应。 */
    private static final double STRIDE_WOBBLE = 0.08;
    /** 10 秒窗口的步数上限：24 条真机全量统计推到 36（10 秒 36 步 = 216 spm 的可复算上沿）。 */
    private static final int MAX_WINDOW_STEPS = 36;
    /** 走/停段：连续 3 个窗口压到 4..8 步，段平均落到步频下限下面（真机 6/198 段的形态）。 */
    private static final int SLOW_WINDOW_STEPS_MIN = 4;
    private static final int SLOW_WINDOW_STEPS_MAX = 8;
    private static final int SLOW_STRETCH_WINDOWS = 3;
    private static final double SLOW_STRETCH_CHANCE = 0.011;

    private final CoreGateway gateway;
    private final HttpDump dump;
    private final Path pointsFile;
    private final Path outFile;
    private final Session session;
    private final double distanceMeters;
    private final long durationSeconds;
    private final Long startMillisOverride;
    private final String uuid;
    private final int runAreaIdOverride;
    /**
     * 官方 `core/ServerDate` 的同构。`startTime` 从它取；未同步过时它退回本机墙钟。
     */
    private final ServerClock serverClock;
    /** `gmttime` 读不到（未登录/离线）时为 `null`，不是错误：官方 `onError` 也是空实现。 */
    private final Long serverMillis;
    /** `address` 的逆地理；空串时整场写空串，等于官方逆地理失败的那个值。 */
    private final String amapKey;
    /** Nominatim 的礼貌间隔：同一进程内两次请求至少隔 1 秒（core 每次调用独立发请求）。 */
    private static long lastNominatimMillis;
    /**
     * `geeToken` / `errorCode` 原值：官方只在 GeeGuard 回调 code==200 时把 `respondedGeeToken`
     * 和 200 写进去，其余情况是 `""` / -999（`RunSportUploadManger.java:72-73`）。
     */
    private final String geeToken;
    private final int errorCode;

    public GenRunCommand(
            CoreGateway gateway,
            HttpDump dump,
            Path pointsFile,
            Path outFile,
            Session session,
            double distanceMeters,
            long durationSeconds,
            Long startMillisOverride,
            String uuid,
            int runAreaIdOverride,
            ServerClock serverClock,
            Long serverMillis,
            String amapKey,
            String geeToken,
            int errorCode) {
        this.gateway = gateway;
        this.dump = dump;
        this.pointsFile = pointsFile;
        this.outFile = outFile;
        this.session = session;
        this.distanceMeters = distanceMeters;
        this.durationSeconds = durationSeconds;
        this.startMillisOverride = startMillisOverride;
        this.uuid = uuid;
        this.runAreaIdOverride = runAreaIdOverride;
        this.serverClock = serverClock;
        this.serverMillis = serverMillis;
        this.amapKey = amapKey == null ? "" : amapKey.trim();
        this.geeToken = geeToken;
        this.errorCode = errorCode;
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
     * 官方两个独立的赋值点，不是一个量推出来的：
     *
     * <ul>
     *   <li>`startTime` = `SportRecord.createTime`，建记录时用 `ServerDate.OooO0o()`
     *       （`core/sport/OooOo.java:411-417`）。所以它是「服务器时间 + 之后走过的单调时间」。</li>
     *   <li>`stopTime` = `System.currentTimeMillis()`，结束那一瞬的裸设备墙钟
     *       （`OooOo.java:536`、`Oooo000.java:145`）。不校时，也不由 `startTime + duration` 推出来。</li>
     * </ul>
     *
     * 两个量之差不等于 `totalTime` 是官方的常态（设备钟偏快时 `stopTime` 会明显偏大），不要
     * 「修正」。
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
        JSONArray rings = fenceData.getJSONArray("geoFences");
        if (rings == null || rings.isEmpty()) {
            throw new IllegalStateException("fence response carried no usable ring");
        }
        JSONObject ring = rings.getJSONObject(0);
        List<double[]> polygon = insetRing(ring.getJSONArray("points"), 8.0);
        List<double[]> checkpoints = checkpoints(state);

        long deviceNow = System.currentTimeMillis();
        UploadWindow window;
        if (startMillisOverride != null) {
            // `--start` 是调用方钉死的时间轴：两个值都从它推，不碰服务器钟。
            window = new UploadWindow(startMillisOverride, startMillisOverride + durationSeconds * 1000L);
        } else {
            window = uploadWindow(serverClock, serverMillis, durationSeconds, deviceNow);
        }
        long start = window.startMillis;

        JSONObject fixes = JSON.parseObject(gateway.genTrack(trackInput(
                polygon, checkpoints, distanceMeters, durationSeconds, start)));
        if (fixes.getString("error") != null) {
            throw new IllegalStateException("the core refused the track plan: " + fixes.getString("error"));
        }
        JSONArray samples = fixes.getJSONArray("samples");

        String address = addressOf(samples);
        JSONObject packet = buildPacket(state, samples, window, address, checkpoints.size());
        if (packet.getString("error") != null) {
            throw new IllegalStateException("the core refused the packet input: " + packet.getString("error"));
        }

        JSONObject out = new JSONObject(true);
        out.put("uuid", uuid);
        out.put("uid", session.uid);
        out.put("unid", session.unid);
        out.put("startMillis", window.startMillis);
        out.put("stopMillis", window.stopMillis);
        out.put("distanceMeters", distanceMeters);
        out.put("durationSeconds", durationSeconds);
        out.put("objectKey", packet.getString("objectKey"));
        out.put("originalSign", packet.getString("originalSign"));
        out.put("signature", packet.getString("signature"));
        out.put("signFields", packet.getJSONObject("signFields"));
        out.put("bodyJson", packet.getString("body"));
        out.put("envelopeJson", packet.getString("envelope"));
        out.put("body", JSON.parseObject(packet.getString("body")));
        out.put("rows", JSON.parseArray(packet.getString("runData")).size());
        out.put("steps", packet.getIntValue("steps"));
        out.put("calorie", packet.getIntValue("calorie"));
        out.put("speed", packet.getLongValue("speed"));
        out.put("samples", samplesJson(samples));
        write(outFile, out.toJSONString());

        System.out.println("run=" + outFile);
        System.out.println("track samples=" + samples.size()
                + " window=" + durationSeconds + "s"
                + " checkpoints=" + checkpoints.size());
        System.out.println("body keys=" + JSON.parseObject(packet.getString("body")).size()
                + " sha256=" + sha256(packet.getString("body"))
                + " bytes=" + packet.getString("body").getBytes(StandardCharsets.UTF_8).length);
        System.out.println("totalDis=" + packet.getIntValue("distanceMeters")
                + " totalTime=" + packet.getLongValue("durationSeconds")
                + " totalSteps=" + packet.getIntValue("steps")
                + " calorie=" + packet.getIntValue("calorie")
                + " speed=" + packet.getLongValue("speed")
                + " objectKey=" + packet.getString("objectKey"));
        System.out.println("startTime=" + window.startMillis + " stopTime=" + window.stopMillis
                + " gmttime=" + (serverMillis == null ? "none" : serverMillis.toString())
                + " address=\"" + address + "\"");
        System.out.println("geeToken len=" + geeToken.length() + " errorCode=" + errorCode);
        return 0;
    }

    /**
     * `campus_gen_track` 的输入：GCJ-02 `[lat, lng]` 对，围栏**已内缩**（core 不管围栏在哪，
     * 只保证每个点不出圈），必过点按 core 自己的最近邻顺序走线。
     */
    private static String trackInput(
            List<double[]> polygon, List<double[]> checkpoints,
            double distanceMeters, long durationSeconds, long startMillis) {
        JSONObject input = new JSONObject(true);
        input.put("distanceMeters", distanceMeters);
        input.put("durationSeconds", durationSeconds);
        input.put("startMillis", startMillis);
        input.put("checkpoints", pairs(checkpoints));
        input.put("polygon", pairs(polygon));
        input.put("pathWaypoints", new JSONArray());
        return input.toString();
    }

    /** `[[lat,lng],...]` of one ring, in GCJ-02. */
    private static JSONArray pairs(List<double[]> ring) {
        JSONArray out = new JSONArray();
        for (double[] point : ring) {
            JSONArray pair = new JSONArray();
            pair.add(point[0]);
            pair.add(point[1]);
            out.add(pair);
        }
        return out;
    }

    /**
     * 按边内法线 miter 内缩 8 米（`Fence.inset` 的同一套算术）：凹角处交点会出圈，出圈的顶点
     * 向质心对半折回来。与质心缩放不同：凹角上缩放后的顶点落在围栏外。
     */
    private static List<double[]> insetRing(JSONArray vertices, double meters) {
        if (vertices == null || vertices.size() < 3 || meters <= 0) {
            List<double[]> out = new ArrayList<>();
            if (vertices != null) {
                for (int i = 0; i < vertices.size(); i++) {
                    out.add(vertexOf(vertices.getJSONObject(i)));
                }
            }
            return out;
        }
        int n = vertices.size();
        List<double[]> ring = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ring.add(vertexOf(vertices.getJSONObject(i)));
        }
        double[] origin = centroid(ring);
        double lonScale = Math.cos(Math.toRadians(origin[0])) * METERS_PER_DEGREE;
        double[][] local = new double[n][2];
        for (int i = 0; i < n; i++) {
            local[i][0] = (ring.get(i)[1] - origin[1]) * lonScale;
            local[i][1] = (ring.get(i)[0] - origin[0]) * METERS_PER_DEGREE;
        }
        double area2 = 0;
        for (int i = 0; i < n; i++) {
            double[] a = local[i];
            double[] b = local[(i + 1) % n];
            area2 += a[0] * b[1] - b[0] * a[1];
        }
        // Interior is left of every edge on a counter-clockwise ring, right of it on a clockwise one.
        double side = area2 >= 0 ? 1.0 : -1.0;
        double[][] anchor = new double[n][2];
        double[][] direction = new double[n][2];
        for (int i = 0; i < n; i++) {
            double[] a = local[i];
            double[] b = local[(i + 1) % n];
            double dx = b[0] - a[0];
            double dy = b[1] - a[1];
            double length = Math.hypot(dx, dy);
            if (length == 0) {
                anchor[i][0] = a[0];
                anchor[i][1] = a[1];
                direction[i][0] = 1;
                direction[i][1] = 0;
                continue;
            }
            double ux = dx / length;
            double uy = dy / length;
            direction[i][0] = ux;
            direction[i][1] = uy;
            anchor[i][0] = a[0] + side * -uy * meters;
            anchor[i][1] = a[1] + side * ux * meters;
        }
        List<double[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int previous = (i + n - 1) % n;
            double[] corner = intersect(anchor[previous], direction[previous], anchor[i], direction[i]);
            if (corner == null) {
                corner = anchor[i];
            }
            out.add(new double[] {
                    origin[0] + corner[1] / METERS_PER_DEGREE,
                    origin[1] + corner[0] / lonScale});
        }
        for (int i = 0; i < n; i++) {
            double[] vertex = out.get(i);
            for (int attempt = 0; attempt < 6 && !ringContains(ring, vertex); attempt++) {
                vertex[0] = (vertex[0] + origin[0]) / 2;
                vertex[1] = (vertex[1] + origin[1]) / 2;
                out.set(i, vertex);
            }
        }
        return out;
    }

    private static double[] vertexOf(JSONObject vertex) {
        return new double[] {vertex.getDoubleValue("glat"), vertex.getDoubleValue("glon")};
    }

    private static double[] centroid(List<double[]> ring) {
        double lat = 0;
        double lng = 0;
        for (double[] point : ring) {
            lat += point[0];
            lng += point[1];
        }
        return new double[] {lat / ring.size(), lng / ring.size()};
    }

    /** Ray casting on the lat/lon plane; adequate at campus scale. */
    private static boolean ringContains(List<double[]> ring, double[] point) {
        boolean inside = false;
        int n = ring.size();
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double[] a = ring.get(i);
            double[] b = ring.get(j);
            if ((a[1] > point[1]) != (b[1] > point[1])
                    && point[0] < (b[0] - a[0]) * (point[1] - a[1]) / (b[1] - a[1]) + a[0]) {
                inside = !inside;
            }
        }
        return inside;
    }

    /** Intersection of the lines `p1 + t*d1` and `p2 + s*d2`, or null when they are parallel. */
    private static double[] intersect(double[] p1, double[] d1, double[] p2, double[] d2) {
        double denominator = d1[0] * d2[1] - d1[1] * d2[0];
        if (Math.abs(denominator) < 1e-9) {
            return null;
        }
        double t = ((p2[0] - p1[0]) * d2[1] - (p2[1] - p1[1]) * d2[0]) / denominator;
        return new double[] {p1[0] + t * d1[0], p1[1] + t * d1[1]};
    }

    /** `pointsResModels[]` 的 `glat/glng`（GCJ-02），core 自己做最近邻排序。 */
    private static List<double[]> checkpoints(JSONObject state) {
        List<double[]> out = new ArrayList<>();
        JSONObject points = state.getJSONObject("fivePoints");
        Object data = points == null ? null : points.get("data");
        JSONArray models = data instanceof JSONObject
                ? ((JSONObject) data).getJSONArray("pointsResModels")
                : null;
        if (models == null) {
            return out;
        }
        for (int i = 0; i < models.size(); i++) {
            JSONObject model = models.getJSONObject(i);
            out.add(new double[] {model.getDoubleValue("glat"), model.getDoubleValue("glon")});
        }
        return out;
    }

    /**
     * 轨迹起点的逆地理，官方同样只在定位回调里拿一次「省+市+区」。任何失败都是空串。
     *
     * <p>两个来源按客户端的固定顺序：高德（配了 {@code AMAP_WEB_KEY} 时）→ Nominatim。
     * 响应的「市」段解析在 core（{@code campus_source_amap} / {@code campus_source_nominatim}）；
     * Nominatim 的每秒一次限速归这里——它是进程级状态，一次 FFI 调用装不下。
     */
    private String addressOf(JSONArray samples) {
        if (samples == null || samples.isEmpty()) {
            return "";
        }
        JSONObject first = samples.getJSONObject(0);
        double latitude = first.getDoubleValue("lat");
        double longitude = first.getDoubleValue("lng");
        // 官方 `map/gaode/OooO.java:21` 的坐标门限：`lat > 1 && lng > 1`。
        if (!(latitude > 1.0 && longitude > 1.0)
                || Double.isNaN(latitude) || Double.isNaN(longitude)) {
            return "";
        }
        if (!amapKey.isEmpty()) {
            String city = gateway.amapAddress(amapKey, latitude, longitude);
            if (!city.isEmpty()) {
                return city;
            }
        }
        paceNominatim();
        return gateway.nominatimAddress(latitude, longitude);
    }

    /** Nominatim 的礼貌间隔：两次请求至少隔 1 秒。 */
    private static void paceNominatim() {
        long now = System.currentTimeMillis();
        long wait = lastNominatimMillis + 1000L - now;
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastNominatimMillis = now;
    }

    /** The core's packet answer for this run: packet texts, signatures and derived scalars. */
    private JSONObject buildPacket(
            JSONObject state, JSONArray samples, UploadWindow window,
            String address, int checkpointCount) {
        JSONObject input = packetInput(state, samples, window, address, checkpointCount);
        JSONObject request = new JSONObject(true);
        request.put("rrid", uuid);
        // The salt both signatures append (`RequestSigner.NATIVE_SALT`), core's own `headers::SALT5`.
        request.put("salt5", "2slhe02lsfiwowlcixisla_sls-_slaor");
        request.put("input", input);
        return JSON.parseObject(gateway.buildRunPacket(request.toJSONString()));
    }

    /**
     * The corpus' `input` shape (`ReportInput` in the core), filled from the fetched points and
     * the generated fixes. Ten-second windows are invented here — the core takes them as input
     * because only a pedometer knows the steps.
     */
    private JSONObject packetInput(
            JSONObject state, JSONArray samples, UploadWindow window,
            String address, int checkpointCount) {
        JSONObject policy = state.getJSONObject("policy");
        JSONObject rules = policy == null ? null : policy.getJSONObject("runRuleModel");
        int policyValue = policy == null ? 0 : policy.getIntValue("policy");
        int selDistance = rules == null ? (int) distanceMeters : rules.getIntValue("minDistance");
        int selRunTime = rules == null ? 0 : rules.getIntValue("minRunTime");
        int timeIntervalSeconds = rules == null ? 0 : rules.getIntValue("timeInterval");
        int stepTop = rules == null ? 0 : rules.getIntValue("stepTop");
        int stepBottom = rules == null ? 0 : rules.getIntValue("stepBottom");
        int speedStandard = rules == null ? 0 : rules.getIntValue("speedStandard");
        int intervalStepModel = rules == null ? 0 : rules.getIntValue("intervalStepModel");
        // `UploadFormatEntity.java:487-488` 拿它和「未达标段占比」比，决定 `useMobilityTools`。
        int unqualifiedRate = rules == null ? 0 : rules.getIntValue("unqualifiedRate");
        // `RunUploadHelper.java:311`: the live path copies `freedomElectronicFence == 1` into
        // `PointJsonEntity.freedomShowFence` instead of the 4-argument constructor's constant false.
        boolean freedomElectronicFence = rules != null && rules.getIntValue("freedomElectronicFence") == 1;
        int runAreaId = runAreaIdOverride >= 0 ? runAreaIdOverride : firstAreaId(policy);
        // `fetch-points` writes this from the parsed rings; a hand-made points file may omit it.
        String geoFencesJson = state.getString("geoFencesJson");
        List<JSONObject> fivePoints = fivePoints(state);
        boolean complete = fivePoints.isEmpty()
                || fivePoints.stream().allMatch(p -> p.getBooleanValue("passed"));

        JSONObject input = new JSONObject(true);
        input.put("uuid", uuid);
        input.put("uid", session.uid);
        input.put("unid", session.unid);
        input.put("startMillis", window.startMillis);
        input.put("flagMillis", flagStamp(window.startMillis));
        input.put("stopMillis", window.stopMillis);
        input.put("runDurationMillis", durationSeconds * 1000L);
        input.put("samples", packetSamples(samples));
        input.put("distanceMeters", distanceMeters);
        input.put("totalSteps", 0);
        input.put("address", address);
        input.put("fivePoints", fivePointRows(fivePoints));
        input.put("geoFencesJson", geoFencesJson == null ? "" : geoFencesJson);
        input.put("runAreaId", runAreaId);
        input.put("freedomElectronicFence", freedomElectronicFence);
        input.put("selDistance", selDistance);
        input.put("policy", policyValue);
        input.put("selRunTime", selRunTime);
        input.put("timeIntervalSeconds", timeIntervalSeconds);
        input.put("complete", complete);
        // `RunRandomPImpl` code for "not all points reached" is 1
        // (`2026-11-02-upload-body-parity.md` §4.3). Unreachable today: the generated loop
        // visits every checkpoint.
        input.put("unCompleteReason", complete ? 0 : 1);
        // Body weight drives `calorie` and `avgPower`; the profile is not readable from here, so
        // the dex's own fallback (67 kg male) applies.
        input.put("weightKg", 0);
        input.put("male", true);
        input.put("windows", tenSecondWindows(samples, durationSeconds, window.startMillis));
        input.put("unqualifiedRate", unqualifiedRate);
        // The official predicate is `timeInterval >= 10` (`SportRecord.java:263-265`).
        input.put("openTimeInterval", timeIntervalSeconds >= 10);
        input.put("stepBottom", stepBottom);
        input.put("intervalStepModel", intervalStepModel);
        input.put("speedStandard", speedStandard);
        input.put("speedTop", rules == null ? 0.0 : rules.getDoubleValue("speedTop"));
        input.put("stepTop", stepTop);
        System.out.println("checkpoints in packet=" + checkpointCount
                + " complete=" + complete + " policy=" + policyValue
                + " selDistance=" + selDistance + " selRunTime=" + selRunTime);
        return input;
    }

    /**
     * `flag` 列的取值：官方是 `SportRecord.timestamp`，与 `startTime` 是两个字段。
     *
     * 24 条真机记录全部比 `startTime` 早 2686..3664 ms（均值 −3180）。这里取 start − 3175 加
     * ±490 ms 的确定性抖动，覆盖 −3664..−2686（同一份计划重跑得到同一个值）。
     */
    public static long flagStamp(long startMillis) {
        long jitter = Math.floorMod((startMillis / 1000L) * 2_654_435_761L, 979L) - 489L;
        return startMillis - 3175L + jitter;
    }

    /** The fixes as `ReportInput.samples` rows; every column the packet reads rides along. */
    private static JSONArray packetSamples(JSONArray samples) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < samples.size(); i++) {
            JSONObject fix = samples.getJSONObject(i);
            JSONObject row = new JSONObject(true);
            row.put("lat", fix.getDoubleValue("lat"));
            row.put("lng", fix.getDoubleValue("lng"));
            row.put("timestampMillis", fix.getLongValue("t"));
            row.put("accuracyMeters", fix.getDoubleValue("acc"));
            row.put("altitudeMeters", fix.getDoubleValue("alt"));
            row.put("satellites", fix.getIntValue("sats"));
            row.put("rowType", fix.getIntValue("type"));
            // The runner has no resume rows: a pause ends one record and opens another, so no
            // sample starts a new segment.
            row.put("startsNewSegment", false);
            row.put("locType", fix.getIntValue("locType"));
            row.put("rowState", fix.getIntValue("rowState"));
            row.put("stepDistance", fix.getDoubleValue("stepDistance"));
            rows.add(row);
        }
        return rows;
    }

    private static JSONArray fivePointRows(List<JSONObject> points) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < points.size(); i++) {
            JSONObject point = points.get(i);
            JSONObject row = new JSONObject(true);
            row.put("id", point.getIntValue("id"));
            row.put("name", point.getString("name"));
            row.put("gcj02Lat", point.getDoubleValue("glat"));
            row.put("gcj02Lng", point.getDoubleValue("glng"));
            row.put("isFixed", point.getBooleanValue("isFixed"));
            row.put("passed", point.getBooleanValue("passed"));
            row.put("position", point.getIntValue("position"));
            rows.add(row);
        }
        return rows;
    }

    /** `pointsResModels[]` when `fetch-points` got an answer, in nearest-neighbour order. */
    private static List<JSONObject> fivePoints(JSONObject state) {
        JSONObject points = state.getJSONObject("fivePoints");
        Object data = points == null ? null : points.get("data");
        JSONArray models = data instanceof JSONObject
                ? ((JSONObject) data).getJSONArray("pointsResModels")
                : null;
        List<JSONObject> out = new ArrayList<>();
        if (models == null) {
            return out;
        }
        for (int i = 0; i < models.size(); i++) {
            JSONObject model = models.getJSONObject(i);
            double glat = model.containsKey("glat") ? model.getDoubleValue("glat") : model.getDoubleValue("lat");
            double glng = model.containsKey("glon") ? model.getDoubleValue("glon") : model.getDoubleValue("lng");
            JSONObject point = new JSONObject(true);
            // 点号从 1 起：真机样本是 1-5 / 11-15 / 41-45，从不为 0。
            point.put("id", i + 1);
            point.put("name", model.getString("pointName") == null ? "打卡点" : model.getString("pointName"));
            point.put("glat", glat);
            point.put("glng", glng);
            point.put("isFixed", model.getIntValue("isFixed") == 1);
            // The generated loop visits every checkpoint, so every one of them is passed.
            point.put("passed", true);
            point.put("position", i);
            out.add(point);
        }
        return out;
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

    /**
     * The ten-second windows the packet is built from. The official recorder closes a window every
     * ten running seconds and stores the window's own increment (`BaseRunPImpl` 10-second loop);
     * the runner has no step sensor, so `stepsNum` is distance divided by a stride draw.
     */
    private static JSONArray tenSecondWindows(JSONArray samples, long durationSeconds, long startMillis) {
        JSONArray windows = new JSONArray();
        if (samples == null || samples.isEmpty()) {
            return windows;
        }
        long firstMillis = samples.getJSONObject(0).getLongValue("timestampMillis");
        int windows10s = (int) (durationSeconds / 10);
        int slowWindows = 0;
        for (int i = 0; i < windows10s; i++) {
            long from = firstMillis + i * 10_000L;
            long to = from + 10_000L;
            double distance = distanceWithin(samples, from, to);
            int steps = Math.min(MAX_WINDOW_STEPS,
                    (int) Math.round(distance / strideMeters(startMillis, i)));
            // 走/停的一段：真机 198 个 30 秒段里有 6 段低于步频下限（`state` 带 131072、段内
            // `speed_json` 行 `state` 为 2）。抽连续三个窗口压到 4..8 步；距离列不动，步数在这里
            // 本来就是独立的一列（步频器数与 GPS 距离只是近似对应）。
            if (slowWindows == 0 && slowRoll(startMillis, i) < SLOW_STRETCH_CHANCE) {
                slowWindows = SLOW_STRETCH_WINDOWS;
            }
            if (slowWindows > 0) {
                slowWindows--;
                steps = SLOW_WINDOW_STEPS_MIN
                        + (int) (slowRoll(startMillis, i + 7) * (SLOW_WINDOW_STEPS_MAX
                                - SLOW_WINDOW_STEPS_MIN + 1));
            }
            JSONObject window = new JSONObject(true);
            window.put("distance", distance);
            window.put("stepsNum", steps);
            window.put("beginTime", from);
            window.put("endTime", to);
            window.put("id", i + 1);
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
        double unit = unitInterval(h);
        return STRIDE_METERS * (1.0 + STRIDE_WOBBLE * (unit * 2 - 1));
    }

    /** 每一步的确定性抽样，用来在窗口序列上抽走/停段，不引入 `Random` 的状态。 */
    static double slowRoll(long startMillis, int window) {
        long h = startMillis * 0xD6E8FEB86659FD93L + (long) window * 0x94D049BB133111EBL;
        return unitInterval(h);
    }

    private static double unitInterval(long h) {
        long x = h ^ (h >>> 32);
        x *= 0xD1343397A5D6DD75L;
        x ^= x >>> 29;
        x *= 0xC1BB59CF0FD1FF31L;
        x ^= x >>> 32;
        return (x & 0x1FFFFFFFFFFFFFL) / (double) (1L << 53);
    }

    /** Distance covered inside `[from, to)` — the overlap share of every hop in between. */
    private static double distanceWithin(JSONArray samples, long from, long to) {
        double total = 0;
        for (int i = 1; i < samples.size(); i++) {
            JSONObject a = samples.getJSONObject(i - 1);
            JSONObject b = samples.getJSONObject(i);
            long at = a.getLongValue("timestampMillis");
            long bt = b.getLongValue("timestampMillis");
            if (bt <= from || at >= to) {
                continue;
            }
            double leg = haversine(
                    a.getDoubleValue("lat"), a.getDoubleValue("lng"),
                    b.getDoubleValue("lat"), b.getDoubleValue("lng"));
            double span = bt - at;
            if (span <= 0) {
                continue;
            }
            double overlapFrom = Math.max(at, from);
            double overlapTo = Math.min(bt, to);
            total += leg * Math.max(0, overlapTo - overlapFrom) / span;
        }
        return total;
    }

    /** The haversine in metres; the windows are approximations, so the standard formula suffices. */
    private static double haversine(double lat1, double lng1, double lat2, double lng2) {
        double rad = Math.PI / 180;
        double dLat = (lat2 - lat1) * rad;
        double dLng = (lng2 - lng1) * rad;
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * 6371008.8 * Math.asin(Math.sqrt(a));
    }

    /** Metres per degree of latitude; the local metre frame uses the same value on both axes. */
    private static final double METERS_PER_DEGREE = 111_320.0;

    private static JSONArray samplesJson(JSONArray samples) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < samples.size(); i++) {
            JSONObject fix = samples.getJSONObject(i);
            JSONObject row = new JSONObject(true);
            row.put("t", fix.getLongValue("t"));
            row.put("lat", fix.getDoubleValue("lat"));
            row.put("lon", fix.getDoubleValue("lng"));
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
