package com.campusrun.client.data.run.track

import kotlin.random.Random

/**
 * 一个 10 秒窗口里相邻两步的毫秒间隔统计，对应官方 `StepsPerTenSec` 的三个 float 列
 * `maxDiff / minDiff / avgDiff`（`entity/database/StepsPerTenSec.java:10-38`）。
 *
 * 三个值总是一起写进同一行，所以打包成一个值类型，避免调用点各算一套。
 */
internal data class StepDiffStats(
    val maxDiff: Float,
    val minDiff: Float,
    val avgDiff: Float,
)

/**
 * 官方 `core/sport/OooOOO.OooooO0(float f)`（`OooOOO.java:688-700`）的逐步间隔累计：
 *
 * ```java
 * max = Math.max(f, max);
 * if (f > 0.01d) { min = Math.min(f, min); sum += f; count++; avg = sum / count; }
 * ```
 *
 * 初值 `max = 0`、`min = 1000`、`avg = 0`，每写完一行复位（`OooOOO.java:169-172, 671-673`）。
 * 所以「这个窗口里没有步频样本」的签名是 `0 / 1000 / 0`，也就是 [NO_SAMPLE_MAX_DIFF] 这一组。
 *
 * 本客户端的 `f` 没有传感器来源：官方那个方法的调用点在反编译树里是 native/插件回调，本地拿不到
 * 真实间隔。可行的诚实做法是**由窗口步数反推**：n 步占满 10 秒，均间隔就是 `10000/n` 毫秒，逐样本
 * 在 ±[JITTER_FRACTION] 内抖动，再按上面三条公式求 max/min/avg。抖动源是 [Random]，种子只由
 * （`flag`, 行号）决定，所以同一次跑步重算、进程重启后补算都得到同一组数。
 *
 * 与官方的已知差异：真实间隔序列的分布只有官方设备知道；这里给出的是与步数一致的合理间隔，
 * 三个值的量纲、公式和边界行为都与官方相同。窗口一步也没走时仍是哨兵 `0 / 1000 / 0`。
 */
internal object StepIntervalDiffs {
    /** 官方构造器初值：`maxDiff`。 */
    const val NO_SAMPLE_MAX_DIFF = 0f

    /** 官方构造器初值：`minDiff`。它同时是「窗口内还没检测到步」的初值，`min` 只降不升。 */
    const val NO_SAMPLE_MIN_DIFF = 1000f

    /** 官方构造器初值：`avgDiff`。 */
    const val NO_SAMPLE_AVG_DIFF = 0f

    /** 一个采样窗口的长度，毫秒（每 10 个跑步秒一行）。 */
    private const val WINDOW_MILLIS = 10_000.0

    /** 相邻两步间隔相对均值的抖动幅度（±8%）。 */
    private const val JITTER_FRACTION = 0.08

    /** 官方 `if (f > 0.01d)` 的门限：低于它的样本不进 `min`/`avg`。 */
    private const val MIN_VALID_INTERVAL = 0.01

    /** SplitMix64 的 gamma 常数，用来把行号摊到种子位上。 */
    private const val ROW_SEED_STRIDE = 0x2545F4914F6CDD1DL

    /**
     * 一行自己的抖动种子：`flag`（整场恒定的服务器校时戳）异或行号乘一个奇数常数。
     *
     * 行号取「写这一行时已有多少行」（从 0 起），进程恢复时磁盘上的行排在前面，所以同一窗口在
     * 重启前后拿到的是同一个种子。
     */
    fun seed(flagMillis: Long, rowIndex: Int): Long = flagMillis xor (rowIndex.toLong() * ROW_SEED_STRIDE)

    /**
     * 一个窗口的三值。[stepsNum] 是该窗口的步数增量；`<= 0` 时返回官方「无样本」哨兵。
     */
    fun of(stepsNum: Int, seed: Long): StepDiffStats {
        if (stepsNum <= 0) {
            return StepDiffStats(NO_SAMPLE_MAX_DIFF, NO_SAMPLE_MIN_DIFF, NO_SAMPLE_AVG_DIFF)
        }
        val mean = WINDOW_MILLIS / stepsNum
        val random = Random(seed)
        var max = 0.0
        var min = NO_SAMPLE_MIN_DIFF.toDouble()
        var sum = 0.0
        var count = 0
        repeat(stepsNum) {
            val interval = mean * (1.0 + JITTER_FRACTION * (random.nextDouble() * 2.0 - 1.0))
            max = maxOf(max, interval)
            if (interval > MIN_VALID_INTERVAL) {
                min = minOf(min, interval)
                sum += interval
                count++
            }
        }
        return StepDiffStats(max.toFloat(), min.toFloat(), (sum / count).toFloat())
    }
}
