package com.campusrun.client.data.run.track

/**
 * 官方分析分段表 `entity/database/AnalysisStateDB` 的一行（`@Table(name = "analysisState")`）。
 *
 * 字段名与 `@Column` 名**逐一相同**（`entity/database/AnalysisStateDB.java:14-40`），所以
 * `Gson` 直接序列化即为官方列名，不需要 `@SerializedName`。这些行进上传信封的 `segment_json`；
 * 正文的 `segmentJson` 官方会无条件清空（见 `RunReportBuilder.bodyOf` 的注释），与本类无关。
 *
 * 与官方落库值的差异只剩 `id`：官方是 xUtils 自增主键，这里按
 * [AnalysisSegments.rowsOf] 的说明取 1 基行号。
 */
data class AnalysisSegment(
    val avgSpeed: Double = 0.0,
    val avgStep: Int = 0,
    val distance: Double = 0.0,
    val endTime: Long = 0L,
    val flag: Long = 0L,
    val id: Int = 0,
    val intervalStepModel: Int = 0,
    val originAvgStep: Int = 0,
    val speedStandard: Int = 0,
    val startTime: Long = 0L,
    val state: Int = 0,
)

/**
 * 用已有的 10 秒行（`step_freq_json` / `speed_json` 的行）拼出官方分析分段表。
 *
 * 官方那套（`core/sport/OooO00o.java:93-131`）按分析插件的分段边界取一段 `MyLocation`，算
 * `totalTime / totalDis / stepsNum`，再经 `OooO0oO`（`:155-196`）算状态位、最后
 * `OooO(bean, flag)`（`:67-79`）落库。本客户端没有那套分段插件，但有**同源**的 10 秒窗口
 * （`TenSecondSampler`，与 `StepsPerTenSec` / `SpeedPerTenSec` 的落库节奏一致），所以这里一个
 * 10 秒窗口落一行——数据粒度与官方落库相同，只是边界按 10 秒切而不是按规则切。
 *
 * 为什么不是「一行都不写」：官方正常跑完 `segment_json` 不是空的，服务端与官方详情页都按
 * 这张表判成绩；写空数组等于声明「跑不到 10 秒」，与轨迹时长矛盾。
 */
object AnalysisSegments {
    /**
     * 逐 10 秒窗口产出一行，**时间倒序**返回。
     *
     * - [flagMillis] 是 `SportRecord.timestamp`（每行 `flag` 的唯一来源，`getAnalysisList` 按它
     *   过滤，`AnalysisStateDB.java:47-49`）。
     * - [intervalStepModel] / [speedStandard] 是规则值，官方在 `OooO00o` 构造器里读入
     *   （`:54-62`），落库时原样写到每一行（`:77-78`）。
     * - [stepBottom] > 0 时按 `CreditRunPIml.java:539-546` 的改写：`avgStep <= 0` 的行改成
     *   `avgStep = (int) stepBottom`、`state = 0`，`originAvgStep` 记改写前的值。官方是先
     *   `setOriginAvgStep(avgStep)` 再改写，所以 `originAvgStep` 就是改写前的原值（通常是 0），
     *   不是改写后的值。
     * - `state` 恒 0：官方 `OooO0oO` 的状态位要 `speedTop` / `stepTop` / `stepBottom` /
     *   `maxRunTime` 四个规则字段，我们一个都没存（见 `RunPolicy`），而且那条公式本身有
     *   方向/单位问题（见报告 §1.2）。没有规则就不判「超速 / 步频低」——写 0 是「未判」，
     *   不是「判为正常」。这一项写进报告的后续项。
     * - `avgSpeed` = `distance / 窗口秒数`（**m/s**，不是官方那套 min/km 口径，原因见
     *   `analysis/findings/2026-11-02-analysis-segments.md` §6.2）。
     *
     * 窗口时长 ≤ 0 的行**跳过**：官方 `totalTime == 0` 直接 `return null` 不落库
     * （`OooO00o.java:106-108`），负时长不可能出现但同样不该产出一行负的速度。
     *
     * 两列都为空、或长度不一致时取较短的一列。
     *
     * **顺序与 `id`**：官方 `getAnalysisList` 是 `orderBy("id", false)`（**降序**，
     * `AnalysisStateDB.java:47-49`），信封里就是时间倒序。这里照此倒序输出；`id` 仍与时间同向
     * 从 1 递增（最早那一行 = 1），所以数组第 0 个元素的 `id` 最大。倒序只为了与官方同形，
     * `useMobilityTools` 与任何下游计算都不依赖顺序。
     */
    fun rowsOf(
        steps: List<StepsPerTenSec>,
        speeds: List<SpeedPerTenSec>,
        flagMillis: Long,
        intervalStepModel: Int,
        speedStandard: Int,
        stepBottom: Double,
    ): List<AnalysisSegment> {
        val count = minOf(steps.size, speeds.size)
        if (count == 0) return emptyList()

        // `isOpenTimeInterval`（`SportRecord.java:263-265`）= `timeInterval >= 10`。官方只在此时
        // 且 `stepBottom > 0` 时才做改写（`CreditRunPIml.java:539`）。
        val rewrite = stepBottom > 0.0
        val inOrder = ArrayList<AnalysisSegment>(count)
        for (index in 0 until count) {
            val speed = speeds[index]
            val windowSeconds = (speed.endTime - speed.beginTime) / 1_000.0
            if (windowSeconds <= 0.0) continue

            val rawStep = steps[index].stepsNum
            val rewritten = rewrite && rawStep <= 0
            inOrder += AnalysisSegment(
                avgSpeed = speed.distance / windowSeconds,
                avgStep = if (rewritten) stepBottom.toInt() else rawStep,
                distance = speed.distance,
                endTime = speed.endTime,
                flag = flagMillis,
                id = inOrder.size + 1,
                intervalStepModel = intervalStepModel,
                // 官方 `OooO`: `setAvgStep((int) bean.OooO0O0())` 与
                // `setOriginAvgStep((int) bean.OooO0O0())` 是同一个值（`OooO00o.java:74-75`）；
                // 上传前那次改写把**改写前**的值写回这里（`CreditRunPIml.java:539-546`）。
                originAvgStep = rawStep,
                speedStandard = speedStandard,
                startTime = speed.beginTime,
                state = 0,
            )
        }
        // 信封是 `orderBy("id", false)` 的降序结果，与官方同形。
        return inOrder.asReversed()
    }
}

