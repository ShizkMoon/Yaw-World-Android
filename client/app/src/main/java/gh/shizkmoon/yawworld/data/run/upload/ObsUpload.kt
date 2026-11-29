package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException

/**
 * The raw OBS side of an upload: the presigned `PUT` and the server's sentence when it rejects it.
 *
 * `ObsClient$putObst$2` is exact about the request: `followRedirects(false)`,
 * `retryOnConnectionFailure(true)`, `cache(null)`, every `actualSignedRequestHeaders` entry sent
 * with its own value — replacing a header the signing computed, not appending to it — the body as
 * `text/plain`, and success judged solely by `isSuccessful()`. Core's `campus_obs_put` is that
 * request: `put_bytes` never follows a redirect, and the headers are the ticket's, verbatim.
 *
 * Everything else is judged the way `obs/error` does it: the signed URL carries the HMAC in its
 * query, so a 4xx must not be retried with a different body, and the response text is the only
 * explanation the runner will ever get. [Outcome] keeps the answer for that reason.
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
    suspend fun put(
        api: SportsWorldApi,
        ticket: ObsTicket,
        body: String,
        onOutcome: ((Outcome) -> Unit)? = null,
    ): Outcome {
        val outcome = try {
            val reply = api.obsPut(ticket.signedUrl, ticket.headers, body)
            Outcome(
                status = reply.status,
                body = reply.body,
                location = reply.location,
                failure = reply.failure,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Outcome(status = 0, body = "", failure = error.message ?: error.javaClass.simpleName)
        }
        runCatching { onOutcome?.invoke(outcome) }
        return outcome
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
