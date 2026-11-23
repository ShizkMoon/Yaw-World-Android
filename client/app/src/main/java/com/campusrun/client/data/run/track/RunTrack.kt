package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import kotlin.math.ceil

/** One accepted GPS sample. Always stored in GCJ-02, which is what the campus backend speaks. */
data class TrackSample(
    val point: GeoPoint,
    val timestampMillis: Long,
    /** Reported accuracy in metres; [Float.NaN] when the platform did not say. */
    val accuracyMeters: Float,
    /**
     * Ellipsoidal height in metres at this sample, the one input to the official `totalAscent`.
     *
     * [Double.NaN] 表示平台没给海拔（不是「海拔为零」）。官方 `bdA` 来自高德
     * `AMapLocation.getAltitude()`，类型是 `double`，Gson 必序列化，非 GPS 点返回 **0.0**，
     * 官方**从不省略这个键**。上传端因此把 NaN 写成 `0.0` 发送，与官方「高德在非 GPS 点返回 0」
     * 同形；`totalAscent` 也按同一个「NaN → 0.0」口径参与计算，详见
     * `RunReportBuilder.totalAscent`。
     */
    val altitudeMeters: Double = Double.NaN,
    /**
     * 该点是「暂停/重启后的第一个被接收的点」：它开启一段新的配速基线，与上一个点之间**不算
     * 时长**。
     *
     * 官方就是这么做的：恢复跑步后的第一个有效点走 `OooOOO.java:518-522` 的恢复分支
     * （`iOoooOOO = 5`），`speed`/`avgSpeed` 都不赋值、保持 0——恢复点与暂停前最后一个点之间的
     * 墙钟差（整段暂停）从不进入行配速。这里的标记让上传端复现同一件事，且它随轨迹一起落盘，
     * 所以进程重建后写入的点也能正确分段。
     */
    val startsNewSegment: Boolean = false,
    /**
     * 上传行 `MyLocation.count`，即官方 `AMapLocation.getSatellites()` 报的卫星数；同时是收点
     * 打分制的 `countTier` 输入（[TrackPointScore.satellitePoints]）。
     *
     * 0 表示平台没有报（无 GNSS 回调、网络定位、旧记录没有这个字段）。**0 在打分制里是 `<3`
     * 一档、0 分**，见 [TrackPointScore] 的风险说明。它不参与签名。
     */
    val satellites: Int = 0,
    /**
     * 收点打分制的 `locationType == 1` **近似**：平台 `Location.getProvider()`，`"gps"` 视为
     * GPS。官方 `AMapLocation.getLocationType()` 的 `1` 包含「GPS 为主 + 网络/缓存补偿」，与
     * provider 不等价（`analysis/findings/2026-11-02-point-filter-scoring-plan.md` §1.4）。
     *
     * 默认 `"unknown"`：旧记录与直接构造的样本没有这个事实，按「不是 GPS」处理 —— 与「未知按最
     * 差算」同向。它不参与签名，也不进行字段。
     */
    val provider: String = "unknown",
    /**
     * 收点打分制的 `speedTier` 输入：平台 `Location.getSpeed()`，单位 m/s（与官方
     * `AMapLocation.getSpeed()` 同源同单位）。`> 0` 给 10 分，`0` / 负值 / `NaN` 都是 0 分。
     *
     * `0f` 既可能是「静止」也可能是「平台没报」（`hasSpeed()` 为 false 时
     * `AndroidLocationSource` 写 0）：两者在官方那里同形，都只可能是 0 分。它不参与签名。
     */
    val speedMetersPerSecond: Float = 0f,
    /**
     * 上传行 `MyLocation.type`，即官方 `PluginableLocationManager.java:527` 写入、`:152-212`
     * 的 `Oooo00O` 判出来的类型码：
     *
     * | type | 含义 |
     * | --- | --- |
     * | `0` | 正常有效点 |
     * | `-1` | `SportJniUtils.isValidPoint` 判否，但官方**照样落库、照样上传** |
     * | `3` | 出了围栏（`changeInArea(false)`）：同一版本的 230 行、4.7% |
     * | `5` | 起跑行（我们由 `RunReportBuilder` 对首个有效行覆盖） |
     * | `6` | 收尾行（对最后一个有效行覆盖；官方 `updateLastValidPoint` 也是改最后一条有效行） |
     * | `7` | 本跳配速 `< 2.0 min/km`（快于 30 km/h）⇒ 视为跳变，**不计入里程** |
     * | `8` | 恢复跑步（未拉活） |
     * | `9` | 恢复跑步（已拉活） |
     *
     * 官方查轨迹是 `where flag = timestamp and count != -999 orderBy id`，**不按 type 过滤**
     * （`SportRecord.java:154-156`），所以被拒的点必须留在行里，否则包体比官方少一大截、
     * 被服务端反查轨迹时对不上。本客户端产生的只有 `0 / -1 / 2 / 3 / 5 / 6 / 7 / 8`。
     *
     * 「收不收这个点」与「算不算这段距离」是两件事：前者由 `isValidPoint` 决定（行 `-1`），
     * 后者是 `Oooo00O` 的另一套配速分支（行 `7`）。后者仍是一行有效点：它推进「上一个有效点」
     * 基线，只是 `totalDis` 不加这一跳（`core/sport/OooOOO0.java` 的 `Oooo` 在 `d2 < 2.0`
     * 分支里把 `d3` 置 0，行 `type = 7`）。
     *
     * 已知未实现（都写在这里，避免以后误以为漏了）：
     *
     * - `3` 只是**标记**：生成器没有逐点围栏状态，`TrackFabricator` 把一段场内定的行标成 3
     *   （真机那些行的坐标确实在场外，我们的轨迹恒在场内——这是已知的形态差），所以这一行
     *   不会改变几何，只改变列值；
     * - `9` 需要官方「是否拉活」的标志，我们没有对应概念，恢复一律记 `8`。
     */
    val rowType: Int = 0,
    /**
     * 上传行 `MyLocation.locType`，即官方 `AMapLocation.getLocationType()`：1 = GPS，4 = 网络
     * 定位，5 = 离线缓存。官方三条真机记录里 99.19% 的行是 1，4/5 只出现在被拒的补点行上。
     */
    val locType: Int = 1,
    /**
     * 上传行 `MyLocation.state`，即**屏幕状态码**：1 = 亮屏，2 = 息屏，3 = 解锁
     * （`plugin/OooO0O0.java` 的广播接收）。官方一次跑步里单调 1→2→3，从不回退。
     */
    val rowState: Int = 1,
    /**
     * 上传行 `MyLocation.stepDistance`：接收机在这一点上报的步距。
     *
     * 真机 24 条里 22 条整场是 `0.0`（被拒行、恢复行也一样）；**另有两条不是**：1311029149 从第
     * 440 行起 71 行都是 `99.94087409973136`，1232250725 从第 18 行起 705 行都是
     * `8.97610263824463`。两条都是「从某一行起锁成一个值，一直到收尾」，值本身与里程、步数、
     * 配速都不相关（8.98 与 99.94 相差一个量级，都不是真正的步长）。所以这一列照样本写，
     * 缺省 `0.0`。
     */
    val stepDistanceMeters: Double = 0.0,
) {
    init {
        require(point.system == CoordinateSystem.GCJ02) { "track samples must be GCJ-02" }
    }

    companion object {
        /** 正常有效点，官方 `Oooooo(0)` 分支。 */
        const val TYPE_VALID = 0

        /** `isValidPoint` 判否：官方仍落库、仍上传，只是不计入有效距离。 */
        const val TYPE_REJECTED = -1

        /** 真机里 1.05% 的行是这个值：形态与被接收的行一致，语义未定（照样本掺入）。 */
        const val TYPE_TWO = 2

        /**
         * 出了围栏（`changeInArea(false)`）：同一版本里 230/4877 = 4.7% 的行是这个值，每条记录
         * 1..96 行连成一段，`locType` 全是 1、**里程照算**。生成器只标列值不动几何（见
         * [TrackSample.rowType] 的说明）。
         */
        const val TYPE_OUT_OF_FENCE = 3

        /** 起跑行，`RunStartViewModel.java:236` 写入。 */
        const val TYPE_START = 5

        /** 收尾行，对最后一个有效点的覆盖（`BaseRunPImpl.updateLastValidPoint`）。 */
        const val TYPE_FINISH = 6

        /** 恢复跑步（未拉活），`Oooo00O` 的 `OooOoOO() == false` 分支。 */
        const val TYPE_RESUMED = 8

        /**
         * 本跳配速 `d2 < 2.0` **min/km**（快于 30 km/h）：点收下了、行也在（与 `-1` 不同），但
         * 这一跳不计入 `totalDis`。
         *
         * 写入点有三处，判据逐字相同（`d2 = j3 / (ceil2(hop) * 60)`，量纲是**每公里分钟数**，
         * 不是 m/s）：
         *
         * - **主力路径** `core/sport/PluginableLocationManager.java:192-195`（serviceType 7/8/9/10，
         *   本客户端对齐的就是这一条）；
         * - `core/sport/OooOOO0.java:631-639` 的 `Oooo`（serviceType 3）；
         * - 旧路径 `core/sport/OooOOO.java:264-271`（serviceType 1/2）。
         *
         * 三处都是「点照收、行照落库照上传，只是本跳距离清零」。恢复分支
         * （`PluginableLocationManager.java:170-180`）**先于**配速门返回 8/9，所以恢复点永远不会
         * 被判成 7——见 [RunTrack.append] 的顺序。
         */
        const val TYPE_TOO_FAST = 7
    }
}

