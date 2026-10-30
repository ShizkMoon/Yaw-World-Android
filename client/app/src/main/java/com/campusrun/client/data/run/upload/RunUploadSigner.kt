package com.campusrun.client.data.run.upload

import com.campusrun.client.data.api.RequestSigner
import java.util.TreeMap

/**
 * The two signatures of `api/v70260/runnings/save/record`.
 *
 * Evidence: `core/o00O00O.java` and `core/HttpUtil.java:204-234` in the business dex. Both digests
 * cover the same map — the 31 non-null fields of `UploadSignEntity` — and differ only in how the
 * keys are ordered and whether salt5 is appended:
 *
 * | field | builder | order | salt |
 * | --- | --- | --- | --- |
 * | `originalSign` | `signRunRecord` → `OooO0Oo(map)` | natural `String` sort | none |
 * | `signature` | `signRunRecord` → `OooO0oO(map)` | `compareToIgnoreCase` | salt5, verbatim |
 *
 * Before hashing, `o00O00O.OooOO0` drops keys whose value is actually `null` and the key named
 * `signature` (case-insensitive). Values are already strings when they reach this object because
 * `UploadSignEntity.OooO00o()` stringifies every field with `String.valueOf` — including the boxed
 * `Integer goalId`, whose "null" spelling is part of the digest.
 */
object RunUploadSigner {
    const val SALT5: String = RequestSigner.NATIVE_SALT

    /** `originalSign`: natural key order, `k=v&…`, no salt, MD5 hex lowercase. */
    fun originalSign(fields: Map<String, String?>): String =
        RequestSigner.md5(join(fields, COMPARATOR_NATURAL) + "")

    /** `signature`: `compareToIgnoreCase` key order, `k=v&…`, salt5 appended verbatim. */
    fun signature(fields: Map<String, String?>, salt: String = SALT5): String =
        RequestSigner.md5(join(fields, COMPARATOR_IGNORE_CASE) + salt)

    private val COMPARATOR_NATURAL: Comparator<String> = naturalOrder()

    private val COMPARATOR_IGNORE_CASE: Comparator<String> = compareBy(String.CASE_INSENSITIVE_ORDER) { it }

    /**
     * `o00O00O.OooO00o` / `OooO0O0`: filter, sort, then join. `TreeMap` is used with the target
     * comparator so the order is explicit and stable; `null` values never enter it.
     */
    private fun join(fields: Map<String, String?>, comparator: Comparator<String>): String {
        val sorted = TreeMap<String, String>(comparator)
        fields.forEach { (key, value) ->
            if (value != null && !key.equals("signature", ignoreCase = true)) {
                sorted[key] = value
            }
        }
        return sorted.entries.joinToString(separator = "&") { (key, value) -> "$key=$value" }
    }
}
