package gh.shizkmoon.yawworld.data.run.upload

/**
 * One run's journey to the server, in the shape the app itself uses.
 *
 * Each method is one HTTP exchange the official client performs, so the orchestration in
 * [RunUploadRepository] can be tested without a network and the production wiring lives in
 * [HttpRunUploadGateway]. Keeping the seam this narrow also means the upload order is readable as
 * data: `time → ticket → put → save(→ resign)`.
 */
interface RunUploadGateway {
    /** `GET api/v3/getserver/gmttime`; `null` when the call itself failed, which the app tolerates. */
    suspend fun serverTimeMillis(): Long?

    /**
     * The session document core's submission chain signs with (`CoreGateway.sessionDocumentFor`).
     * The chain is the one remaining wire consumer of the session beyond the gateway's own calls.
     */
    fun sessionDocumentFor(): String

    /**
     * `POST api/obs/temporary/url`.
     *
     * A refused or failed ticket is not a bare `null` any more: the 2026-10-31 field run ended on
     * "获取上传凭证失败" with no way to tell a 500 from a 403 from a dropped connection, and the
     * three need different responses. Implementations record the reason under
     * [UploadTrace.STEP_TICKET] and return `null`; the repository reads it back.
     */
    suspend fun fetchPutTicket(objectKey: String): ObsTicket?

    /**
     * The raw `PUT` to the signed OBS URL. `true` for a 2xx plus [UploadTrace.STEP_PUT] holding the
     * status/body when it was not (a 403 is the server's sentence, not a transport failure).
     *
     * [onOutcome] sees the same [ObsUpload.Outcome] once, before this call returns, for a 2xx, a
     * non-2xx and a transport failure alike. It exists because the OBS client is deliberately bare
     * (`ObsClient$putObst$2`): a second, observable client would not be the request the official
     * app sends, so the trace line is written from the outcome instead of from an interceptor.
     */
    suspend fun put(ticket: ObsTicket, body: String, onOutcome: ((ObsUpload.Outcome) -> Unit)? = null): Boolean

    /** `POST api/v70260/runnings/save/record`. */
    suspend fun saveRecord(bodyJson: String): SaveResult

    /** `POST api/runnings/upload/originalSign` with `{uuid, originalSign}`. */
    suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean
}

/** A presigned OBS upload: the URL plus the headers the signature was computed over. */
data class ObsTicket(val signedUrl: String, val headers: Map<String, String>)

/**
 * Outcome of `save/record`.
 *
 * `AlreadyRecorded` is the app's reading of error `10304`: the row is on the server, so the client
 * treats it as a success rather than showing an error. `SignatureRejected` is the only server
 * sentence the client acts on (`BaseRunPImpl.onError` compares the message verbatim).
 */
sealed interface SaveResult {
    data object Accepted : SaveResult
    data object AlreadyRecorded : SaveResult
    data object SignatureRejected : SaveResult {
        const val MESSAGE = "验证签名失败"
    }
    data class Refused(val code: Int, val message: String) : SaveResult
    data class Failed(val reason: String) : SaveResult
}

/** What the UI needs to say about a finished run. */
sealed interface UploadResult {
    data class Uploaded(val duplicate: Boolean = false) : UploadResult

    /**
     * The server answered, and said no.
     *
     * [subject] names *what* refused the packet — `save/record error=-10000`, `验证签名失败`,
     * `时间校准` — because [message] alone is often the server's generic sentence and cannot say
     * which step produced it. It rides into the diagnostics export with the attempt line.
     *
     * [retryable] is only true when the server's own sentence asks for another attempt later
     * (`…请稍后继续上传`, and the `-10000` envelope in general). A business refusal that will not
     * change — "当前时间段不允许跑步", a clock gate, a signature the server already rejected — is
     * terminal, because resending it would repeat the identical request. The 2026-11-01 field run
     * parked `-10000 成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传` as `REFUSED` and never
     * retried it, which is the opposite of what the sentence asked for.
     */
    data class Refused(
        val message: String,
        val subject: String? = null,
        val retryable: Boolean = false,
    ) : UploadResult

    data class Failed(val reason: String) : UploadResult

    /**
     * No request was made, because the official client would not make one for this run.
     *
     * `OutdoorRunViewModel.finishRun` abandons a run of ≤30 s or <100 m before building any packet,
     * so sending it can only earn the server's catch-all. Terminal, and not the server's doing.
     */
    data object NotSent : UploadResult
}