/**
 * Track filtering and distance accumulation.
 *
 * 两条判定分开，不能互相反推：
 *
 * - **收不收这个点**：官方 `SportJniUtils.isValidPoint` 的加权打分制（[TrackPointScore]），
 *   总分严格 `> 65`、`provider == "gps"`、且坐标不与上一个**被接受**的点完全相等才收。被拒的
 *   点照样进 [RunTrack.samples]（官方查轨迹不按 type 过滤），只是行 `type = -1`、不推进基线。
 * - **算不算这一跳的距离**：官方 `Oooo00O` 的配速分支（[countsTowardDistance]）。一个被收下的
 *   点若这一跳配速 `< 2.0 min/km`，行记 `type = 7`：点收下了、基线推进，但 [RunTrack.distanceMeters]
 *   不加。反过来不成立 —— 被拒的点不可能计距离。
 *
 * 两件事之上还有一条**优先级**：恢复后的第一个被接收点（[TrackSample.startsNewSegment]）走
 * 官方的恢复分支（`PluginableLocationManager.java:170-180`），它在配速门**之前**就返回 8/9，
 * 所以恢复点永远不是 7、也不参与配速判定。配速门只对非恢复点生效。
 */
object TrackMath {
    /**
     * A single hop longer than this between two consecutive accepted samples is a GPS jump, not a
     * run. At the official 5 s sampling interval (`AMapLocationClientOption.setInterval(5000L)`)
     * 150 m per hop is 108 km/h — still far above any human speed, so the threshold does not
     * change with the cadence. (At the old 1 Hz request it allowed ~540 km/h, i.e. it never fired
     * for anything a runner could do either.)
     *
     * 官方没有距离常量：它的门是配速 `d2 < 2.0 min/km`（[countsTowardDistance]）。5 s 采样下
     * 2.0 min/km 等价于单跳 41.67 m，**已经比 150 m 严**。这个常量只兜平台抖动：我们请求的
     * 是 5 秒一个点，但平台不保证严格 5 秒，1 秒回调下的 45 m 抖动在配速上并不超速
     * （`45000 / (45 × 60) = 16.7 min/km`），官方算式会照加。保留它作为最后一道防线，
     * 不改变常规 5 s 跑步的里程。
     *
     * **它只用于距离判定，不参与收点**：收点由 [TrackPointScore] 决定。
     */
    const val MAX_HOP_METERS = 150.0

