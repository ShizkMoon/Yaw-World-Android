package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Visibility into the wire exchange, with a different amount of detail on each channel.
 *
 * **Logcat (debug builds only).** The request line logs the path and the query-parameter *names*,
 * not their values: `?uid=` and `?unid=` are identifiers. The response summary follows.
 *
 * **Logcat + [DiagnosticsStore] (every build).** The response summary is
 * `← code 1234ms len=… error=… message=…`, and it is recorded even when
 * `BuildConfig.DEBUG == false`. That is the whole point: the 2026-10-31 field run came from a Live
 * (release) APK, which logged nothing at all, and the failure could not be diagnosed afterwards.
 * A release first line in logcat is harmless; the durable copy is what gets exported.
 *
 * What is never logged, in either build: the response body, and anything from `data`. The
 * `SensitiveLog.redactJson` mask only covers the keys it knows about, and one missed key — or a
 * field the server adds tomorrow — puts a real name, phone number or coordinate into logcat and
 * into an export the runner forwards to someone else. Shape is enough to answer "why did this
 * call fail"; the payload is not needed for that.
 */
class WireLogInterceptor(
    /** Injected so tests can pin both channels without a live `BuildConfig`. */
    private val debug: Boolean = BuildConfig.DEBUG,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val started = System.nanoTime()
        if (debug) {
            DiagnosticsLog.i(TAG, "→ ${request.method} ${describeUrl(request.url)}")
            DiagnosticsLog.i(
                TAG,
                "→ headers=" + request.headers.names().sorted().joinToString(",") {
                    if (it.equals("headerSign", true)) "$it(${request.header(it)?.length})" else it
                },
            )
        }
        val response = chain.proceed(request)
        val ms = (System.nanoTime() - started) / 1_000_000
        val body = response.peekBody(MAX_PEEK_BYTES).string()
        val line = summary(response.code, ms, body)
        if (debug) DiagnosticsLog.i(TAG, line)
        // The durable channel: a release build has no logcat anyone can read, but it can export
        // this file from 关于. Recording is failure-tolerant by construction (see DiagnosticsStore).
        // The endpoint rides along: a 404 from `obs/temporary/url` and one from `gmttime` are
        // different failures, and `← 404` alone cannot say which call it was.
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            TAG,
            "${describeUrl(response.request.url)} $line",
        )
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
