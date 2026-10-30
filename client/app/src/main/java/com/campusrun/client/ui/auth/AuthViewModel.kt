package com.campusrun.client.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.auth.AuthRepository
import com.campusrun.client.data.auth.GeeTestSolver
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
            repository
                .signIn(AuthCredentials(account = "demo", password = "demo"))
                .onFailure { _error.value = it.message ?: "演示登录失败" }
        }
    }

    fun signIn(
        account: String,
        password: String,
        geeTestSolver: GeeTestSolver,
    ) {
        android.util.Log.i("AuthVM", "signIn() state=${authState.value} account.len=${account.length}")
        if (authState.value.isBusy()) return
        _error.value = null
        viewModelScope.launch {
            repository
                .signIn(
                    credentials = AuthCredentials(account = account.trim(), password = password),
                    geeTestSolver = geeTestSolver,
                )
                .onFailure { _error.value = it.message ?: "登录失败" }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            repository.signOut()
            selectedTeacherStore.clear()
        }
    }

    companion object {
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
