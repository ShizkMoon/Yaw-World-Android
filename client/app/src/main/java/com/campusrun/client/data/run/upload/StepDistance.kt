package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint

/**
 * 官方 `stepDistance` 的状态对象，逐字段对应 `core/sport/plugin/OooOOO0.java`
 * （`PluginableLocationManager` 持有的那个 `ctx`）。
 *
 * 名字与 dex 的对照见 `analysis/findings/2026-11-02-step-distance.md` §1.2 的表。这里只保留
 * [StepDistance] 用得到的那几个；`ctx` 的其余字段（计时、圈数、上报回调）与本列无关。
 */
class StepDistanceState {
    /** `OooOOOO`：本行的 `stepDistance`，单位米，`double`，**不取整**。 */
    var stepDistance: Double = 0.0

    /**
     * `OooO0O0`：官方自己的累计位移，单位米。
     *
     * 主算式**不读它**（见 [StepDistance.advance] 的注释：`hop` 里减的是 [sideAccum]，不是这个），
     * 只在分支 B/D/E 累加 `max(hop, 0)`。保留它是为了与 dex 状态一一对应、并让测试能观察
     * 「stepDistance 与 totalDis 各自怎么走」；行里的 `totalDis` 不用它（见 [RunReportBuilder.rowsOf]）。
     */
    var totalDis: Double = 0.0

    /** `OooOOOo`：挂账，单位米。被丢弃的那一跳，等下一个有效点按分支 B/D 并入。 */
    var pending: Double = 0.0

    /**
     * `OooOOo0`：侧向累加（模式位 A 下的伪步暂存），单位米。
     *
     * `OooOo0()` 读的就是它，而 `hop` 减的也是它（`PluginableLocationManager` 字节码 `0x0005`
     * `invoke-virtual OooOo0:()D` → 读字段 `OooOOo0`）。全 dex 只有两处写它：
     * `PluginableLocationManager.java:511` 每个有效点清零、`plugin/OooOOOO.java:43`（模式位 A 的
     * 伪步）。模式位 A 恒 false 时它恒 0，`hop` 就是真实的这一跳距离。
     */
    var sideAccum: Double = 0.0

    /** `OooO0o`：最后一个**有效点**的坐标；被拒点从不更新它（`PluginableLocationManager.java:512`）。 */
    var lastAccepted: GeoPoint? = null

    /**
     * `this.OooO00o`（伪步插件自己的字段，不是 `ctx` 的）：上一拍 tick 读到的累计步数。
     *
     * 只在 [StepDistance.compensate] 里用。本客户端拿不到 1 秒粒度的步数（`RunReportInput` 只有
     * 整场 `totalSteps` 与 10 秒行），`compensate` 目前没有调用方，这个字段恒 0 —— 见
     * `analysis/findings/2026-11-02-step-distance.md` §5.4。
     */
    var prevStepCount: Int = 0

    /**
     * `OooO0Oo`：模式位 A。**业务语义未证明**（报告 §7），本客户端恒 `false`：
     * 唯一写入点 `PluginableLocationManager.java:270` 的入参来自外部回调，我们取不到；且
     * 分支 A 与分支 E 对 `stepDistance` 的增量相同（都加 `absHop`），差别只在 `totalDis` 与
     * 返回的 type。恒 false 等价「不走分支 A」，不是编数据。
     */
    var modeA: Boolean = false

    /** `OooOO0`：暂停中。只有伪步的门禁读它。 */
    var paused: Boolean = false

    /** `OooOOoo`：连续无效点数（伪步门限 `> 2`）。被拒点 +1，有效点清零（`PluginableLocationManager.java:524-525`/`:504`）。 */
    var consecutiveInvalid: Int = 0

    /**
     * `OooO`：「恢复跑步待处理」。
     *
     * 官方在 `OooOo0O()`（`PluginableLocationManager.java:454`）置位，由**恢复后的第一个有效点**
     * 消费（`:170-180`）。本客户端逐点重算整条轨迹，没有「从 DB 回填」这一步，所以只在
     * `startsNewSegment` 的点上 [StepDistance.requestResume]，效果与 dex 等价：
     * `stepDistance += 挂账`、`totalDis += 0`、清标志。§5.2 的字段表漏了这一项，这里补上。
     */
    var resumePending: Boolean = false

