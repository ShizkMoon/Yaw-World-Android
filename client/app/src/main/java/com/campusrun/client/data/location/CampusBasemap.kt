package com.campusrun.client.data.location

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.roundToInt
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Builds a campus basemap for **whatever campus the account is actually at**.
 *
 * The bundled `assets/campus-roads.json` is one school's extract (广东药科大学中山校区). This class
 * is the other half: after login the run chain hands over the server's own fence
 * (`getGeoFenceForRun`), the fence's bounding box is the frame, and OpenStreetMap is asked for the
 * geometry inside it — roads, buildings, water, grounds, streams and the campus outline. Everything
 * is converted to GCJ-02 before it is handed to the map, exactly like the offline generator
 * (`tools/osm/campus-roads.py`), and cached so it is built once per campus and read from disk after.
 *
 * Why not an AMap/Baidu basemap like the official app: those SDKs authenticate a tile request with
 * a key bound to *their* package name and signing certificate, so another client cannot reuse them.
 * OSM needs no key, and the conversion is the same work either way.
 *
 * A non-Chinese campus is refused rather than half-supported: the fence is in GCJ-02, which equals
 * WGS-84 outside China, but this client has no evidence of what the server sends there, and OSM data
 * for a foreign campus has no reason to be re-projected.
 */
interface CampusBasemapRepository {
    /**
     * A basemap covering [frame] (GCJ-02), built from OSM the first time and cached after.
     *
     * Never returns another campus's geometry, and never returns a *partial* one: a reply that
     * parsed into zero roads is not cached and is reported as a failure, so the next launch tries
     * again instead of rendering an empty campus forever.
     */
    suspend fun forFrame(frame: CampusRoads.Frame): Result<CampusRoads>

    /**
     * Forgets the cached answer for [frame], so the next [forFrame] asks OSM again.
     *
     * Backs the 「重新下载底图」 action: a campus built while Overpass was rate-limiting deserves a
     * retry that does not wait for the cache to age out.
     */
    fun invalidate(frame: CampusRoads.Frame)
}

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

/**
 * OSM Overpass + the same filtering/transform rules as `tools/osm/campus-roads.py`.
 *
 * The query is the one the Python generator issues (roads, polygons, open water lines), and
 * [CampusBasemapBuilder] applies the identical datum transform and the same "what is worth drawing"
 * rules, so a campus built here and a campus built by the script produce the same shape of JSON.
 * That equality is the test seam: `CampusBasemapBuilderTest` rebuilds this project's bundled asset
 * from the saved OSM response and compares the two.
 */
