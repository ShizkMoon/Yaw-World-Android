package com.campusrun.client.data.run.track

/**
 * 上传信封 `step_freq_json` 里的一行，对应官方 `entity/database/StepsPerTenSec`。
 *
 * 官方每跑满 10 个「跑步秒」（暂停不推进的计时器）写一行：步数是**两次采样快照相减的增量**，
 * 不是累计值（`oo00oO/OooOO0O.java:228-272`：`dStep = this.OooO0oo - this.OooOOO`）。字段顺序
 * 与 `StepsPerTenSec.java` 的 `@Column` 声明顺序一致，Gson 直接按字段名序列化即为 JSON 键。
 *
 * 与官方的已知差异（序列化时不要「修正」，这些就是本客户端能给出的诚实值）：
 *
 * - [id] 是**行号 + 1**：官方是数据库自增主键，真机样本里同一记录内连续、起点任意、从不为 0，
 *   这里取「从 1 起连续」，与 core 的行号口径一致。缺省的 0 只在还没排号时出现。
 * - [queueNum] 是分析分段号，由 [analysisQueueNum] 按**行结束时的跑步秒**算出：与官方同 0 基、
 *   时段数一致，只因 GPS 回调与 10 秒计时器的相位差可能在换号处差一行。`timeInterval < 10`
 *   时恒 0（官方不启用分段）。口径与推导见 [analysisQueueNum] 的 KDoc。
 *   上传前 `RunReportBuilder.tenSecondRowsOf` 会把它换成从 `run_data` 行里读回的同一个号
 *   （`RowSeries.queueNumAt`），所以最终发出去的字节不看这里的相位估。
 * - [maxDiff]/[minDiff]/[avgDiff] 恒为 `0f / 1000f / 0f`：官方三条真机记录的 616 行全是这三个值
 *   （`0/0/1000`，含 `stepsNum = 0` 的窗口）。旧实现按窗口步数反推间隔统计，真机数据否掉了那条路。
 * - 键序是**字典序**，不是 `StepsPerTenSec.java` 的 `@Column` 顺序：真机记录的 `step_freq_json`
 *   行从 `avgDiff` 起头。字段声明顺序就是发包顺序，改顺序前先看一眼样本。
 * - [state] 恒为 0：官方 `StepsPerTenSec` 构造器强制 `this.state = 0`
 *   （`entity/database/StepsPerTenSec.java:127-137`），结算时 `OooO00o.OooO0o` 又把整表刷成 0
 *   （`core/sport/OooO00o.java:133-137`）。合格与否写在配速行上（见 [SpeedPerTenSec.state]），
 *   不在这一列。
 * - [flag] 整场恒定，等于本次跑步的服务器校时时间戳（本客户端取 `RunSessionState.startedAtEpochMillis`）。
 */
data class StepsPerTenSec(
    val avgDiff: Float = STEP_DIFF_AVG,
    val beginTime: Long = 0L,
    val endTime: Long = 0L,
    val flag: Long = 0L,
    val id: Int = 0,
    val maxDiff: Float = STEP_DIFF_MAX,
    val minDiff: Float = STEP_DIFF_MIN,
    val queueNum: Int = 0,
    val state: Int = 0,
    val stepsNum: Int = 0,
)

/**
 * 上传信封 `speed_json` 里的一行，对应官方 `entity/database/SpeedPerTenSec`。
 *
 * 与 [StepsPerTenSec] 同一窗口、同一触发点：每跑满 10 个跑步秒写一行，[distance] 是窗口内
 * **距离增量**（米，`d - this.OooO00o`），不是累计距离。字段顺序与 `SpeedPerTenSec.java` 的
 * `@Column` 声明顺序一致。
 *
 * 与官方的已知差异同 [StepsPerTenSec]：[id] 恒为 0，[flag] 整场恒定为服务器的校时时间戳；
 * [queueNum] 同样由 [analysisQueueNum] 算出。
 */
