package gh.shizkmoon.yawworld.data.account

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Storage for [AccountProfile]s. One file per uid. */
interface AccountStore {
    /** The profile of [uid], or null when nothing is stored for it. */
    suspend fun read(uid: Int): AccountProfile?

    /** Stores [profile], replacing the same uid's file. */
    suspend fun write(profile: AccountProfile)
}

/**
 * `files/account/<uid>.json` → one account's profile facts.
 *
 * Deliberately one file per uid rather than one SharedPreferences blob: accounts switch on one
 * device, and a per-uid file makes the previous account's cache untouched by the switch. Sign-out
 * keeps the file (2026-12-06 用户口径：登出不删，下次登录同号命中缓存); only a write replaces it.
 */
class FileAccountStore(context: Context) : AccountStore {
    private val directory = java.io.File(context.applicationContext.filesDir, "account")

    override suspend fun read(uid: Int): AccountProfile? = withContext(Dispatchers.IO) {
        val file = fileFor(uid)
        val text = file.takeIf { it.isFile }?.let { f -> runCatching { f.readText() }.getOrNull() }
        AccountCodec.decode(text) ?: run {
            // A blob that no longer parses is not a profile and not kept.
            if (text != null) runCatching { file.delete() }
            null
        }
    }

    override suspend fun write(profile: AccountProfile) = withContext(Dispatchers.IO) {
        runCatching {
            directory.mkdirs()
            fileFor(profile.uid).writeText(AccountCodec.encode(profile))
        }
        Unit
    }

    private fun fileFor(uid: Int): java.io.File = java.io.File(directory, "$uid.json")
}