class RemoteCampusBasemapRepository(
    private val cache: CampusBasemapCache,
    private val client: OkHttpClient = sharedClient,
    private val endpoints: List<String> = ENDPOINTS,
    private val marginMeters: Double = MARGIN_METERS,
    /** Wall clock, injected so the "empty answer expires after a week" rule is testable. */
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : CampusBasemapRepository {

    // Request, parse and disk write all leave the main thread: `viewModelScope` runs on Main by
    // default, and a blocking OkHttp call there throws NetworkOnMainThreadException before the
    // request is even made.
    override suspend fun forFrame(frame: CampusRoads.Frame): Result<CampusRoads> =
        withContext(Dispatchers.IO) { build(frame) }

    override fun invalidate(frame: CampusRoads.Frame) {
        cache.delete(FileCampusBasemapCache.keyFor(frame))
    }

    private fun build(frame: CampusRoads.Frame): Result<CampusRoads> {
        val key = FileCampusBasemapCache.keyFor(frame)
        cache.read(key)?.let { text ->
            val cached = CampusRoads.parse(text)
            val staleEmpty = cached.isEmpty && fetchedAtMillis(text)?.let {
                nowMillis() - it >= CampusBasemapCache.EMPTY_RETRY_MILLIS
            } ?: true
            val usable = schemaVersionOf(text) == CampusBasemapCache.SCHEMA_VERSION &&
                cached.frame != null && cached.belongsTo(frame) && !staleEmpty
            if (!usable) {
                // A builder change, a different datum, a broken run, or an "empty campus" old
                // enough to re-ask. Either way the blob is not drawn and not kept.
                DiagnosticsLog.i(
                    "CampusBasemap",
                    "ignoring cache for $key (${cached.roads.size} roads, ${cached.areas.size} areas)",
                )
                cache.delete(key)
                return@let
            }
            return Result.success(cached)
        }
        if (!isInChina(frame)) {
            return Result.failure(
                IllegalStateException("这个校区在中国境外，自绘底图没有可用的坐标转换，先不画底图"),
            )
        }
        val query = CampusBasemapBuilder.overpassQuery(frame, marginMeters)
        var lastError: Exception? = null
        var sawEmpty = false
        for (endpoint in endpoints) {
            val response = runCatching { fetch(endpoint, query) }
            val body = response.getOrElse {
                lastError = it as? Exception ?: IllegalStateException(it)
                continue
            }
            val built = runCatching { CampusBasemapBuilder.build(body, frame) }
            built.onSuccess { roads ->
                if (!isDrawable(roads)) {
                    // A reply with no roads is almost never "this campus has none": it is Overpass
                    // answering `element: []` under load, or a campus outside China the query box
                    // missed. Caching it pinned the campus to a blank basemap forever — the exact
                    // "second render has only a green patch left" report. Remember the attempt as
                    // an *empty* answer (a week's grace) but keep trying the other mirror.
                    sawEmpty = true
                    lastError = IllegalStateException(
                        "OSM 返回了 ${roads.areas.size} 个区域但没有道路",
                    )
                    DiagnosticsLog.w(
                        "CampusBasemap",
                        "unusable reply from $endpoint for $key: ${roads.roads.size} roads, " +
                            "${roads.areas.size} areas",
                    )
                    return@onSuccess
                }
                runCatching {
                    cache.write(key, CampusBasemapBuilder.toJson(roads, nowMillis()))
                }
                DiagnosticsLog.i(
                    "CampusBasemap",
                    "built $key: ${roads.roads.size} roads, ${roads.areas.size} areas, " +
                        "${roads.streams.size} streams, campus=${roads.campus?.points?.size ?: 0}",
                )
                return Result.success(roads)
            }
            built.exceptionOrNull()?.let { lastError = it as? Exception }
        }
        if (sawEmpty) {
            // Last resort: remember that this campus answered empty, so the next launch within a
            // week does not repeat the request, but the answer expires and is retried after that.
            runCatching {
                cache.write(key, CampusBasemapBuilder.toJson(CampusRoads(emptyList(), frame = frame), nowMillis()))
            }
        }
        DiagnosticsLog.w("CampusBasemap", "basemap failed for $key: ${lastError?.message}")
        return Result.failure(
            lastError ?: IllegalStateException("拿不到这个校区的底图"),
        )
    }

    /**
     * A basemap worth drawing *and keeping*: at least one road.
     *
     * Polygons alone are not enough. Overpass under load answers with a partial reply — the
     * buildings come back and the ways do not — and caching that pinned the campus to a map with
     * buildings and no streets, which is the "底图丢了" report. A campus with genuinely no roads
     * pays for one request per week (see [CampusBasemapCache.EMPTY_RETRY_MILLIS]) instead.
     */
    private fun isDrawable(roads: CampusRoads): Boolean = roads.roads.isNotEmpty()

    private fun schemaVersionOf(text: String): Int = runCatching {
        com.google.gson.JsonParser.parseString(text).asJsonObject
            .get("schemaVersion")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
    }.getOrDefault(0)

    private fun fetchedAtMillis(text: String): Long? = runCatching {
        com.google.gson.JsonParser.parseString(text).asJsonObject
            .get("fetchedAtMillis")?.takeIf { it.isJsonPrimitive }?.asLong
    }.getOrNull()

    private fun fetch(endpoint: String, query: String): String {
        val request = Request.Builder()
            .url(endpoint)
            .header("User-Agent", USER_AGENT)
            .post(
                ("data=" + java.net.URLEncoder.encode(query, "UTF-8"))
                    .toRequestBody(FORM_MEDIA_TYPE),
            )
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("OSM 返回 HTTP ${response.code}")
            return response.body?.string().orEmpty().ifBlank {
                throw IllegalStateException("OSM 返回了空响应")
            }
        }
    }

    private fun isInChina(frame: CampusRoads.Frame): Boolean {
        val lat = (frame.south + frame.north) / 2
        val lon = (frame.west + frame.east) / 2
        return lat in 0.8..53.6 && lon in 73.5..135.1
    }

    companion object {
        /**
         * Mirrors, tried in order until one answers with roads.
         *
         * `overpass-api.de` is the canonical instance but its TLS handshake fails from mainland
         * networks (and it rate-limits hard); `kumi` and `openstreetmap.fr` keep the same query
         * working. Ordering a reachable mirror first matters more than canonicality: a failed
         * first endpoint cost a 90 s call timeout before the next was tried, and the runner saw a
         * blank map with 「timeout」 in the sheet.
         */
        val ENDPOINTS = listOf(
            "https://overpass.openstreetmap.fr/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
        )

        /** Geometry this far outside the fence still keeps its shape when clipped at the edge. */
        const val MARGIN_METERS = 250.0

        /** Overpass asks bots to identify themselves; an anonymous UA is throttled or refused. */
        const val USER_AGENT = "campus-run-client/0.2 (basemap; +https://github.com/ShizkMoon)"

        private val FORM_MEDIA_TYPE =
            "application/x-www-form-urlencoded; charset=utf-8".toMediaType()

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(90, TimeUnit.SECONDS)
                .build()
        }
    }
}

