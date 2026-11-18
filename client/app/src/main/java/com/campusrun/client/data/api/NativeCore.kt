package com.campusrun.client.data.api

/** JNI bridge to the Rust campusrun-core library. */
object NativeCore {
    init {
        System.loadLibrary("campusrun_core")
    }

    /**
     * Encrypt body -> `{"wrapper":..,"envelope":..}` JSON. The wrapper holds the
     * keyData strings the server reuses to key its {r,s,v} response; keep it and
     * pass it back to [decryptEnvelopeWithKey].
     */
    external fun encryptEnvelope(body: String, channel: String): String

    /**
     * Decrypt a {r,s,v} response using the request wrapper's keyData. `requestJson`
     * is `{"response":<rsv envelope>,"wrapper":<encrypt wrapper>}`; returns
     * `{"ok":..,"plaintext":..}` — plaintext is the response body when ok.
     */
    external fun decryptEnvelopeWithKey(requestJson: String): String

    /** MD5 hex digest. */
    external fun md5Hex(input: String): String

    /** SHA-256 hex digest. */
    external fun sha256Hex(input: String): String

    /** Core library version. */
    external fun version(): String
}