data class SpeedPerTenSec(
    val beginTime: Long = 0L,
    val distance: Double = 0.0,
    val endTime: Long = 0L,
    val flag: Long = 0L,
    /**
     * 0 = 覆盖这一行的分析段合格，2 = 段不合格，1 = 还没有任何段结算过它。
     *
     * 官方建行时写 `OooO00o.OooO0o0()`（`core/sport/OooO00o.java:133-135`）= `timeInterval >= 10 ? 1 : 0`，
     * 段结算时把 `state = 1` 的那批行刷成 `z ? 0 : 2`（`:138-141`，`z` 即段 `state == 0`）。
     * 采样器建行时不知道未来会不会有段结算它，所以一律给 0，由上传时的分段结算
     * （[SegmentSettlement.speedRowStates]）整体覆盖。
     */
    val id: Int = 0,
    val queueNum: Int = 0,
    val state: Int = 0,
)

/** 一次快照里的两个序列，始终等长且逐行对应同一个 10 秒窗口。 */
data class TenSecondRows(
    val steps: List<StepsPerTenSec> = emptyList(),
    val speeds: List<SpeedPerTenSec> = emptyList(),
)

/** `StepsPerTenSec` 三值列的常量：官方三条真机记录的 616 行逐行都是 `0 / 0 / 1000`。 */
const val STEP_DIFF_AVG = 0f
const val STEP_DIFF_MAX = 0f
const val STEP_DIFF_MIN = 1000f

/** 官方采样窗口：每满 10 个跑步秒一行。 */
const val TEN_SECOND_INTERVAL_MILLIS = 10_000L

/**
 * 把「跑步秒」时间轴切成 10 秒窗口，并在每个窗口关闭时产出两行。
 *
 * 复刻 `core/sport/plugin/OooOo00.java:39-56` 的触发：跑满 10 个跑步秒写第一行（窗口起点是
 * 跑步秒 0，即起跑那一秒），之后每满 10 秒一行；`beginTime` 是窗口起点的墙钟，`endTime` 是
 * 触发瞬间的墙钟，下一行的 `beginTime` 就是上一行的 `endTime`。时间轴参数一律是**跑步计时器**
 * 的值（暂停不推进），不是墙钟。
 *
 * 窗口内步数与距离都取**快照差值**，由调用方每 10 秒读一次累计值即可，不在传感器回调里做
 * 任何事。暂停期间调用方不推进跑步秒、也不调用 [onElapsed]，所以不写行；恢复后计时从暂停
 * 前的累计值继续，前一窗口的零头自然并进恢复后的第一行；`beginTime` 仍停在暂停前最后一次
 * 写行的时刻，于是两行之间的墙钟差把整段暂停包了进去——官方 `this.OooO0oO` 只在写行时更新，
 * 行为相同，不要「修正」。本类本身**不感知暂停**，只在 [begin] 时重置全部状态。
 *
 * 行随 `RunSessionState` 一起落盘（控制器每 5 秒左右持久化一次），进程被杀后由控制器把
 * 磁盘上的行经 [begin] 的 `initialRows` 传回来接上；最多丢失最后一次持久化之后新增的那
 * 5~6 秒里的行。
 *
 * `queueNum` 不依赖采样器的可变计数：行创建时保持默认 0，同时记下该行结束的**跑步秒**
 * （[rowEndRunningMillis]），[rows] 导出时按这个跑步秒走同一个 [analysisQueueNum] 打号。
 * 暂停、进程恢复、接上磁盘旧行都不会让号漂移；磁盘旧行没有跑步秒，保留它落盘时的号。
 */
