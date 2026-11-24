package com.campusrun.client.data.location

import com.campusrun.client.data.api.NativeCore
import com.campusrun.client.data.api.coreAnswer
import com.campusrun.client.data.api.coreRequest
import com.campusrun.client.data.api.textAt
import com.google.gson.JsonObject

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
        policy = KeyPolicy.Slug,
    )

    override fun read(key: String): String? = files.read(key)

    override fun write(key: String, json: String) = files.write(key, json)

    override fun delete(key: String) = files.delete(key)

    override fun keys(): List<String> = files.keys()

    companion object {
        /**
         * The cache key for a campus frame: `campus_<south>-<west>-<north>-<east>` with each
         * coordinate rounded to three decimals (~100 m), so two runs inside the same campus share
         * one entry.
         *
         * The rounding lives in core (`core/src/data/cache.rs`, `frame_key` / `milli`), not here.
         * It has to be the *same* rounding as the `slug` key rule that decides whether the string
         * may become a file name, and `Math.round(value * 1000)` (half **up**, so `-0.0005` → `0`)
         * is not `f64::round` (half away from zero, which would give `-1`). Two implementations of
         * that would eventually disagree on a campus whose boundary sits on a half-millidegree.
         */
        fun keyFor(frame: CampusRoads.Frame): String =
            coreAnswer(
                NativeCore.frameKey(
                    coreRequest {
                        add(
                            "frame",
                            JsonObject().apply {
                                addProperty("south", frame.south)
                                addProperty("west", frame.west)
                                addProperty("north", frame.north)
                                addProperty("east", frame.east)
                            },
                        )
                    },
                ),
            ).textAt("key")
    }
}