    /**
     * 官方 `Oooo` 的「这一跳不计里程」门：配速 `d2 < 2.0`，`d2` 的单位是**每公里分钟数**
     * （`j3 / (ceil2(d) * 60)`，不是 m/s）。2.0 min/km = 30 km/h，比任何人都快，所以
     * `< 2.0` 只能是一个跳变（或位置修正），官方把它记成行 `type = 7`、`totalDis` 不加。
     */
    const val MIN_HOP_PACE_MINUTES_PER_KM = 2.0

    /**
     * `AppExtendKt.OooO0o0`: distance rounded **up** to the nearest centimetre. Both the row pace
     * (`speed`/`avgSpeed`) and the official distance gate use this rounded value, so it lives here
     * to keep the two call sites on one formula.
     */
    fun ceilToCentimetre(meters: Double): Double = ceil(meters * 100.0) / 100.0

    /**
     * `core/sport/OooOOO0.Oooo00O`: one segment's pace in **minutes per kilometre**,
     * `elapsedMs / (ceil2(hop) * 60)`. `0.0` means "unusable" and covers every dex guard at once:
     * non-positive hop or duration, a result ≤ 0 (arithmetic failure) and the dex's `>10000`
     * ceiling. The start row and a resume baseline pass 0 ms and land here.
     *
     * This is the one formula behind the row's `speed`, the distance gate and the official
     * `Oooo` branch; do not re-derive it at a call site.
     */
    fun rowPaceMinutesPerKm(hopMeters: Double, elapsedMillis: Long): Double {
        if (hopMeters <= 0.0 || elapsedMillis <= 0L) return 0.0
        val metres = ceilToCentimetre(hopMeters)
        if (metres <= 0.0) return 0.0
        val pace = elapsedMillis.toDouble() / (metres * 60.0)
        return if (pace <= 0.0 || pace > 10_000.0) 0.0 else pace
    }

