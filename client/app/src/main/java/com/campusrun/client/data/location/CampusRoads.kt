package com.campusrun.client.data.location

import android.content.Context
import com.google.gson.JsonParser

/**
 * Campus roads for the base map, bundled from OpenStreetMap.
 *
 * The client draws its own map (no AMap/Baidu SDK), so the only "basemap" it can offer is vector
 * geometry shipped with the app. `assets/campus-roads.json` is a one-time extract of
 * `highway=*` ways around the campus, already converted to **GCJ-02** — the datum of the fence,
 * the checkpoints and the device fix — so no transform runs at draw time.
 *
 * Source: © OpenStreetMap contributors, ODbL-1.0. The file is small (~11 KB) and static; refresh
 * it with `tools/osm/campus-roads.py` when the campus changes, no network at runtime.
 *
 * A missing or malformed asset is not fatal: the map simply draws without roads, exactly as it did
 * before they were bundled.
 */
class CampusRoads(
    val roads: List<Road>,
    /**
     * The campus itself, as the server's fence (GCJ-02). Roads are drawn only within it: the
     * bundled extract carries a margin, and drawing the margin turns the map into a district view
     * that makes the campus — where the run happens — small and unreadable.
     */
    val frame: Frame? = null,
) {
    /** Bounding box of the runnable campus, (south, west, north, east). */
    data class Frame(val south: Double, val west: Double, val north: Double, val east: Double) {
        companion object {
            fun of(points: List<GeoPoint>): Frame? {
                if (points.isEmpty()) return null
                return Frame(
                    south = points.minOf { it.latitude },
                    west = points.minOf { it.longitude },
                    north = points.maxOf { it.latitude },
                    east = points.maxOf { it.longitude },
                )
            }
        }
    }
    data class Road(
        /** OSM `highway` value (`residential`, `footway`, `path`, …). Drives the stroke width. */
        val kind: String,
        val name: String,
        val points: List<GeoPoint>,
    ) {
        val isFoot: Boolean get() = kind == "footway" || kind == "path" || kind == "steps"

        /** Bounding box as (south, west, north, east) — cheap intersects without allocating a list. */
        fun bounds(): DoubleArray {
            var s = Double.MAX_VALUE
            var w = Double.MAX_VALUE
            var n = -Double.MAX_VALUE
            var e = -Double.MAX_VALUE
            points.forEach { p ->
                if (p.latitude < s) s = p.latitude
                if (p.latitude > n) n = p.latitude
                if (p.longitude < w) w = p.longitude
                if (p.longitude > e) e = p.longitude
            }
            return doubleArrayOf(s, w, n, e)
        }
    }

    val isEmpty: Boolean get() = roads.isEmpty()

    val allPoints: List<GeoPoint> get() = roads.flatMap { it.points }

    /**
     * [CampusRoads.Road.bounds] precomputed at parse time, index-aligned with [roads].
     *
     * `CampusMap` re-fits its projection whenever the device fix moves, and asking "is this road on
     * screen" by walking 300 vertices per frame would allocate on every animation tick.
     */
    val roadBounds: List<DoubleArray> by lazy { roads.map { it.bounds() } }

    companion object {
        const val ASSET = "campus-roads.json"

        /** Parsed once per process: the asset never changes while the app is installed. */
        @Volatile
        private var cached: CampusRoads? = null

        fun load(context: Context): CampusRoads = cached ?: synchronized(this) {
            cached ?: parse(readAsset(context)).also { cached = it }
        }

        private fun readAsset(context: Context): String? = runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()

        /** Exposed for the unit test, which feeds the asset text straight in. */
        fun parse(text: String?): CampusRoads {
            if (text.isNullOrBlank()) return CampusRoads(emptyList())
            return runCatching {
                val root = JsonParser.parseString(text).asJsonObject
                val roads = root.getAsJsonArray("roads").mapNotNull { element ->
                    val obj = element.asJsonObject
                    val points = obj.getAsJsonArray("p").mapNotNull { pair ->
                        val coords = pair.asJsonArray
                        val lat = coords[0].asDouble
                        val lon = coords[1].asDouble
                        if (!GeoMath.isPlausible(lat, lon)) null
                        else GeoPoint(lat, lon, CoordinateSystem.GCJ02)
                    }
                    if (points.size < 2) null
                    else Road(
                        kind = obj.get("k")?.asString.orEmpty(),
                        name = obj.get("n")?.asString.orEmpty(),
                        points = points,
                    )
                }
                CampusRoads(roads, frame = root.getAsJsonArray("frame")?.let { box ->
                    if (box.size() != 4) null
                    else Frame(
                        south = box[0].asDouble,
                        west = box[1].asDouble,
                        north = box[2].asDouble,
                        east = box[3].asDouble,
                    )
                })
            }.getOrDefault(CampusRoads(emptyList()))
        }
    }
}
