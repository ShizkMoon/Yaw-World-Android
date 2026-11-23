package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.CoordinateTransforms
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.AnalysisLap
import com.campusrun.client.data.run.track.AnalysisLaps
import com.campusrun.client.data.run.track.AnalysisSegment
import com.campusrun.client.data.run.track.AnalysisSegments
import com.campusrun.client.data.run.track.RowPoint
import com.campusrun.client.data.run.track.RowSeries
import com.campusrun.client.data.run.track.SegmentClock
import com.campusrun.client.data.run.track.SegmentSettlement
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TenSecondRows
import com.campusrun.client.data.run.track.TrackMath
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.queueNumAt
import com.campusrun.client.data.run.track.useMobilityToolsOf
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.math.ceil
import kotlin.math.roundToLong

/** One checkpoint as the server sent it (GCJ-02) plus whether this run reached it. */
data class RunFivePoint(
    val id: Int,
    val name: String,
    val gcj02: GeoPoint,
    val isFixed: Boolean,
    val passed: Boolean,
    /** Index in the server's `pointsResModels[]`; `FivePoint.compareTo` orders the run by it. */
    val position: Int,
)

/**
 * Everything `save/record` needs that the client cannot invent: the track, the server-issued run
 * context (unid, policy, selected distance, checkpoint set) and the two epoch timestamps.
 */
