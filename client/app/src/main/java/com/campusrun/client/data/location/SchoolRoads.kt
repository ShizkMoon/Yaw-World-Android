package com.campusrun.client.data.location

import android.content.Context
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.text.Normalizer

/**
 * Which school a road-network overlay belongs to, keyed by a digest of the school name.
 *
 * The record page needs a campus road network for the school the account is at, but the app must
 * not ship geometry for every school: one file per school, fetched on demand. The lookup key is
 * therefore a digest rather than the name itself — the server spells the same campus
 * `广东药科大学 中山校区`, `广东药科大学中山校区` and `广东药科大学（中山校区）` depending on the
 * endpoint, and a digest of the *normalized* name makes all three the same school.
 *
 * Normalization is deliberately boring and stable: NFKC (full-width → half-width), drop
 * whitespace and the punctuation that campuses vary on (dots, dashes, brackets, commas), then
 * lowercase. Changing it would orphan every digest in [SchoolRoadsCatalog], so it is pinned by a
 * test against known spellings.
 */
object SchoolKey {

    /** Characters a school name may or may not carry, all dropped before hashing. */
    private val DROPPED = setOf(
        '·', '-', '—', '–', '_', '/', '\\', '(', ')', '（', '）',
        '[', ']', '【', '】', '<', '>', '《', '》', ',', '，',
        '.', '。', ':', '：', ';', '；', '\'', '"', ' ',
    )

    /** The canonical form a digest is computed over. Exposed so the catalog test can pin it. */
    fun normalize(school: String): String =
        Normalizer.normalize(school, Normalizer.Form.NFKC)
            .filterNot { it.isWhitespace() || it in DROPPED }
            .lowercase()

