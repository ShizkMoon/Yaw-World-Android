package gh.shizkmoon.yawworld.data.api

/**
 * What the cipher was asked to print. `error != null` means a stack trace would follow it, which is
 * exactly the shape that produced 84 logcat lines on a cold start (smoke round 2, R1).
 */
internal data class LogLine(
    val priority: Int,
    val tag: String,
    val message: String,
    val error: Throwable?,
)
