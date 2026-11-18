package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.ArrayDeque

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
 * and reuses it to encrypt the reply. We therefore keep the wrapper of each
 * encrypt call (headerSign first, then body, matching HybridSigner) and feed it
 * back to the core on decrypt so the same key can be recomputed.
 */
class RustCipher private constructor() : CampusCipher {

    /** Wrappers of the most recent encrypt calls, oldest first. */
    private val pendingWrappers = ArrayDeque<String>()

    /**
     * Encrypts and returns the {d,h,k,p,t} envelope, queueing the wrapper that
     * produced it for the matching response decrypt. Null on failure.
     */
    override fun headerSign(plain: String): String? = runCatching {
        val out = JsonParser.parseString(
            NativeCore.encryptEnvelope(plain, "0"),
        ).asJsonObject
        // wrapper and envelope are nested objects on current builds; older ones
        // hand back the wrapper as JSON text. jsonMemberText reads either shape.
        val wrapper = jsonMemberText(out, "wrapper")
        val envelope = jsonMemberText(out, "envelope")
        if (wrapper != null) {
            synchronized(pendingWrappers) {
                pendingWrappers.addLast(wrapper)
                while (pendingWrappers.size > MAX_PENDING) pendingWrappers.removeFirst()
            }
        }
        envelope?.takeIf(String::isNotEmpty)
    }.onFailure { e ->
        DiagnosticsLog.w(TAG, "headerSign failed: " + e.message)
    }.getOrNull()

    /** Body encryption — same envelope format as headerSign. */
    override fun encryptBody(plain: String): String? = headerSign(plain)

    /**
     * Decrypt a {r,s,v} response with the key derived from a queued request
     * wrapper. Tries each wrapper the process produced since the last decrypt,
     * headerSign first; surfaces the plaintext body or null (raw passthrough).
     */
    override fun decryptBody(cipherText: String): String? {
        val rsv = runCatching { JsonParser.parseString(cipherText).asJsonObject }
            .getOrNull() ?: return null
        if (!rsv.has("r")) return null
        val wrappers: List<String> = synchronized(pendingWrappers) {
            pendingWrappers.toList().also { pendingWrappers.clear() }
        }
        for (wrapper in wrappers) {
            val plain = tryDecrypt(rsv, wrapper)
            if (plain != null) return plain
        }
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
        private const val MAX_PENDING = 4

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
