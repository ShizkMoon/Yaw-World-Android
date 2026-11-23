package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The upload packet of `api/v70260/runnings/save/record`, rebuilt from the business dex.
 *
 * Every expectation below comes from somewhere other than this class's own arithmetic:
 *
 * - the 11 envelope keys and their order are the `JSONObject.put` sequence in `core/o0Oo0oo.java`;
 * - the 30 `MyLocation` keys and their order are the field declaration order in
 *   `entity/database/MyLocation.java` (Gson uses it as-is);
 * - the 31 signed keys are the field list of `entity/UploadSignEntity.java`;
 * - the numeric vector is the live record captured on 2026-10-30 (`totalDis` 6168 m,
 *   `totalTime` 2609 s, 5087 steps, `speed` 7.05 min/km on the read-side detail): its derived
 *   `avgStepFreq` 117, stored `speed` 7050 and `avgPower` 174 were computed with `python3`, not by
 *   this code.
 * - each row's `speed` is the segment's pace as **minutes per kilometre** and `avgSpeed` the same
 *   segment converted to **m/s** by `50 / (3 * pace)`: `core/sport/OooOOO.java:500-517` takes both
 *   from one `Oooo0oo` result and `Utils.OooOO0` rounds each to two decimals. The `<=0 || >10000`
 *   guard inside `Oooo0oo` is on the min/km scale. The start row (type 5) has no predecessor, so
 *   both are 0.0 and every cumulative total is its zero default.
 */
class RunReportBuilderTest {
    /** Three fixes a minute apart along the meridian, roughly the shape of a real walk. */
    private val samples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
        TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
        TrackSample(GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
    )

    /**
     * A walking-pace fixture for the row-level pace assertions. `samples` covers ~50 m in 60 s,
     * which is ~19.98 min/km — inside the dex's guard. This one covers ~100 m per 60 s, which is
     * ~9.99 min/km. Three points so the middle and last rows each have a predecessor.
     */
    private val slowSamples = listOf(
        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
        TrackSample(GeoPoint(30.500_9, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
        TrackSample(GeoPoint(30.501_8, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
    )

    private fun input(
        distanceMeters: Double = 6_168.0,
        durationMillis: Long = 2_609_000L,
        /** 覆盖 `stopMillis`（只给 10 秒行用例用，让行数与时长对得上）。 */
        stopMillis: Long? = null,
        /**
         * The paused-excluded run clock handed to the builder; defaults to the same span as
         * [durationMillis] so an un-paused fixture needs no extra argument.
         *
         * Pass `null` explicitly to exercise the wall-clock fallback.
         */
        runDurationMillis: Long? = durationMillis,
        totalSteps: Int = 5_087,
        samples: List<TrackSample> = this.samples,
        selRunTime: Int = 0,
        complete: Boolean = true,
        unCompleteReason: Int = 0,
        weightKg: Double = 0.0,
        /** The captured record is a male account, so the dex's 67 kg fallback applies. */
        male: Boolean = true,
        stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
        speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
        /** `SportRecord.unauthorized`（`OooOo.java:448`），0/1；默认 0 = 权限齐全。 */
        unauthorized: Int = 0,
        /** `SportRecord.address`：逆地理现算，官方失败态是空串。 */
        address: String = "",
    ) = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = 1_761_792_000_000L,
        stopMillis = stopMillis ?: (1_761_792_000_000L + durationMillis),
        runDurationMillis = runDurationMillis,
        samples = samples,
        distanceMeters = distanceMeters,
        totalSteps = totalSteps,
        fivePoints = listOf(
            RunFivePoint(
                id = 11,
                name = "起点",
                gcj02 = GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
                isFixed = true,
                passed = true,
                position = 0,
            ),
        ),
        geoFencesJson = "",
        runAreaId = -1,
        freedomElectronicFence = false,
        selDistance = 1_500,
        policy = 1,
        selRunTime = selRunTime,
        complete = complete,
        unCompleteReason = unCompleteReason,
        roomId = 0,
        themeId = -1,
        weightKg = weightKg,
        male = male,
        stepsPerTenSec = stepsPerTenSec,
        speedPerTenSec = speedPerTenSec,
        unauthorized = unauthorized,
        address = address,
    )

    // ---- envelope ---------------------------------------------------------

    @Test
    fun envelopeCarriesTheDeviceKeysInTheDeviceOrder() {
        val envelope = RunReportBuilder.buildEnvelope(input(), rrid = "0")

        // 真机三条记录分别是 11 / 10 / 9 个键：`extension_json` 从不填，没有圈的记录连
        // `laps_json` 都没有。这里是有圈的一次跑步，正好 10 个键。
        assertEquals(
            listOf(
                "uid", "run_data", "step_freq_json", "speed_json", "runFaceCheck",
                "laps_json", "uuid", "rrid", "segment_json", "fixed_point_json",
            ),
            JsonParser.parseString(envelope).asJsonObject.keySet().toList(),
        )
    }

    @Test
    fun everyEnvelopeValueIsGzipThenBase64AndDecodesBackToItsPlaintext() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject

        // rrid/uid/uuid are the identity strings themselves, not JSON.
        assertEquals("0", envelope.plain("rrid"))
        assertEquals("123456", envelope.plain("uid"))
        assertEquals("0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f", envelope.plain("uuid"))

        // The two per-10-second series have **no** length gate in `core/o0Oo0oo.java:109-114`
        // (`entity.OooOO0O().getBytes()` / `entity.OooOO0().getBytes()`), so an empty list really
        // is the text `[]` → `gzip("[]")`, exactly what the official client sends for a run shorter
        // than 10 s.
        for (key in listOf("step_freq_json", "speed_json")) {
            assertEquals(key, "[]", envelope.plain(key))
        }
        // `laps_json` is different: `core/o0Oo0oo.java:157-170` gates it on
        // `str == null || str.length() == 0` and falls back to `"".getBytes()`, so the official
        // client never produces `gzip("[]")` for a lap-less record — not even when
        // `CreditRunPIml.java:203` has already turned the empty list into `"[]"`.
        // 圈表相反：官方收尾时**必写**一行（`OooOo0()`，`OooOOO0.java:288-340`），有轨就有圈，
        // `""` 只可能出现在没有 GPS 行的记录上。键名与顺序 = `LapsBean` 的 14 个字段。
        val laps = JsonParser.parseString(envelope.plain("laps_json")).asJsonArray
        assertTrue("有轨就有圈，至少一行", laps.size() >= 1)
        assertEquals("2 km 只有一圈满圈，第二个整公里归收尾圈", 2, laps.size())
        // 收尾只写**一行**（`OooOo0()`）：这场最后一个点已经越过两公里，剩下 4 168 m ��写成一条
        // 满圈（`distance` 1000、`isFullLap` true），零头随这一行丢掉，不再补残圈。
        for (index in 0 until laps.size() - 1) {
            val lap = laps.get(index).asJsonObject
            assertTrue("圈 $index 是满圈", lap.get("isFullLap").asBoolean)
            assertEquals(1_000.0, lap.get("distance").asDouble, 0.0)
        }
        // 收尾行永远是残圈，带真实统计（真机 1348067741：168.5 m / 172 s / 355 步 / 配速 17.01）。
        val closing = laps.get(laps.size() - 1).asJsonObject
        assertTrue("收尾圈不是满圈", !closing.get("isFullLap").asBoolean)
        assertTrue("收尾圈有真距离", closing.get("distance").asDouble > 0.0)
        assertEquals(
            listOf(
                "avgCadence", "avgPace", "avgStride", "cumulativeDuration", "distance", "duration",
                "elevationGain", "endAltAbs", "endAltRel", "flag", "id", "isFullLap", "lapIndex",
                "step",
            ),
            laps.get(0).asJsonObject.keySet().toList(),
        )
        // No photos and no face check → the helper returns "" for both.
        assertEquals("", envelope.plain("runFaceCheck"))
        // `extension_json` 客户端从不填，所以整个键不出现（真机 10 / 9 键那两条就没有它）。
        assertTrue("extension_json 不应出现", !envelope.has("extension_json"))
        // 分段同理：一段一行，来源是 run_data 的 `queueNum` 分组，与 10 秒行有没有落盘无关。
        val segments = JsonParser.parseString(envelope.plain("segment_json")).asJsonArray
        assertEquals(1, segments.size())
    }

    // ---- 10 秒行（step_freq_json / speed_json）-----------------------------

    private val tenSecFlag = 1_761_792_000_000L

    /** 三行 10 秒数据；步数与距离都是窗口**增量**，不是累计值。 */
    private val stepRows = listOf(
        StepsPerTenSec(stepsNum = 18, beginTime = tenSecFlag, endTime = tenSecFlag + 10_000, flag = tenSecFlag),
        StepsPerTenSec(stepsNum = 21, beginTime = tenSecFlag + 10_000, endTime = tenSecFlag + 20_000, flag = tenSecFlag),
        StepsPerTenSec(stepsNum = 51, beginTime = tenSecFlag + 20_000, endTime = tenSecFlag + 30_000, flag = tenSecFlag),
    )

    private val speedRows = listOf(
        SpeedPerTenSec(distance = 23.5, beginTime = tenSecFlag, endTime = tenSecFlag + 10_000, flag = tenSecFlag),
        SpeedPerTenSec(distance = 26.0, beginTime = tenSecFlag + 10_000, endTime = tenSecFlag + 20_000, flag = tenSecFlag),
        SpeedPerTenSec(distance = 29.25, beginTime = tenSecFlag + 20_000, endTime = tenSecFlag + 30_000, flag = tenSecFlag),
    )

    /**
     * 两个信封值都是 `Gson.toJson(List<…>)` 的明文，再由 `core/o0Oo0oo.java:22-70` 的
     * `OooO00o(byte[])` gzip+Base64（调用点 `:111` / `:114`）。键集合必须与 dex 的 `StepsPerTenSec` / `SpeedPerTenSec`
     * 字段名逐一相同（键序不参与签名，服务端按名取值，这里断言的是本类稳定的序列化顺序）；
     * 实体全是原始类型，`new Gson()` 会让每个键都出现。
     */
    @Test
    fun theTenSecondRowsAreSerialisedIntoTheEnvelope() {
        val envelope = JsonParser.parseString(
            RunReportBuilder.buildEnvelope(
                input(stepsPerTenSec = stepRows, speedPerTenSec = speedRows),
                rrid = "0",
            ),
        ).asJsonObject

        val stepsJson = envelope.plain("step_freq_json")
        val steps = JsonParser.parseString(stepsJson).asJsonArray
        assertEquals(stepRows.size, steps.size())
        assertEquals(
            // 字典序：真机 `step_freq_json` 的行从 `avgDiff` 起头。
            listOf(
                "avgDiff", "beginTime", "endTime", "flag", "id",
                "maxDiff", "minDiff", "queueNum", "state", "stepsNum",
            ),
            steps.get(0).asJsonObject.keySet().toList(),
        )

        val speedsJson = envelope.plain("speed_json")
        val speeds = JsonParser.parseString(speedsJson).asJsonArray
        assertEquals(speedRows.size, speeds.size())
        assertEquals(
            listOf("beginTime", "distance", "endTime", "flag", "id", "queueNum", "state"),
            speeds.get(0).asJsonObject.keySet().toList(),
        )

        // 解码回来必须与原列表一一相等，包括 maxDiff/minDiff/avgDiff 这些默认值。
        val stepType = object : TypeToken<List<StepsPerTenSec>>() {}.type
        val speedType = object : TypeToken<List<SpeedPerTenSec>>() {}.type
        // 行号由信封补成 1..n（真机记录的行号从 1 起连续），其余字段原样。
        assertEquals(
            stepRows.mapIndexed { index, row -> row.copy(id = index + 1) },
            Gson().fromJson<List<StepsPerTenSec>>(stepsJson, stepType),
        )
        assertEquals(
            speedRows.mapIndexed { index, row -> row.copy(id = index + 1) },
            Gson().fromJson<List<SpeedPerTenSec>>(speedsJson, speedType),
        )
    }

    /** 不足 10 秒的跑步没有行，官方同样发空数组——不是「没实现」。 */
    @Test
    fun anEmptyTenSecondSeriesStillSerialisesAsAnEmptyArray() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject

        assertEquals("[]", envelope.plain("step_freq_json"))
        assertEquals("[]", envelope.plain("speed_json"))
    }

    /**
     * `totalSteps` 与 `avgStepFreq` **同源**：都是 10 秒行里 `state == 0` 的 `stepsNum` 之和
     * （`BaseRunPImpl.java:1444-1489`：同一个 `stepsNum` 先 `setTotalSteps`、再算
     * `setAvgStepFreq`），不是 `SportRecord.totalSteps`。这里让两者明显不同：行累加 90 步 /
     * 90 s → `totalSteps` 90、`avgStepFreq` 60/min；若误用 totalSteps 5000 会得到 5000 / 3333。
     * 正文和签名两个地方都必须跟着变成 90。
     */
    @Test
    fun totalStepsAndAvgStepFreqBothComeFromTheTenSecondRows() {
        val report = RunReportBuilder.build(
            input(durationMillis = 90_000L, totalSteps = 5_000, stepsPerTenSec = stepRows),
            rrid = "0",
        )
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("90", report.signFields["totalSteps"])
        assertEquals(90, body.get("totalSteps").asInt)
        assertEquals("60", report.signFields["avgStepFreq"])
        assertEquals(60, body.get("avgStepFreq").asInt)
    }

    /** dex 只累加 `state == 0` 的行；其它屏幕状态的行不能混进来。 */
    @Test
    fun rowsWithANonZeroStateDoNotCountTowardStepsNum() {
        val ignored = StepsPerTenSec(
            stepsNum = 999,
            beginTime = tenSecFlag + 30_000,
            endTime = tenSecFlag + 40_000,
            flag = tenSecFlag,
            state = 1,
        )
        val report = RunReportBuilder.build(
            input(durationMillis = 90_000L, totalSteps = 5_000, stepsPerTenSec = stepRows + ignored),
            rrid = "0",
        )

        assertEquals("90", report.signFields["totalSteps"])
        assertEquals("60", report.signFields["avgStepFreq"])
    }

    /** 没有行（不足 10 秒、或旧记录）时两个键都回退到 `totalSteps`；理由见 `stepsNumOf` 的 KDoc。 */
    @Test
    fun totalStepsAndAvgStepFreqFallBackToTotalStepsWhenThereAreNoTenSecondRows() {
        val report = RunReportBuilder.build(
            input(durationMillis = 60_000L, totalSteps = 120, stepsPerTenSec = emptyList()),
            rrid = "0",
        )
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("120", report.signFields["totalSteps"])
        assertEquals(120, body.get("totalSteps").asInt)
        assertEquals("120", report.signFields["avgStepFreq"])
    }

    @Test
    fun runDataDecodesToTheLocJsonEntityWithEveryTrackRow() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject
        val loc = JsonParser.parseString(envelope.plain("run_data")).asJsonObject

        assertEquals(listOf("allLocJson", "useZip"), loc.keySet().toList())
        assertFalse(loc.get("useZip").asBoolean)
        val rows = JsonParser.parseString(loc.get("allLocJson").asString).asJsonArray
        assertEquals(samples.size, rows.size())
    }