    /** Lowercase hex SHA-256 of [normalize]. Empty input hashes to empty output: no school, no key. */
    fun digestOf(school: String): String {
        val normalized = normalize(school)
        if (normalized.isEmpty()) return ""
        val bytes = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/**
 * One school's road network: where it lives and what to call it.
 *
 * [url] is the only thing fetched, and it is absolute and complete — the entry may live in this
 * project's repository or in anyone else's, which is why there is no shared base or ref. A URL
 * that pins a commit (rather than a branch) is preferred by the publishers, since it keeps a
 * cached document and the code that reads it from drifting apart.
 */
data class SchoolRoadsSource(
    /** [SchoolKey.digestOf] of the school name this entry answers. */
    val digest: String,
    /** Short label for logs and diagnostics. Not shown on the map. */
    val label: String,
    /** Absolute https URL of the GeoJSON. */
    val url: String,
)

/**
 * The school → road-network manifest, published by `campus-nav`.
 *
 * The authoritative copy lives in that repository at `assets/school-roads.json` and is served over
 * jsDelivr, so a school is added by a pull request there — no app release and no bundled geometry.
 * The app ships a copy of the same document as an asset and uses it two ways:
 *
 *  - **seed**: the first launch, and any launch where the remote copy is unreachable, reads the
 *    asset, so the known school works with no network at all;
 *  - **fallback**: a remote manifest that parses into nothing is discarded instead of replacing a
 *    working seed.
 *
 * Keys are digests, so the full school name never appears in the app; the label is the short form
 * the project uses everywhere. `SchoolRoadsCatalogTest` recomputes every digest from the label's
 * known spellings, so a typo in a digest fails a test instead of silently mapping a school to
 * nothing. Parse failures degrade to "no school published" — never to a crash and never to a
 * half-loaded entry: an entry without a digest, label or file is dropped.
 */
object SchoolRoadsCatalog {

    /** The seed shipped in the APK; kept byte-identical to `campus-nav`'s copy. */
    const val ASSET = "school-roads.json"

    /** Where the authoritative copy is served. The ref is `main`: the manifest is meant to move. */
    const val REMOTE_URL =
        "https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@main/assets/school-roads.json"

    /**
     * The manifest: a list of schools, each with its own absolute URL.
     *
     * There is deliberately no shared base or ref. This repository publishes one campus — the
     * demo's own — and a campus contributed by someone else lives in their own repository, so the
     * manifest is a list of links rather than a directory of files under one prefix.
     */
    data class Catalog(
        val entries: List<SchoolRoadsSource>,
    ) {
        val isEmpty: Boolean get() = entries.isEmpty()

        /** The entry for [school], or null when the school has no published network. */
        fun sourceFor(school: String): SchoolRoadsSource? {
            val digest = SchoolKey.digestOf(school)
            if (digest.isEmpty()) return null
            return sourceForDigest(digest)
        }

        /** Same lookup by an already-computed digest (a debug override supplies one directly). */
        fun sourceForDigest(digest: String): SchoolRoadsSource? =
            entries.firstOrNull { it.digest == digest }
    }

    /** Parse a manifest document. Never throws; a broken document is an empty catalog. */
    fun load(text: String?): Catalog = parse(text)

    /** The seed bundled with the app, or an empty catalog when the asset is missing. */
    fun bundled(context: Context): Catalog = load(readAsset(context))

    private fun readAsset(context: Context): String? = runCatching {
        context.assets.open(ASSET).bufferedReader().use { it.readText() }
    }.getOrNull()

    /**
     * `{"schools": [{"digest", "label", "url"}]}` → [Catalog].
     *
     * Each entry carries its **own** absolute URL. That is the honest shape: this repository
     * publishes one campus (the demo's own), and a campus contributed by someone else lives in
     * their repository — the manifest is a list of links, not a directory of files that must all
     * sit under one base.
     *
     * An entry without a 64-char lowercase hex digest, a label, or an absolute https URL is
     * dropped: a typo that reaches the repository would otherwise be a network call to nowhere on
     * every launch.
     */
    fun parse(text: String?): Catalog {
        if (text.isNullOrBlank()) return Catalog(emptyList())
        val root = runCatching { JsonParser.parseString(text) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return Catalog(emptyList())
        val array = root.getAsJsonArray("schools") ?: return Catalog(emptyList())
        val entries = array.mapNotNull { element ->
            val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun text(key: String): String =
                obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().trim()
            val digest = text("digest").lowercase()
            val label = text("label")
            val url = text("url")
            if (digest.length != 64 || digest.any { it !in '0'..'9' && it !in 'a'..'f' }) return@mapNotNull null
            if (label.isBlank() || !url.startsWith("https://")) return@mapNotNull null
            SchoolRoadsSource(digest = digest, label = label, url = url)
        }
        // Duplicate digests would make the lookup order-dependent; keep the first.
        return Catalog(entries.distinctBy { it.digest })
    }
}

/**
 * A school's road network, as `campus-nav` publishes it (GCJ-02, the datum of the fence).
 *
 * The document is a routing graph, not a basemap: its LineStrings are road **centerlines** and its
 * Polygons are either `traverse: "ring"` (a ring road / the running track, boundary only) or
 * `traverse: "area"` (a plaza, freely traversable). It is drawn as a thin overlay on top of the
 * basemap so a runner can see the network the record is planned on.
 *
 * [gateRoads] are the features carrying `random_exclude`: they exist in the graph but are never
 * used when the server generates checkpoints, so they are drawn differently instead of being
 * silently merged into the rest.
 */
data class SchoolRoads(
    val digest: String,
    val label: String,
    /** The URL this copy came from; empty for a debug-provided document. */
    val sourceUrl: String,
    val roads: List<Way>,
    val rings: List<Way>,
    val areas: List<Area>,
    /** Bounding box of every vertex, used as a camera fallback when no fence is known. */
    val frame: CampusRoads.Frame?,
) {
    /** A centerline or a ring boundary. [closed] rings repeat their first vertex. */
    data class Way(
        val name: String,
        val points: List<GeoPoint>,
        /** `random_exclude`: in the graph, never chosen by the server's checkpoint generator. */
        val excluded: Boolean = false,
    )

    /** A `traverse: "area"` polygon, closed and GCJ-02. */
    data class Area(
        val name: String,
        val points: List<GeoPoint>,
    )

    val isEmpty: Boolean get() = roads.isEmpty() && rings.isEmpty() && areas.isEmpty()

    /** Every feature, for the camera fallback and the cache-size bound. */
    val allPoints: List<GeoPoint>
        get() = roads.flatMap { it.points } + rings.flatMap { it.points } + areas.flatMap { it.points }
}

/**
 * `campus-nav` GeoJSON → [SchoolRoads]. Pure: no Android, no network, unit-tested.
 *
 * Coordinates in the document are GeoJSON order — **`[lon, lat]`** — while [GeoPoint] stores
 * latitude first. Swapping them puts the whole campus in the wrong hemisphere, so the conversion
 * happens in exactly one place ([pointOf]) and a test feeds a known vertex through it.
 *
 * The document is GCJ-02 already (`map_gcj02.geojson`); no datum transform runs here. Features
 * whose `traverse` is `fence` are skipped: the fence is the server's, and the record page already
 * draws it.
 */
object SchoolRoadsParser {

    fun parse(text: String, digest: String, label: String, sourceUrl: String = ""): SchoolRoads? {
        if (text.isBlank()) return null
        val root = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null
        val obj = root.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val features = obj.getAsJsonArray("features") ?: return null

        val roads = ArrayList<SchoolRoads.Way>()
        val rings = ArrayList<SchoolRoads.Way>()
        val areas = ArrayList<SchoolRoads.Area>()

        features.forEach { element ->
            val feature = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val geometry = feature.getAsJsonObject("geometry") ?: return@forEach
            val properties = feature.getAsJsonObject("properties") ?: JsonObject()
            fun prop(key: String): String =
                properties.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

            val name = prop("desc").ifBlank { prop("name") }
            val excluded = properties.get("random_exclude")
                ?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
            val traverse = prop("traverse")

            when (geometry.get("type")?.asString) {
                "LineString" -> {
                    val points = line(geometry.getAsJsonArray("coordinates")) ?: return@forEach
                    roads += SchoolRoads.Way(name, points, excluded)
                }

                "Polygon" -> {
                    if (traverse == "fence") return@forEach
                    val ringsJson = geometry.getAsJsonArray("coordinates") ?: return@forEach
                    val outer = ringsJson.firstOrNull()?.let { ring(it) } ?: return@forEach
                    if (traverse == "area") {
                        areas += SchoolRoads.Area(name, outer)
                    } else {
                        // A `ring` is boundary-only, and a missing `traverse` on a Polygon in this
                        // document is still a ring (the roundabout is written that way).
                        rings += SchoolRoads.Way(name, outer, excluded)
                    }
                }
            }
        }

        if (roads.isEmpty() && rings.isEmpty() && areas.isEmpty()) return null
        val frame = CampusRoads.Frame.of(
            roads.flatMap { it.points } + rings.flatMap { it.points } + areas.flatMap { it.points },
        )
        return SchoolRoads(
            digest = digest,
            label = label,
            sourceUrl = sourceUrl,
            roads = roads,
            rings = rings,
            areas = areas,
            frame = frame,
        )
    }

    /** `[[lon, lat], …]` → points, or null when fewer than two survive validation. */
    private fun line(array: JsonElement?): List<GeoPoint>? {
        val json = array?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val points = json.mapNotNull { pointOf(it) }
        return points.takeIf { it.size >= 2 }
    }

    /** A Polygon's first ring, closed for drawing (the document repeats the first vertex). */
    private fun ring(element: JsonElement): List<GeoPoint>? {
        val points = line(element) ?: return null
        if (points.size < 3) return null
        return if (points.first() == points.last()) points else points + points.first()
    }

    /** GeoJSON `[lon, lat]` → GCJ-02 [GeoPoint]. The one place the axis order is swapped. */
    private fun pointOf(element: JsonElement): GeoPoint? {
        val pair = element.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (pair.size() < 2) return null
        val lon = runCatching { pair[0].asDouble }.getOrNull() ?: return null
        val lat = runCatching { pair[1].asDouble }.getOrNull() ?: return null
        if (!GeoMath.isPlausible(lat, lon)) return null
        return GeoPoint(lat, lon, CoordinateSystem.GCJ02)
    }
}