    /** 有效点收尾：注销掉 `OooOOo0`/`OooOO0o` 的语义，这里一次清零（`PluginableLocationManager.java:510-512`）。 */
    internal fun finish(point: GeoPoint) {
        pending = 0.0
        sideAccum = 0.0
        lastAccepted = point
    }
}

/**
 * `MyLocation.stepDistance` 的官方算法（`PluginableLocationManager.Oooo00O`，`java:152-211`）。
 *
 * 它**不是**「步数 × 步幅」：每一步加的是「这一跳里倒退/跳变的那部分位移」，正向里程记进官方
 * 自己的 `totalDis`。完整对账见 `analysis/findings/2026-11-02-step-distance.md`。
 */
object StepDistance {
    /**
     * 分支 E / 无基线时本函数返回的「没有特别判定」值。dex 在分支 E 返回的是点位判定的结果，
     * 本函数不复制那套打分，见 [advance] 的说明。
     */
    const val NORMAL_TYPE = 0

    /** 分支 D（`:194` `type = 7`）：配速 `< 2.0` 或算不出，这一跳不计里程。 */
    const val TOO_FAST_TYPE = 7

    /**
     * 逐点主算式，控制流逐字对照 `Oooo00O`（字节码 `313ae8-313d24`）：四个分支互斥，A/B/C 提前
     * 返回，只有 D/E 落到 `totalDis` 累加；而「挂账清零 + 侧向清零 + 基线更新」在
     * `if (zIsValidPoint)` 内、`Oooo00O` 之外（`PluginableLocationManager.java:510-512`），
     * 所以每个有效点都执行 —— 这就是 [StepDistanceState.finish] 在四条返回路径上各调一次的原因。
     *
     * - `hop = d − sideAccum − pending`（`:156`）。**不是**减 `totalDis`：字节码 `0x0005`
     *   调的是 `OooOo0()`，它读字段 `OooOOo0`（侧向累加）；`totalDis` 的 getter 是 `OooOo0o()`。
     *   报告 §5.3 的伪代码在这里写成 `totalDis`，与同一份报告的 §1.2/§8 以及 legacy
     *   `OooOOO0.Oooo(:568)` 都矛盾，本实现按字节码。
     * - `absHop` 只在 `hop < 0` 时取正值；正常前进的 `hop > 0` **不**增加 `stepDistance`。
     *
     * 参数：
     * - [paceMinPerKm]：官方 `d2`，这一跳的配速（min/km，`0` 表示算不出）。`< 2.0` 或 `0`
     *   都走分支 D（官方 `OooOoo` 把算不出的情况返回 0）。
     * - [inFence]：官方 `fence != null && !fence.OooO0OO(point)` 取反。本客户端**没有逐点围栏
     *   状态**（`RunReportBuilder` 只拿到整场的 `geoFencesJson`，逐点判定会变成编数据），所以
     *   调用方恒传 `true` —— 等价「不走分支 C」，而不是「围栏内」这个未测量的结论。
     * - [modeA]：见 [StepDistanceState.modeA]，恒 `false`。
     *
     * 返回官方 `Oooo00O` 的返回值（`:158` 的 `type`，初值 3；A/C 返回 3、B 返回 8、D 置 7）。
     * 本客户端**不拿它当行类型**：行的 `type` 由 `RunReportBuilder` 的既有判定给出，这里返回
     * 只是为了测试能把「走了哪个分支」钉住。
     *
     * 分支 E 的返回是唯一的偏差：dex 在那里写的是**点位判定**的返回值（`:198`/`:207`，由
     * `isValidPoint`/`changeInArea` 给出），本函数不做那套打分（行 `-1` 在调用方就已分流），
     * 所以返回 [NORMAL_TYPE] 并在注释里标明，而不是编一个官方值。
     */
    fun advance(
        state: StepDistanceState,
        point: GeoPoint,
        paceMinPerKm: Double,
        inFence: Boolean = true,
        modeA: Boolean = state.modeA,
    ): Int {
        val last = state.lastAccepted
        if (last == null) {
            // 起跑行：官方 `Oooo0O0O` 还没有基线，`d = 0`，行的 `stepDistance` 就是 0.0
            // （`RunStartViewModel.java:230-236`）。本行由调用方写 0.0，这里只立基线。
            state.lastAccepted = point
            state.consecutiveInvalid = 0
            return NORMAL_TYPE
        }
        val d = GeoMath.distanceMeters(last, point)              // :506
        var hop = d - state.sideAccum - state.pending            // :156
        val absHop = if (hop < 0.0) -hop else 0.0                // :157
        state.consecutiveInvalid = 0                             // :504 Oooooo(0)

        if (modeA) {                                             // :159-168
            state.stepDistance += absHop                         // :160
            state.finish(point)                                  // :510-512
            return 3
        }
        if (state.resumePending) {                               // :170-180
            state.stepDistance += state.pending                  // :178
            state.totalDis += 0.0                                // :179
            state.resumePending = false                          // :175
            state.paused = false                                 // :176
            state.finish(point)
            return 8
        }
        if (!inFence) {                                          // :182-190
            state.stepDistance += absHop                         // :184
            state.finish(point)
            return 3
        }
        if (paceMinPerKm < 2.0) {                                // :192-195
            state.stepDistance += state.pending                  // :193
            hop = 0.0                                            // :195
            state.totalDis += 0.0                                // :209（hop 已被置 0）
            state.finish(point)
            return TOO_FAST_TYPE                                 // :194 `type = 7`
        }
        state.stepDistance += absHop                             // :199
        state.totalDis += if (hop > 0.0) hop else 0.0            // :209
        state.finish(point)
        return NORMAL_TYPE
    }

