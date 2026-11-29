package gh.shizkmoon.yawworld.data.run.upload

/**
 * Why one upload step failed, in the words the runner (or a support call) needs.
 *
 * [httpStatus] is 0 when the call never got an HTTP answer (timeout, DNS, TLS) and [serverMessage]
 * is the server's own sentence when it sent one. Both exist so the sentence built at the top of
 * the chain can say "获取上传凭证失败（HTTP 500: boom）" instead of the flat "获取上传凭证失败"
 * that told nobody anything.
 */
data class UploadFailure(
    val httpStatus: Int = 0,
    val serverMessage: String? = null,
)

/**
 * The failure behind the boolean-returning gateway verbs.
 *
 * `fetchPutTicket`, `put` and `submitOriginalSign` answer with a value, not with a reason, so the
 * implementation records the reason here on the way out and [RunUploadRepository] reads it back on
 * the same iteration. This is per-thread state, not a cache: the upload runs on one coroutine, and
 * [take] clears the slot so a stale reason can never be attached to a later step.
 */
object UploadTrace {
    private val slots = ThreadLocal.withInitial { HashMap<String, UploadFailure>() }

    fun record(step: String, failure: UploadFailure) {
        slots.get()?.put(step, failure)
    }

    fun take(step: String): UploadFailure? = slots.get()?.remove(step)

    fun clear() {
        slots.get()?.clear()
    }

    const val STEP_TICKET = "obs/temporary/url"
    const val STEP_PUT = "obs/put"
    const val STEP_SAVE = "runnings/save/record"
    const val STEP_SIGN = "runnings/upload/originalSign"
}
