package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState.RuleBand
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState.SchoolModDoc
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState.ValidDateSpan
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState.ValidTimeSpan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * JVM 测试里的 mod 状态：没有 native library，解析函数直接交回预制的属性快照。
 * [gate] 不为 null 时读取先挂起，等测试放行——用来演「validTime 晚到」。
 */
internal class FakeSchoolMods(
    private val doc: SchoolModDoc?,
    private val gate: CompletableDeferred<Unit>? = null,
) : SchoolModRepository {
    override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> {
        gate?.await()
        // text 是消费方（core 判定门）要再解析的 mod 原文：从 doc 的窗口/学期生成一份
        // 合法 JSON，让「text 里带窗口」这一语义成立（判定门的读法）。
        val windows = doc?.validTime.orEmpty().joinToString(",") { span ->
            """{"start":"${span.start}","end":"${span.end}"}"""
        }
        val validDate = doc?.policy?.firstNotNullOfOrNull { it.validDate }
        val text = """{"policy":[{"validTime":[$windows]${
            validDate?.let { span -> ""","validDate":{"start":"${span.start}","end":"${span.end}"}""" } ?: ""
        }}]}"""
        return Result.success(SchoolModPick(text, "testref"))
    }
}

/** 一个进程级 mod 状态，挂在 [dispatcher] 上；读取由测试自己触发（`load`）。 */
internal fun schoolModStateOf(
    doc: SchoolModDoc?,
    dispatcher: CoroutineDispatcher,
    gate: CompletableDeferred<Unit>? = null,
    covers: (String) -> String = { input ->
        val answer = com.google.gson.JsonObject()
        answer.add("inValidTime", com.google.gson.JsonNull.INSTANCE)
        answer.add("inValidDate", com.google.gson.JsonNull.INSTANCE)
        answer.toString()
    },
): SchoolModState = SchoolModState(
    repository = FakeSchoolMods(doc, gate),
    scope = CoroutineScope(SupervisorJob() + dispatcher),
    parse = { doc },
    covers = covers,
)

/** 规则带占位：validTime 判定不读规则带。 */
private val ANY_BAND = RuleBand(
    speedTop = 0.0,
    speedBottom = 0.0,
    stepTop = 0,
    stepBottom = 0.0,
    minRunTime = 0,
    dayGoal = 0.0,
)

/** 一份只带 `validTime` 窗口的 mod 属性快照。 */
internal fun docWithWindows(vararg windows: Pair<String, String>) = SchoolModDoc(
    school = "Demo University",
    policy = listOf(ANY_BAND, ANY_BAND),
    validTime = windows.map { ValidTimeSpan(it.first, it.second) },
    fencePoints = emptyList(),
)

/** 一份带 `validDate` 学期窗的 mod 属性快照，两槽同值。 */
internal fun docWithValidDate(start: String, end: String) = SchoolModDoc(
    school = "Demo University",
    policy = listOf(
        ANY_BAND.copy(validDate = ValidDateSpan(start = start, end = end)),
        ANY_BAND.copy(validDate = ValidDateSpan(start = start, end = end)),
    ),
    validTime = emptyList(),
    fencePoints = emptyList(),
)

/** 2026-03-10 [time]（设备时区）开跑、跑 [runSeconds] 的两端时刻（毫秒）。 */
internal fun runStartingAt(time: String, runSeconds: Long): Pair<Long, Long> {
    val start = java.time.LocalDateTime.parse("2026-03-10T$time")
        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    return start to start + runSeconds * 1000
}

/** 2026-03-10 [time]（设备时区）开跑的时刻（毫秒）。 */
internal fun runStartAt(time: String): Long = runStartingAt(time, 1800).first
