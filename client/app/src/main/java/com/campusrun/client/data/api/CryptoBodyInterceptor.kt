package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonParser
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/**
 * Body encryption for endpoints outside `CommonServerManager.NORMAL_URL`.
 *
 * Mirrors CommonEncryptionInterceptor: a JSON request body is replaced with
 * `encryptStringToServer(json)`, and any `{r,s,v}` response is decrypted — falling back to the
 * raw text when decryption yields nothing, which is how the official client behaves for plain
 * responses.
 *
 * The wrapper a response needs is the one its own request produced, so it travels on the request
 * (`RequestSeal`, written by [SecureHeadersInterceptor] and here) instead of a process-wide queue.
 * The queue version broke as soon as two requests were in flight: the first response to come back
 * took every wrapper and cleared the list, and the other request's reply could not be opened.
 * That is the 2026-11-19 "无法识别的内容" on the run page — `runModePolicy` raced the teacher-binding
 * read that the same screen starts.
 */
class CryptoBodyInterceptor(
    private val cipher: CampusCipher?,
    private val overrides: DebugOverrides? = null,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val flags = overrides?.current().orEmpty()
        val encryptBody = flags["encryptBody"] != "false"
        val decryptResponse = flags["decryptResponse"] != "false"
        var request = chain.request()
        val body = request.body
        val mediaType = body?.contentType()
        val seal = request.tag(RequestSeal::class.java) ?: RequestSeal()

        if (encryptBody && cipher != null && body != null && isJson(mediaType)) {
            val plain = Buffer().also { body.writeTo(it) }.readUtf8()
            val sealed = cipher.encryptBody(plain)
            if (sealed != null) {
                request = request.newBuilder()
                    .method(request.method, sealed.envelope.toRequestBody(mediaType))
                    .tag(RequestSeal::class.java, seal.copy(bodyWrapper = sealed.wrapper))
                    .build()
                DiagnosticsLog.i(
                    TAG,
                    "request body encrypted ${request.url.encodedPath} " +
                        "(${plain.length} -> ${sealed.envelope.length})",
                )
            } else {
                DiagnosticsLog.w(TAG, "body encryption unavailable, sending plain text")
            }
        }

        val response = chain.proceed(request)
        if (cipher == null || !decryptResponse) return response

        val original = response.body ?: return response
        val raw = response.peekBody(MAX_BODY).string()
        if (raw.isEmpty()) return response
        val sentSeal = response.request.tag(RequestSeal::class.java)
        val wrappers = sentSeal?.wrappers().orEmpty()
        val plain = cipher.decryptBody(raw, wrappers)
        if (plain == null) {
            // Only a real {r,s,v} envelope that stayed closed is a fault worth a line; a plain
            // JSON answer (and the endpoints that are not encrypted at all) pass through quietly.
            if (isEnvelope(raw)) {
                DiagnosticsLog.w(
                    TAG,
                    "response left encrypted ${response.request.url.encodedPath} " +
                        "wrappers=${wrappers.size} head=${raw.take(120)}",
                )
            }
            return response
        }
        DiagnosticsLog.i(
            TAG,
            "response body decrypted ${response.request.url.encodedPath} " +
                "(${raw.length} -> ${plain.length})",
        )
        return response.newBuilder()
            .body(plain.toResponseBody(original.contentType()))
            .build()
    }

    private fun isJson(type: MediaType?): Boolean =
        type != null && type.type.equals("application", true) && type.subtype.contains("json", true)

    /** The `{r,s,v}` shape [CampusCipher.decryptBody] refuses to touch. */
    private fun isEnvelope(raw: String): Boolean = runCatching {
        JsonParser.parseString(raw).asJsonObject.has("r")
    }.getOrDefault(false)

    private companion object {
        const val TAG = "CryptoBody"
        const val MAX_BODY = 4L * 1024 * 1024
    }
}
