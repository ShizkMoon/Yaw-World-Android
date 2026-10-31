package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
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
 * `encryptStringToServer(json)`, and any response is run through
 * `decryptStringFromServer` — falling back to the raw text when decryption yields nothing,
 * which is how the official client behaves for plain responses.
 */
class CryptoBodyInterceptor(
    private val cipher: NeteaseCipher?,
    private val overrides: DebugOverrides? = null,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val flags = overrides?.current().orEmpty()
        val encryptBody = flags["encryptBody"] != "false"
        val decryptResponse = flags["decryptResponse"] != "false"
        var request = chain.request()
        val body = request.body
        val mediaType = body?.contentType()

        if (encryptBody && cipher != null && body != null && isJson(mediaType)) {
            val plain = Buffer().also { body.writeTo(it) }.readUtf8()
            val encrypted = cipher.encryptBody(plain)
            if (encrypted != null) {
                request = request.newBuilder()
                    .method(request.method, encrypted.toRequestBody(mediaType))
                    .build()
                DiagnosticsLog.i(TAG, "request body encrypted (${plain.length} -> ${encrypted.length})")
            } else {
                DiagnosticsLog.w(TAG, "body encryption unavailable, sending plain text")
            }
        }

        val response = chain.proceed(request)
        if (cipher == null || !decryptResponse) return response

        val original = response.body ?: return response
        val raw = response.peekBody(MAX_BODY).string()
        if (raw.isEmpty()) return response
        val plain = cipher.decryptBody(raw) ?: return response
        DiagnosticsLog.i(TAG, "response body decrypted (${raw.length} -> ${plain.length})")
        return response.newBuilder()
            .body(plain.toResponseBody(original.contentType()))
            .build()
    }

    private fun isJson(type: MediaType?): Boolean =
        type != null && type.type.equals("application", true) && type.subtype.contains("json", true)

    private companion object {
        const val TAG = "CryptoBody"
        const val MAX_BODY = 4L * 1024 * 1024
    }
}
