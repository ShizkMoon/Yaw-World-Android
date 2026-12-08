package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.SportsWorldApi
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
