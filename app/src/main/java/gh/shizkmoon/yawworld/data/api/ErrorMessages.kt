package gh.shizkmoon.yawworld.data.api

import java.io.IOException

/**
 * 服务端错误码到中文提示的映射。
 *
 * 界面上出现过 "登录失败" 这种没有下文的提示：账号在别的设备登录、不在跑步时段、区域不匹配，
 * 三种情况的处置完全不同，用户看到的却都是同一句话。这里把已知错误码翻成能行动的中文，未知码
 * 带上码值（`登录失败（错误码 10400）`），网络失败和空响应各有自己的句子。
 *
 * 所有失败路径（登录、跑步、上传、绑定老师）都走这里，[fallback] 是那一类操作的名字，只在未知码
 * 时出现在括号前。
 */
object ErrorMessages {

    /** 请求没到服务端：断网、DNS、连接被拒。 */
    const val NETWORK = "网络连接失败，检查网络后重试"

    /** 服务端回了 2xx 但没有 body。 */
    const val EMPTY = "服务器未返回数据"

    /** 服务端回了加密或非 JSON 的内容，解不开。 */
    const val UNREADABLE = "服务器返回的内容无法识别，请稍后重试"

    /**
     * The codes the client has seen in the wild, or that the server documents.
     *
     * 10000 is the success code: it never reaches a failure path, and it is listed so a reader of
     * this table sees the whole vocabulary rather than only the unhappy half.
     */
    private val KNOWN = mapOf(
        10000 to "成功",
        10003 to "需要完成滑块验证",
        10121 to "此账号已在其他设备登录，约1小时后可重试",
        10137 to "跑步区域不匹配",
        10603 to "请求过于频繁，5分钟后再试",
        11016 to "当前不在跑步有效时段",
        401 to "登录已过期，请重新登录",
    )

    /**
     * One line a page can show, for a failed [error] raised anywhere in the data layer.
     *
     * [fallback] names the operation ("登录失败", "上传失败"), so an unrecognised code still says
     * what was being attempted next to the code itself.
     */
    fun forDisplay(error: Throwable, fallback: String): String = when {
        error is ApiException && error.needsDecryption -> UNREADABLE
        error is ApiException && error.code != null -> forCode(error.code, fallback)
        error is ApiException && error.message == EMPTY -> EMPTY
        // A transport failure arrives wrapped: `ApiException("网络请求失败：Unable to resolve host …")`
        // with the real `UnknownHostException` underneath. The wrapper's message is developer prose
        // with a hostname in it, so the cause decides, not the sentence.
        isTransport(error) -> NETWORK
        error is ApiException -> sentence(error.message, fallback)
        error is IOException -> NETWORK
        else -> sentence(error.message, fallback)
    }

    /** 已知码给中文，未知码带上码值，避免"登录失败"四个字承担全部信息。 */
    fun forCode(code: Int, fallback: String): String =
        KNOWN[code] ?: "$fallback（错误码 $code）"

    /** 已知码的中文，未知码返回 null；给还需要拼自己前缀的调用方用。 */
    fun known(code: Int): String? = KNOWN[code]

    private fun sentence(message: String?, fallback: String): String =
        message?.takeIf(String::isNotBlank) ?: fallback

    /**
     * True when a non-[ApiException] [IOException] sits anywhere under [error].
     *
     * `ApiException` is itself an `IOException`, so the test is on the *cause*: any plain IO
     * failure underneath means the request never got an answer.
     */
    private fun isTransport(error: Throwable): Boolean {
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            if (cause is IOException && cause !is ApiException) return true
            cause = cause.cause
            depth++
        }
        return false
    }

    /** Deep enough for OkHttp's `(Call, IOException)` wrappers, shallow enough to stay bounded. */
    private const val MAX_CAUSE_DEPTH = 8
}
