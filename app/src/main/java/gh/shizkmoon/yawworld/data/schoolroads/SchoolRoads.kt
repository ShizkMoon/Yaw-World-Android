package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.geo.GeoFrame
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Which school a road-network overlay belongs to, keyed by a digest of the school name.
 *
 * The record page needs a campus road network for the school the account is at, but the app must
 * not ship geometry for every school: one file per school, fetched on demand. The lookup key is
 * therefore a digest rather than the name itself — the server spells the same campus with and
 * without a space, and with either bracket style, depending on the endpoint, and a digest of the
 * *normalized* name makes all of those the same school.
 *
 * Normalization is deliberately boring and stable: NFKC (full-width → half-width), drop
 * whitespace and the punctuation that campuses vary on (dots, dashes, brackets, commas), then
 * lowercase. Changing it would orphan every cached road-network entry, so the rule lives in
 * one place — `yaw-world-core/protocol/src/data/school_key.rs`, pinned there by a test against known spellings — and
 * this object only asks core for the answer.
 *
 * No real school name appears in this repository: only the digest is committed, and core's test
 * uses a synthetic name to pin the normalization. The digest is the whole contract — the name that
 * produced it is deliberately not written down here.
 */
object SchoolKey {

    /** Lowercase hex SHA-256 of the normalized name. Empty input hashes to empty output: no school, no key. */
    fun digestOf(school: String): String =
        coreAnswer(NativeData.schoolKey(coreRequest { addProperty("name", school) }))
            .textAt("digest")
}

/**
 * A school's road network, as the school mod publishes it (GCJ-02, the datum of the fence).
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
    val frame: GeoFrame?,
) {
    /** A centerline, or a boundary when the feature is a ring (its first vertex is repeated). */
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

    /** Every feature, for the camera fallback and the cache-size bound. */
    val allPoints: List<GeoPoint>
        get() = roads.flatMap { it.points } + rings.flatMap { it.points } + areas.flatMap { it.points }
}

/**
 * 校内路网 GeoJSON（mod 的 `roads` 段）→ [SchoolRoads]。
 *
 * The parse itself is core's (`yaw-world-core/protocol/src/data/school_roads.rs`), which is also the one place the
 * GeoJSON `[lon, lat]` order is swapped into latitude-first [GeoPoint]s — swapping it in two
 * places is how a campus ends up drawn in another hemisphere without anything failing. This object
 * only re-shapes core's answer, whose points are already `[lat, lng]` GCJ-02.
 */
object SchoolRoadsParser {

    fun parse(text: String, digest: String, label: String, sourceUrl: String = ""): SchoolRoads? {
        val answer = coreAnswer(
            NativeData.schoolRoads(
                coreRequest {
                    addProperty("geojson", text)
                    addProperty("digest", digest)
                    addProperty("label", label)
                    addProperty("url", sourceUrl)
                },
            ),
        )
        if (answer.get("ok")?.takeIf { it.isJsonPrimitive }?.asBoolean != true) return null
        return SchoolRoads(
            digest = answer.textAt("digest"),
            label = answer.textAt("label"),
            sourceUrl = answer.textAt("sourceUrl"),
            roads = waysOf(answer, "roads"),
            rings = waysOf(answer, "rings"),
            areas = areasOf(answer, "areas"),
            frame = frameOf(answer.get("frame")),
        )
    }

    private fun waysOf(answer: JsonObject, key: String): List<SchoolRoads.Way> =
        itemsOf(answer, key).mapNotNull { element ->
            val way = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            SchoolRoads.Way(
                name = way.textAt("name"),
                points = pointsOf(way.get("points")),
                excluded = way.get("excluded")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
            )
        }

    private fun areasOf(answer: JsonObject, key: String): List<SchoolRoads.Area> =
        itemsOf(answer, key).mapNotNull { element ->
            val area = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            SchoolRoads.Area(name = area.textAt("name"), points = pointsOf(area.get("points")))
        }

    private fun itemsOf(answer: JsonObject, key: String): List<JsonElement> {
        val array = answer.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.toList()
    }

    private fun pointsOf(element: JsonElement?): List<GeoPoint> {
        val array = element?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { pair ->
            if (!pair.isJsonArray || pair.asJsonArray.size() < 2) return@mapNotNull null
            GeoPoint(
                latitude = pair.asJsonArray[0].asDouble,
                longitude = pair.asJsonArray[1].asDouble,
                system = CoordinateSystem.GCJ02,
            )
        }
    }

    private fun frameOf(element: JsonElement?): GeoFrame? {
        val frame = element?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        return GeoFrame(
            south = frame.get("south")?.asDouble ?: return null,
            west = frame.get("west")?.asDouble ?: return null,
            north = frame.get("north")?.asDouble ?: return null,
            east = frame.get("east")?.asDouble ?: return null,
        )
    }
}
