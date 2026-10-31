package com.campusrun.client.data.location

import android.content.Context
import com.google.gson.JsonElement
import com.google.gson.JsonParser

/**
 * Campus roads for the base map, bundled from OpenStreetMap.
 *
 * The client draws its own map (no AMap/Baidu SDK), so the only "basemap" it can offer is vector
 * geometry shipped with the app. `assets/campus-roads.json` is a one-time extract of
 * `highway=*` ways around the campus, already converted to **GCJ-02** — the datum of the fence,
 * the checkpoints and the device fix — so no transform runs at draw time.
 *
 * Besides roads the extract carries campus **areas** — buildings, water and grounds — the open
 * **streams** and the `amenity=university` **campus outline**, so the map reads as a campus rather
 * than a set of lines. Areas are drawn underneath the run layers and labelled where OSM gives a
 * name (dormitory numbers, canteens, the clinic).
 *
 * Source: © OpenStreetMap contributors, ODbL-1.0. The file is small (~20 KB) and static; refresh
 * it with `tools/osm/campus-roads.py --fence <getGeoFenceForRun reply>` for whichever campus the
 * account runs on, no network at runtime.
 *
 * A missing or malformed asset is not fatal: the map simply draws without roads, exactly as it did
 * before they were bundled.
 */
class CampusRoads(
    val roads: List<Road>,
    /**
     * Polygons drawn under the roads, each tagged with one of:
     * `building`, `water`, `green` (vegetation), `ground` (pitch, parking, sand), `campus`.
     */
    val areas: List<Area> = emptyList(),
    /**
     * The campus itself, as the server's fence (GCJ-02). Roads are drawn only within it: the
     * bundled extract carries a margin, and drawing the margin turns the map into a district view
     * that makes the campus — where the run happens — small and unreadable.
     */
    val frame: Frame? = null,
    /** Open water lines (`waterway=stream|drain`); not areas, drawn thinner than a footpath. */
    val streams: List<Road> = emptyList(),
    /** The `amenity=university` polygon from OSM — the campus outline, not the run area. */
    val campus: Area? = null,
    /** The campus name as OSM (or the fence) spells it; empty when neither had one. */
    val name: String = "",
    /**
     * Areas the run is not allowed in — `access=no|private`, military land, construction sites,
     * cemeteries, prisons. Drawn hatched over everything else: a runner needs to see "not here"
     * before they are inside it, and these are the only polygons OSM states as off-limits.
     */
    val restricted: List<Area> = emptyList(),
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
        /**
         * Whether this way is foot traffic only.
         *
         * The first version knew `footway/path/steps` — three of the seven values a Chinese campus
         * actually uses. Campus OSM is mostly `pedestrian` plazas and squares, `service` access
         * lanes, `track` field paths, `living_street` and `cycleway`, all of which were being drawn
         * at the full road width, which is what made the map read as "streets with no campus".
         *
         * `pedestrian` is `false` on purpose: an OSM pedestrian zone is a paved square / campus
         * spine road, wider than a footpath, and it is the layer the campus reads best on.
         */
        val isFoot: Boolean
            get() = kind in setOf("footway", "path", "steps", "track", "cycleway", "living_street")

        /** Narrow service lanes (`service`), drawn thinner than a footpath. */
        val isService: Boolean get() = kind == "service"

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

    /**
     * A polygon the map fills. [kind] is `building`, `water` or `ground`; [name] is the OSM label
     * and may be empty (most water and grounds are).
     */
    data class Area(
        val kind: String,
        val name: String,
        /** Closed ring in GCJ-02; first and last point are the same. */
        val points: List<GeoPoint>,
        /**
         * Inner rings (a lake with an island, a building with a courtyard). Drawn as holes with
         * an even-odd fill, so the island is ground again instead of painted water.
         */
        val holes: List<List<GeoPoint>> = emptyList(),
    ) {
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

    val isEmpty: Boolean get() =
        roads.isEmpty() && areas.isEmpty() && streams.isEmpty() && restricted.isEmpty()

    /** Green enough to read as vegetation: parks, woods, grass, scrub. */
    val greenAreas: List<Area> get() = areas.filter { it.kind == "green" }

    /** Named areas, e.g. the campus polygon's own name. Not drawn on the map (see `CampusMap`). */
    val namedAreas: List<Area> get() = areas.filter { it.name.isNotBlank() && it.points.size >= 4 }

    val allPoints: List<GeoPoint> get() = roads.flatMap { it.points }

    /**
     * Whether this basemap is the one for [other] — the frame the server is currently serving.
     *
     * The asset is generated per campus (`tools/osm/campus-roads.py --fence …`). An account at a
     * different school would otherwise draw this school's dormitories under its own fence, which
     * reads as a positioning bug instead of missing data.
     *
     * The test used to demand a quarter of the smaller box in overlap, which is not a property of
     * *identity*: the server's fence and the OSM `amenity=university` outline are different
     * polygons of the same place, and the campus proper frequently sits well inside the university
     * grounds. Either box containing the other's centre is the same campus; a school on the other
     * side of the city is still excluded, because neither centre is inside the other.
     */
    fun belongsTo(other: Frame): Boolean {
        val mine = frame ?: return false
        if (sameCampus(mine, other)) return true
        val south = maxOf(mine.south, other.south)
        val north = minOf(mine.north, other.north)
        val west = maxOf(mine.west, other.west)
        val east = minOf(mine.east, other.east)
        if (north <= south || east <= west) return false
        val overlap = (north - south) * (east - west)
        val smaller = minOf(
            (mine.north - mine.south) * (mine.east - mine.west),
            (other.north - other.south) * (other.east - other.west),
        )
        return smaller > 0 && overlap / smaller >= 0.25
    }

    /**
     * This basemap if it is the one for [fence], otherwise an empty one.
     *
     * The map is still always drawable: without a basemap it shows the run area and the points,
     * exactly as it did before any roads were bundled. Drawing another school's geometry is the
     * one outcome to avoid.
     *
     * "Near enough" is decided by [belongsTo], which asks whether the two boxes are the same
     * campus rather than how much they overlap: the server moves a fence by a few metres between
     * requests, and a strict overlap rule made the whole basemap vanish on the second render.
     */
    fun forFence(fence: Frame?): CampusRoads =
        if (fence == null || belongsTo(fence)) this else CampusRoads(emptyList())

    /**
     * [CampusRoads.Road.bounds] precomputed at parse time, index-aligned with [roads].
     *
     * `CampusMap` re-fits its projection whenever the device fix moves, and asking "is this road on
     * screen" by walking 300 vertices per frame would allocate on every animation tick.
     */
    val roadBounds: List<DoubleArray> by lazy { roads.map { it.bounds() } }

    val areaBounds: List<DoubleArray> by lazy { areas.map { it.bounds() } }

    companion object {
        const val ASSET = "campus-roads.json"

        /** Parsed once per process: the asset never changes while the app is installed. */
        @Volatile
        private var cached: CampusRoads? = null

        fun load(context: Context): CampusRoads = cached ?: synchronized(this) {
            cached ?: parse(readAsset(context)).also { cached = it }
        }

        /**
         * Two boxes are the same campus when either contains the other's centre, or when their
         * centres are within [SAME_CAMPUS_METERS].
         *
         * Identity, not similarity: a fence that moved by a street and a university outline that
         * encloses the run area are the same place. Two campuses in one city never satisfy it.
         */
        fun sameCampus(a: Frame, b: Frame): Boolean {
            fun centre(frame: Frame) = GeoPoint(
                latitude = (frame.south + frame.north) / 2,
                longitude = (frame.west + frame.east) / 2,
                system = CoordinateSystem.GCJ02,
            )
            fun contains(frame: Frame, point: GeoPoint): Boolean =
                point.latitude in frame.south..frame.north && point.longitude in frame.west..frame.east

            val centreA = centre(a)
            val centreB = centre(b)
            return contains(a, centreB) || contains(b, centreA) ||
                GeoMath.distanceMeters(centreA, centreB) <= SAME_CAMPUS_METERS
        }

        /** Centres closer than this are one campus even when neither box contains the other. */
        const val SAME_CAMPUS_METERS = 1_000.0

        private fun readAsset(context: Context): String? = runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()

        /** Exposed for the unit test, which feeds the asset text straight in. */
        fun parse(text: String?): CampusRoads {
            if (text.isNullOrBlank()) return CampusRoads(emptyList())
            return runCatching {
                val root = JsonParser.parseString(text).asJsonObject
                fun points(array: com.google.gson.JsonArray, minimum: Int): List<GeoPoint>? =
                    array.mapNotNull { pair ->
                        val coords = pair.asJsonArray
                        val lat = coords[0].asDouble
                        val lon = coords[1].asDouble
                        if (!GeoMath.isPlausible(lat, lon)) null
                        else GeoPoint(lat, lon, CoordinateSystem.GCJ02)
                    }.takeIf { it.size >= minimum }

                // A shape is `{"p":[[lat,lon],…],"h":[…]}`; a hole (or a loose ring) is the bare
                // `[[lat,lon],…]` inside it. Reading holes with the object form threw, and parse's
                // `runCatching` turned that into an empty basemap — every layer gone, silently.
                fun line(element: JsonElement, minimum: Int): List<GeoPoint>? =
                    if (element.isJsonArray) points(element.asJsonArray, minimum)
                    else points(element.asJsonObject.getAsJsonArray("p") ?: return null, minimum)

                val roads = root.getAsJsonArray("roads")?.mapNotNull { element ->
                    val points = line(element, 2) ?: return@mapNotNull null
                    val obj = element.asJsonObject
                    Road(obj.get("k")?.asString.orEmpty(), obj.get("n")?.asString.orEmpty(), points)
                }.orEmpty()
                val streams = root.getAsJsonArray("streams")?.mapNotNull { element ->
                    val points = line(element, 2) ?: return@mapNotNull null
                    val obj = element.asJsonObject
                    Road(obj.get("k")?.asString.orEmpty(), obj.get("n")?.asString.orEmpty(), points)
                }.orEmpty()
                fun areaOf(element: JsonElement): Area? {
                    val ring = line(element, 4) ?: return null
                    val obj = element.asJsonObject
                    val holes = obj.getAsJsonArray("h")?.mapNotNull { hole -> line(hole, 4) }.orEmpty()
                    return Area(
                        kind = obj.get("k")?.asString.orEmpty(),
                        name = obj.get("n")?.asString.orEmpty(),
                        points = ring,
                        holes = holes,
                    )
                }
                val areas = root.getAsJsonArray("areas")?.mapNotNull(::areaOf).orEmpty()
                val restricted = root.getAsJsonArray("restricted")?.mapNotNull(::areaOf).orEmpty()
                // `"campus": null` is written for a school with no `amenity=university` polygon.
                // `getAsJsonObject` on that null throws, and the catch below would blank every
                // layer of a map that was otherwise complete.
                val campus = root.get("campus")?.takeIf { it.isJsonObject }?.asJsonObject?.let { obj ->
                    val ring = line(obj, 3) ?: return@let null
                    Area("campus", obj.get("n")?.asString.orEmpty(), ring)
                }
                val frame = root.getAsJsonArray("frame")?.let { box ->
                    if (box.size() != 4) null
                    else Frame(
                        south = box[0].asDouble,
                        west = box[1].asDouble,
                        north = box[2].asDouble,
                        east = box[3].asDouble,
                    )
                }
                CampusRoads(
                    roads = roads,
                    areas = areas,
                    frame = frame,
                    streams = streams,
                    campus = campus,
                    name = root.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                    restricted = restricted,
                )
            }.getOrDefault(CampusRoads(emptyList()))
        }
    }
}