    /**
     * `Oooo00O` + `Oooo`: does the hop from [previous] to [current], spanning [elapsedMillis], add
     * to `totalDis`?
     *
     * 这是与「收不收这个点」分开的第二个判定，`RunTrack.append` 与 `RunReportBuilder.rowsOf`
     * 都只调用它——两处算出的距离物理上不可能分叉。
     *
     * - `previous == null`（本段第一点）和 `elapsedMillis <= 0`（恢复基线，见
     *   [TrackSample.startsNewSegment]）都不加：dex 在首点 `d = 0.0`，`Oooo00O` 返回 0，
     *   `Oooo` 走 `< 2.0` 分支、`totalDis` 不加。
     * - 配速 `0.0` 是「算不出来」的统一出口（见 [rowPaceMinutesPerKm]），同样不加；它也覆盖了
     *   官方 `>10000` 的封顶。
     * - `hop > [MAX_HOP_METERS]` 是平台抖动的兜底，见该常量的注释。
     */
    fun countsTowardDistance(previous: TrackSample?, current: TrackSample, elapsedMillis: Long): Boolean {
        if (previous == null || elapsedMillis <= 0L) return false
        val hop = GeoMath.distanceMeters(previous.point, current.point)
        if (hop > MAX_HOP_METERS) return false
        val pace = rowPaceMinutesPerKm(hop, elapsedMillis)
        return pace >= MIN_HOP_PACE_MINUTES_PER_KM
    }

    /**
     * 这一跳的**距离**，与 [countsTowardDistance] 同一个判定：`RunTrack.append` 用它累加、
     * `RunReportBuilder.rowsOf` 用它填 `steps[]`。两处都调这一个函数，`totalDis` 不会分叉。
     */
    fun hopDistanceMeters(previous: TrackSample?, current: TrackSample, elapsedMillis: Long): Double =
        if (countsTowardDistance(previous, current, elapsedMillis)) {
            GeoMath.distanceMeters(previous!!.point, current.point)
        } else {
            0.0
        }

