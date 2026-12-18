package gh.shizkmoon.yawworld.data.run.track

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
 *   上传时 core 会把它换成从 `run_data` 行里读回的同一个号
 *   （`yaw-world-core/protocol/src/api/report/series.rs` 的 `queue_num_at`），所以最终发出去的字节不看这里的相位估。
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
