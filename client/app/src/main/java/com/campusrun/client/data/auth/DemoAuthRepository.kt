package com.campusrun.client.data.auth

import com.campusrun.client.data.model.AuthCredentials
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.data.model.CampusUser
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DemoAuthRepository : AuthRepository {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<AuthState>(AuthState.SignedOut)
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    override suspend fun signIn(
        credentials: AuthCredentials,
        geeTestSolver: GeeTestSolver?,
    ): Result<CampusUser> = mutex.withLock {
        if (credentials.account.isBlank()) {
            _state.value = AuthState.SignedOut
            return@withLock Result.failure(IllegalArgumentException("演示账号不能为空"))
        }

        _state.value = AuthState.SigningIn
        delay(DEMO_SIGN_IN_DELAY_MS)
        val user = CampusUser(
            id = "demo-user-001",
            displayName = "陈屿",
            school = "江城大学",
            // A student number is a number. This field used to hold `"2024 级 · 计算机学院"`, which
            // the 我的 tab rendered verbatim under the `学号` label — a year and a department
            // wearing a number's name, and the same two facts printed again above it.
            studentNo = "2024010314",
        )
        _state.value = AuthState.SignedIn(user)
        Result.success(user)
    }

    override suspend fun signOut() {
        mutex.withLock {
            delay(180)
            _state.value = AuthState.SignedOut
        }
    }

    private companion object {
        const val DEMO_SIGN_IN_DELAY_MS = 650L
    }
}
