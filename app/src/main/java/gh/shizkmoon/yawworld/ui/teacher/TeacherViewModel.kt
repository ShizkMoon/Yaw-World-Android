package gh.shizkmoon.yawworld.ui.teacher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import gh.shizkmoon.yawworld.data.model.entity.ClassResModel
import gh.shizkmoon.yawworld.data.account.AccountDomain
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TeacherUiState(
    val query: String = "",
    val candidates: List<Teacher> = emptyList(),
    val pendingTeacher: Teacher? = null,
    /**
     * The current binding. Defined as the teacher row the server flagged `myTeacher == true`; when
     * the class list carries no such row (what a quit semester returns) this stays null and the
     * page says "尚未绑定老师" instead of guessing from the first candidate.
     */
    val boundTeacher: Teacher? = null,
    /**
     * The single class the page will actually submit: the row being bound, or — when that row
     * carries several classes and nothing is bound yet — null until one is picked. A teacher row
     * is not a binding target on its own, `choose/class` takes a `cid`.
     */
    val pendingClassId: Int? = null,
    /** Classes of [pendingTeacher]; empty when the server sent no class list. */
    val pendingClasses: List<ClassResModel> = emptyList(),
    /** Semester-level state of the class list (`quitClass` + semester name), shown as a note. */
    val binding: TeacherBindingStatus = TeacherBindingStatus.NONE,
    val isLoading: Boolean = true,
    val error: String? = null,
    val isBinding: Boolean = false,
    val isUnbinding: Boolean = false,
)

/**
 * Teacher binding: read the current binding, search candidates, bind, unbind.
 *
 * There is no standalone teacher-search endpoint; candidates come from the same
 * `api/v69/student/get/class` response and are filtered client-side.
 */
