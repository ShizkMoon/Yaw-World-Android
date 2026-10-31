package com.campusrun.client.ui.location

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.location.CampusLocator
import com.campusrun.client.data.location.CampusZone
import com.campusrun.client.data.location.CampusZoneRepository
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.ZoneMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LocationUiState(
    val location: LocationState = LocationState.Idle,
    val permission: LocationPermission = LocationPermission.NOT_REQUESTED,
    val zones: List<CampusZone> = emptyList(),
    val match: ZoneMatch = ZoneMatch.NoFix,
    val zonesLoading: Boolean = false,
    val zonesError: String? = null,
) {
    val hasFix: Boolean get() = location is LocationState.Active

    /** One line under the "定位" heading; always short enough for a single row. */
    val statusLabel: String
        get() = when (val current = location) {
            LocationState.Idle -> "未启动"
            LocationState.Acquiring -> "正在获取…"
            is LocationState.Active -> when {
                current.fix.isMock -> "模拟位置"
                current.fix.isCoarse() -> "精度较低"
                else -> "已定位"
            }

            LocationState.PermissionMissing -> "缺少权限"
            LocationState.ServiceDisabled -> "系统定位已关闭"
            is LocationState.Failed -> "定位失败"
        }
}

/**
 * Owns the location subscription and converts every fix into a [ZoneMatch].
 *
 * The provider is injected so this class stays framework-free and unit-testable; the Android
 * wiring lives in [factory].
 */
class LocationViewModel(
    private val repository: CampusZoneRepository,
    private val provider: DefaultLocationProvider,
) : ViewModel() {

    private val _uiState = MutableStateFlow(LocationUiState())
    val uiState: StateFlow<LocationUiState> = _uiState.asStateFlow()

    private var zonesJob: Job? = null
    private var zonesLoaded = false

    init {
        reloadZones()
        viewModelScope.launch {
            provider.state.collect { state ->
                _uiState.update { it.copy(location = state) }
                recomputeMatch()
            }
        }
    }

    fun reloadZones() {
        if (zonesJob?.isActive == true) return
        _uiState.update { it.copy(zonesLoading = true, zonesError = null) }
        zonesJob = viewModelScope.launch {
            try {
                repository.loadZones()
                    .onSuccess { zones ->
                        zonesLoaded = true
                        _uiState.update { it.copy(zones = zones, zonesLoading = false) }
                        recomputeMatch()
                    }
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(zonesLoading = false, zonesError = error.message ?: "校园区加载失败")
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(zonesLoading = false, zonesError = error.message ?: "校园区加载失败")
                }
            }
        }
    }

    /** Called with the result of the system permission dialog, and on every resume refresh. */
    fun onPermissionResult(permission: LocationPermission) {
        _uiState.update { it.copy(permission = permission) }
        if (permission.granted) provider.start()
        recomputeMatch()
    }

    /**
     * Re-read after returning from system settings (location toggle or permission grant).
     *
     * The subscription itself is owned by the view model ([init] collects the provider and
     * [onCleared] stops it), so there is no start/stop pair for a screen to call — the removed
     * `LocationCard` was the only caller of one.
     */
    fun refresh() {
        provider.refresh()
        if (!zonesLoaded) reloadZones()
    }

    private fun recomputeMatch() {
        val current = _uiState.value
        val fix = (current.location as? LocationState.Active)?.fix
        val match = if (fix == null) {
            ZoneMatch.NoFix
        } else {
            CampusLocator.locate(fix.gcj02, current.zones)
        }
        _uiState.update { it.copy(match = match) }
    }

    override fun onCleared() {
        provider.stop()
        super.onCleared()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LocationViewModel(container.campusZoneRepository, container.locationProvider)
            }
        }
    }
}