/**
 * The pure half: Overpass JSON in, [CampusRoads] out. No Android, no network — unit tested against
 * the same OSM response the Python generator used.
 */
object CampusBasemapBuilder {

    /**
     * The same feature set `tools/osm/campus-roads.py` requests.
     *
     * `amenity=university` is separate: it is the campus outline, drawn as its own layer.
     *
     * `out body geom` is load-bearing: `out tags geom` returns a relation with `members: []` and the
     * ring is lost whole. `way(r)` rides along for that same reason — it selects the member ways in
     * their own right, so a broken stitch can still be diagnosed from the reply. With `body geom`
     * the members already carry their geometry, so it adds no element today; [build] reads the
     * rings from the relation's members.
     */
    fun overpassQuery(frame: CampusRoads.Frame, marginMeters: Double = 250.0): String {
        val box = "%.7f,%.7f,%.7f,%.7f".format(frame.south, frame.west, frame.north, frame.east)
        val marginBox = expanded(frame, marginMeters)
        val around = "%.7f,%.7f,%.7f,%.7f".format(marginBox.south, marginBox.west, marginBox.north, marginBox.east)
        return """
            [out:json][timeout:120];
            (
              way["highway"]($around);
              way["building"]($around);
              rel["building"]($around);
              way["natural"]($around);
              rel["natural"]($around);
              way["water"]($around);
              rel["water"]($around);
              way["leisure"]($around);
              rel["leisure"]($around);
              way["landuse"]($around);
              rel["landuse"]($around);
              way["waterway"]($around);
              way["amenity"]($around);
              way["name"]["amenity"="university"]($box);
              rel["name"]["amenity"="university"]($box);
              way["access"~"^(no|private)$"]($around);
              rel["access"~"^(no|private)$"]($around);
              way(r);
            );
            out body geom;
        """.trimIndent()
    }

    private fun expanded(frame: CampusRoads.Frame, metres: Double): CampusRoads.Frame {
        val lat = (frame.south + frame.north) / 2
        val dLat = metres / 110_540.0
        val dLon = metres / (111_320.0 * cos(Math.toRadians(lat)))
        return CampusRoads.Frame(
            south = frame.south - dLat,
            west = frame.west - dLon,
            north = frame.north + dLat,
            east = frame.east + dLon,
        )
    }