internal class TenSecondSampler(
    private val intervalMillis: Long = TEN_SECOND_INTERVAL_MILLIS,
) {
    private val stepRows = ArrayList<StepsPerTenSec>()
    private val speedRows = ArrayList<SpeedPerTenSec>()

    /**
     * 与 [stepRows] / [speedRows] 逐行对应的「该行结束时的跑步秒」（毫秒），[rows] 用它算
     * `queueNum`。进程恢复时接上的旧行没有这个信息，统一记 -1，导出时保留它们已落盘的号。
     */
    private val rowEndRunningMillis = ArrayList<Long>()

    /**
     * `RunRuleModel.timeInterval`（秒）：分析分段的长度。默认 0 表示服务端没给；小于
     * [MIN_ANALYSIS_SEGMENT_SECONDS] 时官方不启用分段，[analysisQueueNum] 恒 0。
     */
    private var timeIntervalSeconds = 0

    /** 下一个关闭窗口的跑步秒；起跑时为第一个 10 秒点。 */
    private var nextBoundaryMillis = intervalMillis

    /** 当前窗口打开时的跑步秒与两个累计快照。 */
    private var windowBeginMillis = 0L
    private var windowSteps = 0L
    private var windowDistance = 0.0

    /**
     * 下一行 `beginTime` 的墙钟：起跑墙钟，或最近一次写行的 `endTime`。与官方的 `this.OooO0oO`
     * 同义——它只在写行时被赋成 `now`，所以暂停期间不推进，恢复后第一行的 `beginTime` 仍是
     * 暂停前最后一次写行的时刻，两行之间的墙钟差把整段暂停包了进去。
     */
    private var windowBeginWallMillis = 0L

    /** `flag`：本次跑步的服务器校时时间戳，整场恒定。 */
    private var flag = 0L
    private var active = false

    /**
     * 标记采样起点并清空已有行。起跑时传跑步秒 0、累计步数/距离 0、起跑墙钟；进程恢复时传
     * 已累计的跑步时间、当前累计步数与距离、恢复瞬间的墙钟，并用 [initialRows] 接上磁盘里
     * 已经写出的行，使恢复后的第一个窗口从恢复那一秒起算。
     *
     * [timeIntervalSeconds] 是规则里的 `RunRuleModel.timeInterval`，只用来说明「段有多长」；
     * 0 表示服务端没给（< 10 时不启用分段，与官方一致）。
     */
    fun begin(
        runningElapsedMillis: Long,
        wallMillis: Long,
        stepsSoFar: Long,
        distanceMeters: Double,
        flag: Long,
        initialRows: TenSecondRows = TenSecondRows(),
        timeIntervalSeconds: Int = 0,
    ) {
        stepRows.clear()
        stepRows.addAll(initialRows.steps)
        speedRows.clear()
        speedRows.addAll(initialRows.speeds)
        rowEndRunningMillis.clear()
        // 磁盘上的行结束于哪一秒没有落盘；保留它们已有的 queueNum，不在这里重算。
        repeat(initialRows.steps.size) { rowEndRunningMillis += UNKNOWN_ROW_END_RUNNING_MILLIS }
        this.timeIntervalSeconds = timeIntervalSeconds
        this.flag = flag
        windowBeginMillis = runningElapsedMillis
        windowBeginWallMillis = wallMillis
        windowSteps = stepsSoFar
        windowDistance = distanceMeters
        nextBoundaryMillis = nextBoundaryAfter(runningElapsedMillis)
        active = true
    }

    /**
     * 用当前跑步秒检查是否该关闭窗口。
     *
     * [nowWallMillis] 是触发瞬间的墙钟，写进 `endTime`。返回本次是否写了行。若计时器一次越过
     * 多个 10 秒点（进程被冻结后恢复），只按当前时刻结算**一个**窗口，因为这段时间里传感器
     * 本身也没有读数，补行只会伪造增量；随后边界顺延到下一个 10 秒点。
     *
     * [timeIntervalSeconds] 会被记下（默认沿用 [begin] 给的值），只影响 [rows] 导出时算的
     * `queueNum`；写行的触发仍然只由 10 个跑步秒决定。
     */
    fun onElapsed(
        runningElapsedMillis: Long,
        stepsSoFar: Long,
        distanceMeters: Double,
        nowWallMillis: Long,
        timeIntervalSeconds: Int = this.timeIntervalSeconds,
    ): Boolean {
        if (!active || runningElapsedMillis < nextBoundaryMillis) return false

        val stepsDelta = (stepsSoFar - windowSteps).coerceAtLeast(0L)
        val distanceDelta = (distanceMeters - windowDistance).coerceAtLeast(0.0)
        val startWall = windowBeginWallMillis
        val endWall = nowWallMillis.coerceAtLeast(startWall)
        val stepsNum = stepsDelta.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        // 三值列走常量（官方真机 0/0/1000），不再从窗口步数反推间隔。
        stepRows += StepsPerTenSec(
            beginTime = startWall,
            endTime = endWall,
            flag = flag,
            id = stepRows.size + 1,
            stepsNum = stepsNum,
        )
        speedRows += SpeedPerTenSec(
            beginTime = startWall,
            distance = distanceDelta,
            endTime = endWall,
            flag = flag,
            id = speedRows.size + 1,
        )
        rowEndRunningMillis += runningElapsedMillis
        this.timeIntervalSeconds = timeIntervalSeconds

        windowBeginMillis = runningElapsedMillis
        windowBeginWallMillis = endWall
        windowSteps = stepsSoFar
        windowDistance = distanceMeters
        nextBoundaryMillis = nextBoundaryAfter(runningElapsedMillis)
        return true
    }

    /**
     * 导出两列行，并给每行打上分析分段号。
     *
     * [timeIntervalSeconds] 可以在导出时再取一次（暂停/恢复不会改规则值）；号由
     * [analysisQueueNum] 从**该行结束的跑步秒**算出，所以同一行不会因为导出时刻不同而变号；
     * 从上一次进程接过来的磁盘旧行没有跑步秒，保留它落盘时的号。
     *
     * 这里的号只是建行时手上有的近似值：官方读的是那一刻的分段号游标，而此刻未来还没发生。
     * 建包时 `RunReportBuilder.tenSecondRowsOf` 会用 `run_data` 行读回的真值覆盖它。
     */
    fun rows(timeIntervalSeconds: Int = this.timeIntervalSeconds): TenSecondRows {
        this.timeIntervalSeconds = timeIntervalSeconds
        return TenSecondRows(
            steps = stepRows.mapIndexed { index, row -> row.withQueueNum(index, timeIntervalSeconds) },
            speeds = speedRows.mapIndexed { index, row -> row.withQueueNum(index, timeIntervalSeconds) },
        )
    }

    /** 一行结束的跑步秒 → 分段号；未知（磁盘旧行）就原样返回。两列共用这一个映射。 */
    private fun StepsPerTenSec.withQueueNum(index: Int, timeIntervalSeconds: Int): StepsPerTenSec {
        val end = rowEndRunningMillis.getOrNull(index) ?: UNKNOWN_ROW_END_RUNNING_MILLIS
        return if (end < 0L) this else copy(queueNum = analysisQueueNum(end / 1_000L, timeIntervalSeconds))
    }

    private fun SpeedPerTenSec.withQueueNum(index: Int, timeIntervalSeconds: Int): SpeedPerTenSec {
        val end = rowEndRunningMillis.getOrNull(index) ?: UNKNOWN_ROW_END_RUNNING_MILLIS
        return if (end < 0L) this else copy(queueNum = analysisQueueNum(end / 1_000L, timeIntervalSeconds))
    }

    private fun nextBoundaryAfter(runningElapsedMillis: Long): Long =
        (runningElapsedMillis / intervalMillis + 1) * intervalMillis

    private companion object {
        /** 不知道行结束跑步秒时的哨兵（磁盘接上的旧行），导出时保留其已有 `queueNum`。 */
        const val UNKNOWN_ROW_END_RUNNING_MILLIS = -1L
    }
}
