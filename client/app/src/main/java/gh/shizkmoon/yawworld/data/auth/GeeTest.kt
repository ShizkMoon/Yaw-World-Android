package gh.shizkmoon.yawworld.data.auth

import com.google.gson.JsonParser

/** Official GeeTest v4 login captcha used by the Android business client. */
object GeeTestConfig {
    const val CAPTCHA_ID = "3b02ad39bd099fd3a8336d9347a189ab"
    const val LANGUAGE = "zh"
    const val TIMEOUT_MILLIS = 9000
}

data class GeeTestChallenge(
    val lotNumber: String,
    val captchaOutput: String,
    val passToken: String,
    val genTime: String,
)

sealed interface GeeTestOutcome {
    data class Completed(val rawResult: String) : GeeTestOutcome
    data class Failed(val message: String) : GeeTestOutcome
    data object Cancelled : GeeTestOutcome
}

fun interface GeeTestSolver {
    suspend fun solve(): GeeTestOutcome
}