    /** Distance added by [next] if it were appended to a track whose last sample is [last]. */
    fun incrementMeters(last: TrackSample?, next: TrackSample): Double {
        if (last == null) return 0.0
        if (next.point.system != CoordinateSystem.GCJ02) return 0.0
        val distance = GeoMath.distanceMeters(last.point, next.point)
        return if (distance <= MAX_HOP_METERS) distance else 0.0
    }

    fun pathLengthMeters(samples: List<TrackSample>): Double {
        var total = 0.0
        for (index in 1 until samples.size) {
            total += incrementMeters(samples[index - 1], samples[index])
        }
        return total
    }
}

/**
 * Why a sample did not become a counted hop.
 *
 * [MOCK] / [SIGNAL] / [IMPLAUSIBLE] / [SAME_AS_LAST] mean the sample was **refused**: the row is
 * still stored, with `rowType = -1`, because the official `getLocList` does not filter by type and
 * the upload must contain what the server would have seen.
 *
 * [SIGNAL] is the one the official scoring filter produces: `isValidPoint`'s weighted score did not
 * clear 65, or the fix was not a GPS fix. It is deliberately **not** named after a single cause —
 * the score mixes satellites, accuracy and speed (plus a fixed stand-in for the one dimension we
 * cannot observe), so a runner-facing "accuracy is low" would be a lie in most of the cases.
 *
 * [TOO_FAST] is the different case the official split makes: the point was **accepted** (it is a
 * valid row that moves the hop baseline) but its pace is under 2.0 min/km, so the hop is booked
 * with `rowType = 7` and `totalDis` does not grow (`Oooo00O` / `Oooo`).
 */
enum class SampleRejection {
    /** Mock fix: never uploaded, so there is no row either. */
    MOCK,
    /** 打分制没收下（分数 `<= 65`）或不是 GPS 点（`locationType == 1` 的近似）。 */
    SIGNAL,
    IMPLAUSIBLE,
    /** 坐标与上一个被接受的点完全相等（官方 `sWLatLng.equals`）。 */
    SAME_AS_LAST,
    /** 点收下了（行 `type = 7`），但这一跳按配速判定为跳变、不计里程。 */
    TOO_FAST,
    NONE,
}

data class TrackAppendResult(
    /**
     * Whether the sample is a **valid** row (`0` / `8`): it was accepted and is the baseline for
     * the next hop. A `type = 7` row is also appended (`rowType != -1`) even though this is false.
     */
    val appended: Boolean,
    val rejection: SampleRejection,
    val addedMeters: Double,
    /** 实际写进行里的 `type`；[appended] 看不出 `7` 与 `-1` 的区别，这个字段可以。 */
    val rowType: Int,
)

/**
 * Mutable, in-memory track for one run. Not thread-safe by itself; the view model owns it and
 * appends from the main dispatcher.
 */
class RunTrack {
    private val _samples = ArrayList<TrackSample>()
    val samples: List<TrackSample> get() = _samples

    /**
     * The last valid row, kept as a field instead of a backwards scan: a streak of points the score
     * refuses (tunnel, indoor, cold start) would otherwise make every append walk the whole list.
     *
     * 「有效」= `rowType != -1`，**包括** `type = 7`（点收了、只是那一跳不计里程）。官方
     * `Oooo0O0O(sWLatLng)` 在 `isValidPoint` 分支里调用，`Oooo` 返回 7 之后依然会
     * `this.OooOo = sWLatLng`（`OooOOO0.java` 的有效分支尾），所以 7 行必须是下一跳的基线；
     * 否则一个跳变会连续吃掉后面每一跳的距离。
     */
    private var accepted: TrackSample? = null

    var distanceMeters: Double = 0.0
        private set

    var rejected: Int = 0
        private set

    fun last(): TrackSample? = _samples.lastOrNull()

    /**
     * The point every new hop is measured from: 官方 `Oooo0O0O(sWLatLng)` 只在**有效点**上调用
     * （`PluginableLocationManager.java:512`，在 `zIsValidPoint` 分支里），被拒的点只 `Oooo(...)`
     * 那个「最后一次看到的点」。所以距离判定与「坐标是否完全相等」都必须从最后一个**有效**点
     * 量起，否则一个被拒的点会吃掉下一跳的整段距离。
     */
    private fun lastAccepted(): TrackSample? = accepted

