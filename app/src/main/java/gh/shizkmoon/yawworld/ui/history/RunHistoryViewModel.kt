package gh.shizkmoon.yawworld.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.model.RunRecord
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.run.history.RunRecordDetail
import gh.shizkmoon.yawworld.data.run.history.RunTrack
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The history list and its detail page.
 *
 * The list pages through `records` (page size 20, all semesters) and stops when the server
 * answers a short page. Opening a card loads the detail summary; the detail screen then asks for
 * the track, which may legitimately be absent (a record before the OBS migration, or one whose
 * object is gone) — that state is carried, not treated as an error.
 *
 * 学期分组：`home/page.semesterInfo` 的 `{sid, sname, startDate, endDate}` 区间把记录归组
 * （[refresh] 顺手取一次）。学期清单读不到时整页回退按日分组——分组是展示增强，不是数据门槛。
 */
class RunHistoryViewModel(
    private val repository: RunHistoryRepository,
    private val schoolRoadsRepository: SchoolRoadsRepository? = null,
    /** The signed-in account's `campusName`, which selects the network. */
    private val schoolName: () -> String? = { null },
    /**
     * The campus-level store, read-only here. The history page never asks the server for the
     * fence: the point route is capped at three requests per five minutes and a read-only page
     * must not spend one — the fence only appears when the run console (or the record page) has
     * already filled the campus document for this school.
     */
    private val campusRepository: CampusRepository? = null,
    /** Where the runner is, so a cached answer from another campus is not drawn here. */
    private val locationAnchor: () -> GeoPoint? = { null },
    /** The account's semester spans from `home/page`; empty when the read fails or is unwired. */
    private val semesterSpans: suspend () -> List<SemesterSpan> = { emptyList() },
    /** The session's school mod: its validTime windows judge which records the server credits. */
    private val modState: SchoolModState? = null,
    /**
     * 历史列表成表 + 逐条判定的 core 门，注入让 JVM 测试喂 canned 应答（JVM 加载不了 native
     * 库）：生产调用是 [NativeCore.historyForm]，规则在 ywp 的 `api/forms.rs`（计入引擎与
     * `historyTable` 同一份）。
     */
    private val historyForm: (String) -> String = { input -> NativeData.historyForm(input) },
) : ViewModel() {

    /** One semester's time window, from `home/page.semesterInfo`. */
    data class SemesterSpan(
        val sid: Int,
        val name: String,
        val startMillis: Long,
        val endMillis: Long,
    )

    private var schoolRoadsRequested = false

    /** Whether this ViewModel has already read the run area cache; [ensureFences]'s latch. */
    private var fencesRequested = false

    /** The list screen's state. */
    data class ListState(
        val loading: Boolean = false,
        val records: List<RunRecord> = emptyList(),
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val error: String? = null,
        /** The next page to ask for; page numbers start at 1. */
        val nextPage: Int = 1,
        /**
         * The account's semester windows, newest first; empty when `home/page` 未给出或读取失败
         * ——空列表让页面回退按日分组。
         */
        val semesters: List<SemesterSpan> = emptyList(),
        /** 学期组当前展开的 sid 集合；不在集合里的学期组收起。 */
        val expandedSemesters: Set<Int> = emptySet(),
        /**
         * 服务端不计里程的记录 id：`complete == false`，或开跑时刻不在 mod 的有效时段内
         * （core 的 [NativeCore.historyForm] 判定）。mod 未加载时只有 `complete` 可读。
         */
        val invalidIds: Set<String> = emptySet(),
        /**
         * 每条记录的计入里程（米），key 是记录 id：实跑里程按规则上下限截断（低于起计记 0、
         * 超出日目标封顶），无效记录（[invalidIds] 里的）记 0。规则值缺失时如实计。
         */
        val creditedMeters: Map<String, Int> = emptyMap(),
        /**
         * 成表用的原始 bean 行，mod 晚到时原样重判（[init] 的 collect 用）；null = 还没有取到
         * 任何一页。
         */
        val rawRecords: com.google.gson.JsonArray? = null,
    )

    /** The detail screen's state. */
    data class DetailState(
        val loading: Boolean = true,
        val detail: RunRecordDetail? = null,
        /** 与列表同一口径：这条记录服务端不计里程。 */
        val invalid: Boolean = false,
        val track: RunTrack? = null,
        /** The track is genuinely absent (no inline copy, no OBS object) — a sentence, not an error. */
        val trackNote: String? = null,
        val error: String? = null,
        /** The account's school road network under the track, as a reference; null until loaded. */
        val schoolRoads: SchoolRoads? = null,
        /** The run area's fence from the run area cache, under the track; empty until read. */
        val fences: List<List<GeoPoint>> = emptyList(),
    )

    private val _list = MutableStateFlow(ListState())
    val list: StateFlow<ListState> = _list.asStateFlow()

    private val _detail = MutableStateFlow(DetailState())
    val detail: StateFlow<DetailState> = _detail.asStateFlow()

    // 这个块必须排在 _list / _detail 之后：viewModelScope 的调度器立即执行，订阅的第一次
    // 发射在构造过程中同步跑到，前面还有没初始化的属性就是空指针。
    init {
        // mod 的 validTime 到得晚（缓存读取或下载）也要重算：先到的记录先按「无窗口」显示，
        // 窗口一到立即补上无效标记；计入里程同批重算（minDistance/dayGoal 随 mod 到位）。
        modState?.let { state ->
            viewModelScope.launch {
                state.state.collect {
                    _list.update { list ->
                        val answer = historyStateOf(list.rawRecords)
                        list.copy(
                            records = answer.records,
                            invalidIds = answer.invalidIds,
                            creditedMeters = answer.creditedMeters,
                        )
                    }
                    _detail.update { current ->
                        current.copy(invalid = current.detail?.let { isInvalid(it) } ?: false)
                    }
                }
            }
        }
    }

    /** First load (or pull-to-refresh): pages 1..n until the server says stop. */
    fun refresh() {
        if (_list.value.loading) return
        _list.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            // 学期清单与记录并行取：学期读失败只让分组回退按日，不挡列表。
            val spans = runCatching { semesterSpans() }.getOrElse { emptyList() }
            repository.loadAll().fold(
                onSuccess = { page ->
                    val answer = historyStateOf(page.rawRecords)
                    _list.update {
                        it.copy(
                            loading = false,
                            records = answer.records,
                            // Everything is here; scrolling past the end asks for nothing more.
                            hasMore = false,
                            nextPage = 1,
                            error = null,
                            semesters = spans.sortedByDescending(SemesterSpan::startMillis),
                            // 最新学期（排序后的第一个）默认展开，其余收起：一页里通常只看
                            // 本学期，旧学期安静躺着，点 header 再展开。
                            expandedSemesters = spans.maxByOrNull(SemesterSpan::startMillis)
                                ?.let { setOf(it.sid) }
                                ?: emptySet(),
                            invalidIds = answer.invalidIds,
                            creditedMeters = answer.creditedMeters,
                            rawRecords = page.rawRecords,
                        )
                    }
                },
                onFailure = { error ->
                    _list.update {
                        it.copy(loading = false, error = error.message ?: "跑步记录加载失败")
                    }
                },
            )
        }
    }

    /** 切换一个学期组的展开/收起。 */
    fun toggleSemester(sid: Int) {
        _list.update { it.copy(expandedSemesters = if (sid in it.expandedSemesters) it.expandedSemesters - sid else it.expandedSemesters + sid) }
    }

    /**
     * 一问拿全：原始 bean 行 → 门（成表 + 逐条 credited/invalid），显示形状与两个判定一起回。
     * door 拒答按「无 mod」渲染并记日志。
     */
    private fun historyStateOf(rawRecords: com.google.gson.JsonArray?): HistoryAnswer {
        if (rawRecords == null || rawRecords.size() == 0) {
            return HistoryAnswer(emptyList(), emptySet(), emptyMap())
        }
        val request = coreRequest {
            add("records", rawRecords)
            addProperty("mod", modState?.state?.value?.text.orEmpty())
            // minDistance / dayGoal 是校区级配置（两侧同值），沿历史读法取 male 侧。
            addProperty("sex", 1)
            addProperty("zoneOffsetSeconds", ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds)
        }
        val answer = coreAnswer(historyForm(request))
        if (answer.has("error")) {
            DiagnosticsLog.w(TAG, "history form refused: ${answer.textAt("error")}")
            return HistoryAnswer(emptyList(), emptySet(), emptyMap())
        }
        val rows = answer.getAsJsonArray("rows") ?: return HistoryAnswer(emptyList(), emptySet(), emptyMap())
        val records = mutableListOf<RunRecord>()
        val invalidIds = mutableSetOf<String>()
        val credited = mutableMapOf<String, Int>()
        for (element in rows) {
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val id = row.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            records += RunRecord(
                id = id,
                startedAt = Instant.ofEpochMilli(row.get("startedAtMillis")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L)
                    .atZone(ZoneId.systemDefault()).toLocalDateTime(),
                distanceMeters = row.get("distanceMeters")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                validDistanceMeters = row.get("validDistanceMeters")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                durationMillis = row.get("durationMillis")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
                complete = row.get("complete")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                rrid = row.get("rrid")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asInt,
                coachName = "",
                routeName = "",
            )
            if (row.get("invalid")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) invalidIds += id
            credited[id] = row.get("credited")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
        }
        return HistoryAnswer(records, invalidIds, credited)
    }

    /** [historyStateOf] 的三元组，拼进 [ListState] 用。 */
    private data class HistoryAnswer(
        val records: List<RunRecord>,
        val invalidIds: Set<String>,
        val creditedMeters: Map<String, Int>,
    )

    /** 开跑时刻交给 mod 的 validTime 判定（拟真链的开始时间就是倒推出的那一刻）。 */
    private fun isInvalid(detail: RunRecordDetail): Boolean {
        // 服务端的复查结论与「达标」无关：2026-12-08 月巡样本 complete=true，而 isCheat=1、
        // appealStatus=4（申诉未通过），官方列表以 status=2 标为无效。
        if (detail.isCheat || detail.appealStatus == APPEAL_REJECTED) return true
        return modState?.isInvalidRun(detail.complete, detail.startedAt.toEpochMillisHere()) ?: false
    }

    /** Scroll-past-the-end load: one more page, appended. */
    fun loadMore() {
        val state = _list.value
        if (state.loading || state.loadingMore || !state.hasMore) return
        _list.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            repository.loadPage(state.nextPage).fold(
                onSuccess = { page ->
                    _list.update { current ->
                        val combined = JsonArray().apply {
                            current.rawRecords?.forEach { add(it) }
                            page.rawRecords?.forEach { add(it) }
                        }
                        val answer = historyStateOf(combined)
                        current.copy(
                            loadingMore = false,
                            records = answer.records,
                            hasMore = page.hasMore,
                            nextPage = current.nextPage + 1,
                            invalidIds = answer.invalidIds,
                            creditedMeters = answer.creditedMeters,
                            rawRecords = combined,
                        )
                    }
                },
                onFailure = { error ->
                    _list.update { it.copy(loadingMore = false, error = error.message) }
                },
            )
        }
    }

    /** Open one record: the summary first, then the track in parallel. */
    fun open(uuid: String?, rrid: Int) {
        // The two reference layers are kept across records: both are latched per ViewModel, so a
        // fresh DetailState here would drop them and a second opened card would draw bare.
        _detail.update {
            DetailState(loading = true, schoolRoads = it.schoolRoads, fences = it.fences)
        }
        ensureSchoolRoads()
        ensureFences()
        viewModelScope.launch {
            repository.loadDetail(uuid, rrid).fold(
                onSuccess = { value ->
                    _detail.update {
                        it.copy(loading = false, detail = value, invalid = value?.let { isInvalid(it) } ?: false)
                    }
                },
                onFailure = { error ->
                    _detail.update {
                        it.copy(loading = false, error = error.message ?: "跑步详情加载失败")
                    }
                },
            )
        }
        viewModelScope.launch {
            repository.loadTrack(uuid, rrid).fold(
                onSuccess = { value ->
                    _detail.update { current ->
                        current.copy(track = value, trackNote = value?.let { null } ?: TRACK_ABSENT)
                    }
                },
                onFailure = { error ->
                    // A track failure does not sink the page: the summary stays readable.
                    _detail.update { it.copy(trackNote = error.message) }
                },
            )
        }
    }

    /**
     * The account's school road network under the track, as a reference for where the run went.
     *
     * Latched like the run console's: one fetch per process, and a failure stays silent — the map
     * simply has no road layer, which is not an error state on a read-only page.
     */
    private fun ensureSchoolRoads() {
        val roadsRepository = schoolRoadsRepository ?: return
        if (schoolRoadsRequested) return
        schoolRoadsRequested = true
        viewModelScope.launch {
            roadsRepository.load(schoolName().orEmpty())
                .onSuccess { roads ->
                    _detail.update { it.copy(schoolRoads = roads) }
                }
                .onFailure { error ->
                    DiagnosticsLog.w("HistoryMap", "school network unavailable: ${error.message}")
                }
        }
    }

    /**
     * The run area's fence under the track, read from the run area cache only.
     *
     * Deliberately not a server path: the point route is capped at three requests per five
     * minutes, and a read-only page opened from a list must never spend one — that also makes the
     * fence appear outside scoring windows, when the server refuses the run chain entirely. A
     * stale answer still draws: a campus fence does not move, and here it is a reference layer,
     * not the live ring a run is judged against. A cache miss (first launch, never opened the run
     * console) stays silent — the map simply has no fence layer.
     */
    private fun ensureFences() {
        val repository = campusRepository ?: return
        if (fencesRequested) return
        fencesRequested = true
        viewModelScope.launch {
            val school = schoolName().orEmpty()
            val document = if (school.isNotBlank()) {
                runCatching { repository.load(school) }.getOrNull()
            } else {
                null
            }
            val rings = listOfNotNull(document?.toRunFence()?.boundary)
                .map { ring -> ring }
                .filter { ring -> ring.size >= 3 }
            if (rings.isEmpty()) {
                DiagnosticsLog.w("HistoryMap", "no campus fence on record; detail map has none")
                return@launch
            }
            _detail.update { it.copy(fences = rings) }
        }
    }

    companion object {
        private const val TAG = "RunHistory"
        private const val TRACK_ABSENT = "这条记录没有存储轨迹"

        /** 服务端申诉状态里「申诉未通过」的值（详情 `appealStatus`，2026-12-08 现网核对）。 */
        private const val APPEAL_REJECTED = 4

        fun factory(
            repository: RunHistoryRepository,
            schoolRoadsRepository: SchoolRoadsRepository? = null,
            schoolName: () -> String? = { null },
            campusRepository: CampusRepository? = null,
            locationAnchor: () -> GeoPoint? = { null },
            semesterSpans: suspend () -> List<SemesterSpan> = { emptyList() },
            modState: SchoolModState? = null,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    RunHistoryViewModel(
                        repository,
                        schoolRoadsRepository,
                        schoolName,
                        campusRepository,
                        locationAnchor,
                        semesterSpans,
                        modState,
                    ) as T
            }
    }
}

/** 墙钟放回设备时区的时间轴——mapping 写下 `startedAt` 时用的同一时区。 */
private fun LocalDateTime.toEpochMillisHere(): Long =
    atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
