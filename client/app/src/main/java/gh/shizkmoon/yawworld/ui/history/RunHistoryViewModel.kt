package gh.shizkmoon.yawworld.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.model.RunRecord
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.run.history.RunRecordDetail
import gh.shizkmoon.yawworld.data.run.history.RunTrack
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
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
 */
class RunHistoryViewModel(
    private val repository: RunHistoryRepository,
    private val schoolRoadsRepository: SchoolRoadsRepository? = null,
    /** The signed-in account's `campusName`, which selects the network. */
    private val schoolName: () -> String? = { null },
) : ViewModel() {

    private var schoolRoadsRequested = false

    /** The list screen's state. */
    data class ListState(
        val loading: Boolean = false,
        val records: List<RunRecord> = emptyList(),
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val error: String? = null,
        /** The next page to ask for; page numbers start at 1. */
        val nextPage: Int = 1,
    )

    /** The detail screen's state. */
    data class DetailState(
        val loading: Boolean = true,
        val detail: RunRecordDetail? = null,
        val track: RunTrack? = null,
        /** The track is genuinely absent (no inline copy, no OBS object) — a sentence, not an error. */
        val trackNote: String? = null,
        val error: String? = null,
        /** The account's `campus-nav` network under the track, as a reference; null until loaded. */
        val schoolRoads: SchoolRoads? = null,
    )

    private val _list = MutableStateFlow(ListState())
    val list: StateFlow<ListState> = _list.asStateFlow()

    private val _detail = MutableStateFlow(DetailState())
    val detail: StateFlow<DetailState> = _detail.asStateFlow()

    /** First load (or pull-to-refresh): pages 1..n until the server says stop. */
    fun refresh() {
        if (_list.value.loading) return
        _list.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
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

    /** Scroll-past-the-end load: one more page, appended. */
    fun loadMore() {
        val state = _list.value
        if (state.loading || state.loadingMore || !state.hasMore) return
        _list.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            repository.loadPage(state.nextPage).fold(
                onSuccess = { page ->
                    _list.update { current ->
                        current.copy(
                            loadingMore = false,
                            records = (current.records + page.records).distinctBy(RunRecord::id),
                            hasMore = page.hasMore,
                            nextPage = current.nextPage + 1,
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
        _detail.update { DetailState(loading = true) }
        ensureSchoolRoads()
        viewModelScope.launch {
            repository.loadDetail(uuid, rrid).fold(
                onSuccess = { value -> _detail.update { it.copy(loading = false, detail = value) } },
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
     * The account's `campus-nav` network under the track, as a reference for where the run went.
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

    companion object {
        private const val TRACK_ABSENT = "这条记录没有存储轨迹"

        fun factory(
            repository: RunHistoryRepository,
            schoolRoadsRepository: SchoolRoadsRepository? = null,
            schoolName: () -> String? = { null },
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    RunHistoryViewModel(repository, schoolRoadsRepository, schoolName) as T
            }
    }
}