data class RunReportInput(
    val uuid: String,
    val uid: Int,
    val unid: Int,
    /** 上传的 `startTime`：服务器钟校准后的开跑时刻（`SportRecord.createTime`）。 */
    val startMillis: Long,
    /**
     * 每行 `flag` 与 `fivePointJson.flag` 的值：**开跑那一刻**落库的 `SportRecord.timestamp`，
     * 整场恒定，不随 [startMillis] 的校准而改（官方 `Oooo0o(long)` 只动 `createTime`）。
     * 缺省等于 [startMillis]，只给「没有单独记下原始开跑时刻」的旧构造用。
     */
    val flagMillis: Long = startMillis,
    val stopMillis: Long,
    /**
     * 暂停已扣除的跑步时长，毫秒；来自 `SavedRun.durationMillis`（会话的 `accumulatedMillis`），
     * 与官方 `SportRecord.getTotalTime()` 同口径——秒计数器只在跑步时 +1，暂停不推进。
     *
     * `null` 表示这份输入根本没有跑步计时（只给了两个墙钟时间的旧构造、0.3.0 之前没有落盘
     * `durationMillis` 的行）。为 null 或 ≤ 0 时 [RunReportBuilder.durationSeconds] 才回退到
     * 墙钟跨度，理由与触发条件写在那里。
     */
    val runDurationMillis: Long? = null,
    val samples: List<TrackSample>,
    val distanceMeters: Double,
    val totalSteps: Int,
    /**
     * `SportRecord.address`：轨迹起点的逆地理结果，`省+市+区` 直接拼接（`gaode/OooO.java:19-29`）。
     * 官方在定位回调里写一次，逆地理失败就是空串；本客户端由 [com.campusrun.client.data.location.ReverseGeocoder]
     * 在入队后、建包前现算，算不出来照发空串，不阻塞上传。正文与签名读同一个值。
     */
    val address: String = "",
    val fivePoints: List<RunFivePoint> = emptyList(),
    /** `SportRecord.geoFencesJson`: the selected area's fences exactly as the server sent them. */
    val geoFencesJson: String = "",
    val runAreaId: Int = -1,
    val freedomElectronicFence: Boolean = false,
    val selDistance: Int,
    val policy: Int,
    /**
     * `SportRecord.selMinRunTime`: the rule's `minRunTime`, which the real-time packet posts back as
     * `selRunTime`. `BaseRunPImpl.uploadEntity` sets it from the record for every sport type but 4
     * (free run); only the history builder hardcodes 0.
     */
    val selRunTime: Int = 0,
    /**
     * `RunRuleModel.timeInterval` in seconds, read from the run's own record
     * (`SavedRun.launch` → `RunReportInput`), never from today's rule — the rule may have changed
     * since the run. It is the length of one official analysis segment, and therefore what decides
     * every row's `queueNum` (`SegmentClock` for the rows, `queueNumAt` for the 10-second arrays).
     * 0 means the server sent none, which the official
     * client treats exactly like `< 10`: no segmentation, `queueNum` stays 0. Never a guessed 10.
     */
    val timeIntervalSeconds: Int = 0,
    /**
     * `SportRecord.complete`, from `CreditRunPIml.getSportRecord`: true only when the run's status
     * machine reached `mStatus == 1`. The server reads this to know whether the run met the rule.
     */
    val complete: Boolean = true,
    /** `SportRecord.unCompleteReason`; 0 when [complete] is true or the status maps to nothing. */
    val unCompleteReason: Int = 0,
    /**
     * `SportRecord.unauthorized`：`OooOo.java:448` 在建记录时算一次，
     * = `(ACTIVITY_RECOGNITION && MANAGE_EXTERNAL_STORAGE && ACCESS_BACKGROUND_LOCATION 全 granted) ? 0 : 1`
     * （权限清单 `XxPermissionHelper.java:269-275` 的 `OooO0oO(false)` + 额外的后台定位）。
     * **不是**开关，也不是「有权限 = 1」；由 [UploadPermissions.unauthorized] 从权限实况算出来。
     * 正文与签名读同一个值，缺省 0 只给不读权限的旧构造和测试用。
     */
    val unauthorized: Int = 0,
    val roomId: Int = 0,
    /** Stored default of `run_themeId` in the official app. */
    val themeId: Int = -1,
    val goalId: Int = 0,
    /** 1 = scored campus run (every live record); 4 = free run; 3 = room. */
    val sportType: Int = RunReportBuilder.SPORT_TYPE_SCORED,
    /** Profile weight, drives `avgPower` and `calorie`; 0 means "unknown" and the dex's fallback applies. */
    val weightKg: Double = 0.0,
    /** `UserInfo.sex == 1`; picks which weight fallback applies when [weightKg] is 0. */
    val male: Boolean = false,
    /**
     * `step_freq_json` 的行：本场跑步每满 10 个跑步秒一行，来自 `SavedRun.stepsPerTenSec`。
     * 空列表就是官方在不足 10 秒时的 `[]`，不是「没实现」。
     */
    val stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
    /** `speed_json` 的行，与 [stepsPerTenSec] 逐行对应同一个 10 秒窗口。 */
    val speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
    /**
     * `RunRuleModel.unqualifiedRate`（%）：`UploadFormatEntity.java:488` 的
     * `((int) ((i3 / size) * 100.0f)) >= unqualifiedRate` 里那个门限。
     *
     * 0 = 没读到规则（官方字段默认值也是 0）。此时非空分段表的百分比 ≥ 0 恒成立，只要
     * [openTimeInterval] 为真就置 1——这是官方在「规则缺失」时的字面结果，不是我们挑的默认值。
     * 线上规则正常时它是 30，不是 0。
     */
    val unqualifiedRate: Int = 0,
    /**
     * `SportRecord.isOpenTimeInterval()` = `timeInterval >= 10`（`SportRecord.java:263-265`）。
     *
     * 与 [timeIntervalSeconds] 同源，但不直接复用它：线上规则可能把 `timeInterval` 调成 0 而
     * 记录里仍留着建记录那一刻的值，两个字段在官方也是分开存的。false ⇒ `useMobilityTools`
     * 恒 0（`UploadFormatEntity.java:488` 的 `z` 项）。
     */
    val openTimeInterval: Boolean = false,
    /** `RunRuleModel.stepBottom`（每 10 秒步数门限）；> 0 时改写 `avgStep <= 0` 的分段行。 */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel`；`== 1` 时 `useMobilityTools` 只数 256/131017 两种状态。 */
    val intervalStepModel: Int = 0,
    /** `RunRuleModel.speedStandard`；分段行的 `speedStandard` 列，也是 131017 行的比较基准。 */
    val speedStandard: Int = 0,
    /**
     * `RunRuleModel.speedTop`（min/km）：分析分段 `state` 的 256 位（配速过快）的比较基准。
     * `OooO0oO` 的段配速就是这个单位，不换算。0 = 服务端没给。
     */
    val speedTop: Double = 0.0,
    /**
     * `RunRuleModel.stepTop`：`> 0` 是「要不要判步频」的开关（`OooO00o.java:169-176`），
     * 131072 位比较的却是 [stepBottom]。0 = 服务端没给，于是永不判步频。
     */
    val stepTop: Int = 0,
)

/** The three artifacts of one upload, produced together so they cannot disagree. */
data class RunReport(
    val bodyJson: String,
    val envelopeJson: String,
    val objectKey: String,
    val signFields: Map<String, String>,
    val originalSign: String,
    val signature: String,
    val locJson: String,
    val distanceMeters: Double,
    val durationSeconds: Long,
)

/**
 * Builds the upload packet of `POST api/v70260/runnings/save/record`.
 *
 * Reconstructed from `mvi/sport/helper/RunUploadHelper.java:160-401` (`buildUploadData`),
 * `core/o0Oo0oo.java:74-176` (the 11-key OBS envelope), `entity/UploadFormatEntity.java`,
 * `entity/database/MyLocation.java` and `entity/LocJsonEntity.java`.
 *
 * Datum contract — settled from the dex, and load-bearing because a wrong tag moves a point ~1 km:
 *
 * - `MyLocation.gLat/gLng` are GCJ-02 (`RunStartViewModel.handleRunData` passes AMap's
 *   coordinates); `lat/lng` are BD-09 and stay at their -1 default, which is why every original
 *   run row carries `"lat":-1`.
 * - `FivePoint.lat/lon` are BD-09 and `glat/glon` GCJ-02: the five points the server hands out
 *   have a `lon/lat` that the standard BD-09→GCJ-02 transform maps back onto the accompanying
 *   `glon/glat` to within 1e-6° (docs/17 §1.3: `SWFixedPoint` passes `(lat, lon, glat, glon)`
 *   as `(gLat, gLon, bLat, bLon)`).
 *
 * Cumulative totals are spread along the polyline so the last row's `totalDis/totalTime` equal the
 * signed values exactly — `buildUploadData` overwrites both from the last row, so they must agree.
 */
object RunReportBuilder {
    /** `sportType=1` is the scored campus run; every live record returns 1. */
    const val SPORT_TYPE_SCORED = 1

    /** The OBS prefix a run packet lives under (`ObsClient.OooOO0o()`). */
    const val OBJECT_PREFIX = "run_data"

    /** `UploadFormatEntity`'s default; the real-time path never overwrites it. */
    private const val ERROR_CODE_UNCHECKED = -999

    /**
     * 行 `bdG` 的取值：高德 `AMapLocation.GPS_ACCURACY_UNKNOWN = -1`（公开常量）。
     *
     * 本客户端拿不到 `getGpsAccuracyStatus()` 的等价物，所以每一行都如实写「未知」。**不要**
     * 改回按精度猜的 1/2：那是编数据，且把精度重复计进了第二个维度。
     *
     * 行里写「未知」，本机收点判定则按「未知按最差算」取该维度的最低档 15 分
     * （[com.campusrun.client.data.run.track.TrackPointScore.GPS_STATUS_POINTS]）—— 两者说的是
     * 同一件事，不是两个值。
     *
     * 真机记录把这一列的真实分布给出来了：GPS 定点（`locType = 1`）全部是 `1`，`-1` 只出现在
     * `locType = 4/5` 的补点行上（1231 行 `1`、10 行 `-1`，三条记录无其他取值）。所以这一列按
     * **定位源**取值：GPS 定点写 `GPS_ACCURACY_GOOD`，非 GPS 写 `BDG_UNKNOWN`。这是官方同一个
     * 映射，不是按精度猜等级——精度仍只进 `radius` 一列。
     */
    private const val BDG_UNKNOWN = -1

    /** `AMapLocation.getGpsAccuracyStatus()` 的 `GPS_ACCURACY_GOOD` 一档。 */
    private const val GPS_ACCURACY_GOOD = 1

    /**
     * 同一列的第三档：卫星少于 [WEAK_FIX_SATELLITES] 的 GPS 定点，接收机给不出定级。
     *
     * 真机 8 行是 0，全部是被拒行、`count` 只有 2 或 3；12401 行 `count > 3` 的 GPS 行全是 1。
     * 2026-05 之后那 10 条里有 7 行（1309384093 一行、1311029149 六行），所以这一档在同一版本
     * 里是常态，不是旧版本的残留。
     */
    private const val BDG_NO_GRADE = 0

    /** 低于这个卫星数，GPS 定点不再有精度档位。最小观测值 2、最大 3。 */
    private const val WEAK_FIX_SATELLITES = 4

    /** `AMapLocation.getLocationType()` 的 GPS 档：1 = 卫星定位，4 = 网络，5 = 离线缓存。 */
    private const val LOCATION_TYPE_GPS = 1

    /** 行 `radius` 在精度未知时的哨兵值，语义同 [ERROR_CODE_UNCHECKED]：-1 = 这个值没有测量。 */
    private const val RADIUS_UNKNOWN = -1f

    /** `o0000O0O.OooO0O0()`: 67 kg when `UserInfo.sex == 1`, 54 kg otherwise. */
    private const val MALE_FALLBACK_WEIGHT_KG = 67.0
    private const val OTHER_FALLBACK_WEIGHT_KG = 54.0

    /**
     * `BaseRunPImpl.timeChanged` 里 calorimetry 的步长：`while (time >= lastConsumptionTime + 10)`，
     * 每次 `OooO0OO(mTotalTime, mTotalDis, 10)`。恒为 10，不随规则变化。
     */
    private const val SEGMENT_SECONDS = 10L

    /**
     * 尾段（`durationSeconds` 不是 10 的整数倍时剩下的零头）算不算进 `calorie`。
     *
     * **默认 false**，证据是打包取值：`RunConsumptionDao_Impl.java:105` 的
     * `SELECT COALESCE(MAX(total_kcal), 0) …` 只看到落库的 10 秒点，尾段从没进过库。
     *
     * 反方口径也成立 —— 若官方结束时补算一次，尾段就该进 `totalConsumptionKcal`；那一步在
     * jadx 树里没有证据，只能靠一次官方端样本对照定论。要试另一边，把它改成 `true`（并跑
     * `RunReportBuilderCalorieTest` 里尾段那条用例的新期望）。
     *
     * 故意不设为 private：单测要能读到它、断言当前口径，改口径时不用猜是哪个分支在起作用。
     */
    internal const val TAIL_SEGMENT_INCLUDED = false

    /**
     * The dex's lower bound for trusting the rows' accumulated `totalTime` (`RunUploadHelper`
     * line 196). Kept because it is the value that decides "a real run, not a stray fix".
     */
    const val MIN_ROW_DURATION_SECONDS = 30L

    /**
     * `status` 的默认值，即 `CreditRunPIml.java:531` 写下去的那个数：
     * `uploadEntity.setStatus(o00OoO0o.OooO0OO.OooO0oO())`。
     *
     * 取值依据（2026-11-02 核对）：`analysis/jadx-entity/sources/o00OoO0o/OooO0OO.java:6` 的
     * `OooOOOO` **没有初始化**（0），`:45-47` 的 `OooO0oO()` 读的就是它；对整个 APK 做
     * `sget/putstatic Lo00OoO0o/OooO0OO;->OooOOOO` 检索，全仓只有 `OooO0oO()` 一处 `sget`，
     * **没有任何 putstatic**。所以默认值是 0；但它是**默认值**，不是最终值——`useMobilityTools == 1`
     * 时它会被改成 1，见 [statusOf]。
     */
    private const val LIVE_RUN_STATUS = 0

    /**
     * 正文与签名的 `status`：默认 [LIVE_RUN_STATUS]，但 `useMobilityTools == 1` 时必为 1。
     *
     * `CreditRunPIml.java:531` 先写默认值，`:552` 又调
     * `setSegmentJson(analysisList, unqualifiedRate, openTimeInterval)`，而
     * `entity/UploadFormatEntity.java:490-493` 在这个方法里写：
     *
     * ```
     * if (i2 == 1) { setStatus(1); }
     * ```
     *
     * `i2` 就是它刚算出的 `this.useMobilityTools`（`:490`），所以最终值由改写决定：
     * `useMobilityTools == 1` → 1，否则保持默认值（0；默认值所在类 `o00Oo0oO/o0OoOo0` 不在
     * 本 dump 里，只能确定「== 1 时必为 1」这一半，见审计第六节第 4 条）。
     * 签名与正文读同一个入参，两处不可能分叉。
     */
    private fun statusOf(useMobilityTools: Int): Int =
        if (useMobilityTools == 1) 1 else LIVE_RUN_STATUS

    /**
     * 序列化 10 秒行用的 Gson，口径与官方 `core/o0O0O00.java:OooO0Oo()` 的 `new Gson()` 一致：
     * 不启用 `serializeNulls`（另一个工厂 `OooO0o0()` 才启用，这里不用它）。两个实体全部是原始
     * 类型、没有 null，所以不管开不开，每个键都会出现；字段名就是 JSON 键（dex 的
     * `@Column(name=...)` 与实体字段名逐一相同，无需 `@SerializedName`）。JSON 对象的键序不参与
     * 任何签名，服务端按名取值；这里沿用 `TenSecondRow.kt` 的字段声明顺序，字段集合与 dex 一致。
     */
    private val gson: Gson = Gson()

    /**
     * AMap's `getCoordType().toLowerCase()` is `"gcj02"` on this platform; the backend reads this
     * field to know which datum `gLat/gLng` are in.
     */
    private const val COORD_TYPE_GCJ = "gcj02"

    /** `rrid` 列的明文：服务端尚未回填记录号时是单个字符 `0`（真机三条样本一致）。 */
    private const val RRID_UNSET = "0"

    /**
     * `DateUtil` formats with the device zone; the campus is in China, so the zone is pinned and
     * the packet (including the OBS prefix) does not depend on the phone's settings.
     */
    private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")
    private val GAIN_TIME: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(BEIJING)
    private val OBJECT_HOUR: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyyMMddHH")
        .withZone(BEIJING)

    /**
     * The whole packet: body, OBS object, both hashes, and the numbers they were computed from.
     *
     * 生产实现是 campusrun-core：同一份输入序列化后交给 Rust（[CoreRunPacket]）。设备上回来的
     * body、run_data、laps、segment、fivePoint 与两枚签名都与下面的 Kotlin 链逐字节相同，10 秒
     * 两列的取值也相同；只有那两列的**键序**不同——Gson 在 ART 上按 DEX 的字段名序写，core 的
     * 顺序是写死的，语料钉的是 JVM 那一份（键序不进签名，服务端按名取值）。
     *
     * core 不可用时（JVM 单测里没有 `.so`、加载失败、或 10 秒两列行无法投影成 core 的窗口）
     * 回落到 [buildInKotlin]——那条链留在仓库里就是给 core 当 oracle 用的，
     * `RunReportCorpusParityTest`（JVM，语料）与 `CoreRunPacketParityTest`（真机，双路）两头钉住。
     */
    fun build(input: RunReportInput, rrid: String): RunReport =
        CoreRunPacket.build(input, rrid) ?: buildInKotlin(input, rrid)

    /**
     * The packet built in Kotlin — the reference implementation every other copy is compared
     * against. Callers go through [build]; this is the fallback and the test oracle, not a second
     * product entry point.
     */
    internal fun buildInKotlin(input: RunReportInput, rrid: String): RunReport {
        val duration = durationSeconds(input)
        val rowObjects = rowsOf(input, duration)
        val locJson = JsonObject().apply {
            addProperty("allLocJson", JsonArray().apply { rowObjects.forEach(::add) }.toString())
            addProperty("useZip", false)
        }.toString()
        val fixedPointJson = fivePointContainer(input)
        // 逐点序列从**已经写好的行**里读回，不重算：`segment_json` / `laps_json` 的分段依据就是
        // `run_data` 自己那批数字，三处不可能分叉。
        val points = RowSeries.pointsOf(rowObjects, input.samples, this::bdAOf)
        // 分段表**只算一次**：信封 `segment_json`、配速行的 `state` 与正文/签名的
        // `useMobilityTools` 必须来自同一次结算，否则两者会在边界用例上分叉
        // （`setSegmentJson` 的公式只数列表里的行）。
        val settlement = segmentsOf(input, points)
        val useMobilityTools = useMobilityToolsOf(
            settlement.segments, input.unqualifiedRate, input.openTimeInterval,
        )
        val tenSecond = tenSecondRowsOf(input, points, settlement.speedRowStates)
        val envelope = envelope(
            input, rrid, locJson, fixedPointJson, settlement.segments, lapsOf(input, points), tenSecond,
        )

        val distance = distanceOf(input)
        // 官方 `totalSteps` 与 `avgStepFreq` **同源**：都是 10 秒行里 `state == 0` 的 `stepsNum`
        // 之和（`BaseRunPImpl.java:1444-1489` 的 `stepsNum` 先 `setTotalSteps`、再算
        // `setAvgStepFreq`）。这里只取一次，两个键共用，物理上不会再分叉。
        val stepsNum = stepsNumOf(input)
        val avgStepFreq = if (duration > 0L) {
            // dex 是 `(stepsNum * 60.0f) / totalTime` 的 **float** 乘除
            // （`BaseRunPImpl.java:1473-1477`），再交给 `o00oO0o.OooO0O0(float)`
            // （`p048o00oOOo0/o00oO0o.java:18-23`）= `Math.round(float)`，返回 int。
            //
            // 两个操作数都必须是 Float：`60.0f * stepsNum` 是 Float，但 `/ duration`（Long）
            // 会把它提升成 Double，于是 `Math.round` 走 Double 重载返回 Long，与官方的
            // `Math.round(float)` 不是同一个函数。`duration.toFloat()` 让整条表达式停在 float
            // 域，返回值直接就是 Int。对 1..6000 的 stepsNum/duration 组合逐对核过：两种写法
            // 结果一致（没有落在 float 精度边界上的输入），这里只是把类型也对齐，不改变数值。
            Math.round((stepsNum * 60.0f) / duration.toFloat())
        } else {
            0
        }
        val speedStored = storedSpeed(input.distanceMeters, duration)
        val ascent = totalAscent(input.samples)
        // `calorie` is computed **once** here and passed to both writers: the signature and the body
        // must carry the same integer, and the server re-derives one of them (`BaseRunPImpl.java:1497`
        // is a single `setCalorie(...)`, so the dex cannot produce two values either).
        val calorie = calorieOf(input, duration)
        val fields = signFields(
            input, distance, duration, stepsNum, avgStepFreq, speedStored, ascent, calorie, useMobilityTools,
        )
        val originalSign = RunUploadSigner.originalSign(fields)
        val signature = RunUploadSigner.signature(fields)
        val body = bodyOf(
            input, distance, duration, stepsNum, avgStepFreq, speedStored, ascent, calorie, originalSign, signature,
            useMobilityTools,
        )

        return RunReport(
            bodyJson = body.toString(),
            envelopeJson = envelope,
            objectKey = objectKey(input),
            signFields = fields,
            originalSign = originalSign,
            signature = signature,
            locJson = locJson,
            distanceMeters = input.distanceMeters,
            durationSeconds = duration,
        )
    }

    /** The 11-key JSON the PUT body carries. Every value is gzip+Base64 of its plaintext. */
    fun buildEnvelope(input: RunReportInput, rrid: String): String {
        val duration = durationSeconds(input)
        val rowObjects = rowsOf(input, duration)
        val locJson = JsonObject().apply {
            addProperty("allLocJson", JsonArray().apply { rowObjects.forEach(::add) }.toString())
            addProperty("useZip", false)
        }.toString()
        val points = RowSeries.pointsOf(rowObjects, input.samples, this::bdAOf)
        val settlement = segmentsOf(input, points)
        return envelope(
            input, rrid, locJson, fivePointContainer(input), settlement.segments, lapsOf(input, points),
            tenSecondRowsOf(input, points, settlement.speedRowStates),
        )
    }

    /**
     * `step_freq_json` / `speed_json` 的行，`queueNum` 换成**写行那一刻**官方游标的值
     * （[queueNumAt]），`speed_json` 的行再按分段结算结果写 `state`。
     *
     * 不直接用 `input` 里带来的号：那些行是在 10 秒计时器上写的，取号时手上只有行尾的跑步秒，
     * 而官方取的是那一刻的分段号游标，两者在换号处相差一行。逐点序列 [points] 是已经写好的
     * `run_data` 行，号、时间戳都在里面，这里只读它，不再算第二套口径。两列用同一个函数，
     * 所以同行同号。
     *
     * [speedRowStates] 来自 [segmentsOf] 的同一次结算，与 `stepsPerTenSec` 同序。**只往配速行
     * 写**：官方的 `step_freq_json` 那个 `state` 恒 0（`StepsPerTenSec` 构造器硬编码，结算时又
     * 整表刷 0），步骤行照旧原样带出。
     */
    fun tenSecondRowsOf(
        input: RunReportInput,
        points: List<RowPoint>,
        speedRowStates: List<Int>,
    ): TenSecondRows = TenSecondRows(
        steps = input.stepsPerTenSec.mapIndexed { index, row ->
            row.copy(
                // 行号从 1 起连续：官方同一记录内连续、起点任意、从不为 0（真机样本 1..260、
                // 1575..1870、173..232）。行自己带了号（> 0）就用它。
                id = if (row.id > 0) row.id else index + 1,
                queueNum = queueNumAt(points, row.endTime, input.timeIntervalSeconds),
            )
        },
        speeds = input.speedPerTenSec.mapIndexed { index, row ->
            row.copy(
                id = if (row.id > 0) row.id else index + 1,
                queueNum = queueNumAt(points, row.endTime, input.timeIntervalSeconds),
                state = speedRowStates.getOrNull(index) ?: row.state,
            )
        },
    )

    /**
     * `segment_json` 的行：一段一行，段 = 同一 `queueNum` 的连续行
     * （[com.campusrun.client.data.run.track.AnalysisSegments]）。
     *
     * `points` 是已经写好的 `run_data` 行读回来的逐点序列，所以行里的 `queueNum`、累计时长、
     * 累计里程与信封里那份数据逐位同源，不靠第二套公式重算。轨迹空时才返回空表，
     * 信封写 `""`。
     *
     * 返回值里同时带着 `speed_json` 每行的 `state`（[com.campusrun.client.data.run.track.SegmentSettlement]），
     * 两者出自同一次遍历，调用方不要各算一遍。
     */
    fun segmentsOf(input: RunReportInput, points: List<RowPoint>): SegmentSettlement =
        AnalysisSegments.rowsOf(
            points = points,
            steps = input.stepsPerTenSec,
            flagMillis = input.flagMillis,
            intervalStepModel = input.intervalStepModel,
            speedStandard = input.speedStandard,
            stepBottom = input.stepBottom,
            stepTop = input.stepTop,
            speedTop = input.speedTop,
            timeIntervalSeconds = input.timeIntervalSeconds,
        )

    /**
     * `laps_json` 的行：每满 1 km 一圈，末尾再补一条收尾行（[com.campusrun.client.data.run.track.AnalysisLaps]）。
     *
     * 只要有轨迹就至少有一行（跑满整数公里时那条是 `distance = 0` 的残圈），与官方
     * `OooOo0()` 的行为一致。
     */
    fun lapsOf(input: RunReportInput, points: List<RowPoint>): List<AnalysisLap> =
        AnalysisLaps.rowsOf(
            points = points,
            steps = input.stepsPerTenSec,
            flagMillis = input.flagMillis,
        )

    /** `run_data/<yyyyMMddHH of startTime>/<uuid>.json` — `DateUtil.OooO0OO("yyyyMMddHH", …)`. */
    fun objectKey(input: RunReportInput): String =
        "$OBJECT_PREFIX/${OBJECT_HOUR.format(Instant.ofEpochMilli(input.startMillis))}/${input.uuid}.json"

    // ---- sign material -------------------------------------------------------

    /**
     * The map entries a signature is computed over, in **insertion order**, as `k1=v1&k2=v2&…`.
     *
     * This is not the string the server re-hashes: [RunUploadSigner] sorts the keys (natural for
     * `originalSign`, case-insensitive for `signature`) before joining. What this function exists
     * for is the diagnostics export: an upload that is rebuilt on a retry produces this string
     * again, and comparing two attempts' [signMaterialDigest] says whether the *values* changed.
     *
     * Contract, and every clause is load-bearing:
     * - key order is exactly [Map.entries]' iteration order (`signFields` is a `LinkedHashMap` kept
     *   in `UploadSignEntity` declaration order) — **never sorted here**, so a caller can see the
     *   map it actually has;
     * - values are reproduced verbatim, without escaping: the values are already the
     *   `String.valueOf` spelling the signer hashes;
     * - an empty value renders as `k=` and a Kotlin `null` renders the same way — the signer drops
     *   null values, but this line must never print the literal word `null` as if it were a value;
     * - one line, no newline (it may be pasted into a diagnostics line).
     */
    fun signMaterial(signFields: Map<String, String?>): String =
        signFields.entries.joinToString(separator = "&") { (key, value) -> "$key=${value.orEmpty()}" }

    /**
     * First 16 hex chars of `SHA-256(signMaterial)` over UTF-8 — short enough for the 300-char
     * diagnostics line, long enough that two different maps colliding is not a practical concern.
     *
     * The digest, not the material, is what a trace line carries: the material contains the uid,
     * the uuid and both epochs, and the store scrubs long digit runs.
     */
    fun signMaterialDigest(signFields: Map<String, String?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(signMaterial(signFields).toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { byte -> "%02x".format(byte) }
    }

    // ---- numbers -------------------------------------------------------------

    /**
     * The run's own clock, **with pauses removed**.
     *
     * Source: [RunReportInput.runDurationMillis] (`SavedRun.durationMillis`, i.e. the session's
     * `accumulatedMillis`). That is the same clock the dex signs: `SportRecord.getTotalTime()` is
     * the per-second counter `OooOOO.o000oOoO` (core/sport/OooOOO.java:364-370) increments only
     * while the run is running, so a pause never reaches the packet's `totalTime`. The row math in
     * [rowsOf] uses this same value (`(OooO0oo - OooOoo) * 1000` at :506 is a counter difference,
     * not a wall-clock difference).
     *
     * Fallback to the wall-clock span `stopMillis - startMillis`, and the exact conditions:
     *
     * - [RunReportInput.runDurationMillis] is `null`: the input was assembled without a run clock
     *   (older call sites and tests that only know the two epoch stamps);
     * - it is ≤ 0: a run that never actually counted (finish within the first second), or a legacy
     *   row whose clock round-trips as 0. There is no run time to sign in either case.
     *
     * The fallback **includes pauses** and is therefore an overestimate for a run that paused; it
     * exists only so such a row still signs a nonzero, ordered `totalTime` instead of zero. Both
     * `speed` ([storedSpeed]), `avgPower`, `calorie` and the rows' cumulative `totalTime` inherit
     * whichever value wins here, which is exactly why the paused-excluded source is preferred.
     */
    fun durationSeconds(input: RunReportInput): Long {
        input.runDurationMillis?.takeIf { it > 0L }?.let { return it / 1000L }
        return (input.stopMillis - input.startMillis).coerceAtLeast(0L) / 1000
    }

    /**
     * 官方的 `stepsNum`：10 秒行里 `state == 0` 的 `stepsNum` 之和
     * （`BaseRunPImpl.java:1444-1451`、`RunUploadHelper.java:227`）。
     *
     * 它就是 `UploadFormatEntity.totalSteps`（`:1489`），`avgStepFreq` 也从同一个值算出来
     * （`:1475-1489`），所以 [build] 只调用一次、两个键共用。
     *
     * 空列表回退到 [RunReportInput.totalSteps]：不足 10 秒的跑步官方根本没有行
     * （`steps == null` 时 dex 的 `stepsNum` 也是 0），0.3.0 之前没有落盘这些行的旧记录同样没有。
     * 那是我们唯一还有的总步数，否则这类跑步会签 0。注意 dex 里 `steps == null` 直接写 0；
     * 我们多做的只是「不丢旧记录」，有行时口径与官方完全一致。
     */
    private fun stepsNumOf(input: RunReportInput): Int =
        input.stepsPerTenSec
            .filter { it.state == 0 }
            .sumOf { it.stepsNum }
            .takeIf { input.stepsPerTenSec.isNotEmpty() }
            ?: input.totalSteps

    /**
     * The whole-run pace the dex stores in `UploadFormatEntity.speed`, in **minutes per kilometre**.
     *
     * `BaseRunPImpl.java:1449-1452` (copied at `:1595-1600`):
     *
     *     speed = (totalTime / AppExtendKt.OooO0o0(distance)) * 50 / 3
     *
     * `totalTime` is **seconds** and `OooO0o0` is `ceil(metres * 100) / 100` — its argument is
     * **metres**, not kilometres (`core/AppExtendKt.java:190-192`) — so this is min/km, the value
     * the dex logs as `配速`. 6168 m / 2609 s → 2609 / 6168 * 50 / 3 = 7.049827 min/km.
     *
     * Returned unrounded because `avgPower` is computed from this raw value; [storedSpeed] rounds
     * a copy for the packet.
     */
    fun paceMinutesPerKm(distanceMeters: Double, durationSeconds: Long): Double {
        if (distanceMeters <= 0.0 || durationSeconds <= 0L) return 0.0
        val metres = ceil(distanceMeters * 100.0) / 100.0
        if (metres <= 0.0) return 0.0
        return (durationSeconds / metres) * 50.0 / 3.0
    }

    /**
     * `UploadFormatEntity.setSpeed` (`entity/UploadFormatEntity.java:373-375`):
     *
     *     speed = (long) (AppExtendKt.OooOooO(pace, 2) * 1000)
     *
     * `OooOooO` is `setScale(2, HALF_UP)` (`core/AppExtendKt.java:425-427`), so the pace is rounded
     * to two decimals **before** the multiply, and the `(long)` cast then truncates: the live
     * record's 7.049827 min/km becomes 7.05 → **7050**, which is exactly the `speed: 7.05` the read
     * side returns for the same run (`docs/24-api-reference.md:962`).
     *
     * Both zero guards are the dex's: a run with no distance leaves the entity's default `0`, and a
     * zero clock has nothing to pace.
     *
     * This is the signed/body figure; the track rows' `speed` / `avgSpeed` are a different pair,
     * computed per segment by [rowPaceMinutesPerKm] and [rowAvgSpeedMetersPerSecond].
     */
    fun storedSpeed(distanceMeters: Double, durationSeconds: Long): Long {
        val pace = paceMinutesPerKm(distanceMeters, durationSeconds)
        if (pace <= 0.0) return 0L
        val rounded = BigDecimal(pace.toString()).setScale(2, RoundingMode.HALF_UP)
        return (rounded.toDouble() * 1000.0).toLong()
    }

    // ---- per-row pace --------------------------------------------------------

    /**
     * `OooOOO.java:184-194` (`Oooo0oo`): the pace of one segment in **minutes per kilometre**.
     *
     * The formula itself lives in [TrackMath.rowPaceMinutesPerKm] — the same function the official
     * distance gate (`Oooo00O`) uses, and the only copy of `ceil(d * 100) / 100` and the
     * `>10000` guard. This overload only exists so the row code reads the same as the dex.
     */
    fun rowPaceMinutesPerKm(distanceMeters: Double, durationMillis: Long): Double =
        TrackMath.rowPaceMinutesPerKm(distanceMeters, durationMillis)

    /**
     * `OooOOO.java:173-178` (`Oooo0OO`): converts the segment's **raw, unrounded** pace in min/km to
     * m/s with `50 / (3 * pace)`. Must see the raw value — rounding to two decimals first would
     * change the result.
     */
    fun rowAvgSpeedMetersPerSecond(minutesPerKilometre: Double): Double =
        if (minutesPerKilometre <= 0.0) 0.0 else 50.0 / (minutesPerKilometre * 3.0)

    /** `Utils.OooOO0`, exposed so the row tests can pin the same rounding the rows use. */
    fun dexRound2(value: Double): Double =
        if (!value.isFinite()) {
            0.0
        } else {
            BigDecimal((value + 1e-4).toString()).setScale(2, RoundingMode.HALF_UP).toDouble()
        }

    /**
     * `core/o0000oo.java` 的 `OooO00o(List<MyLocation>)`：整场累计爬升，单位米，**向零截断**。
     *
     * 官方逐点取 `median(prev.bdA, cur.bdA, next.bdA)`（首尾用自身补位；`OooO0O0(a, b, c)` 六种
     * 排列实测就是三数中位数），得到包络序列后算 `(int) coerceAtLeast(max - min, 0.0)`。
     * 输入是 `SportRecord.getLocList`（`where flag = timestamp and count != -999 orderBy id`），
     * **type = -1 的无效点也参与**，所以这里同样不按有效性过滤 [TrackSample]。
     *
     * `bdA` 是 AMap 的 `AMapLocation.getAltitude()`，等价物是 [TrackSample.altitudeMeters]。
     * 官方 bdA 恒有值（非 GPS 点为 0.0），我们的海拔可能是 NaN；**参与计算的值必须与行里实际
     * 写出去的 bdA 完全一致**，所以这里用的就是 [bdAOf]——NaN 当 `0.0`，不再跳过。跳过会让包体
     * 自相矛盾：行里说这些点海拔是 0，汇总却装作它们不存在。
     *
     * 关于 `where ... count != -999`：那是官方收尾时用 `updateLastValidPoint` /
     * `helper/OooO0O0.OooO0Oo(long, double)` 补写的一条**合成总计行**（复制最后一个有效点的
     * bdA，只为把 `totalDis` 对齐到记录值），查询时被排除，本来就不是轨迹点。本客户端不产生这类
     * 行：本客户端不产生这类行——每一行的 `count` 是真实卫星数（[TrackSample.satellites]，
     * 平台没报时为 0，永远不是 -999），`RunReportInput.samples` 里的每个点都会写进
     * `allLocJson`，所以 [totalAscent] 也必须每个点都算。
     */
    fun totalAscent(samples: List<TrackSample>): Int {
        if (samples.size < 2) return 0
        val altitudes = samples.map(::bdAOf)
        val envelope = altitudes.mapIndexed { index, current ->
            val previous = altitudes.getOrNull(index - 1) ?: current
            val next = altitudes.getOrNull(index + 1) ?: current
            median3(previous, current, next)
        }
        return ((envelope.maxOrNull() ?: 0.0) - (envelope.minOrNull() ?: 0.0))
            .coerceAtLeast(0.0)
            .toInt()
    }

    /**
     * 行 `bdA` 与 [totalAscent] 共用的唯一取值函数：有海拔就用原值，缺失（NaN）写 `0.0`。
     *
     * 官方 `bdA = AMapLocation.getAltitude()` 是 `double`，Gson 必序列化，非 GPS 点返回 0.0 而
     * 不是省略键（`BaseRunPImpl.java:2392` 原样带出）。两处共用这一个函数，是为了让「行内值」
     * 与「汇总值」在物理上不可能再分叉。
     */
    fun bdAOf(sample: TrackSample): Double =
        if (sample.altitudeMeters.isFinite()) sample.altitudeMeters else 0.0

    /** `o0000oo.OooO0O0(a, b, c)` 的等价写法：三数中位数。 */
    private fun median3(a: Double, b: Double, c: Double): Double =
        maxOf(minOf(a, b), minOf(maxOf(a, b), c))

    /**
     * 行 `bdG`（`AMapLocation.getGpsAccuracyStatus()`）的唯一取值函数。
     *
     * 非 GPS 定点没有档位，写 `-1`；卫星少于 [WEAK_FIX_SATELLITES] 的 GPS 定点接收机给不出定级，
     * 写 `0`；其余 GPS 定点写 `1`。三档全由真机统计定住：`bdG = 0` 的 8 行 `count` 只有 2 或 3，
     * `count > 3` 的 12401 行全是 1，非 GPS 的 70 行全是 `-1`。
     */
    fun bdGOf(sample: TrackSample): Int = when {
        sample.locType != LOCATION_TYPE_GPS -> BDG_UNKNOWN
        sample.satellites < WEAK_FIX_SATELLITES -> BDG_NO_GRADE
        else -> GPS_ACCURACY_GOOD
    }

    private fun envelope(
        input: RunReportInput,
        rrid: String,
        locJson: String,
        fixedPointJson: String,
        segments: List<AnalysisSegment>,
        laps: List<AnalysisLap>,
        tenSecond: TenSecondRows,
    ): String {
        fun put(target: JsonObject, key: String, plaintext: String) {
            target.addProperty(key, gzipBase64(plaintext))
        }
        return JsonObject().apply {
            // 顶层键序照真机记录抄：`uid, run_data, step_freq_json, speed_json, runFaceCheck,
            // laps_json, uuid, rrid, segment_json, fixed_point_json`。客户端没填的列**直接缺键**，
            // 不写空串：三条真机记录分别是 11 / 10 / 9 个键，缺的就是没有内容的列。
            put(this, "uid", input.uid.toString())
            put(this, "run_data", locJson)
            // `step_freq_json` / `speed_json` 是 10 秒行的 Gson 文本，再走同一层 gzip+Base64
            // （`core/o0Oo0oo.java:109-114` 对 `RunDataEntity` 的两个 String 直接 `OooO00o(bytes)`）：
            // 传进来的必须是明文 JSON，不能预先编码。
            put(this, "step_freq_json", gson.toJson(tenSecond.steps))
            put(this, "speed_json", gson.toJson(tenSecond.speeds))
            put(this, "runFaceCheck", "")
            // `laps_json` 在不足一圈时整个键不出现（真机 1312394412 就是 9 键那种）：官方
            // `core/o0Oo0oo.java:157-170` 对空字符串走 `"".getBytes()` 的分支，再 gzip+Base64，
            // 而真机记录里那种情况下键直接没有。按后者写。
            if (laps.isNotEmpty()) put(this, "laps_json", gson.toJson(laps))
            put(this, "uuid", input.uuid)
            // `rrid` 这一列的明文是一个字符 `0`（不是 uuid）：真机三条样本都是这样，服务端还没
            // 回填记录号。
            put(this, "rrid", RRID_UNSET)
            // `segment_json` 总是有：真机三条记录都带这个键，空表时官方写空字符串，不是缺键。
            put(this, "segment_json", if (segments.isEmpty()) "" else gson.toJson(segments))
            put(this, "fixed_point_json", fixedPointJson)
        }.toString()
    }

    private fun gzipBase64(text: String): String {
        val bytes = ByteArrayOutputStream().also { buffer ->
            GZIPOutputStream(buffer).use { gzip -> gzip.write(text.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        return Base64.getEncoder().encodeToString(bytes)
    }

    // ---- track rows ----------------------------------------------------------

    /**
     * `List<MyLocation>` in the field-declaration order of `entity/database/MyLocation.java`:
     * Gson writes a class's fields in exactly that order and the server has only ever seen it.
     *
     * `lat/lng` stay at -1 like the original rows (`gLat/gLng` are the coordinates the dex fills);
     * `gainTime` is the sample's own time; the last row lands exactly on the signed totals.
     */
    /**
     * 每一行自己那一跳计入 `totalDis` 的距离，索引与 [samples] 对齐（首行与恢复基线行是 0）。
     *
     * 被拒点（`type = -1`）照旧出行（官方 `getLocList` 不按 type 过滤），但**既不出距离、也不
     * 当基线**：「上一个有效点」是官方的量法，`dOooO0OO` 取的是当前点与最后一次 `Oooo0O0O` 的
     * 有效点的距离，被拒点从不更新那个基线。**第 0 行没有特权**：首点若是 `-1`，它照样不是
     * 基线，第 1 行从「没有上一个有效点」量起，得到 0.0 —— 与 [RunTrack.append] 完全同构
     * （`append` 只在 `previous == null` 之外从不把被拒点设为基线）。旧实现把 `index == 0`
     * 一律当成基线，于是首点 `-1` 时第 1 行会从被拒的首点量距离，与 `RunTrack.distanceMeters`
     * 分叉。
     *
     * `type = 7` 的点是有效点（基线推进），只是它的那一跳不计里程。恢复基线行
     * （`startsNewSegment`）**也不计里程**：官方恢复分支 `totalDis += 0.0`
     * （`PluginableLocationManager.java:179`），且它在配速门之前返回，所以这一跳既不是 7 也不是 0，
     * 就是 8/9 加 0 距离。本函数与 [RunTrack.append] 同构（那里恢复点同样返回 `addedMeters = 0`）。
     *
     * 与 [RunTrack.distanceMeters] 的关系：会话里的距离是从空轨迹逐点累加下来的，而这里是
     * 整份样本列表的一次重算（含进程重建后回放的行、以及 150 m 上限兜底拦下的跳）。两者用
     * 同一个判定、同一个顺序累加，对同一段轨迹逐位相等；但**签名与行内 `totalDis` 只认
     * `input.distanceMeters`**，这个数组只用来分摊 `distanceShare`。
     */
    fun countedStepsMeters(samples: List<TrackSample>): DoubleArray = measuredHops(samples).first

    /**
     * 与 [countedStepsMeters] 同一次遍历的第二个输出：**原始本跳距离**（当前点 → 上一个有效点，
     * 不过 150 m 兜底、不过配速门）。
     *
     * 这是官方行 `speed`/`avgSpeed`/`bdS` 的分子。官方 `Oooo00O` 先算 `d2`（用它自己的原始
     * `d`），`d2 < 2.0` 时只把**累加器**清零（`PluginableLocationManager.java:195`），配速本身
     * 仍然写进 `setSpeed`/`setAvgSpeed`（`:516-517`）——所以 7 行的 `speed` 是真实本跳配速，不是 0。
     * 被拒行与首行没有「上一有效点」，为 0.0。
     *
     * 与 [countedStepsMeters] 共用一次遍历，两者索引对齐、基线定义不可能分叉。
     */
    fun rawHopsMeters(samples: List<TrackSample>): DoubleArray = measuredHops(samples).second

    private fun measuredHops(samples: List<TrackSample>): Pair<DoubleArray, DoubleArray> {
        val steps = DoubleArray(samples.size)
        val hops = DoubleArray(samples.size)
        var lastAccepted: TrackSample? = null
        for (index in samples.indices) {
            val sample = samples[index]
            // 被拒点既不出距离、也不当基线，首行也不例外。
            if (sample.rowType == TrackSample.TYPE_REJECTED) continue
            val from = lastAccepted
            if (from != null) {
                val elapsed = (sample.timestampMillis - from.timestampMillis).coerceAtLeast(0L)
                // 原始本跳（行 `speed`/`avgSpeed`/`bdS` 的分子）：官方 `Oooo00O` 用的是未过门的
                // `d`，`d2 < 2.0` 时只清零累加器，不改配速。
                hops[index] = GeoMath.distanceMeters(from.point, sample.point)
                // 计里程的那一列：恢复行按官方 `:179` 的 `totalDis += 0.0` 单独清零；其余仍走
                // 与 `RunTrack.append` 同一个判定（150 m 兜底 + 配速门）。
                steps[index] = if (sample.startsNewSegment) {
                    0.0
                } else {
                    TrackMath.hopDistanceMeters(from, sample, elapsed)
                }
            }
            lastAccepted = sample
        }
        return steps to hops
    }

    fun rowsOf(input: RunReportInput, duration: Long): List<JsonObject> {
        val samples = input.samples
        if (samples.isEmpty()) return emptyList()

        // 号推进器：整行的 `queueNum` 只由这一个状态机给出，与 `segment_json` / `laps_json`
        // 读到的逐点系列是同一批数字（`OooO00o.java:198-203`）。
        val segmentClock = SegmentClock(input.timeIntervalSeconds)

        // 一行「计里程」当且仅当：它是有效点（type != -1）**且**这一跳被
        // [countedStepsMeters] 收下（官方 `Oooo00O` 的配速分支）。判定与 `RunTrack.append`
        // 共用同一个函数，逐条对应 [RunTrack.distanceMeters]，两处物理上不可能分叉。
        val steps = countedStepsMeters(samples)
        // 与 [steps] 同一次遍历的原始本跳：行 `speed`/`avgSpeed`/`bdS` 的分子用它。官方
        // `Oooo00O` 的 `d2` 就是从原始 `d` 算的，`d2 < 2.0` 只把累加器清零、不改配速，所以 7 行的
        // 三个速度字段是**真实本跳配速**而不是 0（`PluginableLocationManager.java:192-195`、
        // `:516-517`）。
        val hops = rawHopsMeters(samples)
        val pathLength = steps.sum()
        val firstTs = samples.first().timestampMillis
        val tsSpan = (samples.last().timestampMillis - firstTs).coerceAtLeast(0L)
        var distanceSoFar = 0.0
        val lastAcceptedIndex = samples.indexOfLast { it.rowType != TrackSample.TYPE_REJECTED }
        val lastIndex = samples.lastIndex
        // 行类型在落盘时归档：`RunTrack.append` 会把「这一跳按配速不计」的点写成 7。但行也可以
        // 来自 `distanceMeters` 与签名的历史路径（会话里的距离是累加下来的，`TrackStore` 只存
        // `rowType != 0` 的行），那时存储的 `0` 无法区分「计了」与「此版本之前没这个判定」。
        // 这里按同一条规则补出来，只补 `0` 行：`-1` / `7` 已经是判定结果，`8` 是官方恢复分支
        // （`Oooo` 在 8/9 分支里先于配速分支返回，即使那一跳不计也仍是 8）。首行（5）与收尾
        // 行（6）不参与——dex 的首行 `d = 0.0` 同样落在 `< 2.0` 分支，但 5 覆盖它。
        val derivedRowTypes = IntArray(samples.size) { index ->
            val sample = samples[index]
            // 补判只针对非恢复点：恢复点即便这一跳不计里程（官方 `:179` 的 `totalDis += 0.0`）
            // 也仍是 8/9，因为它先于配速门返回。
            if (sample.rowType == TrackSample.TYPE_VALID &&
                !sample.startsNewSegment &&
                index != 0 && index != lastIndex && index != lastAcceptedIndex &&
                pathLength > 0.0 && steps[index] == 0.0
            ) {
                TrackSample.TYPE_TOO_FAST
            } else {
                sample.rowType
            }
        }

        // 行 `stepDistance` 是接收机的步距：真机 24 条里 22 条整场 0.0，两条从某一行起锁成一个值
        // （99.94087409973136 连 71 行、8.97610263824463 连 705 行）。所以这一列照样本写，
        // 不再写常量 0.0——旧实现按 dex 的 `Oooo00O` 累加器逐点重算，真机数据否掉了那条路；
        // 但「永远 0」也同样被那两条否掉了。

        return samples.mapIndexed { index, sample ->
            val previous = samples.getOrNull(index - 1)
            val step = steps[index]
            distanceSoFar += step
            val elapsed = (sample.timestampMillis - firstTs).coerceAtLeast(0L)
            val last = index == samples.lastIndex

            val distanceShare = when {
                last -> 1.0
                pathLength > 0.0 -> (distanceSoFar / pathLength).coerceIn(0.0, 1.0)
                samples.size > 1 -> index.toDouble() / (samples.size - 1)
                else -> 0.0
            }
            // 累计 `totalTime` 铺的是**跑步计时**的总额（`duration`，暂停已扣除），不是墙钟跨度：
            // `OoooOOo` 写的是每秒 +1 的 `OooO0oo`（OooOOO.java:287），暂停期间它不前进。
            // 中间行按墙钟比例插值（跨暂停的行因此只是近似：绝对时间没虚高，暂停那段被挤在
            // 中间），最后一行由 `last -> 1.0` 强制落在签名的 `totalTime` 上——和
            // `buildUploadData` 从最后一行回读的行为一致。
            // `OoooOOo` stamps the start row (type 5) from counters that have not advanced yet:
            // `totalDis`/`validDis`/`stepDistance` are 0.0 and `totalTime`/`validTime` are 0. Later
            // rows spread the signed totals, and the last row is forced onto them.
            val timeShare = when {
                last -> 1.0
                tsSpan > 0L -> elapsed.toDouble() / tsSpan
                samples.size > 1 -> index.toDouble() / (samples.size - 1)
                else -> 0.0
            }
            val totalTime = if (index == 0) 0L else (duration * timeShare).roundToLong()
            val totalDis = if (index == 0) 0.0 else input.distanceMeters * distanceShare
            // `OooOOO.java:500-517`: both values describe the **same** segment — this point against
            // the previous accepted one (`OooOoO0`, i.e. our `previous`), not a cumulative or
            // running figure. `Oooo0oo(step, now, lastAcceptedTs, runSpanMs)` takes the gap between
            // this row and the previous one as its duration `j3`; the fourth argument is a fallback
            // for the run span and only applies when that gap is exactly 0.
            // `speed` is that segment's pace in minutes per kilometre; `avgSpeed` is the same pace
            // converted to m/s by `Oooo0OO`, with `Utils.OooOO0` rounding each to two decimals.
            // The start row is `sWLatLng2 == null` in the dex, so both are 0.0.
            //
            // 暂停/重启后的第一个点是**新基线**：它和上一个点之间的墙钟差里含整段暂停，绝不能
            // 当成这段路的用时。官方恢复跑步后正是这么做的：`OooOOO.java:508-522` 的恢复分支
            // （状态 8/9）走 `OoooO0` 重置基线并把该行当新起点行，`setSpeed`/`setAvgSpeed` 都不
            // 调用，所以该行两个值都是实体的 0 默认。客户端用 `RunTrack.resetBaseline` 打在样本
            // 上的 [TrackSample.startsNewSegment] 复现这件事；标记随轨迹落盘，进程重建后仍有效。
            // 近似之处：客户端没有落盘暂停区间的起止时间（`RunSessionState` 只存累计的
            // `accumulatedMillis`，不存区间），所以只按「打了标记的点」分界，而不是按恢复瞬间
            // 的时间点切；官方在恢复后的固定 30 s 计数器上做同一件事。两者被暂停录制的那段空档
            // 对齐，但恢复后若第一个点被过滤/拒收，边界会晚到真正被接收的那个点。
            val segmentBoundary = index > 0 && sample.startsNewSegment
            val segmentMilliseconds = if (previous == null || segmentBoundary) {
                0L
            } else {
                (sample.timestampMillis - previous.timestampMillis).coerceAtLeast(0L)
            }
            // 分子：7 行用原始本跳 [hops]，其余用门控后的 [step]。两者在「计了里程」的行上逐位相等
            // （`steps` 就是从 `hops` 过门得来的），唯一分叉点就是 `d2 < 2.0` 的行——官方在那里
            // 仍然把 `d2` 的配速写进 `setSpeed`/`setAvgSpeed`，只把 `totalDis` 的累加清零。
            val paceMeters = if (derivedRowTypes[index] == TrackSample.TYPE_TOO_FAST) hops[index] else step
            val segmentPace = if (index == 0 || segmentBoundary) {
                0.0
            } else {
                rowPaceMinutesPerKm(paceMeters, segmentMilliseconds)
            }
            val segmentSpeed = if (index == 0) 0.0 else dexRound2(segmentPace)
            val averageSpeed = if (index == 0) 0.0 else dexRound2(rowAvgSpeedMetersPerSecond(segmentPace))

            JsonObject().apply {
                addProperty("avgSpeed", averageSpeed)
                // `bdA` 是 `AMapLocation.getAltitude()`，官方逐点原样带出、不做换算也不做平滑
                // （`MyLocation.bdA` / `BaseRunPImpl.java:2392`）。取值走 [bdAOf]——NaN 写 0.0，
                // 与官方「高德在非 GPS 点返回 0」同形，**不是**伪造测量值；[totalAscent] 用的是
                // 同一个函数，两处口径物理上不会再分叉。
                addProperty("bdA", bdAOf(sample))
                addProperty(
                    "bdD",
                    if (previous == null) 0f else GeoMath.bearingDegrees(previous.point, sample.point).toFloat(),
                )
                // `bdG` 是 `AMapLocation.getGpsAccuracyStatus()`：`GPS_ACCURACY_GOOD=1 / BAD=0 /
                // UNKNOWN=-1`。本客户端在 Android 平台**没有等价物**（`android.location.Location`
                // 不提供任何 GPS 质量等级，见 analysis/findings/2026-11-02-point-filter-scoring-plan.md
                // §1.2），所以只能如实写「未知」`-1`。它**不是**由 `accuracyMeters` 派生的，
                // 也不参与本机任何判定；旧实现在这里按精度猜 1/2，是把精度重复计了第二遍，已删除。
                addProperty("bdG", bdGOf(sample))
                // `bdS` 是 `AMapLocation.getSpeed()`（m/s），按**一段**算，不是整场平均：分母取
                // 距上一个**已接收**行（`previous`，与 `speed`/`avgSpeed` 用的
                // `segmentMilliseconds` 同一个数）的墙钟差，而不是距首点的 `elapsed`——后者在
                // 暂停/首点被拒时把整段墙钟摊进了这一跳。分子与 `speed`/`avgSpeed` 同一个
                // [paceMeters]（7 行是原始本跳，其余是门控后的距离），基线是上一个**有效**点
                // （[steps] 的 `lastAcceptedPoint`），中间若隔着被拒行，两者分别按各自基线量。
                // 首行与恢复基线行（`startsNewSegment`）没有「上一段」，写 0f。
                addProperty(
                    "bdS",
                    if (previous == null || segmentBoundary || segmentMilliseconds <= 0L) {
                        0f
                    } else {
                        (paceMeters * 1000.0 / segmentMilliseconds).toFloat()
                    },
                )
                addProperty("coorType", COORD_TYPE_GCJ)
                // 官方 `count` 是 `AMapLocation.getSatellites()`（参与定位的卫星数）。平台没报时
                // 是 0；-999 是官方**合成总计行**的哨兵，本客户端从不产生那种行。
                addProperty("count", sample.satellites)
                addProperty("dtr", 0.0)
                // `flag` 是本次跑步记录的 `SportRecord.timestamp`，**整场恒定**（core/sport/OooOo.java:412-416、
                // :304-310），官方查行时也以它为唯一条件——`getLocList` 的 `where flag = timestamp ...`
                // ——同一场次的每一行都必须是这个值。**与 `startTime` 是两个字段**：`startTime` 取
                // `createTime`，会被开跑后的 `gmttime` 校准（`Oooo0o(long)` :512-516）；`flag` 仍是
                // 开跑时 `setTimestamp` 写下的原值，不跟着变。所以两者可以不相等，这是官方正常形态。
                addProperty("flag", input.flagMillis)
                addProperty("gLat", storedCoordinate(sample.point.latitude, sample.locType))
                addProperty("gLng", storedCoordinate(sample.point.longitude, sample.locType))
                addProperty("gainTime", GAIN_TIME.format(Instant.ofEpochMilli(sample.timestampMillis)))
                addProperty("id", index + 1)
                addProperty("lat", -1.0)
                addProperty("lng", -1.0)
                addProperty("locType", sample.locType)
                addProperty("locationId", "")
                // `queueNum` 是**分析分段号**（官方开跑归零，有效 GPS 点到分析间隔时 +1），不是行号：
                // 同一段里的所有点同号。行的跑步秒就是上面铺好的 `totalTime`（暂停已扣除，与官方
                // `SportRecord.totalTime` 同口径），号由 [SegmentClock] 按官方状态机给出：**换号行
                // 保留旧号**，号在它写完之后才 +1（`core/sport/OooOOO.java:443-444`）。
                // 两个 10 秒数组不自己算号，用 [queueNumAt] 从这批行里读当时的值（[tenSecondRowsOf]）。
                addProperty("queueNum", segmentClock.next(totalTime))
                // 官方 `radius` 是 `AMapLocation.getAccuracy()`（水平精度，米）。平台没给精度时
                // 写哨兵 `-1f`（与 `count=-999` 同为「这个值未知」），**不写 0f**：0 在回放打分里
                // 是「精度 0 米」的满分档，而 native 对 NaN 判 0 分，写 0 等于伪造测量值。
                addProperty("radius", if (sample.accuracyMeters.isNaN()) RADIUS_UNKNOWN else sample.accuracyMeters)
                // `OooOOO.java:517`: this segment's pace in minutes per kilometre, two decimals.
                addProperty("speed", segmentSpeed)
                // `state` 是**屏幕状态码**，不是暂停码：1 = 亮屏（官方默认）/ 2 = 息屏 / 3 = 解锁
                // （plugin/OooOOO0.java:249-259，`plugin/OooO0O0.java` 的广播接收，`plugin/OooOo00.java`）。
                // 官方从不写 0。真机记录里一次跑步的 `state` 单调 1→2→3（1312394412 全程 1；
                // 1348067741 第 265 行转 2、516 行转 3），所以「何时息屏、何时解锁」是记录端的事，
                // 由样本自带，行写入不再写死 1。
                addProperty("state", sample.rowState)
                // `MyLocation.stepDistance`：样本带什么写什么，缺省 0.0（见 [TrackSample.stepDistanceMeters]）。
                addProperty("stepDistance", sample.stepDistanceMeters)
                addProperty("totalDis", totalDis)
                addProperty("totalTime", totalTime)
                // `type` 优先取 [derivedRowTypes]（0 有效 / -1 被拒 / 7 不计里程 / 8 恢复），只保留
                // 两处覆盖：起跑行 = 5（`RunStartViewModel.java:236`）、收尾行 = 6（官方
                // `updateLastValidPoint`/`OooO0O0.java:68` 同样改的是**最后一条有效行**，所以
                // 末尾若是恢复点也覆盖成 6）。被拒的尾行保持 -1，不会冒充收尾。
                addProperty(
                    "type",
                    when {
                        index == 0 -> TrackSample.TYPE_START
                        index == lastAcceptedIndex -> TrackSample.TYPE_FINISH
                        else -> derivedRowTypes[index]
                    },
                )
                addProperty("validDis", totalDis)
                addProperty("validTime", totalTime)
            }
        }
    }

    /**
     * 行 `gLat`/`gLng` 的存储形态：GPS 定点原样存 double，非 GPS 补点（`locType` 4/5）舍到
     * 6 位小数。真机记录里那些行的坐标就是 `22.48265` 这种 6 位小数值，GPS 行是全精度。
     */
    private fun storedCoordinate(value: Double, locType: Int): Double =
        if (locType == LOCATION_TYPE_GPS) value else round6(value)

    private fun round6(value: Double): Double = kotlin.math.round(value * 1e6) / 1e6

    // ---- checkpoint container ------------------------------------------------

    /**
     * `PointJsonEntity` in its field order: `fivePointJson / freedomShowFence / geoFencesJson /
     * runAreaId / useZip`. `fivePointJson` is the Gson text of `List<FivePoint>`; a `FivePoint`
     * is written in `FivePoint.java`'s declaration order.
     */
    private fun fivePointContainer(input: RunReportInput): String = JsonObject().apply {
        addProperty("fivePointJson", fivePointsJson(input))
        addProperty("freedomShowFence", input.freedomElectronicFence)
        addProperty("geoFencesJson", input.geoFencesJson)
        addProperty("runAreaId", input.runAreaId)
        addProperty("useZip", false)
    }.toString()

    private fun fivePointsJson(input: RunReportInput): String =
        input.fivePoints.map { point -> fivePointJson(point, input.flagMillis) }
            .joinToString(prefix = "[", postfix = "]")

    /**
     * 一个检查点行。键序是**字典序**（真机记录的 `fivePointJson` 行从 `flag` 起头），不是
     * `FivePoint.java` 的声明顺序；四个坐标都舍到 6 位小数（真机 `lat` 是 `22.48265` 这种形态）。
     */
    private fun fivePointJson(point: RunFivePoint, flag: Long): String {
        val bd09 = CoordinateTransforms.gcj02ToBd09(point.gcj02.asSystem(CoordinateSystem.GCJ02))
        return JsonObject().apply {
            addProperty("flag", flag)
            addProperty("glat", round6(point.gcj02.latitude))
            addProperty("glon", round6(point.gcj02.longitude))
            addProperty("id", point.id)
            addProperty("isFixed", if (point.isFixed) 1 else 0)
            addProperty("isPass", point.passed)
            addProperty("lat", round6(bd09.latitude))
            addProperty("lon", round6(bd09.longitude))
            addProperty("pointName", point.name)
            addProperty("position", point.position)
            addProperty("state", 0)
        }.toString()
    }

    // ---- signed entity -------------------------------------------------------

    /** The 31 non-null fields of `UploadSignEntity`, stringified in declaration order. */
    private fun signFields(
        input: RunReportInput,
        distance: Int,
        duration: Long,
        stepsNum: Int,
        avgStepFreq: Int,
        speedStored: Long,
        ascent: Int,
        calorie: Int,
        useMobilityTools: Int,
    ): Map<String, String> = linkedMapOf(
        "address" to input.address,
        "avgPower" to avgPower(input, duration).toString(),
        "avgStepFreq" to avgStepFreq.toString(),
        "calorie" to calorie.toString(),
        "complete" to input.complete.toString(),
        "errorCode" to ERROR_CODE_UNCHECKED.toString(),
        "faceCheck" to "0",
        "geeToken" to "",
        "getPrize" to "false",
        "goalId" to input.goalId.toString(),
        "policy" to input.policy.toString(),
        "selDistance" to input.selDistance.toString(),
        "selRunTime" to input.selRunTime.toString(),
        "selectedUnid" to input.unid.toString(),
        "speed" to speedStored.toString(),
        "sportType" to input.sportType.toString(),
        "startTime" to input.startMillis.toString(),
        "status" to statusOf(useMobilityTools).toString(),
        "stopTime" to input.stopMillis.toString(),
        "themeId" to input.themeId.toString(),
        "totalAscent" to ascent.toString(),
        "totalDis" to distance.toString(),
        "totalSteps" to stepsNum.toString(),
        "totalTime" to duration.toString(),
        "uid" to input.uid.toString(),
        "unCompleteReason" to input.unCompleteReason.toString(),
        // `SportRecord.getUnauthorized()`：权威值由权限状态算出（`OooOo.java:448`），不是 0。
        "unauthorized" to input.unauthorized.toString(),
        // 正文/签名与信封**共用同一个** [useMobilityTools]：官方 `setSegmentJson`
        // （`UploadFormatEntity.java:461-497`）先拿分段表算出它，再把同一个 int 同时写进
        // `useMobilityTools` 与（=1 时）`status`。本客户端的 `segment_json` 走的是另一条路
        // （`RunDataEntity.segment_json`，不经那次改写），所以这里直接复用公式的结果，
        // 不让两处各算一遍。
        "useMobilityTools" to useMobilityTools.toString(),
        "uuid" to input.uuid,
        "validDis" to distance.toString(),
        "validTime" to duration.toString(),
    )

    /**
     * `o0000O0O.OooO0O0()`: the profile weight, or the official fallback when the profile has none
     * or could not be read — 67 kg for a male account (`sex == 1`), 54 kg otherwise.
     */
    fun weightOf(profileWeightKg: Double, male: Boolean): Double = when {
        profileWeightKg > 0.0 -> profileWeightKg
        male -> MALE_FALLBACK_WEIGHT_KG
        else -> OTHER_FALLBACK_WEIGHT_KG
    }

    /**
     * `o0000O0O.OooO0OO` → `OooO00o`: the kilocalories burned over [durationSeconds], **in one
     * shot from the whole-run average pace**.
     *
     * ⚠️ 这不是官方实时链的口径 —— 只保留给「手里没有任何 10 秒行」的调用方。官方累加的是
     * [caloriesByTenSecondSegments]；两者不等价（见那个函数 KDoc 的 Jensen 论证）。
     *
     * The dex derives its own argument from the run — `d2 = totalDis / 1000` km, then
     * `(totalTime / 60) / d2` — which is **minutes per kilometre (pace)**, and `OooO0Oo` branches
     * at 12 and 10 on exactly that scale: 12+ is a walk (`1 + 33.6/pace`, approaching 1 met),
     * 10–12 a jog (`102/pace - 3.7`), below 10 a run (`33/pace + 4.1`). Reading it as km/h would
     * put every real run in the same branch and make the branches meaningless.
     *
     * The `Math.rint(met * 10) / 10` of `OooO0Oo` is applied here too: the dex rounds the met to one
     * decimal (half-to-even) **inside** the MET table before multiplying, and dropping it shifts
     * every figure in the third significant digit (the live 6168 m / 2609 s record: 8.781 → rint 8.8).
     *
     * The live record at 7.05 min/km → `33/7.05 + 4.1` = 8.781 → 8.8 met → 8.8 * 67 kg * 0.7247 h =
     * **425** kcal at the dex's fallback weight; its stored 512 then implies a ~80 kg runner, which
     * is why the profile weight is read from `user/info` instead of assumed.
     *
     * `OooO00o` returns a double and the `(int)` cast in `OooO0OO` truncates.
     */
    fun calorie(profileWeightKg: Double, male: Boolean, distanceMeters: Double, durationSeconds: Long): Int {
        if (distanceMeters <= 0.0 || durationSeconds <= 0L) return 0
        val kilometres = distanceMeters / 1000.0
        val paceMinutes = (durationSeconds / 60.0) / kilometres
        val met = metForPace(paceMinutes)
        return (met * weightOf(profileWeightKg, male) * (durationSeconds / 3600.0)).toInt()
    }

    /**
     * 官方实时链的 `calorie`：每满 **10 个跑步秒**按**当时**的累计时间 / 累计距离取一次 MET，
     * 乘 `10/3600` 小时，再累加；整场末尾只截断一次。
     *
     * 溯源 `BaseRunPImpl.timeChanged`（`B/mvi/sport/BaseRunPImpl.java:2278-2305`，逐秒回调，
     * `mTotalTime = time` 先写，再进 `while (time >= lastConsumptionTime + 10)`）：
     *
     * ```java
     * totalConsumptionKcal += o0000O0O.OooO0OO(this.mTotalTime, this.mTotalDis, 10);  // :2292
     * lastConsumptionTime += 10;                                                     // 段起点 += 10
     * saveConsumptionSegment(segStart, (int) totalConsumptionKcal);                  // 落库才截断
     * ```
     *
     * 三个常量都是**同一段**的，不是整场的：`OooO0OO(j, d, i)` 的第三个参数 `i` 是段长（恒 10），
     * `OooO00o` 里乘的是 `i / 3600.0` 小时。`j` 是**当时**的累计秒（`mTotalTime` 刚被赋成当前
     * `time`），`d` 是**最新一次** `distanceChanged` 的累计距离 —— 两者不是同一瞬间采的，但都是
     * 「现在」，不是整场平均。
     *
     * 为什么逐段累加与「整场平均配速算一次」不是等价重构：`met(pace)` 是三段分段线性函数
     * （`1 + 33.6/p`、`102/p - 3.7`、`33/p + 4.1`），**二阶导在整条定义域上恒为正**——
     * 逐段取函数值再平均 ≥ 对平均配速取一次（Jensen）。而且两个线性段在 10 min/km 处换斜率，
     * 所以「先快后慢」与「先慢后快」会往**相反**方向偏：同一份 10 行数据（5 段 40 m + 5 段 12 m，
     * 共 260 m / 100 s），先快后慢 → 20 kcal，倒过来 → 10 kcal，整场平均 → 17 kcal。三个整数都
     * 在 `RunReportBuilderCalorieTest.theSegmentSumIsNotTheWholeRunAverage` 里钉着。
     *
     * ## 尾段（不满 10 秒的零头）
     *
     * 官方 `timeChanged` 只在 `time >= lastConsumptionTime + 10` 时推进，所以尾段**永远不会**被
     * 算进去；打包时 `BaseRunPImpl.java:1497` 取的是
     * `E/entity/room/RunConsumptionDao_Impl.java:105`
     *
     * ```sql
     * SELECT COALESCE(MAX(total_kcal), 0) FROM RunConsumption WHERE session_timestamp = ?
     * ```
     *
     * 即**落库序列的最大值** = 最后一个 10 秒点的 `(int)` 截断值。按这个证据，尾段从没进过库，
     * 所以 [TAIL_SEGMENT_INCLUDED] 默认 **false**（只算整 10 秒）。
     *
     * 但反方向也自圆其说：`RunSessionController` 用 `SavedRun.durationMillis` 作为 totalTime，
     * 它比最后一个 10 秒点多出零头；若真实上传走的是「结束时再补算一次」的实现，尾段就该计入。
     * **官方真值只能靠一次官方端样本对照确定**（拿官方跑一场、比对回读的 `calorie` 与两种口径），
     * 在那之前选「有 SQL 证据」的那一边。
     *
     * ## 恢复跑步
     *
     * 进程被杀后恢复时，`BaseRunPImpl.java:1238-1247` 从
     * `RunConsumptionRecorder$getLastConsumptionState$2` 拿回 `(lastSegmentStartSec + 10,
     * lastTotalKcal)` 并写回 `lastConsumptionTime` / `totalConsumptionKcal`，所以停之前算过的
     * 那 10 秒不会重算。那条恢复查询是
     * `E/entity/room/RunConsumptionDao_Impl.java:85`
     *
     * ```sql
     * SELECT * FROM RunConsumption WHERE session_timestamp = ? ORDER BY segment_start_sec DESC LIMIT 1
     * ```
     *
     * 本函数是纯函数、不知道行是本次进程写的还是接回来的；[SpeedPerTenSec] 列表本身就是那份
     * 落库序列（`RunSessionController` 恢复时经 `TenSecondSampler.begin(initialRows=…)` 接回），
     * 所以「已算过的段不重算」由「一行只喂一次」保证，不需要额外状态。
     *
     * @param speedPerTenSec `speed_json` 的行，**按跑步顺序**；每行的 [SpeedPerTenSec.distance]
     *   是窗口增量（米），不是累计值。
     * @param durationSeconds 跑步计时器（暂停不推进）的总秒数。
     * @param profileWeightKg `UserInfo.weight`；0 表示未知，走 [weightOf] 的 67/54 回退。
     * @param male `UserInfo.sex == 1`。
     */
    fun caloriesByTenSecondSegments(
        speedPerTenSec: List<SpeedPerTenSec>,
        durationSeconds: Long,
        profileWeightKg: Double,
        male: Boolean,
    ): Int {
        val weight = weightOf(profileWeightKg, male)
        // Double 累加，只在最后截断一次（官方 `totalConsumptionKcal` 是 double，
        // 截断只发生在 `saveConsumptionSegment(segStart, (int) d)`）。
        var totalKcal = 0.0
        var cumulativeDis = 0.0
        // 段数由**跑步计时**决定，不由行数决定：官方 `while (time >= last + 10)` 数的是秒
        // （`BaseRunPImpl.java:2280-2302`），所以 `duration = 25` 只有 2 段，第 3 个窗口不存
        // 在也不是理由；反过来，10 秒行少落了几行也只少累加那几行里已经发生的距离。
        val slices = durationSeconds / SEGMENT_SECONDS
        // 没有任何 10 秒行 = 没有距离证据（旧记录、或采样器在 10 秒前就结束）。官方这条链的
        // 距离来自实时 `mTotalDis`；本客户端只有行里的距离，缺它就无从取 MET，报 0 而不是把
        // 整场当成 0 距离的 12 分钟配速去计价。
        if (slices > 0 && speedPerTenSec.isEmpty()) return 0

        for (slice in 1..slices) {
            // 第 `slice` 段累计的距离 = 前 `slice` 个 10 秒行的距离之和；行不够时后面的段
            // 沿用已经累计到的距离（官方这时 `mTotalDis` 也不再涨）。
            speedPerTenSec.getOrNull((slice - 1).toInt())?.let { cumulativeDis += it.distance }
            totalKcal += kilocaloriesForSegment(
                cumulativeSeconds = slice * SEGMENT_SECONDS,
                cumulativeDis = cumulativeDis,
                segmentSeconds = SEGMENT_SECONDS,
                weight = weight,
            )
        }

        if (TAIL_SEGMENT_INCLUDED && durationSeconds > slices * SEGMENT_SECONDS) {
            totalKcal += kilocaloriesForSegment(
                cumulativeSeconds = durationSeconds,
                cumulativeDis = cumulativeDis,
                segmentSeconds = durationSeconds - slices * SEGMENT_SECONDS,
                weight = weight,
            )
        }

        return totalKcal.toInt()
    }

    /**
     * `o0000O0O.OooO0OO(j, d, i)` → `OooO00o`：一段的千卡（**这一段**的，不是整场）。
     *
     * ```java
     * double d2 = d / 1000.0d;                                  // km
     * return OooO00o((d2 <= 0.0d || d < 10.0d) ? 12.0d : (j / 60.0d) / d2, ((double) i) / 3600.0d);
     * //      OooO00o(met, hours) = OooO0Oo(met) * OooO0O0() * hours   // weight
     * ```
     *
     * `d2 <= 0` **或** `d < 10` 时强制按 12 min/km（走路档）算 —— 距离太短时配速没有意义。
     * [segmentSeconds] 是段长，乘成小时；这正是官方与「整场平均」最容易被看漏的一处。
     */
    private fun kilocaloriesForSegment(
        cumulativeSeconds: Long,
        cumulativeDis: Double,
        segmentSeconds: Long,
        weight: Double,
    ): Double {
        val kilometres = cumulativeDis / 1000.0
        val pace = if (kilometres <= 0.0 || cumulativeDis < 10.0) {
            12.0
        } else {
            (cumulativeSeconds / 60.0) / kilometres
        }
        return metForPace(pace) * weight * (segmentSeconds / 3600.0)
    }

    /**
     * `o0000O0O.OooO0Oo(pace)`：配速（min/km）→ MET，含 `Math.rint(x * 10) / 10`。
     *
     * `rint` 是**四舍六入五成双**（round half to even），不是四舍五入：`90.5 → 90 → 9.0`，
     * 而不是 `91 → 9.1`。KDoc 里的单测用 `t=10s, d=25m`（pace 6.6667 → 原始 9.05 met）钉住这一点。
     *
     * 三个分支（`p >= 12` 走路 / `p >= 10` 慢跑 / 其余跑步）与 `OooO0Oo` 的 if/else 一一对应。
     */
    private fun metForPace(paceMinutesPerKm: Double): Double {
        if (paceMinutesPerKm <= 0.0) return 1.0
        val met = when {
            paceMinutesPerKm >= 12.0 -> 1.0 + 33.6 / paceMinutesPerKm
            paceMinutesPerKm >= 10.0 -> 102.0 / paceMinutesPerKm - 3.7
            else -> 33.0 / paceMinutesPerKm + 4.1
        }
        // `kotlin.math.rint` 不存在，`java.lang.Math.rint` 才是 `Math.rint` 的同一个函数
        // （四舍六入五成双，返回 double）。
        return Math.rint(met * 10.0) / 10.0
    }

    private fun calorieOf(input: RunReportInput, duration: Long): Int =
        caloriesByTenSecondSegments(
            speedPerTenSec = input.speedPerTenSec,
            durationSeconds = duration,
            profileWeightKg = input.weightKg,
            male = input.male,
        )

    /**
     * `BaseRunPImpl.java:1511-1516`: `(int) ((weight * 1.1 * 60) / pace / 3.6)`.
     *
     * `pace` is the **raw, unrounded** [paceMinutesPerKm] result — the dex reaches this branch only
     * when that pace is `> 0` and divides by it unrounded; feeding it the stored 7.05 would shift
     * the result. `weight` is `o0000O0O.OooO0O0()` (`core/o0000O0O.java:13-23`): the profile
     * weight, else 67 kg for a male account (`sex == 1`), else 54 kg.
     *
     * 6168 m / 2609 s → pace 7.049827 min/km → 67 * 1.1 * 60 / 7.049827 / 3.6 = 174.29 → 174.
     */
    private fun avgPower(input: RunReportInput, duration: Long): Int {
        val pace = paceMinutesPerKm(input.distanceMeters, duration)
        if (pace <= 0.0) return 0
        val weight = weightOf(input.weightKg, input.male)
        return (((weight * 1.1 * 60.0) / pace) / 3.6).toInt()
    }

    /**
     * `UploadFormatEntity` in its own field order. Gson drops null fields.
     *
     * `segmentJson`, `fivePointJson` and the status fields are the values `CreditRunPIml.getSportRecord`
     * leaves on the entity for the real-time path: `setSegmentJson` writes `""` when its list is
     * null (never null), `setFivePointJson` writes the text of a `PointJsonEntity` (not a bare
     * array), and `complete` comes from `mStatus == 1` rather than being fixed. The history builder
     * (`RunUploadHelper`) is the path that sends `""` here — it is not this one.
     */
    private fun bodyOf(
        input: RunReportInput,
        distance: Int,
        duration: Long,
        stepsNum: Int,
        avgStepFreq: Int,
        speedStored: Long,
        ascent: Int,
        calorie: Int,
        originalSign: String,
        signature: String,
        useMobilityTools: Int,
    ): JsonObject = JsonObject().apply {
        addProperty("address", input.address)
        addProperty("allLocJson", "")
        addProperty("avgPower", avgPower(input, duration))
        addProperty("avgStepFreq", avgStepFreq)
        addProperty("calorie", calorie)
        addProperty("complete", input.complete)
        addProperty("errorCode", ERROR_CODE_UNCHECKED)
        addProperty("faceCheck", 0)
        // The real-time path's `setFivePointJson(Gson.toJson(PointJsonEntity))`: a JSON *string*
        // holding the container, which is exactly what the OBS envelope's `fixed_point_json` is too.
        addProperty("fivePointJson", fivePointContainer(input))
        addProperty("geeToken", "")
        addProperty("getPrize", false)
        addProperty("goalId", input.goalId)
        addProperty("isUpload", false)
        addProperty("latitude", 0.0)
        addProperty("longitude", 0.0)
        addProperty("maxRunTime", 0)
        addProperty("minSteps", 0)
        addProperty("more", true)
        addProperty("originalSign", originalSign)
        addProperty("policy", input.policy)
        addProperty("roomId", input.roomId)
        addProperty("selDistance", input.selDistance)
        addProperty("selRunTime", input.selRunTime)
        addProperty("selectedUnid", input.unid)
        // **正文的 `segmentJson` 恒为 `""`，这是官方的最终结果，不是缺实现。**
        // `UploadFormatEntity.setSegmentJson(...)`（`UploadFormatEntity.java:461-497`）最后一行
        // 是 `this.segmentJson = "";`（`:494`）——它先用入参算完 `useMobilityTools`，再把字段
        // 无条件清空；而实时直传（`BaseRunPImpl` 路径）根本没调这个方法，字段保持 `""`
        // （`:350` 的 `setSegmentJson(String)` 默认值也只在传入 null 时写 `""`）。所以官方正常
        // 跑完，正文这一项一定为空串；分段数据走的是信封 `segment_json`
        // （`RunDataEntity.segment_json`），与本键无关。往这里塞 JSON 只会被服务端当成异常值。
        addProperty("segmentJson", "")
        addProperty("signature", signature)
        addProperty("speed", speedStored)
        // The dex proves only that the original clips per-10-second arrays into the body; it does
        // not prove how a bucket is started or closed, so neither series is guessed here.
        add("speedPerTenSec", JsonArray())
        addProperty("sportType", input.sportType)
        addProperty("startTime", input.startMillis)
        addProperty("status", statusOf(useMobilityTools))
        add("stepsPerTenSec", JsonArray())
        addProperty("stopTime", input.stopMillis)
        addProperty("themeId", input.themeId)
        addProperty("totalAscent", ascent)
        addProperty("totalDis", distance)
        addProperty("totalSteps", stepsNum)
        addProperty("totalTime", duration)
        addProperty("uid", input.uid)
        addProperty("unCompleteReason", input.unCompleteReason)
        addProperty("unauthorized", input.unauthorized)
        // 与签名同一个 int（见 [signFields] 的注释），两处不一致服务端校验就对不上。
        addProperty("useMobilityTools", useMobilityTools)
        addProperty("uuid", input.uuid)
        addProperty("validDis", distance)
        addProperty("validTime", duration)
    }

    // ---- misc ----------------------------------------------------------------

    /** `(int) totalDis` in `BaseRunPImpl.getUploadEntity()`: truncation toward zero. */
    private fun distanceOf(input: RunReportInput): Int = input.distanceMeters.toInt()

    private fun round2(value: Double): Double =
        if (!value.isFinite()) 0.0
        else BigDecimal(value.toString()).setScale(2, RoundingMode.HALF_UP).toDouble()
}
