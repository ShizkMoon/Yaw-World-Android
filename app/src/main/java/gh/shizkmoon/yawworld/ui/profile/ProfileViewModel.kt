package gh.shizkmoon.yawworld.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.profile.ProfileRepository
import gh.shizkmoon.yawworld.data.profile.ProfileSnapshot
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
    val snapshot: ProfileSnapshot? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
)

class ProfileViewModel(
    private val repository: ProfileRepository,
    runsChanged: StateFlow<Int> = MutableStateFlow(0),
    /**
     * 有效次数按 mod 的 `validTime` 判定，而 mod 异步加载：首次读取先按 complete 数出的
     * 结果偏大，窗口到位后这里补一次读取，不必等用户手点刷新。
     */
    modState: SchoolModState? = null,
    /** Called when a read comes back with a session-level refusal; drops the local session. */
    private val onSessionRejected: () -> Unit = {},
) : ViewModel() {
    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    init {
        refresh()
        // The view model outlives tab switches, so the first load alone is not enough: a run
        // saved on the 跑步 tab has to show up here without a restart. `drop(1)` skips the
        // store's current value so this never fires as a second copy of the init load.
        viewModelScope.launch {
            runsChanged.drop(1).collect { refresh() }
        }
        if (modState != null) {
            viewModelScope.launch {
                modState.state
                    .map { it.doc }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { refresh() }
            }
        }
    }

    fun refresh() {
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                repository.load()
                    .onSuccess { snapshot ->
                        _uiState.update { it.copy(snapshot = snapshot, isLoading = false, error = null) }
                    }
                    .onFailure { error ->
                        if (error is ApiException && error.isSessionRejection) {
                            // The token is gone (expired or kicked): the login screen takes over,
                            // the remembered credentials prefill it. The error line is moot.
                            onSessionRejected()
                            return@onFailure
                        }
                        _uiState.update {
                            it.copy(isLoading = false, error = error.message ?: "个人信息加载失败")
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isLoading = false, error = error.message ?: "个人信息加载失败")
                }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer, displayName: String, school: String, studentNo: String): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    ProfileViewModel(
                        repository = container.profileRepository(
                            fallbackDisplayName = displayName,
                            fallbackSchool = school,
                            fallbackStudentNo = studentNo,
                        ),
                        runsChanged = container.trackStore.changes,
                        modState = container.schoolModState,
                        onSessionRejected = container.authRepository::onSessionRejected,
                    )
                }
            }
    }
}
