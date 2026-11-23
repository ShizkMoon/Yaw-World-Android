package com.campusrun.client.data.run.upload

import com.campusrun.client.data.run.track.SpeedPerTenSec

/**
 * Kilocalories, MET and the fallback body weight — the arithmetic half of the upload packet.
 *
 * Every formula here is traced to the business dex in `analysis/findings/2026-11-02-upload-body-parity.md`,
 * and the numbers are what the server stores, so this is not "roughly how many calories": it has to
 * reproduce the official client's integers. Two of the rules are easy to get wrong and are pinned
 * by tests that fail on a plausible-looking rewrite:
 *
 *  - `met(pace)` is **piecewise** with the breakpoints at 10 and 12 min/km, and the three branches
 *    have positive curvature, so summing per-segment values is *not* the same as taking the MET at
 *    the whole-run average pace (Jensen). The official live path sums;
 *  - `Math.rint` rounds half to **even**, not half up.
 *
 * Split out of `RunReportBuilder` because it depends on nothing in the packet — no JSON, no
 * signature, no track rows, just numbers — and because a reader of the packet builder should not
 * have to scroll past three hundred lines of physiology to find out where `totalDis` is written.
 * `RunReportBuilder` keeps delegating accessors so its public surface is unchanged.
 */
internal object CalorieMath {

    /** The dex's own fallbacks (`core/o0000O0O.java:13-23`). */
    private const val MALE_FALLBACK_WEIGHT_KG = 67.0
    private const val OTHER_FALLBACK_WEIGHT_KG = 54.0

    /** The official accumulator's window: `while (time >= last + 10)`. */
    const val SEGMENT_SECONDS = 10L

    /**
     * Whether the seconds past the last whole 10-second window are billed.
     *
     * Default **false**: the official `timeChanged` only advances on `time >= last + 10`, so the
     * remainder never entered `RunConsumption` and the packet reads the table's `MAX(total_kcal)`.
     * See [caloriesByTenSecondSegments] for the counter-argument and what would settle it.
     */
    const val TAIL_SEGMENT_INCLUDED = false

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
     * 落库序列（`RunSessionController` 恢复时经引擎的 `collectorRestore` 接回），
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
}
