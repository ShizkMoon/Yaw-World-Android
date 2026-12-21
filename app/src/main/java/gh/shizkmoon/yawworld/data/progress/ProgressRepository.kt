package gh.shizkmoon.yawworld.data.progress

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/** 进展页的跑步统计：里程、当前周日历与本周/本月最佳记录。 */
data class ProgressStats(
    val totalDistanceMeters: Long,
    val weekDistanceMeters: Long,
    val calendar: List<ProgressCalendarDay>,
    val weekBest: BestRecords,
    val monthBest: BestRecords,
)

data class ProgressCalendarDay(
    val epochDay: Long,
    val dayOfMonth: Int,
    val isToday: Boolean,
    val ran: Boolean,
)

data class BestRecords(
    val longestDistanceMeters: Int?,
    val longestDurationSeconds: Long?,
    val bestPaceSecondsPerKm: Double?,
)

interface ProgressSource {
    suspend fun load(): Result<ProgressStats>
}

/**
 * 进展页的读路径：全量记录（`sid: 0` 全部学期）→ core 的 `progressForm` 成表。
 *
 * 统计口径（里程求和、周/月边界、有效记录过滤、最佳记录）全部在 core；这里只读文档与
 * 拼请求，Kotlin 侧不再保留通用算法。
 */
class ProgressRepository(
    private val history: RunHistoryRepository,
    /** 门函数，测试注入 canned 应答（JVM 测试加载不了 native 库）。 */
    private val progressForm: (String) -> String = { input -> NativeData.progressForm(input) },
    private val modText: () -> String = { "" },
    private val sex: () -> Int = { 1 },
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val zoneOffsetSeconds: () -> Int = {
        ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds
    },
) : ProgressSource {
    override suspend fun load(): Result<ProgressStats> = try {
        val page = history.loadAll().getOrElse { error -> return Result.failure(error) }
        val request = coreRequest {
            add("records", page.rawRecords ?: JsonArray())
            addProperty("mod", modText())
            addProperty("sex", sex())
            addProperty("zoneOffsetSeconds", zoneOffsetSeconds())
            addProperty("nowMillis", nowMillis())
        }
        val answer = coreAnswer(progressForm(request))
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            throw ApiException(error.asString)
        }
        Result.success(parse(answer))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(ApiException("进展数据加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    private fun parse(answer: JsonObject): ProgressStats {
        val calendar = answer.getAsJsonArray("calendar")?.mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            ProgressCalendarDay(
                epochDay = row.get("epochDay")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
                dayOfMonth = row.get("dayOfMonth")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                isToday = row.get("isToday")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                ran = row.get("ran")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
            )
        }.orEmpty()
        val best = answer.getAsJsonObject("best")
        return ProgressStats(
            totalDistanceMeters = answer.get("totalDistanceMeters")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
            weekDistanceMeters = answer.get("weekDistanceMeters")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
            calendar = calendar,
            weekBest = bestRecordsOf(best?.getAsJsonObject("week")),
            monthBest = bestRecordsOf(best?.getAsJsonObject("month")),
        )
    }

    private fun bestRecordsOf(obj: JsonObject?): BestRecords {
        if (obj == null) return BestRecords(null, null, null)
        fun number(key: String): com.google.gson.JsonPrimitive? =
            obj.get(key)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asJsonPrimitive
        return BestRecords(
            longestDistanceMeters = number("longestDistanceMeters")?.asInt,
            longestDurationSeconds = number("longestDurationSeconds")?.asLong,
            bestPaceSecondsPerKm = number("bestPaceSecondsPerKm")?.asDouble,
        )
    }
}
