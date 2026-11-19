package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Reads one member of the JNI encrypt result as JSON text. The bridge emits
 * `wrapper` and `envelope` as nested objects, but a build that stringifies the
 * wrapper again hands it back as a JSON string, so both shapes are accepted:
 * an object yields its own text, a string is unquoted.
 */
internal fun jsonMemberText(parent: JsonObject, name: String): String? {
    val member = parent.get(name) ?: return null
    if (member.isJsonNull) return null
    return when {
        member.isJsonObject -> member.asJsonObject.toString()
        member.isJsonPrimitive -> member.asString.takeIf(String::isNotEmpty)
        else -> null
    }
}

/**
 * Pure-Rust cipher for the official {d,h,k,p,t} request and {r,s,v} response
 * envelopes. No official .so, no licence APK — the RSA public key, AES, the
 * wrapper format, and the response-key derivation are all reimplemented in
 * campusrun-core.
 *
 * The response key is not carried in the envelope: the server derives an
 * AES-128 key from the four keyData strings of the request's encrypt wrapper
 * and reuses it to encrypt the reply. So every encrypt call hands its wrapper
 * back to [SealedEnvelope] and the caller stores it on the request
 * ([RequestSeal]); the decrypt side receives it again with the response.
 */
class RustCipher private constructor() : CampusCipher {

    override fun headerSign(plain: String): SealedEnvelope? = seal(plain)

    /** Body encryption — same envelope format as headerSign. */
    override fun encryptBody(plain: String): SealedEnvelope? = seal(plain)

    private fun seal(plain: String): SealedEnvelope? = runCatching {
        val out = JsonParser.parseString(
            NativeCore.encryptEnvelope(plain, "0"),
        ).asJsonObject
        // wrapper and envelope are nested objects on current builds; older ones
        // hand back the wrapper as JSON text. jsonMemberText reads either shape.
        val envelope = jsonMemberText(out, "envelope")?.takeIf(String::isNotEmpty)
        if (envelope == null) return@runCatching null
        SealedEnvelope(envelope = envelope, wrapper = jsonMemberText(out, "wrapper"))
    }.onFailure { e ->
        DiagnosticsLog.w(TAG, "headerSign failed: " + e.message)
    }.getOrNull()

    /**
     * Decrypt a {r,s,v} response with the key derived from one of the request's wrappers.
     * The headerSign wrapper is the one the server uses; the body wrapper is tried second
     * because an endpoint that signs nothing still has to be openable. Null means "hand the
     * raw text through", which is what the official client does for plain responses.
     */
    override fun decryptBody(cipherText: String, wrappers: List<String>): String? {
        val rsv = runCatching { JsonParser.parseString(cipherText).asJsonObject }
            .getOrNull() ?: return null
        if (!rsv.has("r")) return null
        if (wrappers.isEmpty()) {
            DiagnosticsLog.w(TAG, "no request wrapper for this response: " + cipherText.take(120))
            return null
        }
        wrappers.forEachIndexed { index, wrapper ->
            val plain = tryDecrypt(rsv, wrapper)
            if (plain != null) {
                DiagnosticsLog.i(TAG, "decrypted with wrapper #$index of ${wrappers.size}")
                return plain
            }
        }
        DiagnosticsLog.w(
            TAG,
            "no wrapper opened the response (tried ${wrappers.size}): " + cipherText.take(120),
        )
        return null
    }

    private fun tryDecrypt(rsv: JsonObject, wrapperJson: String): String? = runCatching {
        val wrapper = JsonParser.parseString(wrapperJson).asJsonObject
        val request = JsonObject().apply {
            add("response", rsv)
            add("wrapper", wrapper)
        }
        val out = JsonParser.parseString(
            NativeCore.decryptEnvelopeWithKey(request.toString()),
        ).asJsonObject
        out.get("plaintext")
            ?.takeIf { it.isJsonPrimitive && !it.isJsonNull }
            ?.asString
            ?.takeIf(String::isNotEmpty)
    }.onFailure { e ->
        DiagnosticsLog.w(TAG, "decryptBody failed: " + e.message)
    }.getOrNull()

    companion object {
        private const val TAG = "RustCipher"

        @Volatile
        private var cached: RustCipher? = null

        fun get(): RustCipher = cached ?: synchronized(this) {
            cached ?: RustCipher().also { new -> cached = new }
        }

        /** Test hook: reset the singleton. */
        internal fun reset() {
            cached = null
        }
    }
}
