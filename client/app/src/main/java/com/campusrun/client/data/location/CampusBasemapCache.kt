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

class FileCampusBasemapCache(directory: java.io.File) : CampusBasemapCache {

    private val files = KeyedFileCache(
        directory = directory,
        maxBytes = CampusBasemapCache.MAX_BYTES,
        maxEntries = CampusBasemapCache.MAX_CAMPUSES,
        // `campus_30250-120113-30263-120129`: the frame rounded to 3 decimals (~100 m), which is
        // fine to share a cache entry. Anything else is not a key this cache ever produced.
        fileNameFor = { key ->
            key.filter { it.isLetterOrDigit() || it == '-' }.takeIf { it.length in 6..40 }
        },
    )

    override fun read(key: String): String? = files.read(key)

    override fun write(key: String, json: String) = files.write(key, json)

    override fun delete(key: String) = files.delete(key)

    override fun keys(): List<String> = files.keys()

    companion object {
        fun keyFor(frame: CampusRoads.Frame): String {
            fun r(value: Double) = (value * 1000).roundToInt()
            return "campus_${r(frame.south)}-${r(frame.west)}-${r(frame.north)}-${r(frame.east)}"
        }
    }
}
