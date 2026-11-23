package com.campusrun.client.data.location

import kotlin.math.roundToInt

/** Where a built basemap lives between launches. One file per campus, not one for the account. */
interface CampusBasemapCache {
    fun read(key: String): String?
    fun write(key: String, json: String)
    fun delete(key: String)
    fun keys(): List<String>

    companion object {
        /**
         * Bumped whenever [CampusBasemapBuilder] changes what it extracts or how it layers it.
         * A blob written by an older builder is ignored and rebuilt — that is what recovers the
         * campuses pinned as "empty" by the version that cached zero-road replies.
         */
        const val SCHEMA_VERSION = 2

        /** Cache is disposable (it is regenerated from OSM); bound it so it cannot grow forever. */
        const val MAX_CAMPUSES = 8
        const val MAX_BYTES = 400 * 1024

        /** How long a "this campus really has no roads in OSM" answer is believed. */
        const val EMPTY_RETRY_MILLIS = 7L * 24 * 60 * 60 * 1000
    }
}

class FileCampusBasemapCache(private val directory: java.io.File) : CampusBasemapCache {

    override fun read(key: String): String? = runCatching {
        fileFor(key)?.takeIf { it.isFile && it.length() <= CampusBasemapCache.MAX_BYTES }?.readText()
    }.getOrNull()

    override fun write(key: String, json: String) {
        runCatching {
            val dir = directory.apply { mkdirs() }
            fileFor(key)?.writeText(json)
            // Oldest-first eviction: a cache miss costs one Overpass request, disk has no bound.
            dir.listFiles()?.filter { it.isFile && it.extension == "json" }
                ?.sortedBy { it.lastModified() }
                ?.dropLast(CampusBasemapCache.MAX_CAMPUSES)
                ?.forEach { it.delete() }
        }
    }

    override fun delete(key: String) {
        runCatching { fileFor(key)?.delete() }
    }

    override fun keys(): List<String> =
        runCatching {
            directory.listFiles()?.filter { it.isFile && it.extension == "json" }
                ?.map { it.nameWithoutExtension }
                .orEmpty()
        }.getOrDefault(emptyList())

    /** File name is the frame rounded to 3 decimals: ~100 m, fine to share a cache entry. */
    private fun fileFor(key: String): java.io.File? {
        val safe = key.filter { it.isLetterOrDigit() || it == '-' }.takeIf { it.length in 6..40 }
            ?: return null
        return java.io.File(directory, "$safe.json")
    }

    companion object {
        fun keyFor(frame: CampusRoads.Frame): String {
            fun r(value: Double) = (value * 1000).roundToInt()
            return "campus_${r(frame.south)}-${r(frame.west)}-${r(frame.north)}-${r(frame.east)}"
        }
    }
}
