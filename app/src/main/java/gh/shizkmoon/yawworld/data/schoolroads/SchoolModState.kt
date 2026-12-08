package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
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
    /** 窗口/学期判定门（[NativeCore.modCovers]），注入以便 JVM 单测喂 canned 应答。 */
    internal val covers: (String) -> String = { input -> NativeSession.modCovers(input) },
    /**
     * 显式下载（ref 切换或重新下载）成功后把新文档写进校级缓存，地图与生成器读的
     * campus 文件才跟着选中的版本走。缓存优先的读取不触发：内容没有变。
     */
    private val onDownloaded: suspend (String, SchoolModPick) -> Unit = { _, _ -> },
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
         * `meta.address`：校区地址字符串，官方记录页原文（上传 `address` 字段的来源——服务端
         * 对成功跑步存的就是官方客户端自己写的那串，本校是「中山市」三字）。空串 = mod 没带
         * `meta.address`（旧 mod），落官方的空地址失败态（服务端 null/""/市名都收）。
         */
        val addressCity: String = "",
    ) {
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

    /**
     * 重新下载当前选中的版本并写回缓存（我的页刷新的模组部分）。
     *
     * ref 保持选手选定的那个：刷新只取该版本在仓库里的最新内容，不会自己跳到「最新」。
     * 还没有加载过任何版本时没有选中项，退回清单的默认版本（最后一个 ref）。
     */
    fun reDownload(school: String?) {
        val current = _state.value
        val name = school?.takeIf(String::isNotBlank) ?: current.school
        if (name.isBlank()) return
        load(
            school = name,
            force = true,
            atRef = current.ref.takeIf { it.isNotBlank() && current.school == name },
        )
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
                    if (force || atRef != null) {
                        try {
                            onDownloaded(name, pick)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            DiagnosticsLog.w(TAG, "campus document sync failed: ${error.message}")
                        }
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
        val zoneOffset = ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds
        val answer = coreAnswer(
            covers(
                coreRequest {
                    addProperty("text", _state.value.text)
                    addProperty("startMillis", startMillis)
                    addProperty("zoneOffsetSeconds", zoneOffset)
                },
            ),
        )
        // 判定缺席（规则没带 validTime）不减；只有明确「窗外」才无效。mod 没加载时 text 为
        // 空、两个判定都是 null——与旧读法（只有 complete 可读）同向。
        return answer.get("inValidTime")?.isJsonNull?.not() == true &&
            !answer.get("inValidTime").asBoolean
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
                // 旧 mod 没有 meta.address；serde 对 None 也不产出这个键（双保险）。字段本身是
                // 一个字符串（官方记录页原文），不是对象——结构化的三段形状是 2026-12-08 前
                // 的旧契约。
                addressCity = doc.get("address")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
            )
        }
    }
}