    /**
     * Append [sample]. Mock fixes are refused outright (the official app forwards them, but we
     * never upload a track, so keeping fake points would only corrupt the distance shown to the
     * runner).
     *
     * Every other sample — accepted or refused — becomes a row, mirroring the official store: a
     * point `isValidPoint` refuses is written with `type = -1` and **still uploaded** (`getLocList`
     * has no type filter). Refused rows add no distance, and they do not move the hop baseline: the
     * next accepted point is measured from the last accepted one, exactly like `Oooo0O0O`.
     *
     * 收点判定（官方 `isValidPoint`，[TrackPointScore]）是一条链，前一个条件不成立就写 `-1`
     * 并返回，基线不动：
     *
     * 1. 坐标自身合法（[GeoPoint.isValid]）—— 我们自己的护栏，官方没有这一条；
     * 2. `provider == "gps"`（`locationType == 1` 的近似，见 [TrackPointScore.isGps]）；
     * 3. 加权分数 `> 65`；
     * 4. 坐标不与上一个被接受的点**完全相等**（官方 `sWLatLng.equals` 逐分量 `==`）。
     *
     * 「算不算距离」是另一个判定（[TrackMath.countsTowardDistance]，官方 `Oooo00O`）：一个被
     * **收下**的点若这一跳配速 `< 2.0 min/km`，行记 `type = 7`、[distanceMeters] 不加，但它
     * 仍然是有效基线。[TrackAppendResult.appended] 只表示「是不是 0/8 行」，
     * [TrackAppendResult.rowType] 才是行的真实类型。
     */
    fun append(sample: TrackSample, isMock: Boolean = false): TrackAppendResult {
        if (isMock) {
            rejected++
            // 官方会转发 mock 点、也不把它记成 -1；我们连行都不建（不上传假轨迹），这里的
            // rowType 只是「没有行」的占位。
            return TrackAppendResult(false, SampleRejection.MOCK, 0.0, TrackSample.TYPE_REJECTED)
        }
        if (!sample.point.isValid) {
            rejected++
            addRow(sample, TrackSample.TYPE_REJECTED)
            return TrackAppendResult(false, SampleRejection.IMPLAUSIBLE, 0.0, TrackSample.TYPE_REJECTED)
        }
        if (!TrackPointScore.isGps(sample.provider)) {
            rejected++
            addRow(sample, TrackSample.TYPE_REJECTED)
            return TrackAppendResult(false, SampleRejection.SIGNAL, 0.0, TrackSample.TYPE_REJECTED)
        }
        val score = TrackPointScore.score(
            satellites = sample.satellites,
            accuracyMeters = sample.accuracyMeters,
            speedMetersPerSecond = sample.speedMetersPerSecond,
        )
        if (!TrackPointScore.accepts(score)) {
            rejected++
            addRow(sample, TrackSample.TYPE_REJECTED)
            return TrackAppendResult(false, SampleRejection.SIGNAL, 0.0, TrackSample.TYPE_REJECTED)
        }
        // 恢复后的第一个被接收点走官方的恢复分支，行类型是 8；其余有效点是 0。
        // （被拒的点永远是 -1，即便它恰好是恢复后的第一个点——官方 `Oooo00O` 只在有效分支里跑。）
        val acceptedType = if (sample.startsNewSegment) TrackSample.TYPE_RESUMED else TrackSample.TYPE_VALID
        val previous = lastAccepted()
        if (previous == null) {
            addRow(sample, acceptedType)
            accepted = _samples.last()
            return TrackAppendResult(true, SampleRejection.NONE, 0.0, acceptedType)
        }
        // 恢复分支**先于**配速门（`PluginableLocationManager.java:170-180`）：恢复后的第一个被
        // 接收点无条件写 8/9，不看 `d2`。官方那一跳的 `totalDis` 也是 `+0`（`:179`），所以这里
        // 与「首点」一样不加距离，只推进基线；`speed`/`avgSpeed` 由上传端按 `startsNewSegment`
        // 写 0，与官方恢复行「不调 setSpeed」同形。
        //
        // 以前这一步排在配速门之后：暂停后第一个点若离得近（暂停期间几乎没动），`d2` 可能
        // `< 2.0`，于是恢复点被写成 7、`appended` 还是 false——两个错一起出。现在顺序与 dex 一致。
        if (sample.startsNewSegment) {
            addRow(sample, TrackSample.TYPE_RESUMED)
            accepted = _samples.last()
            return TrackAppendResult(true, SampleRejection.NONE, 0.0, TrackSample.TYPE_RESUMED)
        }
        // 官方硬条件：与上一个被接受的点**坐标完全相等**则拒（`sWLatLng.equals` 逐分量 `==`）。
        // 不再是 0.5 m：0.01–0.49 m 的移动官方会收下并计入里程，由距离判定（配速门）决定算不算。
        if (previous.point.latitude == sample.point.latitude &&
            previous.point.longitude == sample.point.longitude
        ) {
            rejected++
            addRow(sample, TrackSample.TYPE_REJECTED)
            return TrackAppendResult(false, SampleRejection.SAME_AS_LAST, 0.0, TrackSample.TYPE_REJECTED)
        }
        // 超长跳不再拒点：官方也没有「跳变 > N 米就扔掉这个点」的规则（`Oooo` 只在
        // `d2 < 2.0` 时不计这一跳）。150 m 上限并进距离判定（[TrackMath.countsTowardDistance]），
        // 因此 200 m / 5 s 这样的跳变与官方一样记成行 7，而不是 -1。
        val elapsedMillis = sample.timestampMillis - previous.timestampMillis
        val counted = TrackMath.hopDistanceMeters(previous, sample, elapsedMillis)
        if (!TrackMath.countsTowardDistance(previous, sample, elapsedMillis)) {
            // 官方跳变分支：点收下、行 type = 7、基线推进、totalDis 不动。
            addRow(sample, TrackSample.TYPE_TOO_FAST)
            accepted = _samples.last()
            return TrackAppendResult(false, SampleRejection.TOO_FAST, 0.0, TrackSample.TYPE_TOO_FAST)
        }
        addRow(sample, acceptedType)
        accepted = _samples.last()
        distanceMeters += counted
        return TrackAppendResult(true, SampleRejection.NONE, counted, acceptedType)
    }

