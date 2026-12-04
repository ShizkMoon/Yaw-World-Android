package gh.shizkmoon.yawworld.data.geocode

import gh.shizkmoon.yawworld.data.runarea.RunZoneCache

import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import com.google.gson.JsonObject
import java.io.File
import java.util.Base64

/** 谁才能把一个键变成文件名。与 core 的 `data::cache::KeyPolicy` 一一对应，标签就是契约。 */
internal enum class KeyPolicy(val label: String) {
    /**
     * Letters, digits and `-`, 6 to 40 characters. The basemap's `campus_30250-120113-…` and the
     * geocode key `geo-22479-113417` both live here; core drops the `_` on the way to disk. A key
     * this rule rejects is a miss and a refused write, never a path.
     */
    Slug("slug"),

    /** Exactly 64 lowercase hex characters: the school-name digest. */
    Digest("digest"),
}

/**
 * One file per key, bounded by both size and count, evicting oldest-first.
 *
 * The basemap cache and the school-road cache are the same thing wearing two names: a key that is
 * a coordinate box or a SHA-256 digest, a value that is a JSON document, and no reason to keep a
 * stale one. Each had its own copy of "validate the key, build the path, read, write, evict" —
 * three chances to get the path validation wrong, and one of them (the basemap) had already
 * skipped it.
 *
 * The implementation is now core's (`yaw-world-protocol/src/data/cache.rs`, `FileCache`), with the on-disk
 * layout unchanged: an entry written by the Kotlin cache is still read after the swap, and the
 * `2..=maxBytes` / oldest-first rules live in one place. What is left here is the request
 * (root, key rule, both bounds) and folding core's answer back into the old signatures — a
 * `read` that answers null is still a miss, and a failed write is still silent, because a cache is
 * disposable and a full disk must degrade to "ask again" rather than to an exception.
 *
 * [RunZoneCache] is deliberately **not** this: its entries live inside one account's file and it is
 * read as a whole list rather than looked up by key, so folding it in would mean bending both.
 */
internal class KeyedFileCache(
    private val directory: File,
    /** Largest value that could be ours; a bigger file is somebody else's or corrupt. */
    private val maxBytes: Int,
    /** How many keys to keep. A miss costs one request, disk has no bound. */
    private val maxEntries: Int,
    /** Which strings may become a file name; see [KeyPolicy]. */
    private val policy: KeyPolicy,
) {

    fun read(key: String): String? {
        val answer = coreAnswer(NativeCore.cacheRead(document { addProperty("key", key) }))
        if (answer.textAt("state") != "fresh") return null
        answer.get("text")?.takeIf { it.isJsonPrimitive }?.let { return it.asString }
        // A value that is not valid UTF-8 comes back base64-encoded; nothing this app stores is.
        val encoded = answer.get("dataBase64")?.takeIf { it.isJsonPrimitive }?.asString
            ?: return null
        return String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    }

    fun write(key: String, json: String) {
        NativeCore.cacheWrite(
            document {
                addProperty("key", key)
                addProperty("text", json)
            },
        )
    }

    fun delete(key: String) {
        NativeCore.cacheDelete(document { addProperty("key", key) })
    }

    /** The keys currently on disk, for the bound tests. Unreadable directory → empty. */
    fun keys(): List<String> =
        coreAnswer(NativeCore.cacheKeys(document {}))
            .get("keys")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { value -> value.isJsonPrimitive }?.asString }
            .orEmpty()

    /** The document every cache call carries: the same four bounds, plus whatever the call adds. */
    private fun document(build: JsonObject.() -> Unit): String =
        coreRequest {
            addProperty("root", directory.absolutePath)
            addProperty("policy", policy.label)
            addProperty("maxBytes", maxBytes)
            addProperty("maxEntries", maxEntries)
            build()
        }
}
