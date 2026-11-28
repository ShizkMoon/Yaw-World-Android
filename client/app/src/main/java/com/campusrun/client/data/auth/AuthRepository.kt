package com.campusrun.client.data.auth

import com.campusrun.client.data.model.AuthCredentials
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.data.model.CampusUser
import kotlinx.coroutines.flow.StateFlow

/**
 * The app only depends on this boundary; [RemoteAuthRepository] is its only implementation.
 */
interface AuthRepository {
    val state: StateFlow<AuthState>

    suspend fun signIn(
        credentials: AuthCredentials,
        geeTestSolver: GeeTestSolver? = null,
    ): Result<CampusUser>

    suspend fun signOut()
}
