package gh.shizkmoon.yawworld.data.run

import com.google.gson.JsonParser
import java.time.Instant
import java.time.ZoneId

/**
 * 服务端计分里程的口径：单条先过起计线，同一天的有效跑再共用每日上限。
 *
 * 历史列表与模拟页各自按单条截断会多算——同一天第二条跑仍与整条上限比较，服务端则把
 * 当天几条合计后只给一次上限。这里把两处共同的算法收在一处，日期用设备时区的自然日，
 * 当天按开跑时刻排序扣额度（两条都超总额时顺序不影响合计，只影响单条显示值）。
 */
object CreditedMileage {
    /** 规则里两级截断值；0 表示该级不存在，无从截断。 */
    data class Bounds(val minMeters: Int = 0, val capMeters: Int = 0)

    /** 一条记录的计入输入；无效记录记 0 且不占当天额度。 */
    data class Row(
        val id: String,
        val startedAtMillis: Long,
        val distanceMeters: Int,
        val invalid: Boolean,
    )

    /** 从 mod 原文的 `policy[sex]` 读校区级规则；文本缺失或字段缺失时那一级不截断。 */
    fun boundsOf(modText: String, sex: Int): Bounds {
        if (modText.isBlank()) return Bounds()
        val policy = JsonParser.parseString(modText).asJsonObject
            .getAsJsonArray("policy")?.get(sex)?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return Bounds()
        val minMeters = policy.get("minDistance")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
        val capMeters = policy.get("dayGoal")?.takeIf { it.isJsonPrimitive }?.asDouble?.toInt() ?: 0
        return Bounds(minMeters, capMeters)
    }

    /** 单条：无效或低于起计记 0；日上限由 [ofDays] 按当天剩余额度施加。 */
    fun single(distanceMeters: Int, invalid: Boolean, bounds: Bounds): Int {
        if (invalid) return 0
        if (bounds.minMeters > 0 && distanceMeters < bounds.minMeters) return 0
        return distanceMeters
    }

    /** 每条记录的计入里程，key 与 [Row.id] 一致；同一天按开跑时刻扣额度。 */
    fun ofDays(rows: List<Row>, bounds: Bounds): Map<String, Int> {
        val result = LinkedHashMap<String, Int>()
        val zone = ZoneId.systemDefault()
        val cap = bounds.capMeters
        rows.groupBy { Instant.ofEpochMilli(it.startedAtMillis).atZone(zone).toLocalDate() }
            .forEach { (_, dayRows) ->
                var remaining = if (cap > 0) cap else Int.MAX_VALUE
                dayRows.sortedBy(Row::startedAtMillis).forEach { row ->
                    val applied = single(row.distanceMeters, row.invalid, bounds).coerceAtMost(remaining)
                    result[row.id] = applied
                    remaining -= applied
                }
            }
        return result
    }
}
