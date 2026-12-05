package gh.shizkmoon.yawworld.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.model.RunRecord
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.run.history.RunRecordDetail
import gh.shizkmoon.yawworld.data.run.history.RunTrack
import gh.shizkmoon.yawworld.data.runarea.RunZoneCache
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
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
     * The run area's own cache, read-only here. The history page never asks the server for the
     * fence: the point route is capped at three requests per five minutes and a read-only page
     * must not spend one — the fence only appears when the run console (or the record page) has
     * already cached it for this campus.
     */
    private val zoneCache: RunZoneCache? = null,
    /** Where the runner is, so a cached answer from another campus is not drawn here. */
    private val locationAnchor: () -> GeoPoint? = { null },
    /** The account's semester spans from `home/page`; empty when the read fails or is unwired. */
    private val semesterSpans: suspend () -> List<SemesterSpan> = { emptyList() },
    /** The session's school mod: its validTime windows judge which records the server credits. */
    private val modState: SchoolModState? = null,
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
         * 服务端不计里程的记录 id：`complete == false`，或两端不在 mod 的有效时段内
         * （[SchoolModState.isInvalidRun]）。mod 未加载时只有 `complete` 可读。
         */
        val invalidIds: Set<String> = emptySet(),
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
        // 窗口一到立即补上无效标记。
        modState?.let { state ->
            viewModelScope.launch {
                state.state.collect {
                    _list.update { list -> list.copy(invalidIds = invalidIdsOf(list.records)) }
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
                onSuccess = { records ->
                    _list.update {
                        it.copy(
                            loading = false,
                            records = records,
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
                            invalidIds = invalidIdsOf(records),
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

    /** 每条记录问一次 mod 状态：服务端不计里程的记录 id。 */
    private fun invalidIdsOf(records: List<RunRecord>): Set<String> =
        records.filter { isInvalid(it) }.map(RunRecord::id).toSet()

    /** 结束 = 开跑 + 用时；两端交给 mod 的 validTime 判定。 */
    private fun isInvalid(record: RunRecord): Boolean {
        val start = record.startedAt.toEpochMillisHere()
        return modState?.isInvalidRun(record.complete, start, start + record.durationMillis) ?: false
    }

    private fun isInvalid(detail: RunRecordDetail): Boolean {
        val start = detail.startedAt.toEpochMillisHere()
        return modState?.isInvalidRun(detail.complete, start, start + detail.durationSeconds * 1000L) ?: false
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
                        val records = (current.records + page.records).distinctBy(RunRecord::id)
                        current.copy(
                            loadingMore = false,
                            records = records,
                            hasMore = page.hasMore,
                            nextPage = current.nextPage + 1,
                            invalidIds = invalidIdsOf(records),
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
        val cache = zoneCache ?: return
        if (fencesRequested) return
        fencesRequested = true
        viewModelScope.launch {
            val anchor = locationAnchor()
            // 条目自证归属（写入时落的校名 digest）：digest 不匹配的条目先排除，几何判别只在
            // 同校条目内进行。无 digest 的旧条目按几何兜底（belongsTo 放行）。
            val digest = schoolName()?.takeIf(String::isNotBlank)?.let(SchoolKey::digestOf).orEmpty()
            val cached = cache.read().firstOrNull {
                it.usable && it.belongsTo(digest) && it.covers(anchor)
            } ?: run {
                DiagnosticsLog.w("HistoryMap", "no cached run area; detail map has no fence")
                return@launch
            }
            val rings = listOfNotNull(cached.zone.fence?.boundary ?: cached.zone.zone?.boundary)
                .filter { ring -> ring.size >= 3 }
            if (rings.isEmpty()) {
                DiagnosticsLog.w("HistoryMap", "cached run area carries no fence ring")
                return@launch
            }
            _detail.update { it.copy(fences = rings) }
        }
    }

    companion object {
        private const val TRACK_ABSENT = "这条记录没有存储轨迹"

        fun factory(
            repository: RunHistoryRepository,
            schoolRoadsRepository: SchoolRoadsRepository? = null,
            schoolName: () -> String? = { null },
            zoneCache: RunZoneCache? = null,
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
                        zoneCache,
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