    @Test
    fun fixedPointJsonCarriesThePointJsonEntityShape() {
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0")).asJsonObject
        val point = JsonParser.parseString(envelope.plain("fixed_point_json")).asJsonObject

        assertEquals(
            listOf("fivePointJson", "freedomShowFence", "geoFencesJson", "runAreaId", "useZip"),
            point.keySet().toList(),
        )
        assertEquals(-1, point.get("runAreaId").asInt)
        assertFalse(point.get("useZip").asBoolean)
        val five = JsonParser.parseString(point.get("fivePointJson").asString).asJsonArray
        assertEquals(1, five.size())
        assertEquals(
            listOf("flag", "glat", "glon", "id", "isFixed", "isPass", "lat", "lon", "pointName", "position", "state"),
            five.get(0).asJsonObject.keySet().toList(),
        )
    }

    // ---- track rows -------------------------------------------------------

    /**
     * 被拒点也要出行、且 `type = -1`：官方 `getLocList` 的查询
     * （`where flag = timestamp and count != -999 orderBy id`，`SportRecord.java:154-156`）
     * 不按 type 过滤，`isValidPoint` 判否的点同样在包里。
     *
     * 回归点：行数变多后 `totalDis`（签名与正文）、最后一行的 `totalDis` 必须与只有有效点的
     * 包完全一致——否则服务端回读最后一行的 `totalDis` 会与签名值分叉。
     */
    @Test
    fun rejectedRowsAreUploadedWithMinusOneAndDoNotMoveAnyTotal() {
        // 三个有效点、两跳各约 100 m；中间插一个低精度点（坐标在 150 m 处，不参与任何一跳）。
        val validOnly = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
            TrackSample(GeoPoint(30.500_9, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 5f),
            TrackSample(GeoPoint(30.501_8, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 5f),
        )
        val withRejected = listOf(
            validOnly[0],
            validOnly[1],
            TrackSample(
                GeoPoint(30.501_35, 114.4, CoordinateSystem.GCJ02),
                1_761_792_090_000L,
                180f,
                rowType = TrackSample.TYPE_REJECTED,
            ),
            validOnly[2],
        )

        fun packet(samples: List<TrackSample>): RunReport =
            RunReportBuilder.build(input(samples = samples, distanceMeters = 200.15, durationMillis = 120_000L), rrid = "0")

        val clean = packet(validOnly)
        val dirty = packet(withRejected)

        fun rowsOf(report: RunReport) = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        val rows = rowsOf(dirty)
        assertEquals(4, rows.size())
        assertEquals(5, rows[0].asJsonObject.get("type").asInt)
        assertEquals(TrackSample.TYPE_REJECTED, rows[2].asJsonObject.get("type").asInt)
        assertEquals(6, rows[3].asJsonObject.get("type").asInt)
        // 被拒行不推进累计距离：与它前面那个有效行一样。
        assertEquals(
            rows[1].asJsonObject.get("totalDis").asDouble,
            rows[2].asJsonObject.get("totalDis").asDouble,
            0.0,
        )
        // 签名与正文与「只有有效点」的包完全一致。
        assertEquals(clean.signFields["totalDis"], dirty.signFields["totalDis"])
        assertEquals(
            JsonParser.parseString(clean.bodyJson).asJsonObject.get("totalDis").asInt,
            JsonParser.parseString(dirty.bodyJson).asJsonObject.get("totalDis").asInt,
        )
        assertEquals(
            rowsOf(clean).last().asJsonObject.get("totalDis").asDouble,
            rows.last().asJsonObject.get("totalDis").asDouble,
            1e-9,
        )
        assertEquals(dirty.distanceMeters, rows.last().asJsonObject.get("totalDis").asDouble, 1e-6)
    }

    /** 末尾若是被拒点，它保持 -1、不冒充收尾；收尾 6 落在最后一个有效行上。 */
    @Test
    fun aRejectedFinalRowKeepsMinusOneAndTheLastValidRowGetsSix() {
        val samples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
            TrackSample(GeoPoint(30.500_9, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 5f),
            TrackSample(
                GeoPoint(30.500_95, 114.4, CoordinateSystem.GCJ02),
                1_761_792_090_000L,
                180f,
                rowType = TrackSample.TYPE_REJECTED,
            ),
        )
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(samples = samples, distanceMeters = 100.08, durationMillis = 60_000L),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(5, rows[0].asJsonObject.get("type").asInt)
        assertEquals(6, rows[1].asJsonObject.get("type").asInt)
        assertEquals(TrackSample.TYPE_REJECTED, rows[2].asJsonObject.get("type").asInt)
    }

    /**
     * 首点被拒（`type = -1`）时，第 1 行不能从它量距离：官方 `Oooo0O0O` 只把**有效点**当基线，
     * `RunTrack.append` 里被拒点也从不推进基线，第 1 行从「没有上一个有效点」量起 ⇒ 0.0。
     *
     * 若第 0 行被无条件当成基线，这里第 1 行会得到约 100 m，`countedStepsMeters` 与
     * `RunTrack.distanceMeters` 立刻分叉。
     */
    @Test
    fun aRejectedFirstRowIsNeverTheBaseline() {
        val start = 1_761_792_000_000L
        val samples = listOf(
            // 首行被拒（`rowType = -1`）。第 1 行显式标成有效行，让这里只检验「基线」语义，
            // 而不是依赖打分的判定结果。
            TrackSample(
                GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02),
                start,
                180f,
                rowType = TrackSample.TYPE_REJECTED,
            ),
            TrackSample(
                GeoPoint(30.500_9, 114.4, CoordinateSystem.GCJ02),
                start + 60_000,
                5f,
                rowType = TrackSample.TYPE_VALID,
            ),
            TrackSample(
                GeoPoint(30.501_8, 114.4, CoordinateSystem.GCJ02),
                start + 120_000,
                5f,
                rowType = TrackSample.TYPE_VALID,
            ),
        )

        val steps = RunReportBuilder.countedStepsMeters(samples)

        assertEquals(0.0, steps[0], 0.0)
        assertEquals("no accepted predecessor: the first accepted row starts a baseline", 0.0, steps[1], 0.0)
        assertEquals("the hop after it measures from that accepted row", 100.15, steps[2], 0.5)
    }

