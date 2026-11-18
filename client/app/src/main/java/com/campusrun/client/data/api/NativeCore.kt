package com.campusrun.client.data.api

/** JNI bridge to the Rust campusrun-core library. */
object NativeCore {
    init {
        System.loadLibrary("campusrun_core")
    }

    /** Encrypt body -> {d,h,k,p,t} envelope JSON. */
    external fun encryptEnvelope(body: String, channel: String): String

    /**
     * Decrypt a server {r,s,v} envelope. `envelopeJson` is the raw response
     * body; returns the decrypted plaintext, or a JSON object describing the
     * failure when the algorithm is not yet configured.
     */
    external fun decryptEnvelope(envelopeJson: String): String

    /** MD5 hex digest. */
    external fun md5Hex(input: String): String

    /** SHA-256 hex digest. */
    external fun sha256Hex(input: String): String

    /** Core library version. */
    external fun version(): String
}
