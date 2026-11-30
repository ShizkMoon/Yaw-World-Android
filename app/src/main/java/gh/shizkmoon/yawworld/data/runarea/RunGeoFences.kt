package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.CoordinateTransforms

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * `SportRecord.geoFencesJson`, in the shape the official app posts back with `save/record`.
 *
 * The app stores the selected run area's rings as `List<GeoFencesBean>` and writes them with Gson,
 * so the blob is `[{distance, id, name, points[{glat, glng, lat, lng}]}]` in that declaration
 * order. Each vertex carries both datums: `glat/glng` is GCJ-02 (what the client draws and judges
 * with), `lat/lng` is the bare pair the server sent. The server re-reads this field when it checks
 * the run, so a vertex that arrived with both pairs is written with the server's own numbers;
 * [CoordinateTransforms.gcj02ToBd09] only fills the gap for a ring received GCJ-only.
 */
object RunGeoFences {
    /** The blob for [fences]; `""` when there is no ring, matching `OooOo.setGeoFencesJson`. */
    fun json(fences: List<RunFence>): String {
        if (fences.isEmpty()) return ""
        val array = JsonArray()
        fences.forEach { fence ->
            val points = JsonArray()
            fence.boundary.forEachIndexed { index, gcj ->
                val bare = fence.bareBoundary?.getOrNull(index)
                    ?.takeIf { it.isValid && it.system == CoordinateSystem.BD09 }
                    ?: CoordinateTransforms.gcj02ToBd09(gcj)
                points.add(
                    JsonObject().apply {
                        addProperty("glat", gcj.latitude)
                        addProperty("glng", gcj.longitude)
                        addProperty("lat", bare.latitude)
                        addProperty("lng", bare.longitude)
                    },
                )
            }
            array.add(
                JsonObject().apply {
                    // `GeoFencesBean.distance`: the official client only reads it to sort and never
                    // sets it, so it stays the field default of 0.
                    addProperty("distance", 0.0)
                    addProperty("id", fence.id)
                    addProperty("name", fence.name)
                    add("points", points)
                },
            )
        }
        return array.toString()
    }
}
