package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.api.NativeSession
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
 * The school mod for one campus: cache scheduling on top of core's own mod face.
 *
 * The network half lives in core ([NativeSession.schoolModManifest] 检查 manifest、
 * [NativeSession.schoolModDownload] 下载并自动读取、[NativeSession.schoolModParse] 读取缓存文本);
 * this class only decides **which** of those runs: a usable cached copy is read (parse) without
 * touching the network, a ref the runner switched to is downloaded, and a school the manifest
 * does not know is reported as the configuration gap it is. The cache is one file per mod hash
 * (`<hash7>.json`), next to the road overlay's cache.
 *
 * The lookup key is the first seven hex characters of the SHA-256 of the school string **as the
 * server spells it** — core computes it (`schoolMod*` answers carry `hash`), so no second copy
 * of the rule exists here. That key is deliberately different from [SchoolKey.digestOf] (the
 * folded digest the road overlay's cache uses): see the mods repository README.
 */
interface SchoolModRepository {
    /**
     * The mod text for [school], or a failure whose message is safe to display.
     *
     * A cached copy is returned without touching the network; [force] re-downloads (at the
     * newest ref). [atRef] pins an explicit ref (the runner's switch); the chosen ref rides the
     * answer through [SchoolModPick.ref].
     */
    suspend fun load(school: String, force: Boolean = false, atRef: String? = null): Result<SchoolModPick>
}

/** The mod text plus the ref it was loaded at — what the 我的 page's mod row displays. */
data class SchoolModPick(
    val text: String,
    val ref: String,
)

/** A school the mods manifest has no entry for: a configuration gap, not a network failure. */
class SchoolModNotPublishedException(val hash: String) :
    IllegalStateException("本校暂无可用 mod（模组）")

class RemoteSchoolModRepository(
    private val cacheDirectory: File,
) : SchoolModRepository {

    override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> =
        withContext(Dispatchers.IO) {
            if (school.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("个人信息里没有学校，拿不到 mod 文件"),
                )
            }
            // An explicit ref is a download, always: the runner asked for that version, and a
            // cached copy of another ref would answer with the wrong document.
            if (atRef == null && !force) {
                cachedPick(school)?.let { return@withContext Result.success(it) }
            }
            try {
                Result.success(download(school, atRef))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A download that failed but a cached copy exists: the cached mod is still the
                // truth this phone has, and the page keeps working with it. An explicit ref is
                // the exception: the runner asked for that version, so answering with another
                // one would silently ignore the switch — the failure is reported instead.
                val cached = if (atRef == null) cachedPick(school) else null
                if (cached != null) {
                    DiagnosticsLog.w(TAG, "download failed (${error.message}); using the cached mod")
                    return@withContext Result.success(cached)
                }
                Result.failure(error)
            }
        }

    /** The cached copy, parsed to prove it is still a mod, with the ref it was fetched at. */
    private suspend fun cachedPick(school: String): SchoolModPick? {
        val hash = hashOf(school) ?: return null
        val file = cacheDirectory.resolve(hash)
        val text = file.takeIf(File::isFile)?.let { f -> runCatching { f.readText() }.getOrNull() }
            ?: return null
        if (!text.contains("\"policy\"") || !text.contains("\"roads\"")) {
            file.delete()
            return null
        }
        var ref = refFile(school, hash)?.takeIf(File::isFile)
            ?.let { f -> runCatching { f.readText() }.getOrNull() }
            .orEmpty()
        if (ref.isBlank()) {
            // A copy from before the ref sidecar existed: the mod is good, only its version is
            // unknown. One manifest check fills the sidecar (latest ref wins) without
            // re-downloading the file; a failed check keeps the mod with a blank ref.
            ref = runCatching { latestRef(school, hash) }.getOrNull().orEmpty()
            if (ref.isNotBlank()) {
                refFile(school, hash)?.writeText(ref)
                DiagnosticsLog.i(TAG, "ref sidecar backfilled: $ref")
            }
        }
        DiagnosticsLog.i(TAG, "mod for $hash read from cache (ref ${ref.ifBlank { "?" }})")
        return SchoolModPick(text, ref)
    }

    /** The newest ref one school's manifest entry carries, through core's 检查 manifest. */
    private fun latestRef(school: String, hash: String): String {
        val answer = coreAnswer(
            NativeSession.schoolModManifest(coreRequest { addProperty("school", school) }),
        )
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean != true) {
            throw IllegalStateException(answer.textAt("failure").ifBlank { "清单检查失败" })
        }
        val answerHash = answer.textAt("hash")
        if (answerHash.isNotBlank() && answerHash != hash) {
            // The school string hashed differently than the cached file's name: the cache is not
            // this school's copy (the hash rule changed underneath it).
            throw IllegalStateException("mod 缓存的 hash 与清单不符")
        }
        val refs = answer.getAsJsonArray("refs")?.mapNotNull { element ->
            element.takeIf { it.isJsonPrimitive }?.asString
        }.orEmpty()
        return refs.lastOrNull().orEmpty()
    }

    /**
     * One download through core (which reads for you — the answer carries the parsed `doc` and
     * it is used to prove the text is a mod before it is cached), at [atRef] or the newest ref.
     */
    private fun download(school: String, atRef: String?): SchoolModPick {
        val request = coreRequest {
            addProperty("school", school)
            if (atRef != null) addProperty("ref", atRef)
        }
        val answer = coreAnswer(NativeSession.schoolModDownload(request))
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean != true) {
            val notPublished = answer.get("notPublished")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            if (notPublished) {
                throw SchoolModNotPublishedException(answer.textAt("hash"))
            }
            val detail = answer.textAt("failure")
            throw IllegalStateException(if (detail.isBlank()) "mod 下载失败" else "mod 下载失败（$detail）")
        }
        val text = answer.textAt("text")
        val ref = answer.textAt("ref")
        val hash = answer.textAt("hash")
        if (text.isBlank() || hash.isBlank()) {
            throw IllegalStateException("mod 下载返回不完整")
        }
        cacheDirectory.mkdirs()
        cacheDirectory.resolve(hash).writeText(text)
        refFile(school, hash)?.writeText(ref)
        DiagnosticsLog.i(TAG, "mod for $hash downloaded at ref $ref (${text.length} chars)")
        return SchoolModPick(text, ref)
    }

    /**
     * The mod hash, asked of core via the manifest-less path: `schoolModParse` of a blank text
     * would not give it, so the hash comes from a download answer — but the cache lookup needs
     * it **before** any download. The client therefore computes the seven-char prefix itself:
     * the rule (SHA-256 of the raw school string) is one line and pinned by core's own test,
     * while every network answer re-derives it and the two must agree for the cache hit to work.
     */
    private fun hashOf(school: String): String? =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(school.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(HASH_CHARS)
            .takeIf { it.isNotBlank() }

    /** The one-line file remembering which ref the cached copy was fetched at. */
    private fun refFile(school: String, hash: String): File? =
        cacheDirectory.resolve("$hash.ref").takeIf { hash.isNotBlank() }

    companion object {
        const val TAG = "SchoolMod"

        /** The mods repository's hash length: the first seven hex characters. */
        const val HASH_CHARS = 7
    }
}
