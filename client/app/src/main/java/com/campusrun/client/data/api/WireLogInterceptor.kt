package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.util.Locale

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
 * **Request summary, failures only.** A non-GET JSON request that comes back with a business
 * failure (envelope `error != 10000`) gets a second durable line:
 * `<METHOD> <path> req=<digest> ← code … error=… message=…`. A success writes nothing extra, so a
 * healthy call costs one line and only a rejected one carries the numbers the server saw. The
 * digest is built from an allow-list of numeric/flag fields ([REQUEST_WHITELIST]) — never `uuid`,
 * `uid`, coordinates or tokens — so the export can answer "which field was rejected" without
 * becoming a copy of the record. To read the body at all it is buffered before `chain.proceed`
 * and the forwarded request is rebuilt from those bytes ([capturedJsonBody]); a request body can
 * only be written once.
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
        val original = chain.request()
        // Buffered before proceed: `RequestBody.writeTo` consumes a one-shot stream, so the bytes
        // are captured once and a fresh request is forwarded in its place.
        val captured = capturedJsonBody(original)
        val request = captured?.forwarded ?: original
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
        // Only a rejected call gets the request side: the packet that was sent is the evidence a
        // later export needs, and success has nothing to explain. A response with no readable
        // envelope counts as not-success (e.g. an HTML 5xx), which is also worth the digest.
        if (captured != null && envelopeError(body) != SUCCESS_ERROR) {
            val digest = requestDigest(captured.text)
            val failure = failedRequestLine(request.method, describeUrl(request.url), digest, line)
            if (failure != null) DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG, failure)
        }
        return response
    }

    /** A JSON request body that can be forwarded again, plus the text it was read from. */
    private class CapturedBody(val forwarded: Request, val text: String)

    companion object {
        const val TAG = "WireLog"

        /** Enough for any envelope we have seen; the body is never printed, only measured. */
        private const val MAX_PEEK_BYTES = 8_192L

        /** Request bodies are small JSON packets; do not buffer an upload through the interceptor. */
        private const val MAX_CAPTURED_BODY_BYTES = 262_144

        /**
         * Digest fields are numbers, flags and short ids only. Order matters: the line is capped,
         * so the verdict fields (`complete`/`unCompleteReason`/`selRunTime`) come before the
         * counters that are only ever context.
         *
         * `speed` is printed in minutes per kilometre (`"%.2f"`), not as the raw value: the packet
         * carries the dex's `round2(pace) * 1000`, which for a real record (6168 m / 2609 s) is
         * `7050` — the same 7.05 min/km the read side returns. The conversion is display-only; the
         * forwarded body is still byte for byte the original.
         */
        private val REQUEST_WHITELIST = listOf(
            "sportType", "totalDis", "validDis", "totalTime", "validTime", "speed",
            "complete", "unCompleteReason", "selRunTime", "selDistance", "status", "errorCode",
            "calorie", "avgPower", "totalSteps", "avgStepFreq", "policy", "themeId", "goalId",
            "roomId", "selectedUnid", "useMobilityTools", "faceCheck", "totalAscent",
        )

        /** `req=` digest cap. The whole line still has to fit [DiagnosticsStore.MAX_LINE_CHARS]. */
        private const val MAX_DIGEST_CHARS = 200

        /** Longest single value kept from the digest; `selectedUnid` is the only string in it. */
        private const val MAX_FIELD_CHARS = 40

        /** Timestamp + level + tag + spaces written ahead of every store line, with slack. */
        private const val STORE_PREFIX_RESERVE = 40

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

        /** The envelope's `error == 10000` is the only success the upload chain knows. */
        private fun envelopeError(body: String): String? =
            runCatching { com.google.gson.JsonParser.parseString(body) }
                .getOrNull()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.get("error")
                ?.takeIf { it.isJsonPrimitive }
                ?.asString

        /**
         * Allow-listed numbers and flags from a JSON body: `sportType=1 totalDis=289 …`. Anything
         * that is not primitive is skipped, control characters are stripped, and each value is
         * capped, so a digest cannot grow a new line or smuggle in a coordinate. A body that is
         * not a JSON object yields `unparseable`; an object with none of the keys yields `none`.
         */
        fun requestDigest(body: String): String {
            val root = runCatching { com.google.gson.JsonParser.parseString(body) }
                .getOrNull()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?: return "unparseable"
            val fields = REQUEST_WHITELIST.mapNotNull { key ->
                val value = root.get(key)?.takeIf { it.isJsonPrimitive } ?: return@mapNotNull null
                val text = value.asString.replace(CONTROL_CHARS, "")
                // `speed` is stored as round2(min/km) * 1000; show it in min/km so the line reads
                // like the server's own `speed` field instead of a four-digit millesimal.
                val shown = if (key == "speed") speedInMinutesPerKm(text) else text
                "$key=${shown.take(MAX_FIELD_CHARS)}"
            }
            return if (fields.isEmpty()) "none" else fields.joinToString(" ")
        }

        /** `7050` (round2 min/km × 1000) → `7.05` (min/km). Non-numeric input passes through. */
        private fun speedInMinutesPerKm(raw: String): String =
            raw.toDoubleOrNull()
                ?.let { String.format(Locale.ROOT, "%.2f", it / 1000.0) }
                ?: raw

        /**
         * `<METHOD> <endpoint> req=<digest> <response line>`, trimmed so the *response* part — the
         * error code and message — is never the piece [DiagnosticsStore] cuts off at 300 chars.
         * Returns null only when the digest would have no room at all.
         */
        fun failedRequestLine(
            method: String,
            endpoint: String,
            digest: String,
            responseLine: String,
        ): String? {
            val head = "$method $endpoint req="
            val tail = " $responseLine"
            val budget = (DiagnosticsStore.MAX_LINE_CHARS - STORE_PREFIX_RESERVE - head.length - tail.length)
                .coerceAtMost(MAX_DIGEST_CHARS)
            if (budget < 8) return null
            val clipped = if (digest.length > budget) {
                digest.take(budget - 1) + "…"
            } else {
                digest
            }
            return head + clipped + tail
        }

        /** Scheme + path + query parameter names; values are identifiers and stay out. */
        fun describeUrl(url: okhttp3.HttpUrl): String {
            val names = url.queryParameterNames.sorted()
            val query = if (names.isEmpty()) "" else "?{${names.joinToString(",")}}"
            return "${url.scheme}://${url.host}${url.encodedPath}$query"
        }

        /** Buffer a non-GET JSON body once and rebuild the request around those bytes. */
        private fun capturedJsonBody(request: Request): CapturedBody? {
            if (request.method == "GET") return null
            val body = request.body ?: return null
            val contentType = body.contentType() ?: return null
            if (!contentType.subtype.contains("json", ignoreCase = true)) return null
            if (body.contentLength() > MAX_CAPTURED_BODY_BYTES) return null
            return runCatching { bufferAndRebuild(request, body, contentType) }.getOrNull()
        }

        private fun bufferAndRebuild(
            request: Request,
            body: okhttp3.RequestBody,
            contentType: okhttp3.MediaType,
        ): CapturedBody? {
            val buffer = Buffer()
            body.writeTo(buffer)
            val bytes = buffer.readByteArray()
            if (bytes.size > MAX_CAPTURED_BODY_BYTES) return null
            val forwarded = request.newBuilder()
                .method(request.method, bytes.toRequestBody(contentType))
                .build()
            return CapturedBody(forwarded, bytes.toString(Charsets.UTF_8))
        }

        private const val MAX_MESSAGE_CHARS = 60
        private const val SUCCESS_ERROR = "10000"
        private val CONTROL_CHARS = Regex("[\\x00-\\x1F\\x7F]")
    }
}
