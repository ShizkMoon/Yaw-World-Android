package com.campusrun.client.data.location

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Source of raw platform fixes. Implemented by [LocationManagerSource] on device and by a fake in
 * unit tests, so the state machine below never touches the Android framework directly.
 */
interface LocationSource {
    fun isLocationEnabled(): Boolean

    /** Best cached fix, if any — lets the UI paint immediately instead of waiting for a new one. */
    fun lastKnownFix(): LocationFix?

    /** Registers for updates; [onFix] is called on the main thread. */
    fun start(onFix: (LocationFix) -> Unit, onError: (String) -> Unit)

    fun stop()
}

/** Permission state, kept behind an interface for the same testability reason. */
interface PermissionGate {
    fun status(): LocationPermission

    val canRequest: Boolean
}

/**
 * Framework-free location state machine.
 *
 * Invariants worth testing:
 *  - a fix that is invalid (0,0 / out of range) never becomes [LocationState.Active];
 *  - mock fixes are surfaced, not dropped, because the UI must warn the runner;
 *  - calling [start] twice does not register twice;
 *  - permission/state changes are re-read on every [start], never cached.
 */
class DefaultLocationProvider(
    private val source: LocationSource,
    private val permissions: PermissionGate,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<LocationState>(LocationState.Idle)
    val state: StateFlow<LocationState> = _state.asStateFlow()

    private var running = false
    private var lastError: String? = null

    fun start() {
        if (running) return
        val permission = permissions.status()
        if (!permission.granted) {
            _state.value = LocationState.PermissionMissing
            return
        }
        if (!source.isLocationEnabled()) {
            _state.value = LocationState.ServiceDisabled
            return
        }
        running = true
        lastError = null
        _state.value = LocationState.Acquiring

        source.lastKnownFix()
            ?.takeIf { it.point.isValid && !it.isStale(nowMillis(), LAST_KNOWN_MAX_AGE_MILLIS) }
            ?.let { _state.value = LocationState.Active(it) }

        source.start(
            onFix = { fix ->
                if (fix.point.isValid) {
                    _state.value = LocationState.Active(fix)
                } else if (_state.value is LocationState.Acquiring) {
                    // Keep whatever we had; a 0,0 fix is a provider glitch, not a position.
                    _state.value = LocationState.Failed("定位返回了无效坐标")
                }
            },
            onError = { message ->
                lastError = message
                if (_state.value !is LocationState.Active) {
                    _state.value = LocationState.Failed(message)
                }
            },
        )
    }

    /** Call after the permission dialog resolves, or when returning from system settings. */
    fun refresh() {
        if (running) stop()
        start()
    }

    /**
     * Re-read the permission and the system location toggle without dropping a live subscription.
     *
     * Used on screen resume, including mid-run: turning location off in the system settings used to
     * be invisible until the whole provider was restarted, which only happened on the next run.
     */
    fun recheck() {
        if (!running) {
            start()
            return
        }
        if (!permissions.status().granted) {
            stop()
            _state.value = LocationState.PermissionMissing
            return
        }
        if (!source.isLocationEnabled()) {
            stop()
            _state.value = LocationState.ServiceDisabled
            return
        }
        if (_state.value is LocationState.Active) return
        _state.value = LocationState.Acquiring
    }

    fun stop() {
        if (!running) return
        running = false
        source.stop()
        _state.value = LocationState.Idle
    }

    /** Last error, for the one-line diagnostics row. Not shown as a toast. */
    fun lastError(): String? = lastError

    /** Authoritative read of the platform permission, for callers with no UI permission state yet. */
    fun hasPermission(): Boolean = permissions.status().granted

    fun currentFix(): LocationFix? = (_state.value as? LocationState.Active)?.fix

    fun update(transform: (LocationState) -> LocationState) {
        _state.update(transform)
    }

    companion object {
        /** A cached fix older than this is worth less than the wait for a fresh one. */
        const val LAST_KNOWN_MAX_AGE_MILLIS = 120_000L
    }
}

/** Signal quality as the runner would judge it. Used to colour the status pill. */
enum class FixQuality {
    EXCELLENT,
    GOOD,
    FAIR,
    POOR,
    MOCK,
}

fun LocationFix.quality(): FixQuality = when {
    isMock -> FixQuality.MOCK
    accuracyMeters <= 10f -> FixQuality.EXCELLENT
    accuracyMeters <= 25f -> FixQuality.GOOD
    accuracyMeters <= LocationFix.COARSE_ACCURACY_METERS -> FixQuality.FAIR
    else -> FixQuality.POOR
}
