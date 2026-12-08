package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The signed-in session's school-mod attributes, held process-wide — the client-side half of
 * the mod session object.
 *
 * 解析在 core（`schoolModParse` / `schoolModDownload` 的 `doc`）；这里持有解析后的**属性快照**
 * 供模拟页直接读（规则带、有效时段、ref），并持久记录 runner 选定的 ref。加载顺序是缓存调度
 * 的另一半：有可用缓存只读取（`schoolModParse`，零网络），切换 ref 或强制刷新才下载
 * （`schoolModDownload`，下载自动读取）。
 *
 * [state] 是 UI 的唯一读取面：我的页的「学校模组」行与模拟页的生成链都从这一个流取值，
 * 任何一页触发的加载结果两边同时可见——这也是三个刷新按钮能并成一个的理由。
 */
class SchoolModState(
    private val repository: SchoolModRepository,
    private val scope: CoroutineScope,
    /**
     * The parse call, injected so a JVM test (no native library) can drive the state with a
     * canned parser: the production call is core's `schoolModParse` (see the companion).
     */
    private val parse: (String) -> SchoolModDoc? = Companion::parseWithCore,
) {
    /** One gender's rule band, in the rule's own units (min/km floats, spm). */
    data class RuleBand(
        val speedTop: Double,
        val speedBottom: Double,
        val stepTop: Int,
        val stepBottom: Double,
        val minRunTime: Int,
        val dayGoal: Double,
        /**
         * The scored-run season (`validDate`, a pair of `"2026-09-15"` date strings). Null when
         * the rule predates the field; the semester card then omits its date bar rather than
         * inventing a span.
         */
        val validDate: ValidDateSpan? = null,
    )

    /** One `validTime` span, verbatim `{"start","end"}` of the rule. */
    data class ValidTimeSpan(val start: String, val end: String)

    /** The season window (`validDate`), verbatim `{"start","end"}` date strings. */
    data class ValidDateSpan(val start: String, val end: String)

    /** The parsed mod attributes the two pages read. */
    data class SchoolModDoc(
        val school: String,
        /** Both sexes' bands, indexed by the server's `sex` value: 0 female, 1 male. */
        val policy: List<RuleBand>,
        val validTime: List<ValidTimeSpan>,
        val fencePoints: List<Pair<Double, Double>>,
        /**
         * `meta.address.city`：校区所在市（上传 `address` 字段的来源；直筒子市如中山没有县级
         * 区划，`district` 是空串，这里只取市段）。空串 = mod 没带 `meta.address`（旧 mod）。
         */
        val addressCity: String = "",
    ) {
        /**
         * Does the run's **start** fall inside one `validTime` window?
         *
         * 只看开跑时刻（2026-12-05 用户口径：拟真链的开始时间本来就是 当前时刻−总用时 倒推
         * 出来的，开跑在窗内即有效；服务端 11016 也只审开始时刻）。Each window is a clock
         * range (`{"start":"06:00:00","end":"21:00:00"}`) resolved on the day the run starts, in
         * [zone], both edges inclusive. Null when the rule carries no window: that reads as "no
         * threshold to fail on", not as "always inside".
         */
        fun coversStart(startMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean? {
            if (validTime.isEmpty()) return null
            val day = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
            val start = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalTime()
            return validTime.any { span ->
                !start.isBefore(LocalTime.parse(span.start)) && !start.isAfter(LocalTime.parse(span.end))
            }
        }

        /** The season window of the first band that carries one; null when the rule predates the field. */
        val season: ValidDateSpan?
            get() = policy.firstNotNullOfOrNull { it.validDate }

        /**
         * Does the run's start date fall inside the scored-run season (`validDate`)? Both date
         * edges inclusive. Null when the rule carries no season: no threshold to fail on, the
         * same reading [coversStart] gives a missing window.
         */
        fun coversSeason(startMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean? {
            val span = season ?: return null
            val day = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
            return !day.isBefore(LocalDate.parse(span.start)) && !day.isAfter(LocalDate.parse(span.end))
        }
    }

    data class UiState(
        val loading: Boolean = false,
        val error: String? = null,
        /** The ref the loaded mod was fetched at; empty when nothing is loaded. */
        val ref: String = "",
        /** The mod's own school label; empty when nothing is loaded. */
        val school: String = "",
        /** The loaded mod text, kept for the record page's sim request. */
        val text: String = "",
        /** The parsed attributes; null when nothing is loaded. */
        val doc: SchoolModDoc? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null

    /**
     * Loads the mod for [school] unless it is already the one loaded (same school, no error):
     * the two pages call this on entering, and the second call is free.
     */
    fun ensure(school: String?) {
        val name = school.orEmpty()
        val current = _state.value
        if (current.loading || (name.isNotBlank() && current.school == name && current.error == null)) {
            return
        }
        load(name)
    }

    /** Reads or downloads the mod for [school]; [atRef] switches the version. */
    fun load(school: String?, force: Boolean = false, atRef: String? = null) {
        if (job?.isActive == true) return
        val name = school.orEmpty()
        job = scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            repository.load(name, force, atRef)
                .onSuccess { pick ->
                    val doc = parse(pick.text)
                    DiagnosticsLog.i(TAG, "school mod state: ref ${pick.ref}, school ${doc?.school}")
                    _state.update {
                        it.copy(
                            loading = false,
                            error = if (doc == null && pick.text.isNotBlank()) "mod 文件无法解析" else null,
                            ref = pick.ref,
                            school = doc?.school.orEmpty(),
                            text = if (doc != null) pick.text else "",
                            doc = doc,
                        )
                    }
                }
                .onFailure { error ->
                    val message = error.message?.takeIf { it.isNotBlank() } ?: "mod 文件加载失败"
                    DiagnosticsLog.w(TAG, "school mod state load failed: $message")
                    _state.update { it.copy(loading = false, error = message) }
                }
        }
    }

    /**
     * Whether the server keeps this run out of the mileage.
     *
     * `complete == false` is the server's own verdict on the run. A `complete` run whose **start**
     * sits outside the mod's `validTime` windows is the other case: the record is in the list,
     * the mileage is not. Without a loaded mod there is no window to judge against, so only
     * `complete` is read.
     */
    fun isInvalidRun(complete: Boolean, startMillis: Long): Boolean {
        if (!complete) return true
        return _state.value.doc?.coversStart(startMillis) == false
    }

    private companion object {
        const val TAG = "SchoolModState"

        /**
         * The parsed attributes out of the mod text, through core's 读取 entry. Companion so it
         * can be the parse parameter's default without touching an uninitialized `this`. A
         * document core refuses returns null; the state then says which section was missing.
         */
        fun parseWithCore(text: String): SchoolModDoc? {
            val answer = coreAnswer(
                NativeSession.schoolModParse(coreRequest { addProperty("text", text) }),
            )
            if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean != true) {
                DiagnosticsLog.w(TAG, "mod parse refused: ${answer.textAt("error")}")
                return null
            }
            val doc = answer.getAsJsonObject("doc") ?: return null
            fun band(sex: Int): RuleBand {
                val obj = doc.getAsJsonArray("policy")?.get(sex)?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return RuleBand(0.0, 0.0, 0, 0.0, 0, 0.0)
                val validDate = obj.get("validDate")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.let { span -> ValidDateSpan(start = span.textAt("start"), end = span.textAt("end")) }
                return RuleBand(
                    speedTop = obj.textAt("speedTop").toDoubleOrNull() ?: 0.0,
                    speedBottom = obj.textAt("speedBottom").toDoubleOrNull() ?: 0.0,
                    stepTop = obj.textAt("stepTop").toIntOrNull() ?: 0,
                    stepBottom = obj.textAt("stepBottom").toDoubleOrNull() ?: 0.0,
                    minRunTime = obj.textAt("minRunTime").toIntOrNull() ?: 0,
                    dayGoal = obj.textAt("dayGoal").toDoubleOrNull() ?: 0.0,
                    validDate = validDate,
                )
            }
            val validTime = doc.getAsJsonArray("validTime")?.mapNotNull { span ->
                val obj = span.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                ValidTimeSpan(start = obj.textAt("start"), end = obj.textAt("end"))
            }.orEmpty()
            val fence = doc.getAsJsonArray("fencePoints")?.mapNotNull { pair ->
                val arr = pair.takeIf { it.isJsonArray }?.asJsonArray ?: return@mapNotNull null
                if (arr.size() < 2) return@mapNotNull null
                arr[0].asDouble to arr[1].asDouble
            }.orEmpty()
            return SchoolModDoc(
                school = doc.textAt("school"),
                policy = listOf(band(0), band(1)),
                validTime = validTime,
                fencePoints = fence,
                // 旧 mod 没有 meta.address；serde 对 None 也不产出这个键（双保险），所以这里
                // 必须先 takeIf { isJsonObject }——`getAsJsonObject` 碰到 JsonNull 会抛异常。
                addressCity = doc.get("address")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.textAt("city") ?: "",
            )
        }
    }
}
