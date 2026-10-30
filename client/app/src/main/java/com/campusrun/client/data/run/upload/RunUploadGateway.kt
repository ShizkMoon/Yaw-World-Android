package com.campusrun.client.data.run.upload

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

    /** `POST api/obs/temporary/url`; `null` when the server refused to hand out a ticket. */
    suspend fun fetchPutTicket(objectKey: String): ObsTicket?

    /** The raw `PUT` to the signed OBS URL. `true` only for a 2xx. */
    suspend fun put(ticket: ObsTicket, body: String): Boolean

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
    data class Refused(val message: String) : UploadResult
    data class Failed(val reason: String) : UploadResult
}
