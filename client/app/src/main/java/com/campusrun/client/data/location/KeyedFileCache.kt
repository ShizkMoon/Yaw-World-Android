package com.campusrun.client.data.location

import java.io.File

/**
 * One file per key, bounded by both size and count, evicting oldest-first.
 *
 * The basemap cache and the school-road cache are the same thing wearing two names: a key that is
 * a coordinate box or a SHA-256 digest, a value that is a JSON document, and no reason to keep a
 * stale one. Each had its own copy of "validate the key, build the path, read, write, evict" —
 * three chances to get the path validation wrong, and one of them (the basemap) had already
 * skipped it.
 *
 * [RunZoneCache] is deliberately **not** this: its entries live inside one account's file and it is
 * read as a whole list rather than looked up by key, so folding it in would mean bending both.
 *
 * Everything here is `runCatching`: a cache is disposable, so a full disk or a half-written file
 * must degrade to "ask again", never to an exception on the main thread.
 */
internal class KeyedFileCache(
    private val directory: File,
    /** Largest value that could be ours; a bigger file is somebody else's or corrupt. */
    private val maxBytes: Int,
    /** How many keys to keep. A miss costs one request, disk has no bound. */
    private val maxEntries: Int,
    /**
     * Turns a key into a file name, or `null` when the key must never become a path.
     *
     * Each cache decides what a legal key is — a digest is hex, a frame is rounded coordinates —
     * and this is the single place that decision is applied, so no cache can forget it.
     */
    private val fileNameFor: (String) -> String?,
) {

    fun read(key: String): String? = runCatching {
        // `2..` rather than `0..`: an empty or single-byte file is a truncated write, not a
        // document, and handing it back only makes the caller parse nothing.
        fileFor(key)?.takeIf { it.isFile && it.length() in 2..maxBytes }?.readText()
    }.getOrNull()

    fun write(key: String, json: String) {
        runCatching {
            directory.mkdirs()
            fileFor(key)?.writeText(json)
            evictOldest()
        }
    }

    fun delete(key: String) {
        runCatching { fileFor(key)?.delete() }
    }

    /** The keys currently on disk, for the bound tests. Unreadable directory → empty. */
    fun keys(): List<String> = runCatching {
        directory.listFiles()
            ?.filter { it.isFile && it.extension == "json" }
            ?.map { it.nameWithoutExtension }
            .orEmpty()
    }.getOrDefault(emptyList())

    /**
     * Oldest-first, down to [maxEntries].
     *
     * `lastModified` has one-second resolution on some filesystems, so a burst of writes can tie;
     * ties are broken by name to keep eviction deterministic instead of "whichever the OS listed".
     */
    private fun evictOldest() {
        val files = directory.listFiles()?.filter { it.isFile && it.extension == "json" } ?: return
        if (files.size <= maxEntries) return
        files.sortedWith(compareBy({ it.lastModified() }, { it.name }))
            .dropLast(maxEntries)
            .forEach { it.delete() }
    }

    private fun fileFor(key: String): File? = fileNameFor(key)?.let { File(directory, "$it.json") }
}