    /** Overpass `out geom` response → basemap. Throws on a response that is not an OSM payload. */
    fun build(overpassJson: String, frame: CampusRoads.Frame): CampusRoads {
        val root = JsonParser.parseString(overpassJson).asJsonObject
        val elements = root.getAsJsonArray("elements") ?: throw IllegalArgumentException("不是 Overpass 响应")
        val roads = ArrayList<CampusRoads.Road>()
        val areas = ArrayList<CampusRoads.Area>()
        val streams = ArrayList<CampusRoads.Road>()
        val restricted = ArrayList<CampusRoads.Area>()
        var campus: CampusRoads.Area? = null

        elements.forEach { element ->
            val way = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val tags = way.getAsJsonObject("tags") ?: JsonObject()
            fun tag(key: String): String = tags.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val type = way.get("type")?.asString
            val name = tag("name")

            if (type == "relation") {
                // Relations are how OSM stores a multi-polygon: a lake with an island, a campus made
                // of several parcels. Reading only ways dropped exactly those — this campus's lake
                // is a relation, which is why water was missing from the map.
                val polygon = relationPolygon(way, frame) ?: return@forEach
                val kind = if (isRestricted(tags)) "restricted" else areaKind(tags) ?: return@forEach
                val area = CampusRoads.Area(kind, name, polygon.outer, polygon.holes)
                when (kind) {
                    "campus" -> if (area.points.size > (campus?.points?.size ?: -1)) campus = area
                    "restricted" -> restricted += area
                    else -> areas += area
                }
                return@forEach
            }
            if (type != "way") return@forEach

            val geometry = geometryOf(way) ?: return@forEach

            val highway = tag("highway")
            if (highway.isNotEmpty()) {
                clipToFrame(geometry, frame)?.forEach { run ->
                    roads += CampusRoads.Road(highway, name, run)
                }
                return@forEach
            }

            val waterway = tag("waterway")
            if (waterway == "stream" || waterway == "drain" || waterway == "ditch") {
                // Underground sections (`tunnel=culvert`, negative `layer`) are not surface water.
                if (tag("tunnel") == "culvert" || tag("layer").startsWith("-")) return@forEach
                if (geometry.size >= 2 && nearFrame(geometry, frame)) {
                    streams += CampusRoads.Road(waterway, name, geometry)
                }
                return@forEach
            }

            val kind = if (isRestricted(tags)) "restricted" else areaKind(tags)
            if (kind != null) {
                // Only closed rings are polygons; an open building way is data damage.
                val closed = geometry.size >= 4 && geometry.first() == geometry.last()
                if (!closed || !nearFrame(geometry, frame)) return@forEach
                val area = CampusRoads.Area(kind, name, geometry)
                when (kind) {
                    "campus" -> if (area.points.size > (campus?.points?.size ?: -1)) campus = area
                    "restricted" -> restricted += area
                    else -> areas += area
                }
            }
        }

        return CampusRoads(
            roads = roads,
            areas = areas,
            frame = frame,
            streams = streams,
            campus = campus,
            name = campus?.name.orEmpty(),
            restricted = restricted,
        )
    }

    /** An OSM multipolygon, already GCJ-02, its outer ring plus any inner rings (holes). */
    private data class Polygon(val outer: List<GeoPoint>, val holes: List<List<GeoPoint>>)

    /** A way element's `geometry`, transformed WGS-84 → GCJ-02; null when it carries none. */
    private fun geometryOf(way: JsonObject): List<GeoPoint>? =
        way.getAsJsonArray("geometry")?.mapNotNull { pair ->
            if (!pair.isJsonObject) return@mapNotNull null
            val obj = pair.asJsonObject
            val lat = obj.get("lat")?.asDouble ?: return@mapNotNull null
            val lon = obj.get("lon")?.asDouble ?: return@mapNotNull null
            if (!GeoMath.isPlausible(lat, lon)) null
            else CoordinateTransforms.wgs84ToGcj02(GeoPoint(lat, lon, CoordinateSystem.WGS84))
        }?.toList().orEmpty().ifEmpty { null }

