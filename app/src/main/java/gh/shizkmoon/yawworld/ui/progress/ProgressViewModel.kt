package gh.shizkmoon.yawworld.ui.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.progress.ProgressRepository
import gh.shizkmoon.yawworld.data.progress.ProgressSource
import gh.shizkmoon.yawworld.data.progress.ProgressStats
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

data class ProgressUiState(
    val stats: ProgressStats? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

class ProgressViewModel(
    private val repository: ProgressSource,
    runsChanged: StateFlow<Int> = MutableStateFlow(0),
    modState: SchoolModState? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ProgressUiState())
    val uiState: StateFlow<ProgressUiState> = _uiState.asStateFlow()

    init {
        refresh()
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
                    .onSuccess { stats ->
                        _uiState.update { it.copy(stats = stats, isLoading = false, error = null) }
                    }
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(isLoading = false, error = error.message ?: "进展数据加载失败")
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isLoading = false, error = error.message ?: "进展数据加载失败")
                }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ProgressViewModel(
                    repository = ProgressRepository(
                        history = container.runHistoryRepository,
                        modText = { container.schoolModState.state.value.text },
                        sex = {
                            container.accountDomain.profile?.sex
                                ?.takeIf { it == 0 || it == 1 }
                                ?: 1
                        },
                    ),
                    runsChanged = container.trackStore.changes,
                    modState = container.schoolModState,
                )
            }
        }
    }
}
