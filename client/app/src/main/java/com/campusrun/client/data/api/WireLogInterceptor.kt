package com.campusrun.client.data.api

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Debug-only visibility into the wire exchange.
 *
 * The log deliberately does **not** contain the response body. `SensitiveLog.redactJson` only
 * masks the keys it knows about, and one missed key (or a field the server adds tomorrow) puts a
 * real name or phone number in logcat. What is logged instead is the shape of the exchange —
 * code, duration, length, and the envelope's `error`/`message` — which is what "why did this
 * call fail" actually needs.
 *
 * The request line logs the path and the query-parameter *names*, not their values: `?uid=` and
 * `?unid=` are identifiers.
 */
class WireLogInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val started = System.nanoTime()
        Log.i(TAG, "→ ${request.method} ${describeUrl(request.url)}")
        Log.i(
            TAG,
            "→ headers=" + request.headers.names().sorted().joinToString(",") {
                if (it.equals("headerSign", true)) "$it(${request.header(it)?.length})" else it
            },
        )
        val response = chain.proceed(request)
        val ms = (System.nanoTime() - started) / 1_000_000
        val body = response.peekBody(MAX_PEEK_BYTES).string()
        Log.i(TAG, summary(response.code, ms, body))
        return response
    }

    companion object {
        const val TAG = "WireLog"

        /** Enough for any envelope we have seen; the body is never printed, only measured. */
        private const val MAX_PEEK_BYTES = 8_192L

        /** `← 200 137ms len=145 error=10000 message=成功` — never the `data` payload. */
        fun summary(code: Int, elapsedMs: Long, body: String): String {
            val envelope = envelopeSummary(body)
            return "← $code ${elapsedMs}ms len=${body.length}" +
                if (envelope.isEmpty()) "" else " $envelope"
        }

        /**
         * `error=… message=…` from a `{error,message,data}` body, or "" when the body is not a
         * JSON object. `data` is dropped on purpose; the message is capped so a server-side echo
         * cannot dump a whole record into one log line.
         */
        fun envelopeSummary(body: String): String {
            val root = runCatching { com.google.gson.JsonParser.parseString(body) }
                .getOrNull()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?: return ""
            val error = root.get("error")?.takeIf { it.isJsonPrimitive }?.asString
            val message = root.get("message")
                ?.takeIf { it.isJsonPrimitive }
                ?.asString
                ?.take(MAX_MESSAGE_CHARS)
            return listOfNotNull(
                error?.let { "error=$it" },
                message?.let { "message=$it" },
            ).joinToString(" ")
        }

        /** Scheme + path + query parameter names; values are identifiers and stay out. */
        fun describeUrl(url: okhttp3.HttpUrl): String {
            val names = url.queryParameterNames.sorted()
            val query = if (names.isEmpty()) "" else "?{${names.joinToString(",")}}"
            return "${url.scheme}://${url.host}${url.encodedPath}$query"
        }

        private const val MAX_MESSAGE_CHARS = 60
    }
}