    /**
     * Builds a polygon from a relation's geometry members.
     *
     * A multipolygon ring is normally **several open ways** joined end to end, in either direction
     * and in either order — accepting only already-closed members (what this used to do) loses every
     * lake, forest and campus parcel large enough to be a multipolygon. Members are stitched here;
     * the largest completed outer is the shape, and the completed inners are the holes the fill cuts
     * out with an even-odd rule, so an island in a lake or a courtyard in a building stays unpainted.
     * A gap the members cannot bridge leaves half an outline, which is not a polygon: it is dropped.
     */
    private fun relationPolygon(relation: JsonObject, frame: CampusRoads.Frame): Polygon? {
        val members = relation.getAsJsonArray("members") ?: return null
        val outers = ArrayList<List<GeoPoint>>()
        val inners = ArrayList<List<GeoPoint>>()
        members.forEach { member ->
            val obj = member.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            if (obj.get("type")?.asString != "way") return@forEach
            val points = obj.getAsJsonArray("geometry")?.mapNotNull { pair ->
                if (!pair.isJsonObject) return@mapNotNull null
                val p = pair.asJsonObject
                val lat = p.get("lat")?.asDouble ?: return@mapNotNull null
                val lon = p.get("lon")?.asDouble ?: return@mapNotNull null
                if (!GeoMath.isPlausible(lat, lon)) null
                else CoordinateTransforms.wgs84ToGcj02(GeoPoint(lat, lon, CoordinateSystem.WGS84))
            }?.toList().orEmpty()
            if (points.size < 2) return@forEach
            when (obj.get("role")?.asString.orEmpty()) {
                "inner" -> inners += points
                else -> outers += points
            }
        }
        val rings = stitchAll(outers)
        val outer = rings.maxByOrNull { it.size } ?: return null
        // No `nearFrame` test here: a reserve that surrounds the campus has every *vertex* outside
        // the frame while covering all of it. Clipping decides — an empty result means "not here".
        val clipped = clipRingToBox(outer, frame) ?: return null
        return Polygon(clipped, stitchAll(inners))
    }

    /**
     * The part of a closed [ring] inside the frame plus the fetch margin, Sutherland–Hodgman.
     *
     * A nature reserve around the campus spans 15 km and 2400 vertices; keeping it whole bloats the
     * cached map and builds a path every frame for geometry the canvas clips away. The box matches
     * `clipToFrame`, so nothing the map can show is lost.
     */
    private fun clipRingToBox(ring: List<GeoPoint>, frame: CampusRoads.Frame): List<GeoPoint>? {
        val (dLat, dLon) = clipDegrees(frame, 500.0)
        val south = frame.south - dLat
        val north = frame.north + dLat
        val west = frame.west - dLon
        val east = frame.east + dLon

        fun vertical(a: GeoPoint, b: GeoPoint, lon: Double): GeoPoint {
            val t = if (b.longitude != a.longitude) (lon - a.longitude) / (b.longitude - a.longitude) else 0.0
            return GeoPoint(a.latitude + t * (b.latitude - a.latitude), lon, CoordinateSystem.GCJ02)
        }

        fun horizontal(a: GeoPoint, b: GeoPoint, lat: Double): GeoPoint {
            val t = if (b.latitude != a.latitude) (lat - a.latitude) / (b.latitude - a.latitude) else 0.0
            return GeoPoint(lat, a.longitude + t * (b.longitude - a.longitude), CoordinateSystem.GCJ02)
        }

        var points = if (ring.first() == ring.last()) ring.dropLast(1) else ring
        val insideWest: (GeoPoint) -> Boolean = { it.longitude >= west }
        val insideEast: (GeoPoint) -> Boolean = { it.longitude <= east }
        val insideSouth: (GeoPoint) -> Boolean = { it.latitude >= south }
        val insideNorth: (GeoPoint) -> Boolean = { it.latitude <= north }
        val edges: List<Pair<(GeoPoint) -> Boolean, (GeoPoint, GeoPoint) -> GeoPoint>> = listOf(
            insideWest to { a, b -> vertical(a, b, west) },
            insideEast to { a, b -> vertical(a, b, east) },
            insideSouth to { a, b -> horizontal(a, b, south) },
            insideNorth to { a, b -> horizontal(a, b, north) },
        )
        for ((inside, intersect) in edges) {
            if (points.isEmpty()) return null
            val output = ArrayList<GeoPoint>()
            points.forEachIndexed { i, current ->
                val previous = points[(i + points.size - 1) % points.size]
                if (inside(current)) {
                    if (!inside(previous)) output += intersect(previous, current)
                    output += current
                } else if (inside(previous)) {
                    output += intersect(previous, current)
                }
            }
            points = output
        }
        if (points.size < 3) return null
        return points + points.first()
    }

