package com.campusrun.client.data.api

/**
 * One encrypt call: the {d,h,k,p,t} envelope that goes on the wire, and the wrapper
 * (`keyDataOne`..`keyDataFour`) the core built while sealing it.
 *
 * The wrapper has to travel with the request, not with the process: the server derives the
 * response key from the wrapper of the request it answers, so a reply can only be opened with
 * the wrapper of its own request.
 */
data class SealedEnvelope(
    val envelope: String,
    /** Null when the provider does not expose one (the NetEase SDK decrypts symmetrically). */
    val wrapper: String? = null,
)

/**
 * The wrappers of one HTTP exchange, attached to the OkHttp request by the two interceptors and
 * read back from `response.request`.
 *
 * This replaced a process-wide FIFO of wrappers. That queue was cleared by whichever response
 * arrived first, so a second request in flight lost its wrapper and its {r,s,v} reply reached
 * [ApiEnvelopes.read] as ciphertext ("needsDecryption"). See [CryptoBodyInterceptor].
 */
data class RequestSeal(
    /** Wrapper of the `headerSign` envelope — the one the response key is derived from. */
    val headerWrapper: String? = null,
    /** Wrapper of the encrypted body envelope, tried second. */
    val bodyWrapper: String? = null,
) {
    /** Candidates in the order the core should try them, most likely first. */
    fun wrappers(): List<String> = listOfNotNull(headerWrapper, bodyWrapper)
}

/** Common interface for the envelope-encryption provider. */
interface CampusCipher {
    /** Encrypt a JSON string into the {d,h,k,p,t} envelope format, keeping its wrapper. */
    fun headerSign(plain: String): SealedEnvelope?

    /** Body encryption — same envelope format, same wrapper bookkeeping. */
    fun encryptBody(plain: String): SealedEnvelope?

    /**
     * Decrypt a response envelope with the wrappers [wrappers] of the request it answers.
     * Returns null when none of them opens it (raw passthrough) or the payload is not an envelope.
     */
    fun decryptBody(cipherText: String, wrappers: List<String>): String?
}
