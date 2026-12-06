package gh.shizkmoon.yawworld.data.campus

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Storage for [CampusDocument]s. One file per school digest. */
interface CampusStore {
    /** The document for [digest], or null when none is stored (or it does not parse). */
    suspend fun read(digest: String): CampusDocument?

    /** Stores [document], replacing the file of the same digest. */
    suspend fun write(document: CampusDocument)
}

/**
 * `files/campus/<digest>.json` → one campus's standing configuration.
 *
 * The file is the [CampusDocument.toJson] text: the mod shape plus the `yaw` ledger. The cache
 * mechanics (bounds, eviction, digest-only keys) live in [KeyedFileCache], core's `FileCache`
 * face; an entry that no longer parses is deleted rather than kept.
 */
class FileCampusStore(
    directory: File,
    /** Documents are tens of kilobytes; anything near this bound is not ours. */
    maxBytes: Int = MAX_BYTES,
) : CampusStore {
    private val files = KeyedFileCache(
        directory = directory,
        maxBytes = maxBytes,
        maxEntries = MAX_CAMPUSES,
        policy = KeyPolicy.Digest,
    )

    override suspend fun read(digest: String): CampusDocument? = withContext(Dispatchers.IO) {
        val text = files.read(digest) ?: return@withContext null
        CampusDocument.fromJson(text, digest, fallbackSchool = "") ?: run {
            // A blob that no longer parses is not a campus and not kept: the next write replaces it.
            files.delete(digest)
            null
        }
    }

    override suspend fun write(document: CampusDocument) = withContext(Dispatchers.IO) {
        files.write(document.digest, document.toJson())
        Unit
    }

    private companion object {
        const val MAX_BYTES = 512 * 1024
        const val MAX_CAMPUSES = 16
    }
}
