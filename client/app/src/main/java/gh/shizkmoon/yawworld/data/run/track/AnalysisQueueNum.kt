package gh.shizkmoon.yawworld.data.run.track

/**
 * 官方 `RunRuleModel.timeInterval` 的下限：小于 10 秒时**不启用分析分段**，`queueNum` 恒 0。
 *
 * `entity/RunRuleModel.java:9` 的 `timeInterval_minValue = 10`；旧路径只有
 * `CacheDataUtils...OooOOo0() >= 10` 才挂分段插件（`core/sport/OooO0O0.java:25`、`:97`），
 * 插件路径的 7/8/10 号组合同理（`core/sport/LocationManagerRegistry.java:30-61`）。所以服务端
 * 即使下发了 5 或 0，官方也不会让号推进。这不是本客户端的近似，是官方的开关条件。
 */
internal const val MIN_ANALYSIS_SEGMENT_SECONDS = 10

/**
 * 一行上传数据所属的**分析分段号**（官方 `queueNum`），0 基。
 *
 * 官方语义（``.agents/knowledge/collect-engine.md``）：
 *
 * - 开跑时归零（`core/sport/plugin/OooO0O0.java:20-24`）；
 * - **有效 GPS 点**到达、且 `跑步秒 - 上次分析锚点 >= timeInterval` 时，先结算旧段再 `+1`
 *   （`core/sport/plugin/OooO0O0.java:56-66` + `core/sport/OooO00o.java:197-203`）；
 * - 10 秒行写下的那一刻直接取当前分段号（`core/sport/plugin/OooOo00.java:56`），逐点行同理
 *   （`core/sport/PluginableLocationManager.java:219`）。
 *
 * **为什么只能是近似**：官方的换号由 GPS 回调线程触发，10 秒行由独立的每秒计时器触发，两者
 * 相位异步。同样是 20 秒的运行时，一次换号可能落在 19.8 s 的有效点、也可能落在 20.4 s 的下一个
 * 点，而 10 秒行在 20.0 s 已经写出——同一行在不同运行里可以拿到不同的号。仅凭客户端状态复现
 * 不了这个相位差。
 *
 * 本函数取 [runningSeconds]（**跑步秒**，暂停不推进；与 `SportRecord.totalTime` 同口径）除以
 * [timeIntervalSeconds] 的整数商：
 *
 * - **段数一致**：第 k 段的判定边界 `k * timeInterval` 与官方的锚点推进同尺度；
 * - **换号处可能差一行**：只在某个 10 秒行/逐点行恰好跨过边界、而官方那次推进落在相邻 GPS 点
 *   的那一刻不同，误差 ±1 行；
 * - [timeIntervalSeconds] 小于 [MIN_ANALYSIS_SEGMENT_SECONDS] 时恒 0（官方不启用分段）。
 *
 * 这是**已证明最接近**的口径（方案 A/B 见 `.agents/knowledge/collect-engine.md`），不是伪造：两个 10 秒数组与 `run_data`
 * 三处都调用这一个函数，物理上不可能分叉。
 */
internal fun analysisQueueNum(runningSeconds: Long, timeIntervalSeconds: Int): Int {
    if (timeIntervalSeconds < MIN_ANALYSIS_SEGMENT_SECONDS) return 0
    if (runningSeconds <= 0L) return 0
    return (runningSeconds / timeIntervalSeconds).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