    /**
     * 恢复点（`PluginableLocationManager.java:174` 的未拉活分支）行类型是 8，且这一跳**不计距离**
     * （`:179` 的 `totalDis += 0.0`）：只有恢复点之后的那一跳进里程。
     */
    @Test
    fun aResumedRowCarriesTypeEight() {
        val samples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
            TrackSample(
                GeoPoint(30.500_9, 114.4, CoordinateSystem.GCJ02),
                1_761_792_360_000L,
                5f,
                startsNewSegment = true,
                rowType = TrackSample.TYPE_RESUMED,
            ),
            TrackSample(GeoPoint(30.501_8, 114.4, CoordinateSystem.GCJ02), 1_761_792_420_000L, 5f),
        )
        // 0 → 8 是恢复，按官方 `:179` 不计里程（那 360 s 含暂停，配速本来就没有意义）；
        // 8 → 6 是 60 s 的 100 m，9.99 min/km，在门内。累计只有 100.15 m。
        val steps = RunReportBuilder.countedStepsMeters(samples)
        assertEquals(0.0, steps[0], 0.0)
        assertEquals("the resume hop itself adds no distance", 0.0, steps[1], 0.0)
        assertEquals(100.15, steps[2], 0.5)

        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(samples = samples, distanceMeters = steps.sum(), durationMillis = 420_000L),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(listOf(5, 8, 6), rows.map { it.asJsonObject.get("type").asInt })
        assertEquals(100.15, rows.last().asJsonObject.get("totalDis").asDouble, 0.5)
        // 恢复基线仍然没有配速（这一点由 startsNewSegment 决定，与 type 无关）。
        assertEquals(0.0, rows[1].asJsonObject.get("speed").asDouble, 0.0)
        assertEquals(0.0, rows[1].asJsonObject.get("avgSpeed").asDouble, 0.0)
        assertEquals(0.0, rows[1].asJsonObject.get("bdS").asDouble, 0.0)
        // 恢复点之后的那一行照常从恢复点量：9.99 min/km。
        assertEquals(9.99, rows[2].asJsonObject.get("speed").asDouble, 0.005)
    }

    // ---- 「收不收点」与「算不算距离」 ------------------------------------------

    /**
     * 200 m / 5 s 的跳变：点收下、行 `type = 7`、距离不加，行内累计 `totalDis` 停在跳变前，
     * 最后一行仍落在签名的 `distanceMeters` 上。
     *
     * 配速 `5000 / (200 × 60) = 0.42 < 2.0` min/km（`Oooo00O` 的量纲是 min/km，不是 m/s）。
     */
    @Test
    fun aTypeSevenJumpKeepsTheRowButNotTheDistance() {
        val start = 1_761_792_000_000L
        val samples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 5f),
            TrackSample(GeoPoint(30.500_126, 114.4, CoordinateSystem.GCJ02), start + 5_000, 5f),
            // ~200 m north in 5 s: an official `type = 7` hop.
            TrackSample(GeoPoint(30.501_927, 114.4, CoordinateSystem.GCJ02), start + 10_000, 5f),
            TrackSample(GeoPoint(30.502_053, 114.4, CoordinateSystem.GCJ02), start + 15_000, 5f),
        )
        val report = RunReportBuilder.build(
            input(samples = samples, distanceMeters = 28.0, durationMillis = 15_000L),
            rrid = "0",
        )
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals(listOf(5, 0, 7, 6), rows.map { it.asJsonObject.get("type").asInt })
        // 7 行自己的累计距离与它前面那行相同（这一跳不加），最后一行落在签名值上。
        assertEquals(
            rows[1].asJsonObject.get("totalDis").asDouble,
            rows[2].asJsonObject.get("totalDis").asDouble,
            1e-9,
        )
        assertEquals(28.0, rows.last().asJsonObject.get("totalDis").asDouble, 1e-6)

        // 7 行的 `speed`/`avgSpeed`/`bdS` 仍是**真实本跳配速**：官方只在 `d2 < 2.0` 时把
        // `totalDis` 的累加清零（`PluginableLocationManager.java:195`），`setSpeed`/`setAvgSpeed`
        // 照写（`:516-517`）。约 200 m / 5 s ⇒ 0.42 min/km，绝不是 0。
        val seven = rows[2].asJsonObject
        assertEquals(0.42, seven.get("speed").asDouble, 0.02)
        // `avgSpeed` 与 `speed` 由**同一个**未舍入的配速换算（`50 / (3 × pace)`），行里两位小数的
        // `speed` 反推最多差 0.4 m/s，所以按 0.42 附近给半米级容差。
        assertEquals(50.0 / (3.0 * 0.42), seven.get("avgSpeed").asDouble, 0.5)
        assertEquals("bdS is the raw hop over the row gap", 200.0 / 5.0, seven.get("bdS").asDouble, 2.0)
        assertTrue("a type 7 row must not look like a zero-speed row", seven.get("bdS").asDouble > 0.0)
        assertTrue("and neither is its speed", seven.get("speed").asDouble > 0.0)
    }

    /**
     * `d2` 的边界是**严格小于** `2.0` min/km：`1.9` 落 7 行、`2.0` 落 0 行。
     *
     * 中间那一跳固定 100 m：用时 11.4 s ⇒ `11400 / (100 × 60) = 1.9`；用时 12 s ⇒ `2.0`。
     * 两条轨迹只差 600 ms，中间行的类型与距离都该分叉。第三点让中间行不是收尾行（6）。
     */
    @Test
    fun thePaceGateBoundaryIsStrict() {
        val start = 1_761_792_000_000L
        // 100 m 一跳：纬度步长按 1/111 320 米换算，`ceil2` 后是 99.89 m，所以 11.4 s ⇒ 1.90、
        // 12 s ⇒ 2.00 min/km，边界两边都稳稳站得住。
        fun north(meters: Double) = GeoPoint(30.5 + meters / 111_320.0, 114.4, CoordinateSystem.GCJ02)
        fun rowsFor(firstHopMillis: Long): com.google.gson.JsonArray {
            // 第二跳固定 100 m / 30 s = 5.0 min/km，稳稳在门内：这样轨迹仍有里程，`steps[1]`
            // 的 0 才只可能来自第一跳的配速门（`pathLength == 0` 时 `derivedRowTypes` 不补判）。
            val samples = listOf(
                TrackSample(north(0.0), start, 5f),
                TrackSample(north(100.0), start + firstHopMillis, 5f),
                TrackSample(north(200.0), start + firstHopMillis + 30_000L, 5f),
            )
            return JsonParser.parseString(
                RunReportBuilder.build(
                    input(
                        samples = samples,
                        distanceMeters = RunReportBuilder.countedStepsMeters(samples).sum(),
                        durationMillis = firstHopMillis + 30_000L,
                    ),
                    rrid = "0",
                ).locJson,
            ).asJsonObject.get("allLocJson").asString
                .let { JsonParser.parseString(it).asJsonArray }
        }

        val tooFast = rowsFor(11_400L)
        assertEquals(TrackSample.TYPE_TOO_FAST, tooFast[1].asJsonObject.get("type").asInt)
        assertEquals("a 7 row's hop is not in the distance", 0.0, tooFast[1].asJsonObject.get("totalDis").asDouble, 1e-9)
        assertEquals("only the second hop counts", 99.89, tooFast.last().asJsonObject.get("totalDis").asDouble, 0.5)
        assertTrue("yet its speed is the real hop pace", tooFast[1].asJsonObject.get("speed").asDouble > 0.0)

        val atThreshold = rowsFor(12_000L)
        assertEquals(TrackSample.TYPE_VALID, atThreshold[1].asJsonObject.get("type").asInt)
        assertEquals(199.78, atThreshold.last().asJsonObject.get("totalDis").asDouble, 1.0)
    }

    /**
     * Property：200 组随机轨迹上，`rowsOf` 的 `steps[]`（走 [RunReportBuilder.countedStepsMeters]）
     * 与 `RunTrack.distanceMeters` 必须相等，且签名 / 行内 `totalDis` 与它一致。
     *
     * 随机轨迹包含正常 5 s 跑动、40–260 m 的跳变（含超过 150 m 兜底的）、亚米级抖动、
     * 低精度点与恢复基线。距离取两边的共同值（会话产出的 `distanceMeters` 就是累加值），
     * 所以「服务端回读最后一行的 `totalDis`」与签名必然一致。
     */
    @Test
    fun rowsAndStepsMatchTheTrackAccumulationOnARandomSample() {
        val random = java.util.Random(20_261_102L)
        repeat(200) { round ->
            val samples = randomSamples(random)
            val track = com.campusrun.client.data.run.track.RunTrack()
            samples.forEach { track.append(it) }

            val steps = RunReportBuilder.countedStepsMeters(track.samples)
            assertTrue("round $round must have some distance", steps.sum() > 0.0)
            assertEquals(
                "round $round: steps[] must sum to the distance RunTrack accumulated",
                track.distanceMeters,
                steps.sum(),
                1e-9,
            )

            val report = RunReportBuilder.build(
                input(
                    samples = track.samples,
                    distanceMeters = steps.sum(),
                    durationMillis = 120_000L,
                ),
                rrid = "0",
            )
            val rows = JsonParser.parseString(report.locJson)
                .asJsonObject.get("allLocJson").asString
                .let { JsonParser.parseString(it).asJsonArray }

            // 行里的 `totalDis` 是 `round2` 过的（与官方 `OoooOOo` 一样保留两位），签名用 `toInt()`
            // 截断，所以这里比到 0.005 m。
            assertEquals(
                "round $round: last row's totalDis must land on the signed distance",
                report.distanceMeters,
                rows.last().asJsonObject.get("totalDis").asDouble,
                0.005,
            )
            assertEquals(
                "round $round: the body signs the same distance",
                report.distanceMeters.toInt(),
                JsonParser.parseString(report.bodyJson).asJsonObject.get("totalDis").asInt,
            )
            // 行类型也由同一份抽样决定：被拒点是 -1，不计里程的中间行是 7（或官方恢复分支 8）。
            // 首行 5 与收尾行 6 是覆盖值，不参与。
            val lastAcceptedIndex = track.samples.indexOfLast { it.rowType != TrackSample.TYPE_REJECTED }
            rows.forEachIndexed { index, element ->
                if (index == 0 || index == rows.size() - 1 || index == lastAcceptedIndex) return@forEachIndexed
                val type = element.asJsonObject.get("type").asInt
                val step = steps[index]
                if (step == 0.0 && type != TrackSample.TYPE_REJECTED && type != TrackSample.TYPE_RESUMED) {
                    assertEquals("round $round row $index: an uncounted hop is type 7", TrackSample.TYPE_TOO_FAST, type)
                }
            }
        }
    }

    /**
     * 随机轨迹：一半的正常跑（5 s 一跳、4–16 m），一半的跳变（40–260 m，可能超过 150 m 上限），
     * 外加 10% 的亚米级抖动、5% 的低精度点与 10% 的弱信号点（被打分制拒掉）。
     *
     * 默认星数/速度是「稳稳过线」的一组（14 星、2.8 m/s ⇒ 85 分），所以只有显式制造的低精度点
     * 与弱信号点会被拒 —— 这样随机轨迹里既有 `-1` 行，也有正常点，覆盖到两种基线语义。
     */
    private fun randomSamples(random: java.util.Random): List<TrackSample> {
        val start = 1_761_792_000_000L
        var metres = 0.0
        var timestamp = start
        return List(24) { index ->
            timestamp += 5_000L
            metres += when {
                index == 0 -> 0.0
                random.nextInt(10) == 0 -> random.nextDouble() * 0.4
                random.nextBoolean() -> 4.0 + random.nextDouble() * 12.0
                else -> 40.0 + random.nextDouble() * 220.0
            }
            val accuracy = if (random.nextInt(20) == 0) 150f else 6f + random.nextFloat() * 4f
            val weakSignal = index != 0 && random.nextInt(10) == 0
            TrackSample(
                point = GeoPoint(30.5 + metres / 111_320.0, 114.4, CoordinateSystem.GCJ02),
                timestampMillis = timestamp,
                accuracyMeters = accuracy,
                satellites = if (weakSignal) 0 else 14,
                speedMetersPerSecond = if (weakSignal) 0f else 2.8f,
                provider = "gps",
            )
        }
    }

    @Test
    fun eachTrackRowCarriesBothDatumsAndTheCumulativeTotals() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals(
            listOf(
                "avgSpeed", "bdA", "bdD", "bdG", "bdS", "coorType", "count", "dtr", "flag",
                "gLat", "gLng", "gainTime", "id", "lat", "lng", "locType", "locationId",
                "queueNum", "radius", "speed", "state", "stepDistance", "totalDis",
                "totalTime", "type", "validDis", "validTime",
            ),
            rows.get(0).asJsonObject.keySet().toList(),
        )

        val first = rows.get(0).asJsonObject
        // `gLat/gLng` are the coordinates the dex fills (GCJ-02); `lat/lng` keep MyLocation's
        // -1 default, which is what every original run row carries.
        assertEquals(samples[0].point.latitude, first.get("gLat").asDouble, 1e-9)
        assertEquals(samples[0].point.longitude, first.get("gLng").asDouble, 1e-9)
        assertEquals(-1.0, first.get("lat").asDouble, 0.0)
        assertEquals(-1.0, first.get("lng").asDouble, 0.0)

        // Type: 5 start, 0 body, 6 finish — the three the dex writes.
        assertEquals(5, first.get("type").asInt)
        assertEquals(0, rows.get(1).asJsonObject.get("type").asInt)
        assertEquals(6, rows.get(2).asJsonObject.get("type").asInt)

        // The start row (type 5) has no predecessor and no elapsed distance: `Oooo0oo` returns 0
        // for it, and `MyLocation`'s cumulative fields keep their zero defaults.
        assertEquals(0.0, first.get("speed").asDouble, 0.0)
        assertEquals(0.0, first.get("avgSpeed").asDouble, 0.0)
        assertEquals(0.0, first.get("totalDis").asDouble, 0.0)
        assertEquals(0.0, first.get("validDis").asDouble, 0.0)
        assertEquals(0L, first.get("totalTime").asLong)
        assertEquals(0L, first.get("validTime").asLong)
        assertEquals(0.0, first.get("stepDistance").asDouble, 0.0)

        // This fixture is ~50 m per 60 s ≈ 19.98 min/km, inside the dex's `>10000` guard. The pair
        // is one segment, so `avgSpeed` must be `50 / (3 * speed)` up to each value's two-decimal
        // rounding; the exact geodesic length is left to [GeoMath], not pinned to a constant.
        val second = rows.get(1).asJsonObject
        assertTrue(second.get("speed").asDouble > 0.0)
        assertTrue(second.get("avgSpeed").asDouble > 0.0)
        assertEquals(
            50.0 / (3.0 * second.get("speed").asDouble),
            second.get("avgSpeed").asDouble,
            0.02,
        )

        // The last row lands exactly on the signed totals, which `buildUploadData` reads back.
        val last = rows.get(2).asJsonObject
        assertTrue(last.get("totalTime").asLong > first.get("totalTime").asLong)
        assertTrue(last.get("totalDis").asDouble > first.get("totalDis").asDouble)
        assertEquals(last.get("totalDis").asDouble, report.distanceMeters, 1e-6)
        assertEquals(last.get("totalTime").asLong, report.durationSeconds)
        // The final segment takes its own baseline (the second fix), so it carries the same pace
        // as the middle row — not a cumulative or running average.
        assertTrue(last.get("speed").asDouble > 0.0)
        assertEquals(second.get("speed").asDouble, last.get("speed").asDouble, 0.0)
        assertEquals(second.get("avgSpeed").asDouble, last.get("avgSpeed").asDouble, 0.0)
        // `o00O0O.OooO00o`: `yyyy-MM-dd HH:mm:ss` with Locale.CHINA (device zone in the original;
        // pinned to Asia/Shanghai here so the packet does not depend on phone settings).
        assertEquals("2025-10-30 10:40:00", first.get("gainTime").asString)
    }

    /**
     * `Oooo0oo`/`Oooo0OO` at `OooOOO.java:173-194`, with `Utils.OooOO0` rounding. The fixture walks
     * ~100.08 m per 60 s, which is the segment `Oooo0oo` prices as a pace:
     *
     *   ceil(100.08 * 100) / 100 = 100.08 m → 60000 / (100.08 * 60) ≈ 9.992 min/km
     *
     * `speed` is that pace rounded to two decimals (9.99) and `avgSpeed` is the *same* segment's
     * `50 / (3 * pace)` ≈ 1.668 m/s → 1.67. The signed `speed` is a different figure (the
     * whole-run pace); it does not feed these rows. The last row re-baselines on the second fix, so
     * it repeats the middle row's segment rather than accumulating — the pair describes a segment,
     * not the run.
     */
    @Test
    fun nonZeroPaceOnASlowFixtureRow() {
        val report = RunReportBuilder.build(
            input(samples = slowSamples, distanceMeters = 200.15, durationMillis = 120_000L),
            rrid = "0",
        )
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        val middle = rows.get(1).asJsonObject
        assertEquals(9.99, middle.get("speed").asDouble, 0.005)
        assertEquals(1.67, middle.get("avgSpeed").asDouble, 0.005)

        val last = rows.get(2).asJsonObject
        assertEquals(9.99, last.get("speed").asDouble, 0.005)
        assertEquals(1.67, last.get("avgSpeed").asDouble, 0.005)

        // The start row still carries no pace.
        assertEquals(0.0, rows.get(0).asJsonObject.get("speed").asDouble, 0.0)
        assertEquals(0.0, rows.get(0).asJsonObject.get("avgSpeed").asDouble, 0.0)
    }

    /**
     * The paused-excluded clock is the source for `totalTime`; the wall clock is only the fallback.
     *
     * Fixture: start 10:00:00, last fix 10:25:00 (`stopMillis` = finish at 10:30:00 after a
     * 5-minute pause), run clock 20 min = 1200 s. The wall-clock span is 1800 s, so a run that
     * paused must sign 1200 — and `speed` / `avgPower` / `calorie` must be derived from 1200, not
     * from the paused-inflated 1800.
     */
    @Test
    fun totalTimeIsTheRunClockWithPausesRemovedNotTheWallClockSpan() {
        val paused = input(
            distanceMeters = 4_000.0,
            durationMillis = 1_800_000L,
            runDurationMillis = 1_200_000L,
            totalSteps = 4_000,
        )
        val report = RunReportBuilder.build(paused, rrid = "0")
        val fields = report.signFields

        assertEquals("1200", fields["totalTime"])
        assertEquals("1200", fields["validTime"])
        assertEquals(1_200L, report.durationSeconds)
        // 4000 m / 1200 s → 5.0 min/km → round2 5.00 → 5000, not 1800 s's 7.50 → 7500.
        assertEquals("5000", fields["speed"])
        // (int) (67 * 1.1 * 60 / 5.0 / 3.6) = (int) 245.66 = 245.
        assertEquals("245", fields["avgPower"])
        // `calorie` 走的是逐 10 秒累加，不看整场平均：本 fixture 没有 10 秒行（paused 的 1200 s
        // 只来自 run clock），所以一个段都没落库 → `MAX(total_kcal)` 查不到 → 0。
        // 整场平均公式（10.7 met × 67 × 1/3 h = 238）在这里**不是**答案，见
        // `RunReportBuilderCalorieTest` 里逐段累加的用例。
        assertEquals("0", fields["calorie"])
        // 4000 steps over 1200 s → 200/min.
        assertEquals("200", fields["avgStepFreq"])

        // Even with pauses, the last row lands exactly on the signed run clock.
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }
        assertEquals(1_200L, rows.last().asJsonObject.get("totalTime").asLong)
    }

    /**
     * The wall-clock fallback exists only for inputs with no run clock: it must sign the span and
     * still keep `stopTime`/`startTime` untouched.
     */
    @Test
    fun theWallClockSpanIsTheFallbackOnlyWhenTheRunClockIsUnavailable() {
        val noClock = input(durationMillis = 1_800_000L, runDurationMillis = null)
        assertEquals(1_800L, RunReportBuilder.durationSeconds(noClock))
        assertEquals("1800", RunReportBuilder.build(noClock, rrid = "0").signFields["totalTime"])

        // A non-positive stored clock is the "never counted" case and falls back too.
        val zeroClock = input(durationMillis = 1_800_000L, runDurationMillis = 0L)
        assertEquals(1_800L, RunReportBuilder.durationSeconds(zeroClock))
    }

    /**
     * A fix accepted right after a resume opens a new pace segment: the wall-clock gap across the
     * pause never becomes that row's `Δt`, so its `speed` is 0 like the dex's resume row
     * (`OooOOO.java:518-522` leaves `setSpeed`/`setAvgSpeed` unset for the type-5 row).
     *
     * Fixture: 0 m → ~44 m over 60 s (a normal row), a 5-minute pause, then ~44 m over 60 s. The
     * resumed row must not be priced as 44 m in 360 s.
     */
    @Test
    fun theFirstFixAfterAResumeIsANewSegmentWithNoPace() {
        val pausedSamples = listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
            TrackSample(GeoPoint(30.500_45, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
            TrackSample(
                GeoPoint(30.500_90, 114.4, CoordinateSystem.GCJ02),
                1_761_792_360_000L,
                6f,
                startsNewSegment = true,
            ),
            TrackSample(GeoPoint(30.501_35, 114.4, CoordinateSystem.GCJ02), 1_761_792_420_000L, 6f),
        )
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(samples = pausedSamples, distanceMeters = 100.0, durationMillis = 420_000L),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        // Without the boundary this row would be ~19.98 min/km over 300 s; the boundary makes it 0.
        assertEquals(0.0, rows[2].asJsonObject.get("speed").asDouble, 0.0)
        assertEquals(0.0, rows[2].asJsonObject.get("avgSpeed").asDouble, 0.0)
        // The row after the boundary prices only its own 60 s again.
        assertTrue(rows[3].asJsonObject.get("speed").asDouble > 0.0)
        assertEquals(
            50.0 / (3.0 * rows[3].asJsonObject.get("speed").asDouble),
            rows[3].asJsonObject.get("avgSpeed").asDouble,
            0.02,
        )
    }

    /**
     * The two row functions as pure arithmetic, with inputs that avoid the geodesic length entirely
     * (100 m and 300 m are exact, so `ceil(d * 100) / 100` is a no-op):
     *
     *   100 m / 60 s → 60000 / (100 * 60) = 10.0 min/km → 50 / 30 = 1.6666… → 1.67 m/s
     *   300 m / 90 s → 90000 / (300 * 60) = 5.0 min/km  → 50 / 15 = 3.3333… → 3.33 m/s
     */
    @Test
    fun rowPaceIsMinutesPerKilometreAndAvgSpeedIsMetersPerSecond() {
        assertEquals(10.0, RunReportBuilder.rowPaceMinutesPerKm(100.0, 60_000L), 1e-12)
        assertEquals(1.67, RunReportBuilder.dexRound2(RunReportBuilder.rowAvgSpeedMetersPerSecond(10.0)), 0.0)

        assertEquals(5.0, RunReportBuilder.rowPaceMinutesPerKm(300.0, 90_000L), 1e-12)
        assertEquals(3.33, RunReportBuilder.dexRound2(RunReportBuilder.rowAvgSpeedMetersPerSecond(5.0)), 0.0)

        // The kilometre rounding to a whole centimetre: 100.001 m becomes 100.01 m.
        assertEquals(60000.0 / (100.01 * 60.0), RunReportBuilder.rowPaceMinutesPerKm(100.001, 60_000L), 1e-12)
    }

    /**
     * `AppExtendKt.OooO0o0` rounds the distance up to a centimetre before pacing it. A 5 cm segment
     * in 60 s is 20 000 min/km, above the dex's `>10000` guard, so it becomes 0.0 — and a
     * non-positive distance or duration is 0.0 without reaching the division.
     */
    @Test
    fun thePaceGuardIsOnTheMinutesPerKilometreScale() {
        // 0.121 m → ceil to 0.13 m → 60000 / (0.13 * 60) ≈ 7692.31 min/km, kept.
        assertEquals(60000.0 / (0.13 * 60.0), RunReportBuilder.rowPaceMinutesPerKm(0.121, 60_000L), 1e-9)
        // 0.05 m in 60 s → 20 000 min/km, rejected by the `>10000` guard.
        assertEquals(0.0, RunReportBuilder.rowPaceMinutesPerKm(0.05, 60_000L), 0.0)

        assertEquals(0.0, RunReportBuilder.rowPaceMinutesPerKm(0.0, 60_000L), 0.0)
        assertEquals(0.0, RunReportBuilder.rowPaceMinutesPerKm(100.0, 0L), 0.0)
        assertEquals(0.0, RunReportBuilder.rowAvgSpeedMetersPerSecond(0.0), 0.0)
    }

    /**
     * `Oooo0OO` is applied to the raw `Oooo0oo` result, never to the two-decimal `speed` value.
     * A pace of 2.004 min/km prints as `speed` 2.00 but converts to 8.32 m/s; starting from the
     * rounded 2.00 would produce 8.33 instead.
     */
    @Test
    fun avgSpeedIsDerivedFromTheUnroundedPace() {
        val rawPace = 2.004
        assertEquals(2.0, RunReportBuilder.dexRound2(rawPace), 0.0)
        assertEquals(8.32, RunReportBuilder.dexRound2(RunReportBuilder.rowAvgSpeedMetersPerSecond(rawPace)), 0.0)
        // The shortcut the dex does not take, for contrast.
        assertEquals(8.33, RunReportBuilder.dexRound2(RunReportBuilder.rowAvgSpeedMetersPerSecond(2.0)), 0.0)
    }

    /**
     * `distanceOf` truncates: the dex casts the summed `totalDis` to `int`, so 6168.9 m signs as
     * 6168 in both the signed map and the body — never 6169.
     */
    @Test
    fun totalDisIsTruncatedNotRounded() {
        val report = RunReportBuilder.build(input(distanceMeters = 6_168.9), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("6168", report.signFields["totalDis"])
        assertEquals(6168, body.get("totalDis").asInt)
        // 6168.0 truncates to the same 6168, so the captured record is unaffected.
        assertEquals(
            "6168",
            RunReportBuilder.build(input(distanceMeters = 6_168.0), rrid = "0").signFields["totalDis"],
        )
    }

    // ---- signed fields ----------------------------------------------------

    @Test
    fun theSignedMapIsExactlyThe31FieldsOfUploadSignEntity() {
        val fields = RunReportBuilder.build(input(), rrid = "0").signFields

        assertEquals(
            setOf(
                "address", "avgPower", "avgStepFreq", "calorie", "complete", "errorCode",
                "faceCheck", "geeToken", "getPrize", "goalId", "policy", "selDistance",
                "selRunTime", "selectedUnid", "speed", "sportType", "startTime", "status",
                "stopTime", "themeId", "totalAscent", "totalDis", "totalSteps", "totalTime",
                "uid", "unCompleteReason", "unauthorized", "useMobilityTools", "uuid",
                "validDis", "validTime",
            ),
            fields.keys,
        )
    }

    @Test
    fun theAddressIsTheSameStringInTheBodyAndInTheSignedFields() {
        val report = RunReportBuilder.build(input(address = "广东省深圳市南山区"), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("广东省深圳市南山区", report.signFields["address"])
        assertEquals("广东省深圳市南山区", body.get("address").asString)
        // 逆地理没成功时两边一起是空串，而不是一边有一个空、一边缺键。
        val empty = RunReportBuilder.build(input(), rrid = "0")
        assertEquals("", empty.signFields["address"])
        assertEquals(
            "",
            JsonParser.parseString(empty.bodyJson).asJsonObject.get("address").asString,
        )
    }

    @Test
    fun theCapturedRecordReproducesEveryDerivedNumber() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val fields = report.signFields

        // 6168 m / 2609 s / 5087 steps — the live record's own numbers.
        assertEquals("6168", fields["totalDis"])
        assertEquals("6168", fields["validDis"])
        assertEquals("2609", fields["totalTime"])
        assertEquals("2609", fields["validTime"])
        assertEquals("5087", fields["totalSteps"])
        // round(5087 * 60 / 2609) = 117
        assertEquals("117", fields["avgStepFreq"])
        // BaseRunPImpl.java:1449-1452, with OooO0o0's argument in **metres** (AppExtendKt.java:190-192):
        //   2609 / ceil(6168.0) * 50 / 3 = 7.049827… min/km
        // UploadFormatEntity.setSpeed (entity jar:373-375) then rounds to 7.05 and *1000, cast:
        //   (long) (7.05 * 1000) = 7050
        assertEquals("7050", fields["speed"])
        // BaseRunPImpl.java:1511-1516, on the **unrounded** pace and the 67 kg male fallback:
        //   (int) (67 * 1.1 * 60 / 7.049827 / 3.6) = (int) 174.29 = 174
        assertEquals("174", fields["avgPower"])
        assertEquals("1500", fields["selDistance"])
        // `CreditRunPIml.java:527` reads `o00OoO0o.OooO0OO.OooO0oO()`, i.e. the **uninitialised**
        // `OooOOOO` (0) — see [theStatusIsTheUninitialisedFieldTheRealTimePathReads]. The value the
        // brief attributes to this getter (`OooOOOo = 1`) belongs to `OooO0o()`.
        assertEquals("0", fields["status"])
        assertEquals("-999", fields["errorCode"])
        assertEquals("", fields["geeToken"])
        assertEquals("true", fields["complete"])
        assertEquals("0", fields["unCompleteReason"])
        assertEquals("0", fields["goalId"])
        assertEquals("3001", fields["selectedUnid"])
        assertEquals("123456", fields["uid"])
        assertEquals("1", fields["policy"])
        assertEquals("1761792000000", fields["startTime"])
        assertEquals("1761794609000", fields["stopTime"])
    }

    /**
     * `CreditRunPIml.java:527` is `setStatus(o00OoO0o.OooO0OO.OooO0oO())`, and that getter returns
     * `OooOOOO` — a field **without an initialiser** (`o00OoO0o/OooO0OO.java:6`), i.e. 0.
     *
     * The value `1` the change brief quotes (`OooOOOo = 1`) belongs to a different getter,
     * `OooO0o()` (`:37-39`). Checked against the smali of every dex in the APK
     * (`sget/putstatic Lo00OoO0o/OooO0OO;->OooOOOO`): the only `sget` in the whole app is this
     * getter and there is **no** `putstatic` anywhere, so the live path always sends 0. (The one
     * place that does send 1 is `UploadFormatEntity.java:492`, a side effect of
     * `useMobilityTools == 1`; `RunHistoryPImpl.java:596` even sends 0 explicitly for sport types
     * 4 and 6.) The builder must therefore keep signing 0, and the body must agree with the signed
     * map, because `status` is part of `UploadSignEntity`.
     */
    @Test
    fun theStatusIsTheUninitialisedFieldTheRealTimePathReads() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("0", report.signFields["status"])
        assertEquals(0, body.get("status").asInt)
        assertEquals(body.get("status").asInt.toString(), report.signFields["status"])
    }

    /**
     * `avgStepFreq` is `Math.round((stepsNum * 60.0f) / totalTime)` with the division staying in
     * **float** (`BaseRunPImpl.java:1473-1477` + `p048o00oOOo0/o00oO0o.java:18-23`).
     *
     * These cases pin the boundary behaviour of `Math.round(float)`: half-up at exactly .5
     * (`0.5f → 1`, `1.5f → 2`, `2.5f → 3`) and a value whose exact double quotient would be just
     * below the half (`stepsNum = 1, duration = 121` → 0.4959 → 0, not 1). Each expectation is
     * hand arithmetic, not an echo of the builder.
     */
    @Test
    fun avgStepFreqRoundsTheFloatQuotientHalfUp() {
        fun frequency(steps: Int, seconds: Long): Int =
            JsonParser.parseString(
                RunReportBuilder.build(
                    input(
                        distanceMeters = 500.0,
                        durationMillis = seconds * 1_000L,
                        totalSteps = steps,
                    ),
                    rrid = "0",
                ).bodyJson,
            ).asJsonObject.get("avgStepFreq").asInt

        // 1 * 60 / 120 = 0.5 → Math.round(0.5f) = 1.
        assertEquals(1, frequency(steps = 1, seconds = 120L))
        // 3 * 60 / 120 = 1.5 → 2; 5 * 60 / 120 = 2.5 → 3 (half-up, not banker's rounding).
        assertEquals(2, frequency(steps = 3, seconds = 120L))
        assertEquals(3, frequency(steps = 5, seconds = 120L))
        // 1 * 60 / 121 = 0.495867… → 0: below the half, so it must not round up.
        assertEquals(0, frequency(steps = 1, seconds = 121L))
        // 60 * 60 / 120 = 30 exactly.
        assertEquals(30, frequency(steps = 60, seconds = 120L))
    }

    /**
     * The body is `UploadFormatEntity` serialised by Gson with `null`s dropped. The entity declares
     * 47 fields (`entity/UploadFormatEntity.java:14-60`); the live path only leaves `prizeName` and
     * `recordUrl` at `null`, so exactly 45 keys must be present — no more, no fewer.
     *
     * The expected set is compared **sorted**, because JSON object order carries no meaning for the
     * server (and `signature`/`originalSign` are computed over the 31-field sign map, not this body).
     */
    @Test
    fun theBodyCarriesExactlyTheFortyFiveNonNullFormatEntityFields() {
        val body = JsonParser.parseString(RunReportBuilder.build(input(), rrid = "0").bodyJson).asJsonObject

        assertEquals(
            listOf(
                "address", "allLocJson", "avgPower", "avgStepFreq", "calorie", "complete",
                "errorCode", "faceCheck", "fivePointJson", "geeToken", "getPrize", "goalId",
                "isUpload", "latitude", "longitude", "maxRunTime", "minSteps", "more",
                "originalSign", "policy", "roomId", "segmentJson", "selDistance", "selRunTime",
                "selectedUnid", "signature", "speed", "speedPerTenSec", "sportType", "startTime",
                "status", "stepsPerTenSec", "stopTime", "themeId", "totalAscent", "totalDis",
                "totalSteps", "totalTime", "uid", "unCompleteReason", "unauthorized",
                "useMobilityTools", "uuid", "validDis", "validTime",
            ),
            body.keySet().toList().sorted(),
        )
        // The two fields the entity keeps null on the live path are absent, not sent as null.
        assertFalse(body.has("prizeName"))
        assertFalse(body.has("recordUrl"))
    }

    /**
     * The whole-run pace and its stored form, as pure arithmetic against the dex.
     *
     * `paceMinutesPerKm` is `BaseRunPImpl.java:1449-1452` with the distance in **metres**:
     * 100 m in 60 s → 60 / 100 * 50 / 3 = 10.0 min/km; 1000 m in 300 s → 5.0 min/km.
     * `storedSpeed` is `setSpeed`'s round2-then-×1000-then-truncate.
     */
    @Test
    fun theStoredSpeedIsTheRound2PaceTimesOneThousand() {
        assertEquals(10.0, RunReportBuilder.paceMinutesPerKm(100.0, 60L), 1e-12)
        assertEquals(5_000L, RunReportBuilder.storedSpeed(1_000.0, 300L))

        // The setter's HALF_UP round2 runs before the multiply: 3.3333… → 3.33 → 3330.
        assertEquals(3.333_333, RunReportBuilder.paceMinutesPerKm(300.0, 60L), 1e-6)
        assertEquals(3_330L, RunReportBuilder.storedSpeed(300.0, 60L))

        // The live record: 2609 / 6168 * 50 / 3 = 7.049827… → 7.05 → 7050 (the read side's 7.05).
        assertEquals(7.049_827, RunReportBuilder.paceMinutesPerKm(6_168.0, 2_609L), 1e-6)
        assertEquals(7_050L, RunReportBuilder.storedSpeed(6_168.0, 2_609L))

        // Both guards are the dex's: no distance or no clock leaves the entity's default 0.
        assertEquals(0L, RunReportBuilder.storedSpeed(0.0, 2_609L))
        assertEquals(0L, RunReportBuilder.storedSpeed(6_168.0, 0L))
    }

    /**
     * `BaseRunPImpl.java:1511-1516` divides by the **unrounded** pace. With a pace of exactly
     * 5.0 min/km a 67 kg runner gets `int(67 * 1.1 * 60 / 5 / 3.6) = int(245.66) = 245`; the same
     * body read back for a female fallback (54 kg) is 198 and a 70 kg profile is 256.
     */
    @Test
    fun avgPowerUsesTheUnroundedRoundPaceAndTheDexWeightBranches() {
        fun power(weightKg: Double, male: Boolean): Int =
            JsonParser.parseString(
                RunReportBuilder.build(
                    input(
                        distanceMeters = 1_000.0,
                        durationMillis = 300_000L,
                        weightKg = weightKg,
                        male = male,
                    ),
                    rrid = "0",
                ).bodyJson,
            ).asJsonObject.get("avgPower").asInt

        assertEquals(245, power(0.0, true))
        assertEquals(198, power(0.0, false))
        assertEquals(256, power(70.0, false))

        // The live record and its 67 kg fallback: (int) (67 * 1.1 * 60 / 7.049827 / 3.6) = 174.
        val fields = RunReportBuilder.build(input(), rrid = "0").signFields
        assertEquals("174", fields["avgPower"])
    }

    /**
     * The dex's `dOooO0O0 > 0` / `dOooO0o0 > 0` guards: a run with no distance and a run with no
     * clock both sign `speed=0` and `avgPower=0`, not a division artefact.
     */
    @Test
    fun aZeroDistanceOrZeroClockLeavesSpeedAndPowerAtZero() {
        for (run in listOf(
            input(distanceMeters = 0.0),
            input(durationMillis = 0L),
        )) {
            val report = RunReportBuilder.build(run, rrid = "0")
            val body = JsonParser.parseString(report.bodyJson).asJsonObject
            assertEquals("0", report.signFields["speed"])
            assertEquals("0", report.signFields["avgPower"])
            assertEquals(0L, body.get("speed").asLong)
            assertEquals(0, body.get("avgPower").asInt)
        }
        // The first row's all-zero convention is unaffected by the clock being zero.
        val rows = JsonParser.parseString(
            RunReportBuilder.build(input(durationMillis = 0L), rrid = "0").locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }
        assertEquals(0.0, rows.get(0).asJsonObject.get("speed").asDouble, 0.0)
        assertEquals(0.0, rows.get(0).asJsonObject.get("avgSpeed").asDouble, 0.0)
    }

    /**
     * `unauthorized` 不是常量：它是 `SportRecord.getUnauthorized()`（`OooOo.java:448`，由
     * `ACTIVITY_RECOGNITION && MANAGE_EXTERNAL_STORAGE && ACCESS_BACKGROUND_LOCATION` 是否全授予
     * 决定），正文与 31 字段签名读同一个值、必须一致——签名覆盖 `unauthorized`，两处不一致
     * 服务端校验就对不上。
     *
     * `useMobilityTools` 默认仍是 0：这份 input 没有 10 秒行 ⇒ 分段表为空 ⇒
     * `setSegmentJson` 的公式不成立（`UploadFormatEntity.java:464-467` 的空串早退）。
     */
    @Test
    fun theBodyAndTheSignatureCarryTheRunsOwnUnauthorized() {
        for (value in listOf(0, 1)) {
            val report = RunReportBuilder.build(input(unauthorized = value), rrid = "0")
            val body = JsonParser.parseString(report.bodyJson).asJsonObject

            assertEquals(value.toString(), report.signFields["unauthorized"])
            assertEquals(value, body.get("unauthorized").asInt)
            assertEquals("0", report.signFields["useMobilityTools"])
            assertEquals(0, body.get("useMobilityTools").asInt)
        }
    }

    // ---- 分析分段（segment_json / useMobilityTools）--------------------------

    private fun segmentInput(
        stepsPerTenSec: List<StepsPerTenSec>,
        speedPerTenSec: List<SpeedPerTenSec>,
        timeIntervalSeconds: Int = 30,
    ) = input(
        stepsPerTenSec = stepsPerTenSec,
        speedPerTenSec = speedPerTenSec,
    ).copy(
        timeIntervalSeconds = timeIntervalSeconds,
        // `SportRecord.isOpenTimeInterval()`（`SportRecord.java:263-265`）= `timeInterval >= 10`。
        openTimeInterval = timeIntervalSeconds >= 10,
        unqualifiedRate = 50,
        stepBottom = 60.0,
        intervalStepModel = 0,
        speedStandard = 900,
    )

    /**
     * 信封 `segment_json` 解开 gzip+Base64 后是合法 JSON 数组，元素键集合就是
     * `AnalysisStateDB` 的 11 个列名（`entity/database/AnalysisStateDB.java:14-40`），
     * 顺序按 `orderBy("id", false)` 升序。
     */
    @Test
    fun theEnvelopeCarriesTheSegmentRowsAfterGzipAndBase64() {
        val envelope = JsonParser.parseString(
            RunReportBuilder.buildEnvelope(
                segmentInput(stepRows, speedRows),
                rrid = "0",
            ),
        ).asJsonObject

        val plain = envelope.plain("segment_json")
        val rows = JsonParser.parseString(plain).asJsonArray
        // 段数不再等于 10 秒行数：段是 run_data 按 `queueNum` 分组的结果（`OooO00o.java:93-131`），
        // 3 个 10 秒行覆盖 2 个分段号，所以是 2 行。
        assertEquals(2, rows.size())
        assertEquals(
            listOf(
                "avgSpeed", "avgStep", "distance", "endTime", "flag", "id",
                "intervalStepModel", "originAvgStep", "speedStandard", "startTime", "state",
            ),
            rows.get(0).asJsonObject.keySet().toList(),
        )
        // 升序（`getAnalysisList` 的 `orderBy("id", false)` 是 ASC，`AnalysisStateDB.java:47-49`）。
        assertEquals(listOf(1, 2), rows.map { it.asJsonObject.get("id").asInt })
        assertEquals(tenSecFlag, rows.get(0).asJsonObject.get("flag").asLong)
        assertTrue(rows.get(0).asJsonObject.get("avgStep").asInt > 0)
    }

    /** 没有 10 秒行时信封写 `""`（`CreditRunPIml.java:194` 的空表分支），不是 `[]`。 */
    @Test
    fun anEmptySegmentTableStillSerialisesAsAnEmptyString() {
        // 只有一行、且它自己就是基线 ⇒ `totalTime == 0` ⇒ 没有段行（`OooO00o.java:106-108`）。
        val single = input(samples = listOf(samples.first()), durationMillis = 0L, runDurationMillis = 0L)
        val envelope = JsonParser.parseString(RunReportBuilder.buildEnvelope(single, rrid = "0")).asJsonObject
        assertEquals("", envelope.plain("segment_json"))
    }

    /**
     * 正文的 `segmentJson` 是 `""`：`setSegmentJson` 最后一行无条件
     * `this.segmentJson = ""`（`UploadFormatEntity.java:494`），分段数据只走信封。
     * 而 `useMobilityTools` 由信封那张表算出来，正文与签名必须是同一个 int。
     */
    @Test
    fun useMobilityToolsComesFromTheSegmentTableAndTheBodyJsonStaysEmpty() {
        // 3 段里 1 段 `avgStep <= 0` ⇒ 被 stepBottom 改写成 60 并置 state 0 ⇒ 不达标段数 0。
        val zeroStepRows = listOf(
            stepRows[0],
            stepRows[1].copy(stepsNum = 0),
            stepRows[2],
        )
        val report = RunReportBuilder.build(segmentInput(zeroStepRows, speedRows), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("", body.get("segmentJson").asString)
        // 改写后没有未达标段 ⇒ 0%。
        assertEquals("0", report.signFields["useMobilityTools"])
        assertEquals(0, body.get("useMobilityTools").asInt)

        // 打开 `intervalStepModel = 1` 并让一段超速：1/3、2/4 在官方公式里都是 int 除法 ⇒ 0%，
        // 所以这里只验证「body 与签名同值」，门槛跨越由 AnalysisSegmentsTest 的 4/4 用例覆盖。
        val fourSteps = stepRows + stepRows[0].copy(
            beginTime = tenSecFlag + 30_000,
            endTime = tenSecFlag + 40_000,
        )
        val fourSpeeds = speedRows + speedRows[0].copy(
            beginTime = tenSecFlag + 30_000,
            endTime = tenSecFlag + 40_000,
        )
        val onReport = RunReportBuilder.build(
            segmentInput(fourSteps, fourSpeeds).copy(
                unqualifiedRate = 50,
                intervalStepModel = 1,
                speedStandard = 900,
            ),
            rrid = "0",
        )
        // 分段行的 state 恒 0（没有 speedBottom/speedTop 规则），所以 `intervalStepModel == 1`
        // 的公式数不到 256/131017 ⇒ 0%。
        assertEquals("0", JsonParser.parseString(onReport.bodyJson).asJsonObject.get("useMobilityTools").asString)
    }

    /** `openTimeInterval == false`（`timeInterval < 10`）⇒ 无论表里有什么都是 0。 */
    @Test
    fun aRunWithoutTimeIntervalNeverTurnsUseMobilityToolsOn() {
        val report = RunReportBuilder.build(
            segmentInput(stepRows, speedRows, timeIntervalSeconds = 0).copy(unqualifiedRate = 0),
            rrid = "0",
        )
        assertEquals("0", report.signFields["useMobilityTools"])
    }

    /**
     * 正文/签名的 `status`：默认 0，但 `useMobilityTools == 1` 时必为 1
     * （`entity/UploadFormatEntity.java:490-493`，由 `CreditRunPIml.java:531` 的默认值与
     * `:552` 的改写共同决定）。
     *
     * fixture 只留前两个定位点（相隔 60 s）并把间隔设成 300 s ⇒ 恰好一段，3 个 10 秒行全落在
     * 段内，`avgStep` 不为 0。默认的 3 点 / 30 s 组合会切成多段，没有 10 秒行的段会被
     * `applyStepBottomRewrite` 把 `state` 改写成 0（`RunUploadHelper.java:196-207`），而
     * `setSegmentJson` 看到的正是改写后的值 —— 那种 fixture 上 `useMobilityTools` 只能是 0。
     * `speedTop` 抬到 30 min/km 后段行 `avgSpeed` 是 7.05 min/km，两个门限（短段 21、长段 30）
     * 都高于它 ⇒ 段置 256 ⇒ 100% 未达标 ⇒ 阈值 50 打开 ⇒ `useMobilityTools = 1`、`status = 1`，
     * 签名与正文同值。
     */
    @Test
    fun statusTurnsOneWhenUseMobilityToolsTurnsOne() {
        val report = RunReportBuilder.build(
            segmentInput(stepRows, speedRows, timeIntervalSeconds = 300)
                .copy(speedTop = 30.0, samples = samples.take(2)),
            rrid = "0",
        )
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("1", report.signFields["useMobilityTools"])
        assertEquals(1, body.get("useMobilityTools").asInt)
        assertEquals("1", report.signFields["status"])
        assertEquals(1, body.get("status").asInt)
    }

    /** 没有未达标段时 `setSegmentJson` 不动 `status`，正文与签名保持默认值 0。 */
    @Test
    fun statusStaysAtTheDefaultWhenNothingIsDisqualified() {
        val report = RunReportBuilder.build(segmentInput(stepRows, speedRows), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("0", report.signFields["useMobilityTools"])
        assertEquals("0", report.signFields["status"])
        assertEquals(0, body.get("status").asInt)
    }

    /**
     * 段结算把 `speed_json` 的行标成 0/2，`step_freq_json` 的行恒 0，`totalSteps` 仍然计入
     * **全部**步骤行。
     *
     * 三处证据见 `SegmentSettlement` 的 KDoc：`OooO00o.java:133-144` 两个入参来自不同查询、
     * `StepsPerTenSec.java:127-137` 构造器硬编码 state=0。所以这条用例同时钉住「配速行拿到 2」
     * 和「步骤行没拿到 2、`totalSteps` 没被剔除」。
     */
    @Test
    fun disqualifiedSegmentsMarkTheSpeedRowsButNeverTheStepRows() {
        val disqualified = RunReportBuilder.build(
            segmentInput(stepRows, speedRows, timeIntervalSeconds = 300)
                .copy(speedTop = 30.0, samples = samples.take(2)),
            rrid = "0",
        )
        val qualified = RunReportBuilder.build(
            segmentInput(stepRows, speedRows, timeIntervalSeconds = 300).copy(samples = samples.take(2)),
            rrid = "0",
        )

        val envelope = JsonParser.parseString(disqualified.envelopeJson).asJsonObject
        val speeds = JsonParser.parseString(envelope.plain("speed_json")).asJsonArray
        val steps = JsonParser.parseString(envelope.plain("step_freq_json")).asJsonArray

        assertEquals(speedRows.size, speeds.size())
        assertEquals(List(speedRows.size) { 2 }, speeds.map { it.asJsonObject.get("state").asInt })
        assertEquals(List(stepRows.size) { 0 }, steps.map { it.asJsonObject.get("state").asInt })
        // totalSteps 与「没有不合格段」那次逐值相同：步骤行的 state 从没变过。
        assertEquals("90", disqualified.signFields["totalSteps"])
        assertEquals(qualified.signFields["totalSteps"], disqualified.signFields["totalSteps"])
        assertEquals(90, JsonParser.parseString(disqualified.bodyJson).asJsonObject.get("totalSteps").asInt)

        val qualifiedSpeeds = JsonParser.parseString(
            JsonParser.parseString(qualified.envelopeJson).asJsonObject.plain("speed_json"),
        ).asJsonArray
        assertEquals(List(speedRows.size) { 0 }, qualifiedSpeeds.map { it.asJsonObject.get("state").asInt })
    }

    /**
     * The whole-run-pace overload `RunReportBuilder.calorie` — the **legacy** shape, kept only for
     * callers with no 10-second rows. The live path no longer signs it (see
     * `RunReportBuilderCalorieTest`); these numbers are the whole-run formula at the *rounded* met
     * (`OooO0Oo`'s `Math.rint(met * 10) / 10`), and are here to pin the rounding, not to claim the
     * packet uses them.
     *
     * Live shape (6168 m in 2609 s = 7.0498 min/km, `< 10` branch `33/7.0498 + 4.1` = 8.781 →
     * **8.8** met after rint, 0.7247 h): 67 kg → 427, 54 kg → 344, an explicit 70 kg → 446.
     * Without the rint these were 426 / 343 / 445.
     *
     * Every expectation is arithmetic done here from the formula, not an echo of the builder.
     */
    @Test
    fun theWholeRunPaceOverloadRoundsTheMetBeforeMultiplying() {
        assertEquals(427, RunReportBuilder.calorie(profileWeightKg = 0.0, male = true, distanceMeters = 6_168.0, durationSeconds = 2_609L))
        // No weight and not male → the 54 kg fallback.
        assertEquals(344, RunReportBuilder.calorie(profileWeightKg = 0.0, male = false, distanceMeters = 6_168.0, durationSeconds = 2_609L))
        // A profile weight wins over both fallbacks.
        assertEquals(446, RunReportBuilder.calorie(profileWeightKg = 70.0, male = false, distanceMeters = 6_168.0, durationSeconds = 2_609L))
        // 2 km in 30 min is 15 min/km, the walking branch: 1 + 33.6/15 = 3.24 → 3.2 met; * 67 * 0.5 h
        assertEquals(107, RunReportBuilder.calorie(profileWeightKg = 0.0, male = true, distanceMeters = 2_000.0, durationSeconds = 1_800L))
        // 3 km in 33 min is 11 min/km, the middle branch: 102/11 - 3.7 = 5.5727 → 5.6 met; * 67 * 0.55 h
        assertEquals(206, RunReportBuilder.calorie(profileWeightKg = 0.0, male = true, distanceMeters = 3_000.0, durationSeconds = 1_980L))
        // Without a distance there is no speed, and the dex's guard yields 0.
        assertEquals(0, RunReportBuilder.calorie(profileWeightKg = 0.0, male = true, distanceMeters = 0.0, durationSeconds = 2_609L))
    }

    /**
     * The live packet's `calorie` is the **per-10-second accumulation**, not the whole-run average.
     * With no rows it is 0 — the official client would have written no `RunConsumption` row either,
     * so `COALESCE(MAX(total_kcal), 0)` reads 0 (`RunConsumptionDao_Impl.java:105`).
     */
    @Test
    fun theBodyAndTheSignedMapCarryTheSameCalorieFigure() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals(body.get("calorie").asInt.toString(), report.signFields["calorie"])
        // The default fixture has no 10-second rows → no segment was ever saved → 0.
        assertEquals(0, body.get("calorie").asInt)

        // With rows, both writers still see the same single value. The wall clock stops at the
        // last row's end (3 rows × 10 s) — 4 km in 30 s would be a car, not a run.
        val withRows = RunReportBuilder.build(
            input(
                speedPerTenSec = speedRows,
                durationMillis = 30_000L,
                stopMillis = 1_761_792_000_000L + 30_000L,
            ),
            rrid = "0",
        )
        val withRowsBody = JsonParser.parseString(withRows.bodyJson).asJsonObject
        assertTrue("three rows must burn something", withRowsBody.get("calorie").asInt > 0)
        assertEquals(withRowsBody.get("calorie").asInt.toString(), withRows.signFields["calorie"])
    }

    @Test
    fun bothHashesAreComputedOverTheSameFieldMap() {
        val report = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(RunUploadSigner.originalSign(report.signFields), report.originalSign)
        assertEquals(RunUploadSigner.signature(report.signFields), report.signature)
    }

    @Test
    fun theBodyIsTheFormatEntityAsTheRealTimePathLeavesIt() {
        val body = JsonParser.parseString(RunReportBuilder.build(input(), rrid = "0").bodyJson).asJsonObject

        assertEquals("", body.get("allLocJson").asString)
        assertEquals(1, body.get("sportType").asInt)
        assertEquals(true, body.get("more").asBoolean)
        assertEquals(false, body.get("isUpload").asBoolean)
        assertEquals(0, body.get("minSteps").asInt)
        assertEquals(0, body.get("maxRunTime").asInt)
        assertEquals(-1, body.get("themeId").asInt)
        assertEquals(0, body.get("roomId").asInt)
        assertNotNull(body.get("stepsPerTenSec"))
        assertNotNull(body.get("speedPerTenSec"))
        assertTrue(body.get("stepsPerTenSec").asJsonArray.isEmpty)
        // `CreditRunPIml.getSportRecord` always calls `setSegmentJson`, which stores "" for a null
        // list — the key is present on every real-time packet. Only the history builder sends no
        // segment data, and even it leaves the key in place.
        assertEquals("", body.get("segmentJson").asString)

        // `setFivePointJson(Gson.toJson(PointJsonEntity))`: the body carries that text, not the bare
        // array the earlier builds wrote (which the real-time path never produces).
        val point = JsonParser.parseString(body.get("fivePointJson").asString).asJsonObject
        assertEquals(
            listOf("fivePointJson", "freedomShowFence", "geoFencesJson", "runAreaId", "useZip"),
            point.keySet().toList(),
        )
        assertEquals(
            point.toString(),
            JsonParser.parseString(
                JsonParser.parseString(RunReportBuilder.buildEnvelope(input(), rrid = "0"))
                    .asJsonObject.plain("fixed_point_json"),
            ).toString(),
        )

        // The two hashes are written back into the body before it is serialised.
        assertEquals(RunUploadSigner.originalSign(RunReportBuilder.build(input(), rrid = "0").signFields), body.get("originalSign").asString)
    }

    /**
     * `BaseRunPImpl.uploadEntity` posts `SportRecord.selMinRunTime` as `selRunTime` for every sport
     * type but 4, and the server compares it with the run clock. The earlier builds hardcoded 0,
     * which is the value only the history builder (`RunUploadHelper:262`) sends.
     */
    @Test
    fun selRunTimeIsTheRulesMinRunTimeNotZero() {
        val report = RunReportBuilder.build(input(selRunTime = 600), rrid = "0")
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("600", report.signFields["selRunTime"])
        assertEquals(600, body.get("selRunTime").asInt)
    }

    /**
     * `CreditRunPIml.getSportRecord`: `mStatus != 1` → `complete = false` plus the status machine's
     * reason. A run that came up short is described as such instead of being claimed complete.
     */
    @Test
    fun aShortRunIsSignedAsIncompleteWithItsReason() {
        val report = RunReportBuilder.build(
            input(complete = false, unCompleteReason = 3),
            rrid = "0",
        )
        val body = JsonParser.parseString(report.bodyJson).asJsonObject

        assertEquals("false", report.signFields["complete"])
        assertEquals("3", report.signFields["unCompleteReason"])
        assertEquals(false, body.get("complete").asBoolean)
        assertEquals(3, body.get("unCompleteReason").asInt)
    }

    // ---- OBS object key ---------------------------------------------------

    @Test
    fun theObjectKeyIsTypeStartHourUuid() {
        val report = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(
            "run_data/2025103010/0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f.json",
            report.objectKey,
        )
    }

    // ---- totalAscent / 行 flag / 行 state ----------------------------------

    /** 沿子午线每 60 s 一点，只改海拔；默认 [Double.NaN] 表示平台没给海拔。 */
    private fun samplesWithAltitudes(vararg altitudes: Double): List<TrackSample> =
        altitudes.mapIndexed { index, altitude ->
            TrackSample(
                GeoPoint(30.5 + index * 0.000_45, 114.4, CoordinateSystem.GCJ02),
                1_761_792_000_000L + index * 60_000L,
                5f,
                altitudeMeters = altitude,
            )
        }

    /**
     * `core/o0000oo.java`: 逐点取 `median(prev, cur, next)` 构造包络，再取 `(int)(max - min)`。
     * 原始序列 10 → 20 → 12 → 30 → 14 直接取极差是 20，中位数包络把它压成
     * [10, 12, 20, 14, 14]，极差 10——这也正好拆穿了「写死 0」。
     */
    @Test
    fun totalAscentIsTheSpreadOfTheMedianEnvelope() {
        assertEquals(10, RunReportBuilder.totalAscent(samplesWithAltitudes(10.0, 20.0, 12.0, 30.0, 14.0)))
        // 两点时首尾都用自身补位，包络就是原值本身：5 → 8，极差 3。
        assertEquals(3, RunReportBuilder.totalAscent(samplesWithAltitudes(5.0, 8.0)))
    }

    /** 官方 `(int)` 是向零截断：123.9 m 签成 123，不是四舍五入的 124。 */
    @Test
    fun totalAscentTruncatesTowardZeroInsteadOfRounding() {
        assertEquals(123, RunReportBuilder.totalAscent(samplesWithAltitudes(100.0, 223.9)))
    }

    /**
     * 列表为 null/空/单点时官方直接返回 0；全 NaN 的输入按 [RunReportBuilder.bdAOf] 全部变成
     * 0.0，包络也是全 0，极差仍是 0——不是靠「跳过」得到的。
     */
    @Test
    fun totalAscentIsZeroForTooFewOrAltitudeLessSamples() {
        assertEquals(0, RunReportBuilder.totalAscent(emptyList()))
        assertEquals(0, RunReportBuilder.totalAscent(samplesWithAltitudes(100.0)))
        assertEquals(0, RunReportBuilder.totalAscent(samplesWithAltitudes(Double.NaN, Double.NaN, Double.NaN)))
    }

    /**
     * 缺海拔的点在行里写的是 `0.0`，`totalAscent` 必须用同一批值算（不会再「跳过」）。
     *
     * 5 → NaN → 9 → NaN → 7 的 bdA 序列是 [5, 0, 9, 0, 7]，中值包络
     * `[5, 5, 0, 7, 7]`，极差 **7**。旧实现跳过 NaN 得到 [5, 9, 7]、包络 [5, 7, 7]、极差 2，
     * 与行里写出去的 0.0 自相矛盾。
     */
    @Test
    fun totalAscentTreatsAltitudeLessSamplesAsTheZeroItWritesIntoTheRows() {
        assertEquals(
            7,
            RunReportBuilder.totalAscent(
                samplesWithAltitudes(5.0, Double.NaN, 9.0, Double.NaN, 7.0),
            ),
        )
    }

    /**
     * 行 `bdA` 与 [RunReportBuilder.totalAscent] 用的是同一个 [RunReportBuilder.bdAOf]：把行里
     * 实际写出去的 bdA 序列拿回来当作海拔重新喂给 `totalAscent`，结果必须相等。这条断言让两处
     * 口径分叉时测试直接失败，而不是靠注释约定。
     */
    @Test
    fun totalAscentEqualsTheAscentOfTheRowsOwnBdAValues() {
        val fixtures = listOf(
            samplesWithAltitudes(10.0, 20.0, 12.0, 30.0, 14.0),
            samplesWithAltitudes(5.0, Double.NaN, 9.0, Double.NaN, 7.0),
            samplesWithAltitudes(Double.NaN, 5.0, 5.0),
        )
        for (samples in fixtures) {
            val rows = JsonParser.parseString(
                RunReportBuilder.build(
                    input(distanceMeters = 200.0, durationMillis = 240_000L, samples = samples),
                    rrid = "0",
                ).locJson,
            ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

            val fromRows = samples.indices.map { index ->
                samples[index].copy(altitudeMeters = rows[index].asJsonObject.get("bdA").asDouble)
            }
            assertEquals(RunReportBuilder.totalAscent(samples), RunReportBuilder.totalAscent(fromRows))
        }
    }

    /** 平坦（含全部为负海拔）没有高差，`coerceAtLeast(0.0)` 保证结果不会是负数。 */
    @Test
    fun totalAscentIsZeroOnFlatTerrainEvenBelowSeaLevel() {
        assertEquals(0, RunReportBuilder.totalAscent(samplesWithAltitudes(50.0, 50.0, 50.0)))
        assertEquals(0, RunReportBuilder.totalAscent(samplesWithAltitudes(-20.0, -20.0, -20.0)))
    }

    /**
     * 行 `bdA` 是 `AMapLocation.getAltitude()` 的原样回显（`BaseRunPImpl.java:2392`）：有海拔就写
     * 该值，平台没给（NaN）就写 0.0——与官方「高德在非 GPS 点返回 0」同形，不伪造测量值。
     * [RunReportBuilder.totalAscent] 用的也是同一个 `bdAOf`，两处口径一致。
     */
    @Test
    fun eachRowEchoesTheSampleAltitudeAsBdAAndUsesZeroWhenMissing() {
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(
                    distanceMeters = 200.0,
                    durationMillis = 240_000L,
                    samples = samplesWithAltitudes(12.5, Double.NaN, -3.25),
                ),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(12.5, rows.get(0).asJsonObject.get("bdA").asDouble, 0.0)
        assertEquals(0.0, rows.get(1).asJsonObject.get("bdA").asDouble, 0.0)
        assertEquals(-3.25, rows.get(2).asJsonObject.get("bdA").asDouble, 0.0)
    }

    /** 计算出的爬升要同时进入签名 map 和请求体；没有海拔的默认 fixture 仍然签 0。 */
    @Test
    fun thePacketSignsTheComputedTotalAscentInBothPlaces() {
        val climbed = RunReportBuilder.build(
            input(
                distanceMeters = 200.0,
                durationMillis = 240_000L,
                samples = samplesWithAltitudes(10.0, 20.0, 12.0, 30.0, 14.0),
            ),
            rrid = "0",
        )
        assertEquals("10", climbed.signFields["totalAscent"])
        assertEquals(10, JsonParser.parseString(climbed.bodyJson).asJsonObject.get("totalAscent").asInt)

        val noAltitude = RunReportBuilder.build(input(), rrid = "0")
        assertEquals("0", noAltitude.signFields["totalAscent"])
        assertEquals(0, JsonParser.parseString(noAltitude.bodyJson).asJsonObject.get("totalAscent").asInt)
    }

    /**
     * 行 `state` 是屏幕状态码：官方默认 1（亮屏），从不写 0（plugin/OooOOO0.java:249-259）。
     * 行 `flag` 是整场恒定的 `SportRecord.timestamp`，即服务器校时的开跑时刻。
     */
    @Test
    fun everyRowCarriesScreenStateOneAndTheRunsTimestampAsFlag() {
        val rows = JsonParser.parseString(RunReportBuilder.build(input(), rrid = "0").locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals(samples.size, rows.size())
        for (row in rows) {
            assertEquals(1, row.asJsonObject.get("state").asInt)
            assertEquals(1_761_792_000_000L, row.asJsonObject.get("flag").asLong)
        }
    }

    // ---- 行字段：真数（count / bdG / radius / bdS）-------------------------

    /**
     * `count` 是 `AMapLocation.getSatellites()`（参与定位的卫星数），不是 0：
     * 样本的 [TrackSample.satellites] 原样写进每一行；平台没报时是 0。
     */
    @Test
    fun eachRowCarriesTheSamplesRealSatelliteCount() {
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(
                    samples = listOf(
                        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f, satellites = 12),
                        TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f, satellites = 0),
                        TrackSample(GeoPoint(30.5018, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f, satellites = 17),
                    ),
                ),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(listOf(12, 0, 17), rows.map { it.asJsonObject.get("count").asInt })
    }

    /**
     * `bdG` 是接收机给的档位，三档都由真机统计定住：GPS 定点且有 4 颗以上卫星写
     * `GPS_ACCURACY_GOOD`（1，12401 行），卫星只有 2、3 颗的 GPS 定点接收机给不出档位，写 `0`
     * （24 条共 8 行，同一版本 7 行），非 GPS 定点写 `-1`（70 行）。它**不是**由精度派生的：
     * 同一行 `radius` 变化时 `bdG` 不变，也不出现旧实现那些按精度猜的 0/2 值。
     */
    @Test
    fun bdGIsTheFixesGradeAndNeverDerivedFromAccuracy() {
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(
                    samples = listOf(
                        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 2f, satellites = 12),
                        TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 45f, satellites = 30),
                        TrackSample(GeoPoint(30.5018, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, Float.NaN, satellites = 3),
                        TrackSample(
                            GeoPoint(30.5027, 114.4, CoordinateSystem.GCJ02),
                            1_761_792_180_000L,
                            30f,
                            satellites = 0,
                            // `AMapLocation.getLocationType()`：4 = 网络定位，没有精度档位。
                            locType = 4,
                        ),
                    ),
                ),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(listOf(1, 1, 0, -1), rows.map { it.asJsonObject.get("bdG").asInt })
    }

    /**
     * 精度未知时 `radius` 写哨兵 `-1f`（「没有测量」），不写 `0f`——0 在回放打分里是「精度 0 米」
     * 的满分档。已知精度原样写。
     */
    @Test
    fun anUnknownAccuracyIsWrittenAsTheMinusOneSentinel() {
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(
                    samples = listOf(
                        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 7.5f),
                        TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, Float.NaN),
                    ),
                ),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(7.5, rows[0].asJsonObject.get("radius").asDouble, 0.0)
        assertEquals(-1.0, rows[1].asJsonObject.get("radius").asDouble, 0.0)
    }

    /**
     * `bdS` 的分母是「距上一个**已接收**点」的时间，与分子 `step` 的基线一致（`previous` 是行里
     * 的前一个点，被拒点也算已接收）。首行与恢复基线行没有上一段，写 0f。
     *
     * 两条 ~100 m 的跳，每跳 60 s：两行都应是 100.08 / 60 ≈ 1.668 m/s；若分母是「距首点」，末行会
     * 被摊成一半。恢复点（type 8）与紧跟其后的一行按同样规则重新起算。
     */
    @Test
    fun bdSUsesTheGapToThePreviousReceivedPointNotToTheFirstOne() {
        val rows = JsonParser.parseString(
            RunReportBuilder.build(
                input(
                    samples = listOf(
                        TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f),
                        TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, 4f),
                        TrackSample(GeoPoint(30.5018, 114.4, CoordinateSystem.GCJ02), 1_761_792_120_000L, 6f),
                        TrackSample(
                            GeoPoint(30.5027, 114.4, CoordinateSystem.GCJ02),
                            1_761_792_180_000L,
                            6f,
                            startsNewSegment = true,
                            rowType = TrackSample.TYPE_RESUMED,
                        ),
                    ),
                ),
                rrid = "0",
            ).locJson,
        ).asJsonObject.get("allLocJson").asString.let { JsonParser.parseString(it).asJsonArray }

        assertEquals(0.0, rows[0].asJsonObject.get("bdS").asDouble, 0.0)
        val firstHop = rows[1].asJsonObject.get("bdS").asDouble
        assertTrue(firstHop > 1.6 && firstHop < 1.7)
        // 末行不是恢复行，且分母只看前一个点 → 与上一跳同速，而不是被首点时间摊薄。
        assertEquals(firstHop, rows[2].asJsonObject.get("bdS").asDouble, 1e-6)
        // 恢复行是新基线，没有「上一段」。
        assertEquals(0.0, rows[3].asJsonObject.get("bdS").asDouble, 0.0)
    }

    // ---- sign material -----------------------------------------------------

    /**
     * The trace line's digest is only worth anything if `signMaterial` is a faithful, order-keeping
     * spelling of the map the signer consumes: insertion order, verbatim values, an empty value as
     * `k=` rather than `null`, and no newline.
     */
    @Test
    fun signMaterialKeepsTheMapsOwnOrderAndRendersEmptyValuesAsBareEquals() {
        val fields: Map<String, String?> = linkedMapOf(
            "uuid" to "abc",
            "address" to "",
            "geeToken" to null,
            "avgPower" to "174",
        )

        assertEquals("uuid=abc&address=&geeToken=&avgPower=174", RunReportBuilder.signMaterial(fields))
        assertFalse(RunReportBuilder.signMaterial(fields).contains('\n'))
        // Deliberately not sorted: `avgPower` sorts before `address`, and it must stay last.
        assertFalse(RunReportBuilder.signMaterial(fields).startsWith("address="))
    }

    /**
     * On the real packet: the material's key order is the map's, which is
     * `UploadSignEntity`'s declaration order (`signFields` is a `LinkedHashMap`), and the values are
     * the ones that were hashed.
     */
    @Test
    fun signMaterialReproducesTheSignedPairsInDeclarationOrder() {
        val report = RunReportBuilder.build(input(), rrid = "0")
        val mapKeys = report.signFields.keys.toList()
        val materialKeys = RunReportBuilder.signMaterial(report.signFields)
            .split('&')
            .map { pair -> pair.substringBefore('=') }

        assertEquals(listOf("address", "avgPower", "avgStepFreq", "calorie", "complete"), mapKeys.take(5))
        assertEquals(mapKeys, materialKeys)
        assertTrue(
            RunReportBuilder.signMaterial(report.signFields).startsWith(
                // `calorie=0`: this fixture has no 10-second rows, so no segment was saved.
                "address=&avgPower=174&avgStepFreq=117&calorie=0&complete=true&" +
                    "errorCode=-999&faceCheck=0&geeToken=&getPrize=false&goalId=0&policy=1&",
            ),
        )
    }

    /** The digest is stable for the same values and moves when any value does. */
    @Test
    fun signMaterialDigestIsStableAndValueSensitive() {
        val fields = linkedMapOf("address" to "", "avgPower" to "174", "geeToken" to "", "uuid" to "abc")

        // sha256("address=&avgPower=174&geeToken=&uuid=abc")[:16], computed with python3 hashlib.
        assertEquals("ea9575ee1d3e3f53", RunReportBuilder.signMaterialDigest(fields))
        assertEquals(
            RunReportBuilder.signMaterialDigest(fields),
            RunReportBuilder.signMaterialDigest(linkedMapOf("address" to "", "avgPower" to "174", "geeToken" to "", "uuid" to "abc")),
        )
        assertEquals(16, RunReportBuilder.signMaterialDigest(fields).length)
        assertTrue(RunReportBuilder.signMaterialDigest(fields).matches(Regex("[0-9a-f]{16}")))
        assertTrue(
            RunReportBuilder.signMaterialDigest(fields)
                != RunReportBuilder.signMaterialDigest(fields + ("avgPower" to "175")),
        )
    }

    /**
     * The comparison the field repro relies on: the same run built twice signs the same values, so
     * a second `-10000` with an unchanged digest cannot be blamed on a packet that drifted.
     */
    @Test
    fun aRebuiltPacketHasTheSameSignDigest() {
        val first = RunReportBuilder.build(input(), rrid = "0")
        val second = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(first.bodyJson, second.bodyJson)
        assertEquals(
            RunReportBuilder.signMaterialDigest(first.signFields),
            RunReportBuilder.signMaterialDigest(second.signFields),
        )
        assertTrue(
            RunReportBuilder.signMaterialDigest(first.signFields)
                != RunReportBuilder.signMaterialDigest(
                    RunReportBuilder.build(input(distanceMeters = 6_169.0), rrid = "0").signFields,
                ),
        )
    }

    // ---- helpers ----------------------------------------------------------

    private fun com.google.gson.JsonObject.plain(key: String): String {
        val raw = Base64.getDecoder().decode(get(key).asString)
        return GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
