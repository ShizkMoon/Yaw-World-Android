package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog

/**
 * Drop-in replacement for [NeteaseCipher] that uses the Rust campusrun-core
 * library instead of the official NetEase SDK. No licence APK needed —
 * the RSA public key and crypto are fully implemented in Rust.
 */
class RustCipher private constructor() : CampusCipher {

    /** Returns the {d,h,k,p,t} envelope JSON, or null on failure. */
    override fun headerSign(plain: String): String? = runCatching {
        NativeCore.encryptEnvelope(plain, "0").ifEmpty { null }
    }.onFailure { e ->
        DiagnosticsLog.w(TAG, "headerSign failed: " + e.message)
    }.getOrNull()

    /** Body encryption — same envelope format as headerSign. */
    override fun encryptBody(plain: String): String? = headerSign(plain)

    /** Response decrypt — not yet implemented (RSA private key server-side). */
    override fun decryptBody(cipherText: String): String? = null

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