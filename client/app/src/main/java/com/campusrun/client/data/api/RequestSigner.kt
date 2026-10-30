package com.campusrun.client.data.api

import java.security.MessageDigest

/**
 * Evidence: core/o00O00O.OooO0o0 / OooO0oo in the business dex.
 *
 * Values are filtered for nulls, sorted by key, joined as key=value&..., then the salt is
 * appended verbatim and the whole string is hashed with MD5 (lowercase hex).
 *
 * The official main REST path uses the native salt from SportJniUtils.getSecretKey(5)
 * (docs/15-native-salt-and-headersign.md). The resource salt in
 * res/values/strings.xml:md5_sign_salt only covers lite/verify requests and native fallbacks.
 */
object RequestSigner {
    const val NATIVE_SALT = "2slhe02lsfiwowlcixisla_sls-_slaor"
    const val FALLBACK_SALT = "&wh2016_swcampus"

    /** Login-gated REST calls use the native salt unless a debug override says otherwise. */
    const val DEFAULT_SALT = NATIVE_SALT

    /** Origin the run endpoints sign against (`Utils.OooO0Oo` builds the URL from this host). */
    const val RUN_ORIGIN = "https://run.gxapp.iydsj.com"

    /**
     * Resolves `tokenSalt` from overrides.json. `native` and `fallback` are aliases; anything
     * else is treated as a literal salt so an experiment can test an exact string.
     */
    fun resolveSalt(override: String?): String {
        val value = override?.trim().orEmpty()
        return when (value.lowercase()) {
            "", "native", "default" -> NATIVE_SALT
            "fallback", "legacy", "wh2016" -> FALLBACK_SALT
            else -> value
        }
    }

    fun tokenSign(
        uid: Int,
        token: String,
        timeStamp: String,
        salt: String = DEFAULT_SALT,
    ): String = md5(preSign(uid, token, timeStamp, salt))

    fun preSign(
        uid: Int,
        token: String,
        timeStamp: String,
        salt: String = DEFAULT_SALT,
    ): String {
        val values = sortedMapOf(
            "timeStamp" to timeStamp,
            "token" to token,
            "uid" to uid.toString(),
        )
        return values.entries.joinToString(separator = "&") { (key, value) -> "$key=$value" } + salt
    }

    /**
     * Per-request body signature for the run domain (docs/25 §3, `core/Utils.OooO0Oo`):
     *
     * ```
     * base = ("https://run.gxapp.iydsj.com" + path).replace("https", "http")
     * sign = MD5_hex_lower(base + salt5)
     * ```
     *
     * Only the path string participates, so the value is computable offline; it does not need a
     * live run session. [path] may be given with or without the leading slash.
     */
    fun pathSign(path: String, salt: String = DEFAULT_SALT): String {
        require(path.isNotBlank()) { "path must not be blank" }
        val withSlash = if (path.startsWith("/")) path else "/$path"
        val base = (RUN_ORIGIN + withSlash).replace("https", "http")
        return md5(base + salt)
    }

    fun md5(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