    /**
     * Closed rings assembled from open [segments], greedily.
     *
     * A segment that touches neither end of the ring being grown cannot close it; the ring is
     * abandoned there and the next one starts from the following segment.
     */
    private fun stitchAll(segments: List<List<GeoPoint>>): List<List<GeoPoint>> {
        val pending = segments.mapIndexed { index, points -> index to points }.toMutableList()
        val rings = ArrayList<List<GeoPoint>>()
        while (pending.isNotEmpty()) {
            val stitched = stitchOne(pending.map { it.second }) ?: break
            rings += stitched.ring
            val used = stitched.members.toSet()
            pending.removeAll { (_, points) -> points in used }
        }
        return rings
    }

    private class Stitched(val ring: List<GeoPoint>, val members: List<List<GeoPoint>>)

    private fun stitchOne(segments: List<List<GeoPoint>>): Stitched? {
        var ring = segments.first().toMutableList()
        val used = arrayListOf(0)
        while (ring.first() != ring.last()) {
            val index = segments.indices.firstOrNull { it !in used && touches(segments[it], ring) }
                ?: return null
            val next = segments[index]
            ring = when {
                next.first() == ring.last() -> (ring + next.drop(1)).toMutableList()
                next.last() == ring.last() -> (ring + next.dropLast(1).reversed()).toMutableList()
                next.last() == ring.first() -> (next.dropLast(1) + ring).toMutableList()
                else -> (next.drop(1).reversed() + ring).toMutableList()
            }
            used += index
        }
        return if (ring.size >= 4) Stitched(ring, used.map { segments[it] }) else null
    }

    private fun touches(segment: List<GeoPoint>, ring: List<GeoPoint>): Boolean =
        segment.first() == ring.last() || segment.last() == ring.last() ||
            segment.first() == ring.first() || segment.last() == ring.first()

    /**
     * Whether OSM says this area is off-limits to the public.
     *
     * Only tags that state it explicitly count: `access=no|private`, military land, a construction
     * site, a cemetery or a prison. Guessing at a school's own rules would paint half the campus
     * red, so anything else stays a normal area.
     */
    fun isRestricted(tags: JsonObject): Boolean {
        fun value(key: String) = tags.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        if (value("access") == "no" || value("access") == "private") return true
        if (value("landuse") == "military" || value("landuse") == "construction") return true
        if (value("amenity") == "prison" || value("amenity") == "grave_yard") return true
        if (value("landuse") == "cemetery") return true
        if (value("military").isNotEmpty()) return true
        return false
    }


    /**
     * Serialise in the same shape as the bundled asset, so [CampusRoads.parse] reads both.
     *
     * [nowMillis] stamps the blob: the cache uses it to tell a fresh "OSM has no roads here" answer
     * from one old enough to ask about again, and to expire a whole schema.
     */
    fun toJson(roads: CampusRoads, nowMillis: Long = System.currentTimeMillis()): String {
        val root = JsonObject().apply {
            addProperty("schemaVersion", CampusBasemapCache.SCHEMA_VERSION)
            addProperty("fetchedAtMillis", nowMillis)
            addProperty("source", "OpenStreetMap")
            addProperty("license", "ODbL-1.0")
            addProperty("attribution", "© OpenStreetMap contributors")
            addProperty("datum", "GCJ-02")
            addProperty("fetched", java.time.LocalDate.now().toString())
            roads.frame?.let {
                add("frame", com.google.gson.JsonArray().apply {
                    add(it.south); add(it.west); add(it.north); add(it.east)
                })
            }
            add("campus", roads.campus?.let(::areaJson))
            add("roads", com.google.gson.JsonArray().apply { roads.roads.forEach { add(lineJson(it)) } })
            add("areas", com.google.gson.JsonArray().apply { roads.areas.forEach { add(areaJson(it)) } })
            add("streams", com.google.gson.JsonArray().apply { roads.streams.forEach { add(lineJson(it)) } })
            if (roads.restricted.isNotEmpty()) {
                add("restricted", com.google.gson.JsonArray().apply {
                    roads.restricted.forEach { add(areaJson(it)) }
                })
            }
            if (roads.name.isNotBlank()) addProperty("name", roads.name)
        }
        return root.toString()
    }

    private fun lineJson(road: CampusRoads.Road): JsonObject = JsonObject().apply {
        addProperty("k", road.kind)
        addProperty("n", road.name)
        add("p", pointsJson(road.points))
    }

