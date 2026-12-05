package gh.shizkmoon.yawworld.data.map

import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Builds the whole offline MapLibre style: bundled template + inline GeoJSON sources.
 *
 * There is no tile server, no style URL, no API key, no glyph endpoint and no sprite. Every source
 * is a `geojson` source whose `data` is embedded in the document, so the renderer never opens a
 * socket. Geometry is already GCJ-02 (server fence, school network, device fixes) and is written
 * through unchanged: the renderer treats it as ordinary lat/lon, so nothing is re-projected to
 * another datum.
 *
 * One source per layer is deliberate. A source can be replaced with [sourceFeatures] without
 * touching the layer graph, and each layer can be reasoned about in isolation.
 */
object OfflineMapStyle {
    /** Style skeleton shipped in assets; only metadata, `version` and an empty layer list. */
    const val TEMPLATE_ASSET = "map/campus-map-style.json"

    const val BACKGROUND_LAYER = "background"
    const val FENCE = "run-fence"
    const val FENCE_OUTLINE = "run-fence-outline"
    const val TRACK = "run-track"
    const val CHECKPOINT_PASSED = "run-checkpoint-passed"
    const val CHECKPOINT_PENDING = "run-checkpoint-pending"
    const val CHECKPOINT_NEXT = "run-checkpoint-next"
    const val ACCURACY = "run-accuracy"
    const val RUNNER = "run-runner"
    const val WAYPOINT_PATH = "run-waypoint-path"
    const val WAYPOINT_NODE = "run-waypoint-node"

    /**
     * The school's own road network (the school mod's `roads` segment), drawn over the background.
     *
     * Three layers, because the document distinguishes three things a runner needs to tell apart:
     * normal centerlines, the one-way/ring stretches (the running track and the roundabout), and
     * the `random_exclude` gate roads the server never uses for checkpoints. They are a separate
     * source group from the run, so the record page can show them without any run layers at all,
     * and the run console (which passes none) is unchanged.
     */
    const val SCHOOL_ROAD = "school-road"
    const val SCHOOL_RING = "school-ring"
    const val SCHOOL_AREA = "school-area"
    const val SCHOOL_GATE = "school-gate"

    val RUN_SOURCE_IDS: List<String> = listOf(
        FENCE, FENCE_OUTLINE, TRACK, CHECKPOINT_PASSED, CHECKPOINT_PENDING, CHECKPOINT_NEXT,
        ACCURACY, RUNNER, WAYPOINT_PATH, WAYPOINT_NODE,
    )

    val SCHOOL_SOURCE_IDS: List<String> = listOf(SCHOOL_ROAD, SCHOOL_RING, SCHOOL_AREA, SCHOOL_GATE)

    val SOURCE_IDS: List<String> = RUN_SOURCE_IDS + SCHOOL_SOURCE_IDS

    /** Everything the run layer needs. Kept separate from the school network so each can refresh alone. */
    data class RunLayers(
        val runner: GeoPoint? = null,
        val accuracyMeters: Float? = null,
        val checkpoints: List<CheckpointState> = emptyList(),
        /**
         * The point the runner is working towards — drawn as a stroke-only ring under its ordinal.
         * Null when every point is passed or nothing is loaded, which is also when the ring
         * disappearing is correct.
         */
        val nextCheckpoint: CheckpointState? = null,
        val track: List<GeoPoint> = emptyList(),
        val fences: List<List<GeoPoint>> = emptyList(),
        /** Points picked on the map, in visit order: one line through them and one node each. */
        val waypoints: List<GeoPoint> = emptyList(),
        /**
         * The school's routing network, drawn under the run layers. Null when it has not loaded;
         * both pages pass the account's school network here.
         */
        val schoolRoads: SchoolRoads? = null,
    )