class TeacherViewModel(
    private val repository: TeacherRepository,
    private val accountDomain: AccountDomain,
    /** The uid the binding belongs to; -1 (no session) makes every write a no-op. */
    private val sessionUid: () -> Int = { -1 },
) : ViewModel() {
    val currentTeacher: StateFlow<Teacher?> = accountDomain.selectedTeacher

    /** The uid the binding writes carry. */
    private fun uid(): Int = sessionUid()

    private val _uiState = MutableStateFlow(TeacherUiState())
    val uiState: StateFlow<TeacherUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var searchJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch {
            // 进页即全新开始：残留的搜索词与解绑后残留搜索词是同一个坑——把名单缩成上一次
            // 查过的那几个人，看起来像没有别的老师可选。
            _uiState.update { it.copy(isLoading = true, error = null, query = "") }
            try {
                // 刷新必须绕过仓库缓存：绑定可能在别处（网页端、另一台设备）变动，缓存只会
                // 把旧列表永远重放。失败不挡后面的读——能读到的仍然读。
                repository.refresh().onFailure { error ->
                    _uiState.update { it.copy(error = ErrorMessages.forDisplay(error, "老师绑定读取失败")) }
                }
                // The semester flags ride along with the binding read, but a failure there must not
                // turn a readable teacher list into an error screen.
                val status = repository.bindingStatus().getOrNull() ?: TeacherBindingStatus.NONE
                repository.currentBinding()
                    .onSuccess { bound ->
                        // The store follows the server's truth, null included: a binding dropped
                        // elsewhere must not keep showing on 我的 through the persisted copy.
                        accountDomain.selectTeacher(uid(), bound)
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                boundTeacher = bound,
                                // A page (re)entry is a fresh start: whatever class-picking was in
                                // flight when the list went away is discarded, the dialog is closed
                                // by recomposition anyway.
                                pendingTeacher = null,
                                pendingClasses = emptyList(),
                                pendingClassId = null,
                                binding = status,
                            )
                        }
                    }
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                binding = status,
                                error = ErrorMessages.forDisplay(error, "老师绑定读取失败"),
                            )
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = ErrorMessages.forDisplay(error, "老师绑定读取失败"),
                    )
                }
            }
            runSearch("", debounce = false)
        }
    }

    fun onQueryChange(query: String) {
        _uiState.update { it.copy(query = query) }
        runSearch(query, debounce = true)
    }

    fun selectPending(teacher: Teacher) {
        _uiState.update {
            it.copy(
                pendingTeacher = teacher,
                pendingClasses = teacher.classes,
                pendingClassId = teacher.classId,
            )
        }
    }

    fun selectClass(classId: Int) {
        _uiState.update { state -> state.copy(pendingClassId = classId) }
    }

    /** Closes the class dialog without arming anything. */
    fun dismissPending() {
        _uiState.update {
            it.copy(pendingTeacher = null, pendingClasses = emptyList(), pendingClassId = null)
        }
    }

    fun bindSelected() {
        val state = _uiState.value
        val pending = state.pendingTeacher ?: return
        if (state.isBinding) return
        // The write takes a class id, not a teacher: when the row offers several classes and the
        // student has not picked one, there is nothing to submit yet. Sending the first class
        // silently would bind a timetable slot nobody chose.
        if (state.pendingClasses.size > 1 && state.pendingClassId == null) {
            viewModelScope.launch { _events.emit("先选一个班级，再提交绑定") }
            return
        }
        // The picked row carries the class name the semester card then shows; `pending.className`
        // is only the primary class, which is the wrong one when the student picked another.
        val pickedClass = pending.classes.firstOrNull { it.cid == state.pendingClassId }
        val target = pending.copy(
            classId = state.pendingClassId ?: pending.classId,
            className = pickedClass?.className?.takeIf(String::isNotBlank) ?: pending.className,
        )
        _uiState.update { it.copy(isBinding = true) }
        viewModelScope.launch {
            try {
                repository.bind(target)
                    .onSuccess {
                        val bound = target.copy(isBound = true)
                        accountDomain.selectTeacher(uid(), bound)
                        _uiState.update {
                            it.copy(isBinding = false, boundTeacher = bound, pendingTeacher = bound)
                        }
                        _events.emit("已绑定 ${target.name} 老师")
                    }
                    .onFailure { error ->
                        _uiState.update { it.copy(isBinding = false) }
                        _events.emit(error.message ?: "绑定没有完成")
                    }
            } catch (cancelled: CancellationException) {
                _uiState.update { it.copy(isBinding = false) }
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(isBinding = false) }
                _events.emit(error.message ?: "绑定没有完成")
            }
        }
    }

    fun unbind() {
        if (_uiState.value.isUnbinding) return
        _uiState.update { it.copy(isUnbinding = true) }
        viewModelScope.launch {
            try {
                repository.unbind()
                    .onSuccess {
                        accountDomain.selectTeacher(uid(), null)
                        _uiState.update {
                            it.copy(
                                isUnbinding = false,
                                boundTeacher = null,
                                pendingTeacher = null,
                                pendingClasses = emptyList(),
                                pendingClassId = null,
                                // 改选从完整名单开始：解绑多半发生在「搜某人→绑定→发现选错」
                                // 的路上，残留的搜索词会把名单缩成刚解绑的那一个人，看起来
                                // 像没有别的老师可选。解绑的验证回读刚刷新过缓存，立即重搜
                                // 拿到的就是解绑后的完整列表。
                                query = "",
                            )
                        }
                        runSearch("", debounce = false)
                        _events.emit("已解绑老师")
                    }
                    .onFailure { error ->
                        _uiState.update { it.copy(isUnbinding = false) }
                        _events.emit(ErrorMessages.forDisplay(error, "解绑失败"))
                    }
            } catch (cancelled: CancellationException) {
                _uiState.update { it.copy(isUnbinding = false) }
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(isUnbinding = false) }
                _events.emit(ErrorMessages.forDisplay(error, "解绑失败"))
            }
        }
    }

    private fun runSearch(query: String, debounce: Boolean) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (debounce) delay(SEARCH_DEBOUNCE_MILLIS)
            try {
                repository.search(query)
                    .onSuccess { teachers ->
                        _uiState.update {
                            it.copy(candidates = teachers, error = null)
                        }
                    }
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(error = ErrorMessages.forDisplay(error, "无法加载老师列表"))
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(error = ErrorMessages.forDisplay(error, "无法加载老师列表"))
                }
            }
        }
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MILLIS = 240L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                TeacherViewModel(
                    repository = container.teacherRepository,
                    accountDomain = container.accountDomain,
                    sessionUid = { container.sessionStore.session.value?.uid ?: -1 },
                )
            }
        }
    }
}