    /**
     * Rows the caller already decided about are stored as they are: `RunSessionMachine.restore`
     * replays persisted samples, and re-deriving `rowType` there would turn a stored `-1` back into
     * `0` (or vice versa) without any new evidence.
     *
     * [distanceMeters] is the restored run's own total, passed in instead of re-derived: the
     * replay must not decide whether a stored hop "counted" with today's filter, and the caller
     * already persisted the number the runner was shown. Later [append] calls accumulate on top.
     */
    fun restore(samples: List<TrackSample>, distanceMeters: Double) {
        _samples.addAll(samples)
        accepted = _samples.lastOrNull { it.rowType != TrackSample.TYPE_REJECTED }
        this.distanceMeters = distanceMeters
    }

    /**
     * The point that starts the fresh, distance-free baseline a resume creates. It is stored with
     * [TrackSample.startsNewSegment] set so the uploader can put the segment boundary where the
     * official client does, even after the track has been through the store, and with
     * `rowType = 8` — the official resume branch (`Oooo00O` :174) writes 8 (not pulled alive) or 9
     * (pulled alive); we have no "pulled alive" notion, so it is always 8.
     *
     * The point is a normal row, not a refusal: it is what the runner's first post-pause fix was,
     * so it also becomes the baseline for the next hop.
     */
    fun resetBaseline(sample: TrackSample) {
        val resumed = sample.copy(startsNewSegment = true, rowType = TrackSample.TYPE_RESUMED)
        _samples.add(resumed)
        accepted = resumed
    }

    private fun addRow(sample: TrackSample, rowType: Int) {
        _samples.add(if (sample.rowType == rowType) sample else sample.copy(rowType = rowType))
    }
}
