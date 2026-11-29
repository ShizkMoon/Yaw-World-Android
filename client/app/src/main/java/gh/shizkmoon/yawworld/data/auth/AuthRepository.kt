package gh.shizkmoon.yawworld.data.auth

import gh.shizkmoon.yawworld.data.model.AuthCredentials
import gh.shizkmoon.yawworld.data.model.AuthState
import gh.shizkmoon.yawworld.data.model.CampusUser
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