    /**
     * Every source id → its inline FeatureCollection JSON. Missing geometry becomes an empty
     * collection instead of a missing source, so the style graph is stable while data arrives.
     */
    fun sourceFeatures(run: RunLayers): Map<String, String> {
        val fences = run.fences.mapNotNull { ring -> polygonFeature(ring, emptyList(), JsonObject()) }
        val track = lineFeature(run.track, JsonObject())
        val passed = run.checkpoints.filter { it.passed }.mapNotNull(::checkpointFeature)
        val pending = run.checkpoints.filterNot { it.passed }.mapNotNull(::checkpointFeature)
        // The next point keeps everything the pending layer has (kind/order/name) plus a flag the
        // ring layer can filter on, so the two layers never disagree about which point is next.
        val next = run.nextCheckpoint
            ?.takeIf { !it.passed }
            ?.let(::checkpointFeature)
            ?.let { feature ->
                feature.getAsJsonObject("properties").addProperty("next", true)
                feature
            }
        val accuracy = run.accuracyMeters?.takeIf { it.isFinite() && it > 0f }
            ?.let { run.runner?.let { center -> accuracyFeature(center, it) } }
        val runner = run.runner?.let(::pointFeature)
        // The picked points are a line only from the second one on; the node layer still draws the
        // single first pick, which is the only feedback that the tap landed.
        val waypointPath = lineFeature(run.waypoints, JsonObject())
        val waypointNodes = run.waypoints.filter { it.isValid }.mapNotNull(::pointFeature)

        return linkedMapOf(
            FENCE to collection(fences),
            FENCE_OUTLINE to collection(fences),
            TRACK to collection(listOfNotNull(track)),
            CHECKPOINT_PASSED to collection(passed),
            CHECKPOINT_PENDING to collection(pending),
            CHECKPOINT_NEXT to collection(listOfNotNull(next)),
            ACCURACY to collection(listOfNotNull(accuracy)),
            RUNNER to collection(listOfNotNull(runner)),
            WAYPOINT_PATH to collection(listOfNotNull(waypointPath)),
            WAYPOINT_NODE to collection(waypointNodes),
            SCHOOL_ROAD to collection(
                // A gate road is drawn once, in its own layer: emitting it here as well would
                // paint the same line twice and hide the "never picked" distinction.
                run.schoolRoads?.roads.orEmpty()
                    .filterNot { it.excluded }
                    .mapNotNull { schoolWayFeature(it, "road") },
            ),
            SCHOOL_RING to collection(
                run.schoolRoads?.rings.orEmpty().mapNotNull { schoolWayFeature(it, "ring") },
            ),
            SCHOOL_AREA to collection(
                run.schoolRoads?.areas.orEmpty().mapNotNull { area ->
                    polygonFeature(area.points, emptyList(), JsonObject().apply {
                        addProperty("name", area.name)
                        addProperty("kind", "area")
                    })
                },
            ),
            SCHOOL_GATE to collection(
                run.schoolRoads?.roads.orEmpty()
                    .filter { it.excluded }
                    .mapNotNull { schoolWayFeature(it, "gate") },
            ),
        )
    }

    /** Full style document: skeleton + sources + layers. Used on first load and by the parser test. */
    fun buildDocument(
        template: String?,
        run: RunLayers,
        palette: Palette = Palette.light,
    ): String {
        val root = template?.takeIf { it.isNotBlank() }?.let(::parseTemplate) ?: defaultTemplate()
        if (!root.has("version")) root.addProperty("version", 8)
        if (!root.has("name")) root.addProperty("name", "YawWorld offline style")

        val metadata = root.getAsJsonObject("metadata") ?: JsonObject().also { root.add("metadata", it) }
        if (!metadata.has("yaw-world:offline")) metadata.addProperty("yaw-world:offline", true)
        if (!metadata.has("yaw-world:datum")) metadata.addProperty("yaw-world:datum", "GCJ-02")

        val sources = JsonObject()
        val features = sourceFeatures(run)
        SOURCE_IDS.forEach { id ->
            sources.add(
                id,
                JsonObject().apply {
                    addProperty("type", "geojson")
                    add("data", JsonParser.parseString(features.getValue(id)))
                },
            )
        }
        root.add("sources", sources)

        val layers = JsonArray()
        layers.add(backgroundLayer(palette))
        layerSpecs(palette).forEach { layers.add(it) }
        root.add("layers", layers)
        return root.toString()
    }

    // ---------------------------------------------------------------------------------------
    // Layers
    // ---------------------------------------------------------------------------------------

