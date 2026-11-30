package gh.shizkmoon.yawworld.ui.auth

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import gh.shizkmoon.yawworld.data.auth.GeeTestOutcome
import gh.shizkmoon.yawworld.data.auth.GeeTestSolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun rememberGeeTestSolver(): GeeTestSolver {
    val context = LocalContext.current
    val pending = remember { mutableStateOf<CompletableDeferred<GeeTestOutcome>?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val deferred = pending.value
        pending.value = null
        val outcome = when (result.resultCode) {
            Activity.RESULT_OK -> {
                val raw = result.data?.getStringExtra(GeeTestActivity.EXTRA_RESULT_JSON)
                if (raw.isNullOrBlank()) {
                    GeeTestOutcome.Failed("验证码未返回结果")
                } else {
                    GeeTestOutcome.Completed(raw)
                }
            }

            else -> GeeTestOutcome.Cancelled
        }
        deferred?.complete(outcome)
    }

    DisposableEffect(Unit) {
        onDispose {
            pending.value?.complete(GeeTestOutcome.Cancelled)
            pending.value = null
        }
    }

    return remember(launcher) {
        GeeTestSolver {
            withContext(Dispatchers.Main.immediate) {
                val deferred = CompletableDeferred<GeeTestOutcome>()
                pending.value?.complete(GeeTestOutcome.Cancelled)
                pending.value = deferred
                launcher.launch(Intent(context, GeeTestActivity::class.java))
                deferred.await()
            }
        }
    }
}