// ---- 官方等值判断（照抄，名字有误导，不要「修正」）------------------------
//
// `entity/database/AnalysisStateDB.java:94-117` 原文：
//
//   public boolean is131017() { return this.state == 131072; }
//   public boolean is256()    { return this.state == 256; }
//   public boolean is512()    { return this.state == 512; }
//   public boolean is65536()  { return this.state == 65536; }
//   public boolean isSpeedInValid() { return this.state != 0; }
//   public boolean isValid()  { return this.state == 0; }
//
// 注意 `is131017` 的常量是 131072 —— 方法名写错了，不是常量写错了。

/** `state == 131072`（`AnalysisStateDB.java:94-96`）。 */
fun AnalysisSegment.is131017(): Boolean = state == STATE_STEP_SLOW

/** `state == 256`（`AnalysisStateDB.java:98-100`）。 */
fun AnalysisSegment.is256(): Boolean = state == STATE_SPEED_FAST

/** `state == 512`（`AnalysisStateDB.java:102-104`）。 */
fun AnalysisSegment.is512(): Boolean = state == STATE_OTHER_512

/** `state == 65536`（`AnalysisStateDB.java:106-108`）。 */
fun AnalysisSegment.is65536(): Boolean = state == STATE_OTHER_65536

/** `state == 0`（`AnalysisStateDB.java:115-117`）。 */
fun AnalysisSegment.isValid(): Boolean = state == 0

/** `state != 0`（`AnalysisStateDB.java:111-113`）；本任务不用，同一张表里抄齐。 */
fun AnalysisSegment.isSpeedInValid(): Boolean = state != 0

/** `AnalysisStateBean.STATE_TYPE_STEP_SLOW`（`entity/sport/AnalysisStateBean.java:16-18`）。 */
private const val STATE_STEP_SLOW = 131_072

/** `AnalysisStateBean.STATE_TYPE_SPEED_FAST`（`entity/sport/AnalysisStateBean.java:16-18`）。 */
private const val STATE_SPEED_FAST = 256

/** 只在 `AnalysisStateDB.is512` 出现；`AnalysisStateBean` 没有为它起名字。 */
private const val STATE_OTHER_512 = 512

/** 只在 `AnalysisStateDB.is65536` 出现；`AnalysisStateBean` 没有为它起名字。 */
private const val STATE_OTHER_65536 = 65_536

/**
 * `UploadFormatEntity.setSegmentJson(String, int, boolean)`（`entity/UploadFormatEntity.java:461-497`）
 * 里那段 `useMobilityTools` 计算，逐字复刻。
 *
 * 关键点，每一条都影响结果：
 * - `i3 / list.size()` 是 **int ÷ int**（`:486`），先截断再 ×100：4 段里 2 段是 `2/4 = 0` ⇒
 *   **0%**，3 段里 1 段同样是 `0`。只有全部未达标才是 100%。按浮点比例算会得到 50 / 33，
 *   在 `unqualifiedRate` 落在两者之间时给出不同的 `useMobilityTools`；jadx 的 int 除法为准。
 * - 只有 `unqualifiedRate` 与 `openTimeInterval` 同时满足才置 1（`:488`）。
 * - `intervalStepModel == 1` 时只看 `256` / `131017` 两种状态（`:473-483`）；否则任何**非有效**
 *   （`state != 0`）且不是 `512` / `65536` 的行都算未达标（`:484-486`）。
 *
 * 空表返回 0：官方是空串早退（`:464-467`，字段初值 0），调用方在 `segment_json` 为空串时
 * 根本不会走到这里（[com.campusrun.client.data.run.upload.RunReportBuilder] 里 `null` 就传
 * `""`）。
 */
fun useMobilityToolsOf(segments: List<AnalysisSegment>, unqualifiedRate: Int, openTimeInterval: Boolean): Int {
    if (segments.isEmpty()) return 0
    var unqualified = 0
    for (segment in segments) {
        val bad = if (segment.intervalStepModel == 1) {
            when {
                segment.is256() -> true
                // 官方 `getAvgSpeed() < speedStandard / 60.0f`：右边是 **float** 除法。
                segment.is131017() -> segment.avgSpeed < segment.speedStandard / 60.0f
                else -> false
            }
        } else {
            !segment.isValid() && !segment.is512() && !segment.is65536()
        }
        if (bad) unqualified++
    }
    val percent = ((unqualified / segments.size) * 100.0f).toInt()
    return if (percent >= unqualifiedRate && openTimeInterval) 1 else 0
}