    private fun backgroundLayer(palette: Palette): JsonObject =
        JsonObject().apply {
            addProperty("id", BACKGROUND_LAYER)
            addProperty("type", "background")
            add("paint", JsonObject().apply { addProperty("background-color", palette.background) })
        }

    private fun layerSpecs(palette: Palette): List<JsonObject> = listOf(
        fillLayer(FENCE, palette.fenceFill, 0.10f, null),
        // The fence's edge on its own line layer: a fill-outline shares the fill's opacity and
        // disappeared into the background (the ring sat at 10% like the wash it borders). A
        // full-opacity line keeps the boundary readable wherever the wash blends in — offline
        // previews, a track that hugs the inside, any palette.
        lineLayer(FENCE_OUTLINE, palette.fenceStroke, 1.6f, 1f),
        // The school's own network sits above the background and below the run: it is context for
        // the plan, never something the plan is confused with. Areas are a faint wash so the
        // plaza reads as a surface; rings are dashed because they are one-way boundaries; the
        // gate roads are thinner and dashed in their own colour, which is the honest picture of
        // "in the graph, never picked by the generator".
        fillLayer(SCHOOL_AREA, palette.schoolArea, 0.22f, palette.schoolAreaOutline),
        lineLayer(SCHOOL_ROAD, palette.schoolRoad, 2.6f, 0.85f),
        lineLayer(SCHOOL_RING, palette.schoolRing, 3f, 0.95f),
        lineLayer(SCHOOL_GATE, palette.schoolGate, 1.8f, 0.7f),
        lineLayer(TRACK, palette.track, 4.5f, 1f),
        // The picked route is a plan, not a recorded path: thinner than the live track and in its
        // own colour, so a glance cannot mistake one for the other.
        lineLayer(WAYPOINT_PATH, palette.waypointLine, 3f, 0.9f),
        circleLayer(WAYPOINT_NODE, palette.waypointNode, 1f, palette.markerStroke),
        circleLayer(CHECKPOINT_PASSED, palette.checkpointPassed, 0.4f, palette.markerStroke),
        circleLayer(CHECKPOINT_PENDING, palette.checkpointPending, 1f, palette.markerStroke),
        // The ring sits on top of every marker and under nothing: it is the "go here" cue and must
        // survive both palettes. Stroke-only, no fill, so the pending dot stays visible inside it.
        JsonObject().apply {
            addProperty("id", CHECKPOINT_NEXT)
            addProperty("type", "circle")
            addProperty("source", CHECKPOINT_NEXT)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("circle-color", palette.checkpointPending)
                    addProperty("circle-opacity", 0f)
                    addProperty("circle-radius", 15f)
                    addProperty("circle-stroke-color", palette.checkpointNext)
                    addProperty("circle-stroke-width", 3f)
                },
            )
        },
        fillLayer(ACCURACY, palette.accuracyFill, 0.16f, palette.accuracyStroke),
        circleLayer(RUNNER, palette.runnerFill, 1f, palette.runnerStroke),
    )

    private fun fillLayer(id: String, color: String, opacity: Float, outline: String?): JsonObject =
        JsonObject().apply {
            addProperty("id", id)
            addProperty("type", "fill")
            addProperty("source", id)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("fill-color", color)
                    addProperty("fill-opacity", opacity)
                    if (outline != null) addProperty("fill-outline-color", outline)
                },
            )
        }

    private fun lineLayer(id: String, color: String, width: Float, opacity: Float): JsonObject =
        JsonObject().apply {
            addProperty("id", id)
            addProperty("type", "line")
            addProperty("source", id)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("line-color", color)
                    addProperty("line-width", width)
                    addProperty("line-opacity", opacity)
                },
            )
            add(
                "layout",
                JsonObject().apply {
                    addProperty("line-cap", "round")
                    addProperty("line-join", "round")
                },
            )
        }

    private fun circleLayer(id: String, color: String, opacity: Float, stroke: String): JsonObject =
        JsonObject().apply {
            addProperty("id", id)
            addProperty("type", "circle")
            addProperty("source", id)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("circle-color", color)
                    addProperty("circle-opacity", opacity)
                    addProperty("circle-radius", 9f)
                    addProperty("circle-stroke-color", stroke)
                    addProperty("circle-stroke-width", 2f)
                },
            )
        }

    // ---------------------------------------------------------------------------------------
    // Features
    // ---------------------------------------------------------------------------------------

    private fun lineFeature(points: List<GeoPoint>, properties: JsonObject): JsonObject? =
        GeoJsonFeatures.line(points, properties)

    private fun pointFeature(point: GeoPoint): JsonObject? = GeoJsonFeatures.point(point)

    private fun checkpointFeature(state: CheckpointState): JsonObject? {
        if (!state.point.isValid) return null
        return GeoJsonFeatures.feature(
            "Point",
            GeoJsonFeatures.position(state.point),
            JsonObject().apply {
                addProperty("id", state.id)
                addProperty("order", state.order)
                addProperty("name", state.name)
                addProperty("passed", state.passed)
            },
        )
    }

    private fun polygonFeature(
        ring: List<GeoPoint>,
        holes: List<List<GeoPoint>>,
        properties: JsonObject,
    ): JsonObject? = GeoJsonFeatures.polygon(ring, holes, properties)

    private fun accuracyFeature(center: GeoPoint, radiusMeters: Float): JsonObject? =
        accuracyRing(center, radiusMeters)

    private fun collection(features: List<JsonObject>): String = GeoJsonFeatures.collection(features)

    private fun parseTemplate(template: String): JsonObject =
        runCatching { JsonParser.parseString(template).asJsonObject }.getOrElse { defaultTemplate() }

    private fun defaultTemplate(): JsonObject = JsonObject().apply {
        addProperty("version", 8)
        addProperty("name", "YawWorld offline style")
        add("sources", JsonObject())
        add("layers", JsonArray())
    }

    /** Map paint colours. Alpha lives in the layer, so every value here is an opaque `#RRGGBB`. */
    data class Palette(
        val background: String,
                                                        val fenceFill: String,
        val fenceStroke: String,
        val track: String,
        val checkpointPassed: String,
        val checkpointPending: String,
        val checkpointNext: String,
        val markerStroke: String,
        val runnerFill: String,
        val runnerStroke: String,
        val accuracyFill: String,
        val accuracyStroke: String,
        val waypointLine: String,
        val waypointNode: String,
        val schoolRoad: String,
        val schoolRing: String,
        val schoolArea: String,
        val schoolAreaOutline: String,
        val schoolGate: String,
    ) {
        companion object {
            val light = Palette(
                background = "#F2F0EA",
                fenceFill = "#2E7D6B",
                fenceStroke = "#1F5F52",
                track = "#0B7A5A",
                checkpointPassed = "#0B7A5A",
                checkpointPending = "#C2410C",
                checkpointNext = "#9A3412",
                markerStroke = "#FFFFFF",
                runnerFill = "#E0563C",
                runnerStroke = "#FFFFFF",
                accuracyFill = "#E0563C",
                accuracyStroke = "#B23A2E",
                waypointLine = "#1D4ED8",
                waypointNode = "#2563EB",
                schoolRoad = "#7C6F5B",
                schoolRing = "#B07A2E",
                schoolArea = "#8A7F6A",
                schoolAreaOutline = "#7C6F5B",
                schoolGate = "#9A6B6B",
            )

            val dark = Palette(
                background = "#101613",
                fenceFill = "#4FC3A1",
                fenceStroke = "#A7E8D2",
                track = "#4FC3A1",
                checkpointPassed = "#4FC3A1",
                checkpointPending = "#F59E0B",
                checkpointNext = "#FBBF24",
                markerStroke = "#101613",
                runnerFill = "#FF7A5C",
                runnerStroke = "#101613",
                accuracyFill = "#FF7A5C",
                accuracyStroke = "#FF7A5C",
                waypointLine = "#93C5FD",
                waypointNode = "#60A5FA",
                schoolRoad = "#C9B79A",
                schoolRing = "#F0C070",
                schoolArea = "#B9A88E",
                schoolAreaOutline = "#C9B79A",
                schoolGate = "#C08A8A",
            )
        }
    }
}