    private fun areaJson(area: CampusRoads.Area): JsonObject = JsonObject().apply {
        addProperty("k", area.kind)
        addProperty("n", area.name)
        add("p", pointsJson(area.points))
        if (area.holes.isNotEmpty()) {
            add("h", com.google.gson.JsonArray().apply { area.holes.forEach { add(pointsJson(it)) } })
        }
    }

    private fun pointsJson(points: List<GeoPoint>): com.google.gson.JsonArray =
        com.google.gson.JsonArray().apply {
            points.forEach { point ->
                add(com.google.gson.JsonArray().apply {
                    add((point.latitude * 1e6).roundToInt() / 1e6)
                    add((point.longitude * 1e6).roundToInt() / 1e6)
                })
            }
        }

    /** Mirrors `_area_kind` / `AMENITY_AREAS` / `GROUND_NATURAL` in the Python generator. */
    fun areaKind(tags: JsonObject): String? {
        fun has(key: String) = tags.has(key) && tags.get(key)?.isJsonPrimitive == true
        fun value(key: String) = tags.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        if (has("building")) return "building"
        when (value("amenity")) {
            "university", "college" -> return "campus"
            "hospital", "clinic", "restaurant", "canteen", "school", "library", "dormitory" -> return "building"
            "sports_centre", "pitch", "parking" -> return "ground"
        }
        if (value("natural") == "water" || has("water") || value("landuse") == "reservoir") return "water"
        // Vegetation is its own colour: a runner reads trees and lawns as passable parkland, which
        // is what makes the map look like the ground under their feet.
        if (value("natural") in setOf("wood", "scrub", "grass", "grassland", "heath", "forest")) return "green"
        if (value("leisure") in setOf("park", "garden", "nature_reserve", "golf_course")) return "green"
        if (value("landuse") in setOf("grass", "forest", "meadow", "village_green", "recreation_ground")) {
            return "green"
        }
        // Bare ground and built surfaces stay neutral.
        if (value("natural") in setOf("bare_rock", "sand", "scree")) return "ground"
        if (has("leisure")) return "ground"
        if (value("landuse") in setOf("school", "residential", "industrial", "commercial", "retail")) {
            return "ground"
        }
        return null
    }

    /**
     * How far outside the fence geometry is still kept, in degrees.
     *
     * Matches the generator's default: it fetches `frame ± 2 × margin` and clips at that box, so a
     * road leaving the campus keeps its visible shape instead of stopping dead at the fence. The
     * frame still decides the map's extent — this only decides how much context is drawn around it.
     */
    internal fun clipDegrees(frame: CampusRoads.Frame, metres: Double): Pair<Double, Double> {
        val lat = (frame.south + frame.north) / 2
        return metres / 110_540.0 to metres / (111_320.0 * cos(Math.toRadians(lat)))
    }

    private fun nearFrame(points: List<GeoPoint>, frame: CampusRoads.Frame): Boolean {
        val (dLat, dLon) = clipDegrees(frame, 250.0)
        return points.any {
            it.latitude >= frame.south - dLat && it.latitude <= frame.north + dLat &&
                it.longitude >= frame.west - dLon && it.longitude <= frame.east + dLon
        }
    }

    /**
     * Maximal runs of vertices inside the frame (plus a small margin), i.e. `build()`'s clip step.
     * A way that leaves the campus is cut where it leaves instead of dragging hillside into view.
     */
    private fun clipToFrame(points: List<GeoPoint>, frame: CampusRoads.Frame): List<List<GeoPoint>>? {
        // 500 m = `--margin 250` twice, the box the generator fetches and clips at.
        val (dLat, dLon) = clipDegrees(frame, 500.0)
        val runs = ArrayList<List<GeoPoint>>()
        var current = ArrayList<GeoPoint>()
        points.forEach { point ->
            val inside = point.latitude in (frame.south - dLat)..(frame.north + dLat) &&
                point.longitude in (frame.west - dLon)..(frame.east + dLon)
            if (inside) {
                current += point
            } else {
                if (current.size >= 2) runs += current
                current = ArrayList()
            }
        }
        if (current.size >= 2) runs += current
        return runs.ifEmpty { null }
    }

}
