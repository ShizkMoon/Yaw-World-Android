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

    /**
     * A signed-in request came back with a session-level refusal (HTTP 401, 10121 kicked by
     * another device). Drops the local session and flips [state] to [AuthState.SignedOut], which
     * sends the UI back to the login screen; the remembered credentials then prefill it.
     */
    fun onSessionRejected()
}
