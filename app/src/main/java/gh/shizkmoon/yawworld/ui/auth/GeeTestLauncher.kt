package gh.shizkmoon.yawworld.ui.auth

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import gh.shizkmoon.yawworld.data.auth.GeeTestOutcome
import gh.shizkmoon.yawworld.data.auth.GeeTestSettings
import gh.shizkmoon.yawworld.data.auth.GeeTestSolver
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The login chain's handle on the captcha panel, and the panel host itself.
 *
 * `solve()` flips [captchaRequested] up and suspends until [GeeTestPanel] reports an outcome
 * through `rememberGeeTestSolver`'s result callback; `YawWorldApp` renders the panel while the
 * flag is up. One request at a time — a second one completes the first as cancelled, mirroring
 * what the old activity launch did to a pending wait.
 */
@Composable
fun rememberGeeTestSolver(settings: GeeTestSettings): GeeTestSolver {
    var captchaRequested by remember { mutableStateOf(false) }
    val pending = remember { mutableStateOf<CompletableDeferred<GeeTestOutcome>?>(null) }

    fun complete(outcome: GeeTestOutcome) {
        captchaRequested = false
        val deferred = pending.value
        pending.value = null
        deferred?.complete(outcome)
    }

    DisposableEffect(Unit) {
        onDispose {
            pending.value?.complete(GeeTestOutcome.Cancelled)
            pending.value = null
        }
    }

    if (captchaRequested) {
        GeeTestPanel(
            settings = settings,
            onOutcome = { outcome ->
                DiagnosticsLog.i("GeeTestPanel", "outcome=$outcome")
                complete(outcome)
            },
        )
    }

    return remember {
        GeeTestSolver {
            withContext(Dispatchers.Main.immediate) {
                val deferred = CompletableDeferred<GeeTestOutcome>()
                pending.value?.complete(GeeTestOutcome.Cancelled)
                pending.value = deferred
                captchaRequested = true
                deferred.await()
            }
        }
    }
}
