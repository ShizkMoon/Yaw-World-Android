package com.campusrun.client.data.api

/** Common interface for the envelope-encryption provider. */
interface CampusCipher {
    /** Encrypt a JSON string into the {d,h,k,p,t} envelope format. */
    fun headerSign(plain: String): String?

    /** Body encryption — same envelope format. */
    fun encryptBody(plain: String): String?

    /** Decrypt a response envelope, or null if unsupported. */
    fun decryptBody(cipherText: String): String?
}
