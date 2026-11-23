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
    public static final int ERROR_CODE_UNCHECKED = -999;
    private static final int LIVE_RUN_STATUS = 0;

    /**
     * 10 秒行建行时的 `state`：分段插件开着（`timeInterval >= 10`）时是「待结算」
     * （`core/sport/OooO00o.java:133-135` 的 `this.OooO00o >= 10 ? 1 : 0`），否则就是 0。
     */
    private static final int TEN_SECOND_STATE_PENDING = 1;

    /** 覆盖这一行的分析段不合格（`OooO00o.java:140` 的 `z ? 0 : 2`）。 */
    private static final int TEN_SECOND_STATE_REJECTED = 2;
    private static final String COORD_TYPE_GCJ = "gcj02";
    /**
     * `MyLocation.bdG`: Android has no API for the GNSS signal grade AMap writes here, so the
     * client stores `-1` on every row it builds on a phone. The runner used to write the
     * generator's own status field, which no real recording can reproduce.
     */
    public static final int BDG_UNKNOWN = -1;
    /** `MyLocation.radius` when the fix carries no accuracy: `Float.NaN` becomes `-1`. */
    private static final float RADIUS_UNKNOWN = -1.0f;
    private static final int SPORT_TYPE_SCORED = 1;
    private static final String OBJECT_PREFIX = "run_data";

    /**
     * 跑步时的每步距离，米。真机 `stepsNum` 是 0..33、均值 20.1，对应约 1.15 m 的步长
     * （6168 m / 2609 s = 2.36 m/s，117 步/分）。0.70 是走路步长，写出来的步频会到 170 以上。
     */
    private static final double STRIDE_METERS = 1.15;

    /**
     * Cadence wobbles from window to window the way stride length does. The pedometer cannot be
     * read here, so the stride is drawn per window around `STRIDE_METERS`. Keeping the draw
     * independent of the window's distance stops the step series from being a copy of the pace
     * series; a real runner's cadence does not track pace one for one over ten seconds.
     */
    private static final double STRIDE_WOBBLE = 0.08;

    /**
     * 真机 616 个窗口的 `stepsNum` 上限本来是 33，24 条全量统计把它推到 36（10 秒 36 步 = 216
     * 步/分），同一版本里 1307621556 与 1366964083 都有这样的冲刺窗口。
     */
    static final int MAX_WINDOW_STEPS = 36;

    /** 走/停段：连续三个窗口 4..8 步，按约 1.1% 的窗口概率抽，落在真机 3% 的不合格段比例上。 */
    private static final int SLOW_STRETCH_WINDOWS = 3;
    private static final double SLOW_STRETCH_CHANCE = 0.011;
    private static final int SLOW_WINDOW_STEPS_MIN = 4;
    private static final int SLOW_WINDOW_STEPS_MAX = 8;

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
         * `SportRecord.unauthorized`: 0 when the record was built with every permission the
         * official app asks for, 1 when any is missing (`OooOo.java:447`, the `^ 1` of a three-way
         * AND). A phone that recorded a whole run has ACTIVITY_RECOGNITION, MANAGE_EXTERNAL_STORAGE
         * and ACCESS_BACKGROUND_LOCATION granted, so the official app writes 0; 1 is the signature
         * of a run it refused to score.
         */
        public int unauthorized = 0;
        public int roomId;
        public int timeIntervalSeconds;
        /**
         * `RunRuleModel.freedomElectronicFence`: the official live path writes
         * `freedomShowFence = (freedomElectronicFence == 1)` into `PointJsonEntity` (5-argument
         * constructor, `RunUploadHelper.java:306-313`), so the flag is a rule value and not a
         * constant.
         */
        public boolean freedomElectronicFence;
        /**
         * `SportRecord.address`: 逆地理得到的「省+市+区」，官方 `map/gaode/OooO.java:21` 的拼接结果。
         * 逆地理失败或没网络时是 `""`，与官方失败态相同（`OooOO0O.java:60-71` 不写记录）。
         * 由 `GenRunCommand` 用 `ReverseGeocoder` 从轨迹起点填进来，建包时只读。
         */
        public String address = "";
        /** `RunRuleModel` fields the analysis segment's `state` bits are computed from. */
        public double speedTop;
        public double speedBottom;
        public int stepTop;
        public int stepBottom;
        public int speedStandard;
        public int intervalStepModel;
        /**
         * `RunRuleModel.unqualifiedRate`（百分数）：分析分段里「未达标」段占比的阈值，
         * `UploadFormatEntity.java:487-493` 拿它和 `(未达标/总数)*100` 比。
         */
        public int unqualifiedRate;
        /**
         * `UploadSignEntity.geeToken`: the official app writes the GeeGuard `respondedGeeToken` when
         * the receipt callback reports 200, and the empty string otherwise
         * (`RunSportUploadManger.java:72` is the static default, `DeepKnowUtils$emitSenseData$2.java:36-40`
         * is the only assignment). Default `""`; `gen-run --gee-token-file` fills a real one.
         */
        public String geeToken = "";
        /**
         * `UploadSignEntity.errorCode`: the GeeGuard callback code. `RunSportUploadManger.java:73`
         * starts at -999 and only a 200 receipt replaces it. `gen-run --error-code` overrides.
         */
        public int errorCode = ERROR_CODE_UNCHECKED;
        /**
         * The recorded 10-second windows, in run order, exactly as the client's
         * `RunReportInput.stepsPerTenSec` / `speedPerTenSec` carry them. `null` (the default)
         * keeps the runner's own fabrication from the samples; a caller that has the real windows
         * passes them in and every table uses them verbatim. Without this the runner and the
         * client cannot produce the same `step_freq_json`: only the client has a pedometer.
         */
        public List<TenSecond> windows;
        /**
         * `SportRecord.timestamp`: the stamp every analysis table writes as `flag`. Constant for
         * the whole run and not necessarily `startMillis`; `null` falls back to `startMillis`.
         */
        public Long flagMillis;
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
        List<RowPoint> points = rowPoints(plan);
        report.rows = rows(plan, points);
        JSONObject locContainer = new JSONObject(true);
        locContainer.put("allLocJson", report.rows.toJSONString());
        locContainer.put("useZip", false);
        String locJson = locContainer.toJSONString();
        String fixedPointJson = fivePointContainer(plan);
        // 分段表、`speed_json` 每行的 `state`、正文/签名的 `useMobilityTools` 全部从这一次结算
        // 出来，三者不可能分叉。
        SegmentTable segments = segmentTable(plan, points);
        int useMobilityTools = useMobilityTools(segments.rows, plan.unqualifiedRate, openTimeInterval(plan));
        report.envelopeJson = envelope(plan, rrid, locJson, fixedPointJson, segments);

        report.distance = (int) plan.distanceMeters;
        List<TenSecond> windows = windowsOf(plan);
        report.steps = windows.stream().mapToInt(w -> w.stepsNum).sum();
        report.speedStored = storedSpeed(plan.distanceMeters, plan.durationSeconds);
        int ascent = totalAscent(plan.samples);
        report.calorie = calorie(plan, plan.weightKg, plan.male);
        int avgStepFreq = plan.durationSeconds > 0
                ? Math.round(report.steps * 60.0f / (float) plan.durationSeconds)
                : 0;
        int avgPower = avgPower(plan);

        report.signFields = signFields(plan, report, avgStepFreq, ascent, avgPower, useMobilityTools);
        report.originalSign = originalSign(report.signFields);
        report.signature = signature(report.signFields);
        report.bodyJson = body(plan, report, avgStepFreq, ascent, avgPower, useMobilityTools).toJSONString();
        report.objectKey = OBJECT_PREFIX + "/"
                + OBJECT_HOUR.format(Instant.ofEpochMilli(plan.startMillis))
                + "/" + plan.uuid + ".json";
        return report;
    }

    // ---- track rows ----------------------------------------------------------

    /**
     * The analysis segment counter, as the official location manager keeps it (`OooO00o.OooO0oo`,
     * `:198-203`): the row being written keeps the number it already had, and only then does the
     * clock decide whether the next row starts a new segment.
     *
     * The two orders matter. Advancing on `runningSeconds - lastSeconds >= interval` is not the same
     * as `floor(runningSeconds / interval)`: the boundary is wherever a fix lands past the
     * interval, so a run whose fixes sit between multiples of the interval segments differently
     * from a clock-aligned one. An interval below `MIN_ANALYSIS_SEGMENT_SECONDS` means the official
     * client never attaches the segment plugin at all (`entity/RunRuleModel.java:9`,
     * `core/sport/OooO0O0.java:25`), so the number stays 0 and the run is one segment.
     */
    static final class SegmentClock {
        private final int intervalSeconds;
        private long lastSeconds;
        private int queueNum;

        SegmentClock(int intervalSeconds) {
            this.intervalSeconds = intervalSeconds;
        }

        int next(long runningSeconds) {
            if (intervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS) {
                return 0;
            }
            int current = queueNum;
            if (runningSeconds - lastSeconds >= intervalSeconds) {
                lastSeconds = runningSeconds;
                queueNum++;
            }
            return current;
        }
    }

    /**
     * One `MyLocation` row's numbers: the running clock, the counted distance and the analysis
     * segment number. All three are derived once here so `run_data`, `laps_json` and
     * `segment_json` cannot drift apart (the official recorder derives them from one accumulator
     * pair, `OooOOO0.java:459-462`).
     */
    static final class RowPoint {
        final int index;
        final long millis;
        final long totalTime;
        final double totalDis;
        final int queueNum;
        final double altitude;

        RowPoint(int index, long millis, long totalTime, double totalDis, int queueNum, double altitude) {
            this.index = index;
            this.millis = millis;
            this.totalTime = totalTime;
            this.totalDis = totalDis;
            this.queueNum = queueNum;
            this.altitude = altitude;
        }
    }

    /**
     * The per-row clock and distance series. `totalDis` ends at `plan.distanceMeters` on the last
     * row and stays unrounded, which is what the official row carries (`OooOOO0.java:459`); the
     * generated polyline is a hair shorter than the signed distance because every chord cuts a
     * corner, so the series is scaled onto the signed total instead of being the raw sum.
     */
    List<RowPoint> rowPoints(Plan plan) {
        List<TrackSample> samples = plan.samples;
        List<RowPoint> points = new ArrayList<>(samples.size());
        if (samples.isEmpty()) {
            return points;
        }
        double[] steps = countedSteps(samples);
        double pathLength = 0;
        for (double step : steps) {
            pathLength += step;
        }
        long firstTs = samples.get(0).timestampMillis;
        long tsSpan = Math.max(0, samples.get(samples.size() - 1).timestampMillis - firstTs);
        int last = samples.size() - 1;
        SegmentClock clock = new SegmentClock(plan.timeIntervalSeconds);

        double distanceSoFar = 0;
        for (int index = 0; index <= last; index++) {
            TrackSample sample = samples.get(index);
            distanceSoFar += steps[index];
            long elapsed = Math.max(0, sample.timestampMillis - firstTs);
            double distanceShare = index == last ? 1.0
                    : pathLength > 0 ? Math.min(1.0, Math.max(0.0, distanceSoFar / pathLength))
                    : (double) index / last;
            double timeShare = index == last ? 1.0
                    : tsSpan > 0 ? (double) elapsed / tsSpan
                    : (double) index / last;

            long totalTime = index == 0 ? 0 : Math.round(plan.durationSeconds * timeShare);
            double totalDis = index == 0 ? 0.0 : plan.distanceMeters * distanceShare;
            points.add(new RowPoint(
                    index,
                    sample.timestampMillis,
                    totalTime,
                    totalDis,
                    clock.next(totalTime),
                    altitudeOf(sample)));
        }
        return points;
    }

    /**
     * `TrackMath.countsTowardDistance` per row, the way `measured_hops` in `core/src/report/rows.rs`
     * does it: the metres the hop from the last **accepted** row contributes to `totalDis`. Zero on
     * a rejected row (it contributes nothing and never becomes the baseline), and zero on a hop that
     * is too long or too fast to be a run.
     *
     * The runner's generator has no resume rows, so the official resume branch (a `2` in
     * `startsNewSegment`) has nothing to key on here; core writes `starts_new_segment: false` on the
     * same tracks.
     */
    static double[] countedSteps(List<TrackSample> samples) {
        double[] steps = new double[samples.size()];
        int lastAccepted = -1;
        for (int index = 0; index < samples.size(); index++) {
            TrackSample sample = samples.get(index);
            if (sample.rowType == TrackSample.TYPE_REJECTED) {
                continue;
            }
            if (lastAccepted >= 0) {
                TrackSample from = samples.get(lastAccepted);
                long elapsed = Math.max(0, sample.timestampMillis - from.timestampMillis);
                steps[index] = countedHop(from.point, sample.point, elapsed);
            }
            lastAccepted = index;
        }
        return steps;
    }

    /** One hop under the official gate: over {@link #MAX_HOP_METERS} or faster than the pace floor. */
    private static double countedHop(GeoPoint from, GeoPoint to, long elapsedMillis) {
        if (elapsedMillis <= 0) {
            return 0;
        }
        double hop = GeoPoint.distanceMeters(from, to);
        if (hop > MAX_HOP_METERS) {
            return 0;
        }
        return rowPaceMinutesPerKm(hop, elapsedMillis) >= MIN_HOP_PACE_MINUTES_PER_KM ? hop : 0;
    }

    /**
     * `List<MyLocation>` in the entity's field-declaration order. The server has only ever seen
     * that order, and `allLocJson` is the text of exactly this array.
     *
     * `im`, `mp` and `ra` are not written: the official row builder never assigns them, and bare
     * Gson omits a null `String`, so an official row has no such keys (`MyLocation.java:68-92`).
     * `id` is the SQLite autoincrement primary key, so the first row is 1, not 0.
     */
    JSONArray rows(Plan plan, List<RowPoint> points) {
        List<TrackSample> samples = plan.samples;
        JSONArray rows = new JSONArray();
        if (samples.isEmpty()) {
            return rows;
        }
        int last = samples.size() - 1;
        // `type = 7` 的派生：与 core 的 `derived_row_types` / Kotlin `RunReportBuilder` 同一条规则。
        // 一个被接受的行，不是首末行、也不是最后一个被接受的行，而这一跳量出来是 0（步频闸门
        // 判否），就写 7：它推进「上一个有效点」基线，但不计里程。生成器造不出这么快的跳，这条
        // 规则只在别人把改过的样本交给这个行写入器时生效，与 core 的行为一致。
        double[] steps = countedSteps(samples);
        double pathLength = 0;
        for (double step : steps) {
            pathLength += step;
        }
        int lastAcceptedIndex = 0;
        for (int index = 0; index <= last; index++) {
            if (samples.get(index).rowType != TrackSample.TYPE_REJECTED) {
                lastAcceptedIndex = index;
            }
        }
        // `speed` / `avgSpeed` / `bdS` measure from the last **accepted** row, not from the row
        // before: a rejected row adds no distance, and the next accepted row carries the whole
        // stretch at once. `bdD` still reads the immediately previous row, because the bearing is a
        // property of the geometry and the official row builder computes it before the pace branch.
        int lastAccepted = 0;

        for (int index = 0; index <= last; index++) {
            TrackSample sample = samples.get(index);
            TrackSample previous = index == 0 ? null : samples.get(index - 1);
            RowPoint point = points.get(index);
            boolean rejected = sample.rowType == TrackSample.TYPE_REJECTED;
            double hop = previous == null ? 0 : GeoPoint.distanceMeters(previous.point, sample.point);
            double paceHop = index == 0 || rejected
                    ? 0
                    : GeoPoint.distanceMeters(samples.get(lastAccepted).point, sample.point);

            long segmentMillis = previous == null
                    ? 0
                    : Math.max(0, sample.timestampMillis - previous.timestampMillis);
            double segmentPace = paceHop <= 0 ? 0 : rowPaceMinutesPerKm(paceHop, segmentMillis);

            JSONObject row = new JSONObject(true);
            // `bdG`, `count`, `locType` and `radius` are scored by the official `isValidPoint`
            // (`PointFilter`), so they come from the fix the generator produced rather than from a
            // constant: a row the official filter would reject is a row no real recording carries.
            row.put("avgSpeed", paceHop <= 0 ? 0.0 : dexRound2(rowAvgSpeedMetersPerSecond(segmentPace)));
            row.put("bdA", point.altitude);
            row.put("bdD", previous == null ? 0.0f : (float) GeoPoint.bearingDegrees(previous.point, sample.point));
            row.put("bdG", sample.gpsStatus);
            // `bdS` is AMap's `getSpeed()`, the GNSS Doppler speed in m/s. A generated track has no
            // receiver output, so the row carries chord over elapsed time instead: same quantity,
            // derived rather than measured, which is as close as a fabricated track can get.
            row.put("bdS", paceHop <= 0 || segmentMillis <= 0
                    ? 0.0f
                    : (float) (paceHop * 1000.0 / segmentMillis));
            row.put("coorType", COORD_TYPE_GCJ);
            row.put("count", sample.satellites);
            row.put("dtr", 0.0);
            row.put("flag", flagOf(plan));
            row.put("gLat", storedCoordinate(sample.point.latitude, sample.locationType));
            row.put("gLng", storedCoordinate(sample.point.longitude, sample.locationType));
            row.put("gainTime", GAIN_TIME.format(Instant.ofEpochMilli(sample.timestampMillis)));
            row.put("id", index + 1);
            row.put("lat", -1.0);
            row.put("lng", -1.0);
            // 1 = `AMapLocation` GPS fix, 4/5 = the network fallbacks the samples carry on
            // `type = -1` rows. Per fix, from the generator.
            row.put("locType", sample.locationType);
            row.put("locationId", "");
            row.put("queueNum", point.queueNum);
            // `MyLocation.radius` is a `Float` in the client, so this must be written as a float:
            // `(double) 6.4f` would serialise as 6.400000095367432. `-1` is what a fix without an
            // accuracy stores.
            row.put("radius", Double.isNaN(sample.accuracyMeters)
                    ? RADIUS_UNKNOWN
                    : (float) sample.accuracyMeters);
            row.put("speed", paceHop <= 0 ? 0.0 : dexRound2(segmentPace));
            // Screen state, not pause state: 1 = screen on, 2 = screen off, 3 = unlocked. The
            // official belts are monotone 1→2→3 within one run, so the value comes per fix.
            row.put("state", sample.rowState);
            // The receiver's step distance: 0.0 on every row of 22 of the 24 device records, a
            // latched value on the other two (99.94087409973136 / 8.97610263824463).
            row.put("stepDistance", sample.stepDistance);
            row.put("totalDis", point.totalDis);
            row.put("totalTime", point.totalTime);
            int rowType = sample.rowType;
            if (rowType == TrackSample.TYPE_VALID
                    && index != 0
                    && index != last
                    && index != lastAcceptedIndex
                    && pathLength > 0
                    && steps[index] == 0.0) {
                rowType = TrackSample.TYPE_TOO_FAST;
            }
            row.put("type", index == 0 ? 5 : index == last ? 6 : rowType);
            row.put("validDis", point.totalDis);
            row.put("validTime", point.totalTime);
            rows.add(row);
            if (!rejected) {
                lastAccepted = index;
            }
        }
        return rows;
    }

    /**
     * `gLat`/`gLng` 的存储形态：GPS 定点原样存 double，非 GPS 补点（`locType` 4/5）舍到 6 位小数。
     * 真机记录里那些行的坐标是 `22.48265` 这种 6 位小数值，GPS 行是全精度。
     */
    private static double storedCoordinate(double value, int locType) {
        if (locType == TrackGenerator.LOCATION_TYPE_GPS) {
            return value;
        }
        return Math.round(value * 1e6) / 1e6;
    }

    // ---- analysis segments --------------------------------------------------

    /** `AnalysisStateBean.STATE_TYPE_SPEED_FAST`; the pace came out slower than the rule allows. */
    private static final int STATE_SPEED_FAST = 256;

    /** `AnalysisStateBean.STATE_TYPE_STEP_SLOW` (`is131017` reads the same constant). */
    private static final int STATE_STEP_SLOW = 131072;

    /** 只在 `AnalysisStateDB.is512` 出现（`AnalysisStateDB.java:102-104`）；`useMobilityTools` 的公式要它。 */
    private static final int STATE_OTHER_512 = 512;

    /** 只在 `AnalysisStateDB.is65536` 出现（`AnalysisStateDB.java:106-108`）。 */
    private static final int STATE_OTHER_65536 = 65536;

    /** 一次分段结算的产物：`segment_json` 的行 + `speed_json` 每行的 `state`。 */
    static final class SegmentTable {
        final List<JSONObject> rows = new ArrayList<>();
        /**
         * 与 {@code tenSecondWindows(plan)} 同序：0 = 覆盖它的段合格，2 = 段不合格，
         * 1 = 还没有任何段结算过这一行。
         */
        final List<Integer> tenSecondStates = new ArrayList<>();
    }

    /**
     * `segment_json`: one row per analysis segment, in the official `AnalysisStateDB` declaration
     * order and in ascending `id` (`getAnalysisList` orders by `id` with `desc = false`,
     * `AnalysisStateDB.java:47-49`).
     *
     * A segment is the rows sharing one `queueNum`. Its duration and distance are the difference
     * between its last row and the row before its first one; segment 0 uses its own first row as
     * the baseline, which is why its first point is not counted (`OooO00o.java:100-101`). A segment
     * whose duration is zero produces no row and consumes no ten-second windows, exactly like the
     * official `totalTime == 0` early return (`OooO00o.java:106-108`).
     *
     * `avgSpeed` is minutes per kilometre over the ceil2-rounded segment distance, `avgStep` is
     * steps per minute truncated to an int (`OooO00o.java:160-161`). Neither is rounded afterwards:
     * the official row stores the raw `Double`.
     *
     * The same walk also settles the ten-second windows it consumes into
     * {@link SegmentTable#tenSecondStates}: `OooO00o.OooO0o(boolean, List, List)` writes
     * `z ? 0 : 2` onto the speed rows of the segment it just closed (`:133-144`), and the window
     * cursor it uses is the one that feeds `stepsNum` (`:112-126`). Windows no segment has closed
     * keep the creation value (`OooO00o.java:133-135`).
     */
    SegmentTable segmentTable(Plan plan, List<RowPoint> points) {
        SegmentTable table = new SegmentTable();
        List<TenSecond> windows = windowsOf(plan);
        int pending = openTimeInterval(plan) ? TEN_SECOND_STATE_PENDING : 0;
        for (int index = 0; index < windows.size(); index++) {
            table.tenSecondStates.add(pending);
        }
        if (points.isEmpty()) {
            return table;
        }
        int windowCursor = 0;
        int first = 0;
        while (first < points.size()) {
            int queueNum = points.get(first).queueNum;
            int end = first;
            while (end + 1 < points.size() && points.get(end + 1).queueNum == queueNum) {
                end++;
            }
            RowPoint firstRow = points.get(first);
            RowPoint lastRow = points.get(end);
            RowPoint baseline = first == 0 ? firstRow : points.get(first - 1);
            first = end + 1;

            long totalTime = lastRow.totalTime - baseline.totalTime;
            if (totalTime == 0) {
                continue;
            }
            double totalDis = lastRow.totalDis - baseline.totalDis;
            // The segment's steps are the ten-second windows flushed since the previous segment, so
            // the cursor only advances for a segment that produced a row.
            int windowsFrom = windowCursor;
            int stepsNum = 0;
            while (windowCursor < windows.size() && windows.get(windowCursor).endTime <= lastRow.millis) {
                stepsNum += windows.get(windowCursor).stepsNum;
                windowCursor++;
            }
            int avgStep = (int) (((long) stepsNum * 60L) / totalTime);
            double avgSpeed = totalDis > 0
                    ? (1000.0 * totalTime) / (ceil2(totalDis) * 60.0)
                    : 0.0;
            int state = segmentState(plan, totalTime, avgSpeed, avgStep);
            for (int index = windowsFrom; index < windowCursor; index++) {
                table.tenSecondStates.set(index, state == 0 ? 0 : TEN_SECOND_STATE_REJECTED);
            }

            JSONObject row = new JSONObject(true);
            row.put("avgSpeed", avgSpeed);
            row.put("avgStep", avgStep);
            row.put("distance", totalDis);
            row.put("endTime", lastRow.millis);
            row.put("flag", flagOf(plan));
            row.put("id", table.rows.size() + 1);
            row.put("intervalStepModel", plan.intervalStepModel);
            row.put("originAvgStep", avgStep);
            row.put("speedStandard", plan.speedStandard);
            row.put("startTime", baseline.millis);
            row.put("state", state);
            table.rows.add(row);
        }
        applyStepBottomRewrite(plan, table.rows);
        return table;
    }

    /** `SportRecord.isOpenTimeInterval()`（`entity/database/SportRecord.java:263-265`）：`timeInterval >= 10`。 */
    static boolean openTimeInterval(Plan plan) {
        return plan.timeIntervalSeconds >= MIN_ANALYSIS_SEGMENT_SECONDS;
    }

    /**
     * `UploadFormatEntity.setSegmentJson(String, int, boolean)` (`entity/UploadFormatEntity.java:471-496`)
     * 里那段 `useMobilityTools` 计算，与 client 的 `useMobilityToolsOf` 同一口径。
     *
     * 关键点，每一条都影响结果：
     * - `i3 / list.size()` 是 **int ÷ int**（`:487`），先截断再 ×100：4 段里 2 段未达标是
     *   `2/4 = 0` ⇒ **0%**，只有全部未达标才是 100%。
     * - `intervalStepModel == 1` 时只看 `256` / `131072` 两种状态（`:473-483`）；否则任何
     *   非 0 且不是 `512` / `65536` 的段都算未达标（`:484-486`）。
     * - 只有「占比达标」与「开着分段」同时成立才置 1（`:488`）。
     */
    static int useMobilityTools(List<JSONObject> segments, int unqualifiedRate, boolean openTimeInterval) {
        if (segments.isEmpty()) {
            return 0;
        }
        int unqualified = 0;
        for (JSONObject segment : segments) {
            int state = segment.getIntValue("state");
            boolean bad;
            if (segment.getIntValue("intervalStepModel") == 1) {
                if (state == STATE_SPEED_FAST) {
                    bad = true;
                } else if (state == STATE_STEP_SLOW) {
                    // 官方 `getAvgSpeed() < getSpeedStandard() / 60.0f`，右边是 float 除法。
                    bad = segment.getDoubleValue("avgSpeed") < segment.getIntValue("speedStandard") / 60.0f;
                } else {
                    bad = false;
                }
            } else {
                bad = state != 0 && state != STATE_OTHER_512 && state != STATE_OTHER_65536;
            }
            if (bad) {
                unqualified++;
            }
        }
        int percent = (int) ((unqualified / segments.size()) * 100.0f);
        return percent >= unqualifiedRate && openTimeInterval ? 1 : 0;
    }

    /**
     * 正文与签名的 `status`：默认 {@link #LIVE_RUN_STATUS}，`useMobilityTools == 1` 时必为 1。
     *
     * `CreditRunPIml.java:531` 先写默认值，`:552` 再调 `setSegmentJson(...)`；
     * `entity/UploadFormatEntity.java:490-493` 在那边 `if (i2 == 1) { setStatus(1); }`，`i2` 就是
     * 刚算出的 `useMobilityTools`。所以 `== 1` 必定改写成 1，默认值（官方 `o00Oo0oO/o0OoOo0` 不在
     * dump 里）按 0 发。
     */
    static int statusOf(int useMobilityTools) {
        return useMobilityTools == 1 ? 1 : LIVE_RUN_STATUS;
    }

    /**
     * `OooO00o.OooO0oO` state bits (`:162-181`), with the constructor's argument order.
     *
     * The official comparison objects are the pace ceiling `speedTop` and the cadence floor
     * `stepBottom`; `speedBottom` is read into the object but never compared. `stepTop > 0` is only
     * the switch that says "judge cadence at all".
     *
     * The cadence compared against `stepBottom` is the segment's cadence in steps per minute
     * (`i8 = (int) ((stepsNum * 60L) / totalTime)`, `:160`), not the segment's step count: the raw
     * count is thirty times larger over a thirty-second segment, so comparing it would flag every
     * row.
     */
    private static int segmentState(Plan plan, long totalTime, double pace, int avgStep) {
        if (totalTime <= 5) {
            return 0;
        }
        int state = 0;
        if (totalTime <= plan.timeIntervalSeconds / 2) {
            state |= pace >= plan.speedTop * 0.7 ? 0 : STATE_SPEED_FAST;
            state |= plan.stepTop > 0 && avgStep < plan.stepBottom * 0.7 ? STATE_STEP_SLOW : 0;
        } else {
            state |= pace >= plan.speedTop ? 0 : STATE_SPEED_FAST;
            state |= plan.stepTop > 0 && avgStep < plan.stepBottom ? STATE_STEP_SLOW : 0;
        }
        return state;
    }

    /**
     * The rewrite the official client does just before serialising (`RunUploadHelper.java:196-207`):
     * only when the segment interval is open, the cadence floor is set and at least one row has a
     * positive cadence, every row's `originAvgStep` becomes its current `avgStep`, and a row with
     * no cadence is replaced by the floor with its state cleared.
     */
    private static void applyStepBottomRewrite(Plan plan, List<JSONObject> rows) {
        boolean anyPositive = rows.stream().anyMatch(row -> row.getIntValue("avgStep") > 0);
        if (plan.timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS || plan.stepBottom <= 0 || !anyPositive) {
            return;
        }
        for (JSONObject row : rows) {
            int avgStep = row.getIntValue("avgStep");
            row.put("originAvgStep", avgStep);
            if (avgStep <= 0) {
                row.put("avgStep", plan.stepBottom);
                row.put("state", 0);
            }
        }
    }

    // ---- laps ---------------------------------------------------------------

    /** `OooOOO0.java:697`: a lap closes the moment the counted distance leaves this much behind. */
    private static final double LAP_METERS = 1000.0;

    /**
     * `laps_json`: the official `laps_data` rows, one per completed kilometre plus one closing row
     * (`OooOOO0.java:288-340, 697-730`). Every numeric value is raw, including the lap distance of
     * a partial lap, and the closing row is written even when nothing is left, which is how a run
     * that ends exactly on a kilometre leaves a row of zeros.
     *
     * `endAltRel` is relative to the run's first altitude, the `OooOo.OooOo00()` the official code
     * subtracts, and `elevationGain` is the raw positive altitude delta accumulated inside the lap,
     * which is not the same number as the body's `totalAscent`.
     */
    List<JSONObject> lapRows(Plan plan) {
        List<JSONObject> rows = new ArrayList<>();
        List<RowPoint> points = rowPoints(plan);
        if (points.isEmpty()) {
            return rows;
        }
        List<TenSecond> windows = windowsOf(plan);
        int[] cumulativeSteps = cumulativeSteps(points, windows);
        double startAltitude = points.get(0).altitude;
        double lapStartDis = 0.0;
        long lapStartSec = 0L;
        int lapStartStep = 0;
        double lapAscent = 0.0;
        double previousAltitude = 0.0;
        int lapIndex = 1;

        for (int i = 0; i < points.size(); i++) {
            RowPoint point = points.get(i);
            if (point.altitude > 0 && previousAltitude > 0) {
                double climb = point.altitude - previousAltitude;
                if (climb > 0) {
                    lapAscent += climb;
                }
            }
            previousAltitude = point.altitude;
            // 末点不在这里开满圈：满圈判定跳过最后一行，最后一行永远归收尾圈。
            if (point.totalDis - lapStartDis >= LAP_METERS && i + 1 < points.size()) {
                rows.add(lapRow(plan, rows.size() + 1, lapIndex, true, LAP_METERS,
                        point.totalTime - lapStartSec, point.totalTime,
                        cumulativeSteps[i] - lapStartStep, point, lapAscent, startAltitude));
                lapStartDis += LAP_METERS;
                lapStartSec = point.totalTime;
                lapStartStep = cumulativeSteps[i];
                lapIndex++;
                lapAscent = 0.0;
            }
        }

        RowPoint lastPoint = points.get(points.size() - 1);
        // 收尾只写一行，且**永远是残圈**（`isFullLap = false`）：真机记录的最后一行都带完整统计
        // （1348067741 是 168.5 m / 172 s / 355 步 / 配速 17.01），哪怕剩余正好 1000 m。
        double remaining = lastPoint.totalDis - lapStartDis;
        rows.add(lapRow(plan, rows.size() + 1, lapIndex, false, remaining,
                lastPoint.totalTime - lapStartSec, lastPoint.totalTime,
                cumulativeSteps[points.size() - 1] - lapStartStep, lastPoint, lapAscent, startAltitude));
        return rows;
    }

    /** Pedometer total at each point: the sum of the ten-second windows that have closed by then. */
    private static int[] cumulativeSteps(List<RowPoint> points, List<TenSecond> windows) {
        int[] cumulative = new int[points.size()];
        int cursor = 0;
        int sum = 0;
        for (int i = 0; i < points.size(); i++) {
            while (cursor < windows.size() && windows.get(cursor).endTime <= points.get(i).millis) {
                sum += windows.get(cursor).stepsNum;
                cursor++;
            }
            cumulative[i] = sum;
        }
        return cumulative;
    }

    /** One `LapsBean` row in the entity's field order, with the two pace formulas kept apart. */
    private static JSONObject lapRow(
            Plan plan,
            int id,
            int lapIndex,
            boolean fullLap,
            double distance,
            long duration,
            long cumulativeDuration,
            int step,
            RowPoint endPoint,
            double elevationGain,
            double startAltitude) {
        double avgCadence = 0.0;
        double avgPace = 0.0;
        double avgStride = 0.0;
        if (duration > 0) {
            avgCadence = step * 60.0 / duration;
            if (fullLap) {
                // A full lap is 1 km, so its pace is just its duration in minutes.
                avgPace = duration / 60.0;
            } else if (distance > 0) {
                avgPace = duration * 1000.0 / (distance * 60.0);
            }
        }
        if (step > 0) {
            avgStride = fullLap ? 100000.0 / step : distance * 100.0 / step;
        }
        JSONObject row = new JSONObject(true);
        row.put("avgCadence", avgCadence);
        row.put("avgPace", avgPace);
        row.put("avgStride", avgStride);
        row.put("cumulativeDuration", cumulativeDuration);
        row.put("distance", distance);
        row.put("duration", duration);
        row.put("elevationGain", elevationGain);
        row.put("endAltAbs", endPoint.altitude);
        row.put("endAltRel", endPoint.altitude - startAltitude);
        row.put("flag", flagOf(plan));
        row.put("id", id);
        row.put("isFullLap", fullLap);
        row.put("lapIndex", lapIndex);
        row.put("step", step);
        return row;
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
    /**
     * The windows the packet is built from: the recorded ones when the caller supplied them, the
     * fabricated ones otherwise. Every table reads this, so `calorie`, `totalSteps`, the two
     * series and the analysis segments cannot disagree about which windows exist.
     */
    static List<TenSecond> windowsOf(Plan plan) {
        if (plan.windows != null) {
            return plan.windows;
        }
        return tenSecondWindows(plan);
    }

    /** The `flag` column: `SportRecord.timestamp` when the caller has it. */
    static long flagOf(Plan plan) {
        return plan.flagMillis != null ? plan.flagMillis : plan.startMillis;
    }

    /** The salt both signatures append (`RequestSigner.NATIVE_SALT`), exposed for the core call. */
    public String salt5() {
        return salt5;
    }

    /**
     * The ten-second windows this plan builds from, as the core's `input.windows` array.
     *
     * The core takes the windows as input because only the client has a pedometer; `gen-run --core`
     * therefore hands it the same windows the Java path used, and the two packets differ only if the
     * two builders do.
     */
    public JSONArray windowsJson(Plan plan) {
        JSONArray windows = new JSONArray();
        for (TenSecond window : windowsOf(plan)) {
            JSONObject row = new JSONObject(true);
            row.put("distance", window.distance);
            row.put("stepsNum", window.stepsNum);
            row.put("beginTime", window.beginTime);
            row.put("endTime", window.endTime);
            windows.add(row);
        }
        return windows;
    }

    static List<TenSecond> tenSecondWindows(Plan plan) {
        List<TenSecond> windows = new ArrayList<>();
        if (plan.samples.isEmpty()) {
            return windows;
        }
        int windows10s = (int) (plan.durationSeconds / 10);
        int slowWindows = 0;
        for (int i = 0; i < windows10s; i++) {
            long from = plan.samples.get(0).timestampMillis + i * 10_000L;
            long to = from + 10_000L;
            double distance = distanceBetween(plan.samples, from, to);
            TenSecond window = new TenSecond();
            window.distance = distance;
            window.stepsNum = Math.min(MAX_WINDOW_STEPS,
                    (int) Math.round(distance / strideMeters(plan.startMillis, i)));
            // 走/停的一段：真机 198 个 30 秒段里有 6 段低于步频下限（`state` 带 131072、段内
            // `speed_json` 行 `state` 为 2）。抽连续三个窗口压到 4..8 步，段平均就落到下限下面；
            // 距离列不动，步数在这里本来就是独立的一列（步频器数与 GPS 距离只是近似对应）。
            if (slowWindows == 0 && slowRoll(plan.startMillis, i) < SLOW_STRETCH_CHANCE) {
                slowWindows = SLOW_STRETCH_WINDOWS;
            }
            if (slowWindows > 0) {
                slowWindows--;
                window.stepsNum = SLOW_WINDOW_STEPS_MIN
                        + (int) (slowRoll(plan.startMillis, i + 7) * (SLOW_WINDOW_STEPS_MAX
                                - SLOW_WINDOW_STEPS_MIN + 1));
            }
            window.beginTime = from;
            window.endTime = to;
            window.id = i + 1;
            windows.add(window);
        }
        return windows;
    }

    /**
     * Stride length for one ten-second window, uniform within ±`STRIDE_WOBBLE` of the nominal and
     * deterministic in the run's start time and the window index.
     */
    /** 每一步的确定性抽样，用来在窗口序列上抽走/停段，不引入 `Random` 的状态。 */
    static double slowRoll(long startMillis, int window) {
        long h = startMillis * 0xD6E8FEB86659FD93L + (long) window * 0x94D049BB133111EBL;
        return unitInterval(h);
    }

    static double strideMeters(long startMillis, int window) {
        long h = startMillis * 0x9E3779B97F4A7C15L + (long) window * 0xBF58476D1CE4E5B9L;
        double unit = unitInterval(h);
        return STRIDE_METERS * (1.0 + STRIDE_WOBBLE * (unit * 2 - 1));
    }

    /** SplitMix64 的输出映射到 [0, 1)。同一个哈希也用在 {@link #strideMeters} 上。 */
    private static double unitInterval(long h) {
        long mixed = h;
        mixed ^= mixed >>> 30;
        mixed *= 0xBF58476D1CE4E5B9L;
        mixed ^= mixed >>> 27;
        mixed *= 0x94D049BB133111EBL;
        mixed ^= mixed >>> 31;
        return (mixed >>> 11) * 0x1.0p-53;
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
        container.put("freedomShowFence", plan.freedomElectronicFence);
        container.put("geoFencesJson", plan.geoFencesJson);
        container.put("runAreaId", plan.runAreaId);
        container.put("useZip", false);
        return container.toJSONString();
    }

    /** 6 位小数：真机 `fivePointJson` 的坐标形态（`22.48265`）。 */
    private static double round6(double value) {
        return Math.round(value * 1e6) / 1e6;
    }

    private String fivePointsJson(Plan plan) {
        // `joinToString(", ")` in the client: the separator is a comma *and* a space, and
        // `isPass` is the boolean itself (`isFixed` is written as 1/0).
        List<String> points = new ArrayList<>();
        for (FivePoint point : plan.fivePoints) {
            GeoPoint bd09 = GeoPoint.gcj02ToBd09(point.gcj02);
            // 键序是**字典序**（真机 `fivePointJson` 行从 `flag` 起头），四个坐标舍到 6 位小数。
            JSONObject obj = new JSONObject(true);
            obj.put("flag", flagOf(plan));
            obj.put("glat", round6(point.gcj02.latitude));
            obj.put("glon", round6(point.gcj02.longitude));
            obj.put("id", point.id);
            obj.put("isFixed", point.fixed ? 1 : 0);
            obj.put("isPass", point.passed);
            obj.put("lat", round6(bd09.latitude));
            obj.put("lon", round6(bd09.longitude));
            obj.put("pointName", point.name);
            obj.put("position", point.position);
            obj.put("state", 0);
            points.add(obj.toJSONString());
        }
        return "[" + String.join(", ", points) + "]";
    }

    // ---- signed entity -------------------------------------------------------

    /**
     * 上传的 `address`：逆地理结果原样发，没有就是空串。官方的 `getAddress()` 是 `null` 时同样写
     * 空串（`RunUploadHelper.java:277-281`），所以两条分支在服务端看来是同一个值。
     */
    private static String addressOf(Plan plan) {
        return plan.address == null ? "" : plan.address;
    }

    /** The 31 non-null fields of `UploadSignEntity`, stringified in declaration order. */
    JSONObject signFields(Plan plan, Report report, int avgStepFreq, int ascent, int avgPower, int useMobilityTools) {
        JSONObject fields = new JSONObject(true);
        fields.put("address", addressOf(plan));
        fields.put("avgPower", Integer.toString(avgPower));
        fields.put("avgStepFreq", Integer.toString(avgStepFreq));
        fields.put("calorie", Integer.toString(report.calorie));
        fields.put("complete", Boolean.toString(plan.complete));
        fields.put("errorCode", Integer.toString(plan.errorCode));
        fields.put("faceCheck", "0");
        fields.put("geeToken", plan.geeToken);
        fields.put("getPrize", "false");
        fields.put("goalId", Integer.toString(plan.goalId));
        fields.put("policy", Integer.toString(plan.policy));
        fields.put("selDistance", Integer.toString(plan.selDistance));
        fields.put("selRunTime", Integer.toString(plan.selRunTime));
        fields.put("selectedUnid", Integer.toString(plan.unid));
        fields.put("speed", Long.toString(report.speedStored));
        fields.put("sportType", Integer.toString(plan.sportType));
        fields.put("startTime", Long.toString(plan.startMillis));
        fields.put("status", Integer.toString(statusOf(useMobilityTools)));
        fields.put("stopTime", Long.toString(plan.stopMillis));
        fields.put("themeId", Integer.toString(plan.themeId));
        fields.put("totalAscent", Integer.toString(ascent));
        fields.put("totalDis", Integer.toString(report.distance));
        fields.put("totalSteps", Integer.toString(report.steps));
        fields.put("totalTime", Long.toString(report.duration));
        fields.put("uid", Integer.toString(plan.uid));
        fields.put("unCompleteReason", Integer.toString(plan.unCompleteReason));
        fields.put("unauthorized", Integer.toString(plan.unauthorized));
        fields.put("useMobilityTools", Integer.toString(useMobilityTools));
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

    JSONObject body(Plan plan, Report report, int avgStepFreq, int ascent, int avgPower, int useMobilityTools) {
        JSONObject body = new JSONObject(true);
        body.put("address", addressOf(plan));
        body.put("allLocJson", "");
        body.put("avgPower", avgPower);
        body.put("avgStepFreq", avgStepFreq);
        body.put("calorie", report.calorie);
        body.put("complete", plan.complete);
        body.put("errorCode", plan.errorCode);
        body.put("faceCheck", 0);
        body.put("fivePointJson", fivePointContainer(plan));
        body.put("geeToken", plan.geeToken);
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
        body.put("status", statusOf(useMobilityTools));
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
        body.put("useMobilityTools", useMobilityTools);
        body.put("uuid", plan.uuid);
        body.put("validDis", report.distance);
        body.put("validTime", report.duration);
        return body;
    }

    /**
     * `speed_json` 的行。`state` 是分段结算的结果，不是常量：`OooO00o.java:138-141` 把刚关掉那段
     * 的配速行写成 `z ? 0 : 2`（`z` = 段 `state == 0`），没被任何段结算到的尾行保留建行时的值。
     */
    JSONArray speedPerTenSec(Plan plan, List<Integer> states) {
        List<RowPoint> points = rowPoints(plan);
        List<TenSecond> windows = windowsOf(plan);
        JSONArray rows = new JSONArray();
        for (int index = 0; index < windows.size(); index++) {
            TenSecond window = windows.get(index);
            // 键序是字典序（真机 `speed_json` 行从 `beginTime` 起头）；行号从 1 起连续。
            JSONObject row = new JSONObject(true);
            row.put("beginTime", window.beginTime);
            row.put("distance", window.distance);
            row.put("endTime", window.endTime);
            row.put("flag", flagOf(plan));
            row.put("id", window.id > 0 ? window.id : index + 1);
            row.put("queueNum", queueNumAt(points, window.endTime, plan.timeIntervalSeconds));
            row.put("state", states.get(index));
            rows.add(row);
        }
        return rows;
    }

    /**
     * `step_freq_json` 的行。`state` 恒 0：`StepsPerTenSec` 构造器把它硬编码成 0
     * （`entity/database/StepsPerTenSec.java:127-137`），结算时 `OooO00o.java:133-137` 又把整表
     * 刷成 0（那个入参的查询只带 `flag`，没有 state 条件）。所以合格与否**不写在这一列**，
     * `totalSteps` 也因此包含全部步骤行（`BaseDueRunPImpl.java:1228-1236`）。
     */
    /** 真机 `step_freq_json` 三值列的常量：616 行逐行都是 `0 / 0 / 1000`。 */
    static final float STEP_DIFF_AVG = 0f;
    static final float STEP_DIFF_MAX = 0f;
    static final float STEP_DIFF_MIN = 1000f;

    JSONArray stepsPerTenSec(Plan plan) {
        List<RowPoint> points = rowPoints(plan);
        JSONArray rows = new JSONArray();
        List<TenSecond> windows = windowsOf(plan);
        for (int index = 0; index < windows.size(); index++) {
            TenSecond window = windows.get(index);
            // 键序是字典序（真机 `step_freq_json` 行从 `avgDiff` 起头）；三值列是常量
            // `0 / 0 / 1000`（真机 616 行逐行如此），行号从 1 起连续。
            JSONObject row = new JSONObject(true);
            row.put("avgDiff", STEP_DIFF_AVG);
            row.put("beginTime", window.beginTime);
            row.put("endTime", window.endTime);
            row.put("flag", flagOf(plan));
            row.put("id", window.id > 0 ? window.id : index + 1);
            row.put("maxDiff", STEP_DIFF_MAX);
            row.put("minDiff", STEP_DIFF_MIN);
            row.put("queueNum", queueNumAt(points, window.endTime, plan.timeIntervalSeconds));
            row.put("state", 0);
            row.put("stepsNum", window.stepsNum);
            rows.add(row);
        }
        return rows;
    }

    // ---- OBS envelope --------------------------------------------------------

    /** The 11-key JSON the `PUT` body carries; every value is gzip+Base64 of its plaintext. */
    /** `rrid` 列的明文：服务端尚未回填记录号时是单个字符 `0`（真机三条样本一致）。 */
    static final String RRID_UNSET = "0";

    String envelope(Plan plan, String rrid, String locJson, String fixedPointJson, SegmentTable table) {
        List<JSONObject> segments = table.rows;
        List<JSONObject> laps = lapRows(plan);
        JSONObject envelope = new JSONObject(true);
        // 顶层键序照真机记录：`uid, run_data, step_freq_json, speed_json, runFaceCheck, laps_json,
        // uuid, rrid, segment_json, fixed_point_json`。客户端没填的列**直接缺键**，不写空串：
        // 三条真机记录分别是 11 / 10 / 9 个键，缺的就是没有内容的列（`extension_json` 我们从不填）。
        envelope.put("uid", gzipBase64(Integer.toString(plan.uid)));
        envelope.put("run_data", gzipBase64(locJson));
        envelope.put("step_freq_json", gzipBase64(stepsPerTenSec(plan).toJSONString()));
        envelope.put("speed_json", gzipBase64(speedPerTenSec(plan, table.tenSecondStates).toJSONString()));
        envelope.put("runFaceCheck", gzipBase64(""));
        if (!laps.isEmpty()) {
            envelope.put("laps_json", gzipBase64(arrayOf(laps).toJSONString()));
        }
        envelope.put("uuid", gzipBase64(plan.uuid));
        // `rrid` 这一列的明文是一个字符 `0`：真机三条样本都是这样，服务端还没回填记录号。
        envelope.put("rrid", gzipBase64(RRID_UNSET));
        // `segment_json` 总是有：真机三条记录都带这个键，空表时官方写空字符串，不是缺键。
        envelope.put("segment_json",
                gzipBase64(segments.isEmpty() ? "" : arrayOf(segments).toJSONString()));
        envelope.put("fixed_point_json", gzipBase64(fixedPointJson));
        return envelope.toJSONString();
    }

    /** fastjson's `JSONArray` only has a `List<Object>` constructor, so row lists are copied in. */
    private static JSONArray arrayOf(List<JSONObject> rows) {
        JSONArray array = new JSONArray();
        for (JSONObject row : rows) {
            array.add(row);
        }
        return array;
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
        double metres = ceil2(distanceMeters);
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
    /** `MAX_HOP_METERS`: a hop longer than this counts nothing toward `totalDis`. */
    private static final double MAX_HOP_METERS = 150.0;

    /** `MIN_HOP_PACE_MINUTES_PER_KM`: a hop faster than this is not a run and counts nothing. */
    private static final double MIN_HOP_PACE_MINUTES_PER_KM = 2.0;

    static double rowPaceMinutesPerKm(double distanceMeters, long durationMillis) {
        if (distanceMeters <= 0 || durationMillis <= 0) {
            return 0;
        }
        double metres = ceil2(distanceMeters);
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

    /** `AppExtendKt.OooO0o0`: distance rounded **up** to two decimals, the segment pace divisor. */
    static double ceil2(double value) {
        return Math.ceil(value * 100.0) / 100.0;
    }

    static double round2(double value) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        return new BigDecimal(Double.toString(value)).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /** `RunRuleModel.timeInterval_minValue`; below it the official client never advances the number. */
    private static final int MIN_ANALYSIS_SEGMENT_SECONDS = 10;

    /**
     * The segment number a ten-second row carries: the live counter at the moment the row is
     * written, `OooOOO.java:669`'s last argument `this.Oooo0O0`. The counter only moves after a
     * location row has been written (`:443-444`), so a ten-second row that lands after the crossing
     * row already reads the incremented number. That is where it differs from
     * `floor(runningSeconds / interval)`, and it is why the two arrays can sit one row off the
     * `run_data` rows at each crossing.
     *
     * The value is read back off the rows rather than re-derived: the counter after row `i` is
     * exactly the number row `i + 1` was written with, so the value at `wallMillis` is the number of
     * the first row after it. With no row after it (the window closed after the last fix) the last
     * row's own number decides, plus one when that row itself crossed: running seconds against the
     * anchor of the last crossing, the same test `SegmentClock` applies.
     */
    static int queueNumAt(List<RowPoint> points, long wallMillis, int timeIntervalSeconds) {
        // `timeInterval` below ten seconds switches analysis segmentation off entirely
        // (`RunRuleModel.timeInterval_minValue = 10`), so the number stays zero whatever the rows say.
        if (timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS || points.isEmpty()) {
            return 0;
        }
        for (RowPoint point : points) {
            if (point.millis > wallMillis) {
                return point.queueNum;
            }
        }
        long anchor = 0;
        for (int i = 0; i + 1 < points.size(); i++) {
            if (points.get(i + 1).queueNum != points.get(i).queueNum) {
                anchor = points.get(i).totalTime;
            }
        }
        RowPoint last = points.get(points.size() - 1);
        return last.queueNum + (last.totalTime - anchor >= timeIntervalSeconds ? 1 : 0);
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
     * The official live `calorie`: the loop runs while the running second counter is at least the
     * next multiple of ten, so the slice count is exactly `floor(duration / 10)` and the partial
     * tail never contributes (`BaseRunPImpl.java:2278-2298`). Each slice carries the cumulative
     * running time and the cumulative distance of its own ten-second row, not the slice's pace, and
     * the sum is truncated once at the end. The client does the same over `speedPerTenSec`
     * (`RunReportBuilder.caloriesByTenSecondSegments`), so both sides need the windows, not the
     * rows.
     */
    static int calorie(Plan plan, double profileWeightKg, boolean male) {
        List<TenSecond> windows = windowsOf(plan);
        long slices = plan.durationSeconds / 10;
        if (slices > 0 && windows.isEmpty()) {
            return 0;
        }
        double weight = weightOf(profileWeightKg, male);
        double totalKcal = 0;
        double cumulativeDis = 0;
        for (long slice = 1; slice <= slices; slice++) {
            // Slice n is fed the distance of window n; a slice with no row keeps the last
            // cumulative value, which is what the client's loop does.
            if (slice - 1 < windows.size()) {
                cumulativeDis += windows.get((int) (slice - 1)).distance;
            }
            totalKcal += kilocaloriesForSegment(slice * 10, cumulativeDis, 10, weight);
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
