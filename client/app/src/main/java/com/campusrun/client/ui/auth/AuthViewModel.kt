package com.campusrun.client.ui.auth

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.api.ErrorMessages
import com.campusrun.client.data.auth.AuthRepository
import com.campusrun.client.data.auth.GeeTestSolver
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.model.AuthCredentials
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.data.teacher.SelectedTeacherStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AuthViewModel(
    private val repository: AuthRepository,
    private val selectedTeacherStore: SelectedTeacherStore,
) : ViewModel() {
    val authState: StateFlow<AuthState> = repository.state

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun enterDemo() {
        if (authState.value.isBusy()) return
        _error.value = null
        viewModelScope.launch {
            val result = repository.signIn(AuthCredentials(account = "demo", password = "demo"))
            note("演示登录", result)
            result.onFailure { _error.value = ErrorMessages.forDisplay(it, "演示登录失败") }
        }
    }

    fun signIn(
        account: String,
        password: String,
        geeTestSolver: GeeTestSolver,
    ) {
        DiagnosticsLog.i("AuthVM", "signIn() state=${authState.value} account.len=${account.length}")
        if (authState.value.isBusy()) return
        _error.value = null
        viewModelScope.launch {
            val result = repository.signIn(
                credentials = AuthCredentials(account = account.trim(), password = password),
                geeTestSolver = geeTestSolver,
            )
            note("登录", result)
            result.onFailure { _error.value = ErrorMessages.forDisplay(it, "登录失败") }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            repository.signOut()
            selectedTeacherStore.clear()
            DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, AUTH_TAG, "退出登录")
        }
    }

    /**
     * The outcome of a sign-in, without the account: never the id, never the phone number, never
     * the failure body. "登录失败" plus the server's own sentence is what triage needs.
     */
    private fun note(action: String, result: Result<*>) {
        result.fold(
            onSuccess = {
                DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, AUTH_TAG, "$action 成功")
            },
            onFailure = { error ->
                val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                DiagnosticsStore.append(DiagnosticsStore.LEVEL_WARN, AUTH_TAG, "$action 失败：$reason")
            },
        )
    }

    companion object {
        private const val AUTH_TAG = "Auth"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AuthViewModel(
                    repository = container.authRepository,
                    selectedTeacherStore = container.selectedTeacherStore,
                )
            }
        }
    }
}

private fun AuthState.isBusy(): Boolean = when (this) {
    AuthState.SigningIn,
    AuthState.GeeTestRequired,
    AuthState.VerifyingCaptcha,
    -> true

    AuthState.SignedOut,
    is AuthState.SignedIn,
    -> false
}
