package gh.shizkmoon.yawworld.data.api

import java.io.IOException

/**
 * Turns a transport/business failure into a line the run screen can show.
 *
 * The live acceptance found `HTTP 404: Not Found` rendered verbatim in the run card, which says
 * nothing a runner can act on. Rules:
 *  - an HTTP status (100..599) becomes a readable "服务端暂时不可用（404）";
 *  - a business error keeps the server's own `message` untouched (`.agents/knowledge/client-architecture.md`: 失败时原样展示);
 *  - encrypted/unparseable payloads and network failures get their own sentences;
 *  - anything else falls back to its message.
 *
 * [subject] is the thing that could not be fetched, e.g. "点位" or "跑法配置".
 */
object ApiErrorText {
    fun forDisplay(error: Throwable, subject: String): String = when {
        error is ApiException && error.needsDecryption ->
            "服务端返回了无法识别的内容，暂时拿不到$subject"

        error is ApiException && error.code != null && error.code!! in 100..599 ->
            "服务端暂时不可用（${error.code}），拿不到$subject"

        error is ApiException ->
            error.message?.takeIf(String::isNotBlank) ?: "拿不到$subject"

        error is IOException ->
            "网络连接失败，拿不到$subject"

        else ->
            "拿不到${subject}：${error.message ?: error.javaClass.simpleName}"
    }
}
