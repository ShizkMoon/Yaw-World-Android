package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The school mod for one campus, fetched once and kept on disk.
 *
 * The mod is the record generator's data source: roads, fence and per-gender scoring rules in one
 * JSON document, published by `yaw-world-school-modules` over jsDelivr. The lookup key is the first
 * seven hex characters of the SHA-256 of the school string **as the server spells it** — no
 * normalization, unlike [SchoolKey.digestOf] for the road overlay (the mod's file name is defined
 * over the raw string, and the two keys must not be confused: see the mods repository README).
 *
 * The manifest maps each hash to the refs its file changed in; the **last** ref serves the default
 * version. The document is fetched through core's third-party HTTP layer (`sourceGeojson`), which
 * carries the Accept header, the User-Agent and the same 45-second budget the road overlay uses.
 */
interface SchoolModRepository {
    /**
     * The mod JSON text for [school] (the `campusName` the session carries), or a failure whose
     * message is safe to display. A cached copy is returned without touching the network; [force]
     * re-fetches.
     */
    suspend fun load(school: String, force: Boolean = false): Result<String>
}

/** A school the mods manifest has no entry for: a configuration gap, not a network failure. */
class SchoolModNotPublishedException(val hash: String) :
    IllegalStateException("这所学校还没有发布 mod 文件")

class RemoteSchoolModRepository(
    private val cacheDirectory: File,
    /** Where the manifest lives; the ref is `main` because the manifest is meant to move. */
    private val manifestUrl: String = REMOTE_MANIFEST_URL,
) : SchoolModRepository {

    /** The manifest, once fetched. Null until first needed; a failed fetch retries next lookup. */
    @Volatile
    private var manifest: Map<String, List<String>>? = null

    override suspend fun load(school: String, force: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            if (school.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("个人信息里没有学校，拿不到 mod 文件"),
                )
            }
            val hash = modHash(school)
            if (!force) {
                cacheDirectory.readText(hash)?.let { text ->
                    // The cached blob is trusted only if it still parses as a mod: the shape is
                    // pinned by the mods repository README, and `simRun` would refuse a stale one
                    // anyway — better to say so here, where the page can re-fetch.
                    if (text.contains("\"rules\"") && text.contains("\"roads\"")) {
                        DiagnosticsLog.i(TAG, "mod for $hash read from cache")
                        return@withContext Result.success(text)
                    }
                    cacheDirectory.delete(hash)
                }
            }
            try {
                val refs = manifestOf()[hash]
                    ?: return@withContext Result.failure(SchoolModNotPublishedException(hash))
                val ref = refs.lastOrNull()?.takeIf(String::isNotBlank)
                    ?: return@withContext Result.failure(SchoolModNotPublishedException(hash))
                val url = "https://cdn.jsdelivr.net/gh/demoliisher/yaw-world-school-modules@$ref/collected/$hash.json"
                val text = fetch(url)
                cacheDirectory.writeText(hash, text)
                DiagnosticsLog.i(TAG, "mod for $hash fetched at ref $ref (${text.length} chars)")
                Result.success(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }

    /** The manifest, fetched on demand and retried on every lookup while absent. */
    private suspend fun manifestOf(): Map<String, List<String>> {
        manifest?.let { return it }
        val text = fetch(manifestUrl)
        val obj = runCatching { com.google.gson.JsonParser.parseString(text) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw IllegalStateException("mod 清单不是 JSON 对象")
        val parsed = obj.entrySet().associate { (hash, refs) ->
            hash to (refs.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { element ->
                element.takeIf { it.isJsonPrimitive }?.asString
            } ?: emptyList())
        }.filterKeys(String::isNotBlank)
        if (parsed.isEmpty()) {
            throw IllegalStateException("mod 清单解析为空，当作发布损坏不采纳")
        }
        manifest = parsed
        DiagnosticsLog.i(TAG, "mod manifest: ${parsed.size} school(s)")
        return parsed
    }

    /** One text fetch through core's third-party HTTP layer. */
    private fun fetch(url: String): String {
        val answer = coreAnswer(
            NativeCore.sourceGeojson(coreRequest { addProperty("url", url) }),
        )
        if (answer.get("ok")?.asBoolean != true) {
            val detail = answer.textAt("failure")
            throw IllegalStateException(if (detail.isEmpty()) "mod 下载失败" else "mod 下载失败（$detail）")
        }
        return answer.textAt("geojson")
    }

    /**
     * The mod's file hash: SHA-256 (lowercase hex) of the school string **verbatim** — no
     * normalization — cut to seven characters. The mods repository pins the file name over the
     * raw session spelling (its README's rule), unlike [SchoolKey.digestOf] for the road overlay,
     * which folds. Computed here directly rather than through core: core's entry is the folding
     * digest, and passing the raw string through it would return the wrong key.
     */
    private fun modHash(school: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(school.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(HASH_CHARS)

    private fun File.readText(hash: String): String? =
        resolve(hash).takeIf(File::isFile)?.let { file ->
            runCatching { file.readText() }.getOrNull()
        }

    private fun File.writeText(hash: String, text: String) {
        resolve(hash).writeText(text)
    }

    private fun File.delete(hash: String) {
        resolve(hash).delete()
    }

    companion object {
        const val TAG = "SchoolMod"

        const val REMOTE_MANIFEST_URL =
            "https://cdn.jsdelivr.net/gh/demoliisher/yaw-world-school-modules@main/manifest.json"

        /** The mods repository's hash length: the first seven hex characters. */
        const val HASH_CHARS = 7
    }
}
