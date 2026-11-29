package gh.shizkmoon.yawworld.ui.run

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * The one-shot request that opens the finish dialog from outside the screen.
 *
 * 结束 has exactly one shape in this app — hold the button, confirm in a dialog — and 0.2.0 was
 * breaking it from the notification, where a single tap on 结束 wrote the record with no
 * confirmation at all. The notification now asks for the dialog instead, and this is the wire: the
 * activity pushes at most one request and the console pulls it.
 *
 * A conflated channel rather than a `StateFlow<Boolean>` on purpose. State that stays `true` pops
 * the dialog again on every recomposition or activity recreation; a consumed value cannot. Two
 * rapid taps collapse into one dialog for the same reason a hold produces one.
 */
class FinishRequestBus {
    private val channel = Channel<Unit>(Channel.CONFLATED)

    /** Delivered to the console once, if one is composed. Never blocks the caller. */
    fun request() {
        channel.trySend(Unit)
    }

    /** For the console to collect; at most one request per emission. */
    val requests: Flow<Unit> = channel.receiveAsFlow()
}

/**
 * How the console reaches the bus. Provided by `MainActivity`; a default exists so previews and
 * tests that mount `RunScreen` alone still compose.
 */
val LocalFinishRequest = staticCompositionLocalOf { FinishRequestBus() }
