package gh.shizkmoon.yawworld.ui.auth

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.auth.AuthRepository
import gh.shizkmoon.yawworld.data.auth.GeeTestSolver
import gh.shizkmoon.yawworld.data.auth.RememberedCredentials
import gh.shizkmoon.yawworld.data.auth.RememberedCredentialsStore
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.model.AuthCredentials
import gh.shizkmoon.yawworld.data.model.AuthState
import gh.shizkmoon.yawworld.data.teacher.SelectedTeacherStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AuthViewModel(
    private val repository: AuthRepository,
    private val selectedTeacherStore: SelectedTeacherStore,
    private val rememberedCredentials: RememberedCredentialsStore? = null,
) : ViewModel() {
    val authState: StateFlow<AuthState> = repository.state

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()


    fun signIn(
        account: String,
        password: String,
        geeTestSolver: GeeTestSolver,
        rememberPassword: Boolean = false,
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
            result.onSuccess {
                // 记住密码: the checkbox decides — checking keeps (or refreshes) the pair, leaving
                // it unchecked clears whatever an earlier session stored. A failed sign-in leaves
                // the stored pair untouched.
                if (rememberPassword) {
                    rememberedCredentials?.write(RememberedCredentials(account = account.trim(), password = password))
                } else {
                    rememberedCredentials?.clear()
                }
            }
            result.onFailure { _error.value = ErrorMessages.forDisplay(it, "登录失败") }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            repository.signOut()
            selectedTeacherStore.clear()
            // 记住密码 survives a sign-out on purpose: the prefill is exactly what the next
            // sign-in needs; unchecking the box is the only way to wipe it.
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
                    rememberedCredentials = container.rememberedCredentials,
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
