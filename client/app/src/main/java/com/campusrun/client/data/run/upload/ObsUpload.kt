package com.campusrun.client.data.run.upload

import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The raw OBS side of an upload: the presigned `PUT` and the server's sentence when it rejects it.
 *
 * `ObsClient$putObst$2` is exact about the request: a **fresh** `OkHttpClient` per call (no gateway
 * interceptors, no crypto, no logging), `followRedirects(false)`, `retryOnConnectionFailure(true)`,
 * `cache(null)`, every `actualSignedRequestHeaders` entry copied with `header()` — replacing a
 * header the signing computed, not appending to it — the body as `text/plain`, and success judged
 * solely by `isSuccessful()`.
 *
 * Everything else is judged the way `obs/error` does it: the signed URL carries the HMAC in its
 * query, so a 4xx must not be retried with a different body, and the response text is the only
 * explanation the runner will ever get. [Probe] keeps the answer for that reason.
 */
object ObsUpload {
    /** Bucket the business dex uploads every `run_data/…` object to. */
    const val BUCKET = "iydsj-hbase-hot"

    /** `Put` for [bucketName]; the two other fields are the object key and this content type. */
    const val CONTENT_TYPE = "text/plain"

    /** What a `PUT` ended with. [status] is the HTTP status, [body] the server's own text. */
    data class Outcome(
        val status: Int,
        val body: String,
        val location: String? = null,
        val failure: String? = null,
    ) {
        val isSuccess: Boolean get() = failure == null && status in 200..299
    }

    /**
     * `PUT [ticket]` with [body]. Never throws for an HTTP answer — a 403 is reported, not raised.
     * A transport exception is reported the same way, because the caller's only decision is
     * "retry later", and the message is what it will show.
     *
     * [onOutcome] is the visibility hook the bare client deliberately lacks: it is invoked exactly
     * once, before this function returns, for all three endings (2xx, non-2xx, transport failure).
     * The client itself stays interceptor-free — adding one would change what `putObst` puts on the
     * wire — so the trace is recorded here by the caller instead.
     */
    fun put(ticket: ObsTicket, body: String, onOutcome: ((Outcome) -> Unit)? = null): Outcome {
        val request = Request.Builder()
            .url(ticket.signedUrl)
            .apply { ticket.headers.forEach { (name, value) -> header(name, value) } }
            .put(body.toByteArray(Charsets.UTF_8).toRequestBody(CONTENT_TYPE.toMediaType()))
            .build()
        val client = bareClient()
        val outcome = try {
            client.newCall(request).execute().use { response -> response.toOutcome() }
        } catch (error: Exception) {
            Outcome(status = 0, body = "", failure = error.message ?: error.javaClass.simpleName)
        }
        runCatching { onOutcome?.invoke(outcome) }
        return outcome
    }

    /**
     * The client `putObst` builds per call. Exposed so a test can assert the two flags that the
     * signed URL depends on: redirects must not be followed (the `Location` would drop the
     * signature) and the cache must be off.
     */
    fun bareClient(cache: okhttp3.Cache? = null): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(true)
        .cache(cache)
        .build()

    private fun Response.toOutcome(): Outcome {
        val text = runCatching { body?.string().orEmpty() }.getOrDefault("")
        return Outcome(
            status = code,
            body = text,
            location = header("Location"),
        )
    }
}

/**
 * Reads `api/obs/temporary/url`'s `data`, which has two shapes in the dex: the Java side is typed
 * `BasicBean<String>` while the Dart side decodes `ObsSignedPut {signedUrl,
 * actualSignedRequestHeaders}` — and the OBS upload needs the object shape with the headers, or the
 * signature is missing from the request. The plain-string shape is a bare URL with nothing to sign,
 * so it is accepted only when it has no query: anything else would be a PUT OBS rejects.
 */
object ObsTicketCodec {
    data class Parsed(val ticket: ObsTicket?, val note: String)

    fun parse(raw: String): Parsed {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Parsed(null, "obs ticket 为空")

        val asObject = runCatching { JsonParser.parseString(trimmed) }.getOrNull()
        if (asObject != null && asObject.isJsonObject) {
            val obj = asObject.asJsonObject
            val url = obj.get("signedUrl")?.takeIf { it.isJsonPrimitive }?.asString
                ?: obj.get("url")?.takeIf { it.isJsonPrimitive }?.asString
            val headers = obj.get("actualSignedRequestHeaders")
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.entrySet()
                ?.associate { (name, value) -> name to value.asString }
                .orEmpty()
            return when {
                url.isNullOrBlank() -> Parsed(null, "obs ticket 缺少 signedUrl")
                headers.isEmpty() -> Parsed(null, "obs ticket 缺少 actualSignedRequestHeaders")
                else -> Parsed(ObsTicket(url, headers), "obj")
            }
        }

        val url = runCatching { asObject?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()
            ?: trimmed
        val hasQuery = url.substringAfter('?', missingDelimiterValue = "").isNotEmpty()
        return if (url.startsWith("http") && !hasQuery) {
            Parsed(ObsTicket(url, emptyMap()), "string")
        } else {
            Parsed(null, "obs ticket 是字符串但不像可直接 PUT 的地址：${url.take(60)}")
        }
    }
}