    /** 被拒点（行 `-1`）：官方不调用 `Oooo00O`，累加器不动，只把连续无效点数 +1（`:524-525`）。 */
    fun reject(state: StepDistanceState) {
        state.consecutiveInvalid += 1
    }

    /** 恢复后的第一个有效点：官方 `OooOo0O()` 置 `OooO`（`PluginableLocationManager.java:454`）。 */
    fun requestResume(state: StepDistanceState) {
        state.resumePending = true
        state.paused = false
    }

    /**
     * 伪步补偿（`core/sport/plugin/OooOOOO.java:33-72`）：每 **1 秒** tick 一次，把
     * `0.8 × Δ步数` 记进挂账与官方 `totalDis`（模式位 A 下则只进侧向累加）。
     *
     * **本客户端没有调用方，也不会有正确的结果**：它要的是「上一拍 tick 的累计步数」，
     * 也就是 1 秒粒度；`RunReportInput` 只有整场 `totalSteps` 与 10 秒行
     * `stepsPerTenSec`。用 10 秒增量去近似是编数据（见任务书的明确要求），所以这里只保留
     * 逐字照抄的实现，等拿到 1 秒粒度的步数源再接线。
     *
     * TODO(step-distance §5.4): 官方在 tick 侧做 0.8×Δ步数，我们只有 10 秒粒度，无法等价；
     * 见 analysis/findings/2026-11-02-step-distance.md §5.4。接上 1 秒步数之前不要调用它。
     *
     * @param stepsNow 传感器累计步数（官方 `ctx.OooOo()`）。
     * @param selDistance 官方 `OooOo.OooO().OooOOOo()`，cap = 0.2 × 它。
     */
    fun compensate(state: StepDistanceState, stepsNow: Int, selDistance: Int) {
        val cap = selDistance * 0.2                                    // :34
        if (state.stepDistance + state.pending >= cap ||
            state.consecutiveInvalid <= 2 ||
            state.paused
        ) {                                                            // :36
            state.prevStepCount = 0                                    // :37-38
            return
        }
        var add = if (state.prevStepCount > 0) {
            (stepsNow - state.prevStepCount) * 0.8                     // :41
        } else {
            0.0
        }
        if (state.modeA) {
            state.sideAccum += add                                     // :43（不进 stepDistance）
        } else {
            if (state.stepDistance + state.pending + add > cap) {      // :45-46
                add = (cap - state.stepDistance) - state.pending
            }
            state.pending += add                                       // :48
            state.totalDis += add                                      // :49
        }
        state.prevStepCount = stepsNow                                 // :71
    }
}
