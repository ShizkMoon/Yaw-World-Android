package com.campusrun.client.data.map

import com.campusrun.client.data.location.CampusRoads
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.SchoolRoads
import com.campusrun.client.data.run.track.CheckpointState
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Builds the whole offline MapLibre style: bundled template + inline GeoJSON sources.
 *
 * There is no tile server, no style URL, no API key, no glyph endpoint and no sprite. Every source
 * is a `geojson` source whose `data` is embedded in the document, so the renderer never opens a
 * socket. Geometry is already GCJ-02 (campus extract, server fence, device fixes) and is written
 * through unchanged: the renderer treats it as ordinary lat/lon, so nothing is re-projected to
 * another datum.
 *
 * One source per layer is deliberate. A source can be replaced with [sourceFeatures] without
 * touching the layer graph, and each layer can be reasoned about in isolation.
 */
object OfflineMapStyle {
    /** Style skeleton shipped in assets; only metadata, `version` and an empty layer list. */
    const val TEMPLATE_ASSET = "map/campus-map-style.json"

    const val ATTRIBUTION = "© OpenStreetMap contributors"

    const val BACKGROUND_LAYER = "background"
    const val GREEN = "basemap-green"
    const val GROUND = "basemap-ground"
    const val WATER = "basemap-water"
    const val BUILDING = "basemap-building"
    const val RESTRICTED = "basemap-restricted"
    const val STREAM = "basemap-stream"
    const val ROAD = "basemap-road"
    const val SERVICE = "basemap-service"
    const val FOOTPATH = "basemap-footpath"
    const val CAMPUS = "basemap-campus"
    const val FENCE = "run-fence"
    const val TRACK = "run-track"
    const val CHECKPOINT_PASSED = "run-checkpoint-passed"
    const val CHECKPOINT_PENDING = "run-checkpoint-pending"
    const val CHECKPOINT_NEXT = "run-checkpoint-next"
    const val ACCURACY = "run-accuracy"
    const val RUNNER = "run-runner"
    const val WAYPOINT_PATH = "run-waypoint-path"
    const val WAYPOINT_NODE = "run-waypoint-node"

    /**
     * The school's own road network (`campus-nav` GeoJSON), drawn over the basemap.
     *
     * Three layers, because the document distinguishes three things a runner needs to tell apart:
     * normal centerlines, the one-way/ring stretches (the running track and the roundabout), and
     * the `random_exclude` gate roads the server never uses for checkpoints. They are a separate
     * source group from the basemap and from the run, so the record page can show them without a
     * basemap at all, and the run console (which passes none) is unchanged.
     */
    const val SCHOOL_ROAD = "school-road"
    const val SCHOOL_RING = "school-ring"
    const val SCHOOL_AREA = "school-area"
    const val SCHOOL_GATE = "school-gate"

    val BASEMAP_SOURCE_IDS: List<String> = listOf(
        GREEN, GROUND, WATER, BUILDING, RESTRICTED, STREAM, ROAD, SERVICE, FOOTPATH, CAMPUS,
    )

    val RUN_SOURCE_IDS: List<String> = listOf(
        FENCE, TRACK, CHECKPOINT_PASSED, CHECKPOINT_PENDING, CHECKPOINT_NEXT, ACCURACY, RUNNER,
        WAYPOINT_PATH, WAYPOINT_NODE,
    )

    val SCHOOL_SOURCE_IDS: List<String> = listOf(SCHOOL_ROAD, SCHOOL_RING, SCHOOL_AREA, SCHOOL_GATE)

    val SOURCE_IDS: List<String> = BASEMAP_SOURCE_IDS + RUN_SOURCE_IDS + SCHOOL_SOURCE_IDS

    /** Everything the run layer needs. Kept separate from [CampusRoads] so the two can refresh alone. */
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
         * The school's routing network, drawn under the run layers. Null on the run console, which
         * does not show it; the record page passes the account's school network here.
         */
        val schoolRoads: SchoolRoads? = null,
    )

    /**
     * The basemap to draw for [fences], or `null` when there is nothing safe to show.
     *
     * The bundled / cached extract belongs to one campus. If the server's fence is somewhere else,
     * drawing that campus's dormitories under this fence reads as a positioning bug, so the map
     * falls back to the run area and the checkpoints only.
     *
     * Two guards that used to black the map out together:
     *  - `roads.isEmpty` is "nothing to draw", not "another campus" — it is checked first so an
     *    answer in flight (no roads yet) cannot make the frame look foreign;
     *  - the fence is compared with `belongsTo`, which asks whether the two boxes are the *same*
     *    campus, not how much they overlap. A fence nudged by the server used to fail the 25%
     *    overlap rule and the whole basemap vanished on the second render.
     */
    fun basemapFor(roads: CampusRoads?, fences: List<List<GeoPoint>>): CampusRoads? {
        if (roads == null || roads.isEmpty) return null
        val frame = fences.asSequence()
            .flatMap { it.asSequence() }
            .filter { it.isValid }
            .toList()
            .takeIf { it.size >= 3 }
            ?.let(CampusRoads.Frame::of)
        if (frame == null) return roads
        if (roads.belongsTo(frame)) return roads
        // The closed fence ring repeats its first vertex and `Frame.of` is a box, so a fence that
        // jitters across a degree boundary can still miss. Fall back to the frame the build was
        // made for: same file, same campus, one degree of rounding apart.
        val built = roads.frame ?: return null
        return if (CampusRoads.sameCampus(built, frame)) roads else null
    }

    /**
     * Every source id → its inline FeatureCollection JSON. Missing geometry becomes an empty
     * collection instead of a missing source, so the style graph is stable while data arrives.
     */
    fun sourceFeatures(roads: CampusRoads?, run: RunLayers): Map<String, String> {
        val green = areasOf(roads, "green")
        val ground = areasOf(roads, "ground")
        val water = areasOf(roads, "water")
        val building = areasOf(roads, "building")
        val restricted = roads?.restricted.orEmpty().mapNotNull(::areaFeature)
        val streams = roads?.streams.orEmpty().mapNotNull(::lineFeature)
        // Three widths, not two: driveways are not streets but they are not footpaths either,
        // and drawing every `service` lane at road width is what made a campus look like a city.
        //
        // When the school's own network is on the map, OSM's `highway=*` lines are dropped: they
        // are a different, coarser drawing of the same ground (OSM traces the kerb, the network is
        // the routing centerline), and drawing both leaves two overlapping road systems under the
        // runner. The OSM layers that are *not* roads — buildings, water, green, grounds — stay,
        // because they are what makes the campus recognisable. A school with no published network
        // keeps the OSM roads, so the map is never emptier than before.
        val drawOsmRoads = run.schoolRoads == null
        val vehicular = roads?.roads.orEmpty()
            .filterNot { it.isFoot || it.isService }
            .takeIf { drawOsmRoads }
            .orEmpty()
            .mapNotNull(::lineFeature)
        val services = roads?.roads.orEmpty()
            .filter { it.isService }
            .takeIf { drawOsmRoads }
            .orEmpty()
            .mapNotNull(::lineFeature)
        val footways = roads?.roads.orEmpty()
            .filter { it.isFoot }
            .takeIf { drawOsmRoads }
            .orEmpty()
            .mapNotNull(::lineFeature)
        val campus = roads?.campus?.let(::areaFeature)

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
            GREEN to collection(green),
            GROUND to collection(ground),
            WATER to collection(water),
            BUILDING to collection(building),
            RESTRICTED to collection(restricted),
            STREAM to collection(streams),
            ROAD to collection(vehicular),
            SERVICE to collection(services),
            FOOTPATH to collection(footways),
            CAMPUS to collection(listOfNotNull(campus)),
            FENCE to collection(fences),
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
                    .mapNotNull { wayFeature(it, "road") },
            ),
            SCHOOL_RING to collection(
                run.schoolRoads?.rings.orEmpty().mapNotNull { wayFeature(it, "ring") },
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
                    .mapNotNull { wayFeature(it, "gate") },
            ),
        )
    }

    /** Full style document: skeleton + sources + layers. Used on first load and by the parser test. */
    fun buildDocument(
        template: String?,
        roads: CampusRoads?,
        run: RunLayers,
        palette: Palette = Palette.light,
    ): String {
        val root = template?.takeIf { it.isNotBlank() }?.let(::parseTemplate) ?: defaultTemplate()
        if (!root.has("version")) root.addProperty("version", 8)
        if (!root.has("name")) root.addProperty("name", "CampusRun offline campus")

        val metadata = root.getAsJsonObject("metadata") ?: JsonObject().also { root.add("metadata", it) }
        if (!metadata.has("campusrun:offline")) metadata.addProperty("campusrun:offline", true)
        if (!metadata.has("campusrun:datum")) metadata.addProperty("campusrun:datum", "GCJ-02")
        if (!metadata.has("campusrun:attribution")) metadata.addProperty("campusrun:attribution", ATTRIBUTION)

        val sources = JsonObject()
        // A basemap for another campus is never drawn, even when the caller forgot to filter it.
        val features = sourceFeatures(basemapFor(roads, run.fences), run)
        SOURCE_IDS.forEach { id ->
            sources.add(
                id,
                JsonObject().apply {
                    addProperty("type", "geojson")
                    add("data", JsonParser.parseString(features.getValue(id)))
                    if (id in BASEMAP_SOURCE_IDS) addProperty("attribution", ATTRIBUTION)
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
        // Painter's order: vegetation, then the neutral ground wash (35% opacity — deliberately
        // under every other fill), then water, then buildings at building strength so a pitch or
        // car park can never paint over a dormitory.
        fillLayer(GREEN, palette.green, 0.55f, null),
        fillLayer(GROUND, palette.ground, 0.35f, null),
        fillLayer(WATER, palette.water, 0.78f, palette.waterOutline),
        fillLayer(BUILDING, palette.building, 0.92f, palette.buildingOutline),
        fillLayer(RESTRICTED, palette.restricted, 0.18f, palette.restricted),
        lineLayer(STREAM, palette.stream, 1.4f, 0.75f),
        // Draw order inside the road group: footway under service under road, so a campus spine
        // road crossing a path reads as one road rather than a dashed zipper.
        lineLayer(FOOTPATH, palette.footpath, 2.2f, 0.9f),
        lineLayer(SERVICE, palette.service, 3.2f, 0.95f),
        lineLayer(ROAD, palette.road, 5f, 1f),
        JsonObject().apply {
            addProperty("id", CAMPUS)
            addProperty("type", "line")
            addProperty("source", CAMPUS)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("line-color", palette.campusOutline)
                    addProperty("line-width", 1.5f)
                    addProperty("line-opacity", 0.7f)
                    add("line-dasharray", JsonArray().apply { add(4); add(6) })
                },
            )
        },
        fillLayer(FENCE, palette.fenceFill, 0.10f, palette.fenceStroke),
        // The school's own network sits above the basemap and below the run: it is context for
        // the plan, never something the plan is confused with. Areas are a faint wash so the
        // plaza reads as a surface; rings are dashed because they are one-way boundaries; the
        // gate roads are thinner and dashed in their own colour, which is the honest picture of
        // "in the graph, never picked by the generator".
        fillLayer(SCHOOL_AREA, palette.schoolArea, 0.22f, palette.schoolAreaOutline),
        lineLayer(SCHOOL_ROAD, palette.schoolRoad, 2.6f, 0.85f),
        JsonObject().apply {
            addProperty("id", SCHOOL_RING)
            addProperty("type", "line")
            addProperty("source", SCHOOL_RING)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("line-color", palette.schoolRing)
                    addProperty("line-width", 3f)
                    addProperty("line-opacity", 0.95f)
                    add("line-dasharray", JsonArray().apply { add(2); add(1.4) })
                },
            )
            add(
                "layout",
                JsonObject().apply {
                    addProperty("line-cap", "round")
                    addProperty("line-join", "round")
                },
            )
        },
        JsonObject().apply {
            addProperty("id", SCHOOL_GATE)
            addProperty("type", "line")
            addProperty("source", SCHOOL_GATE)
            add(
                "paint",
                JsonObject().apply {
                    addProperty("line-color", palette.schoolGate)
                    addProperty("line-width", 1.8f)
                    addProperty("line-opacity", 0.7f)
                    add("line-dasharray", JsonArray().apply { add(3); add(3) })
                },
            )
            add(
                "layout",
                JsonObject().apply {
                    addProperty("line-cap", "round")
                    addProperty("line-join", "round")
                },
            )
        },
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

    private fun areasOf(roads: CampusRoads?, kind: String): List<JsonObject> =
        roads?.areas.orEmpty().filter { it.kind == kind }.mapNotNull(::areaFeature)

    private fun areaFeature(area: CampusRoads.Area): JsonObject? =
        polygonFeature(area.points, area.holes, JsonObject().apply {
            addProperty("name", area.name)
            addProperty("kind", area.kind)
        })

    private fun lineFeature(road: CampusRoads.Road): JsonObject? =
        lineFeature(
            road.points,
            JsonObject().apply {
                addProperty("name", road.name)
                addProperty("kind", road.kind)
            },
        )

    /** One `campus-nav` way. [kind] is `road`, `ring` or `gate` (the server's excluded roads). */
    private fun wayFeature(way: SchoolRoads.Way, kind: String): JsonObject? =
        lineFeature(
            way.points,
            JsonObject().apply {
                addProperty("name", way.name)
                addProperty("kind", kind)
                addProperty("excluded", way.excluded)
            },
        )

    private fun lineFeature(points: List<GeoPoint>, properties: JsonObject): JsonObject? {
        val valid = points.filter { it.isValid }
        if (valid.size < 2) return null
        return feature("LineString", coordinates(valid), properties)
    }

    private fun pointFeature(point: GeoPoint): JsonObject? {
        if (!point.isValid) return null
        return feature("Point", position(point), JsonObject())
    }

    private fun checkpointFeature(state: CheckpointState): JsonObject? {
        if (!state.point.isValid) return null
        return feature(
            "Point",
            position(state.point),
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
    ): JsonObject? {
        val outer = closedRing(ring) ?: return null
        val coordinates = JsonArray()
        coordinates.add(ringCoordinates(outer))
        holes.forEach { hole ->
            closedRing(hole)?.let { coordinates.add(ringCoordinates(it)) }
        }
        return feature("Polygon", coordinates, properties)
    }

    /** A circle of [radiusMeters] around [center], as a polygon so it renders in one fill layer. */
    private fun accuracyFeature(center: GeoPoint, radiusMeters: Float): JsonObject? {
        if (!center.isValid) return null
        val lat = center.latitude
        val dLat = radiusMeters / 110_540.0
        val dLon = radiusMeters / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(1e-6))
        val ring = (0 until 32).map { step ->
            val angle = 2.0 * PI * step / 32.0
            GeoPoint(lat + dLat * sin(angle), center.longitude + dLon * cos(angle), CoordinateSystem.GCJ02)
        }
        return polygonFeature(ring, emptyList(), JsonObject())
    }

    private fun feature(type: String, coordinates: com.google.gson.JsonElement, properties: JsonObject): JsonObject =
        JsonObject().apply {
            addProperty("type", "Feature")
            add("geometry", JsonObject().apply {
                addProperty("type", type)
                add("coordinates", coordinates)
            })
            add("properties", properties)
        }

    private fun coordinates(points: List<GeoPoint>): JsonArray = JsonArray().apply {
        points.forEach { add(position(it)) }
    }

    private fun position(point: GeoPoint): JsonArray = JsonArray().apply {
        add(point.longitude)
        add(point.latitude)
    }

    private fun ringCoordinates(ring: List<GeoPoint>): JsonArray = coordinates(ring)

    /**
     * [ring] as a GeoJSON closed ring, or null when it cannot form a polygon.
     *
     * GeoJSON wants [lon, lat] and a repeated first position; the app stores open GCJ-02 rings in
     * [lat, lon] order, so the swap and the closing vertex happen here exactly once.
     */
    private fun closedRing(ring: List<GeoPoint>): List<GeoPoint>? {
        val valid = ring.filter { it.isValid }
        if (valid.size < 3) return null
        val closed = if (valid.first() == valid.last()) valid else valid + valid.first()
        return closed.takeIf { it.size >= 4 }
    }

    private fun collection(features: List<JsonObject>): String =
        JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", JsonArray().apply { features.forEach { add(it) } })
        }.toString()

    private fun parseTemplate(template: String): JsonObject =
        runCatching { JsonParser.parseString(template).asJsonObject }.getOrElse { defaultTemplate() }

    private fun defaultTemplate(): JsonObject = JsonObject().apply {
        addProperty("version", 8)
        addProperty("name", "CampusRun offline campus")
        add("sources", JsonObject())
        add("layers", JsonArray())
    }

    /** Map paint colours. Alpha lives in the layer, so every value here is an opaque `#RRGGBB`. */
    data class Palette(
        val background: String,
        val green: String,
        val ground: String,
        val water: String,
        val waterOutline: String,
        val building: String,
        val buildingOutline: String,
        val restricted: String,
        val stream: String,
        val road: String,
        val footpath: String,
        val service: String,
        val campusOutline: String,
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
                green = "#6FB271",
                ground = "#D9D5C8",
                water = "#5AA9D6",
                waterOutline = "#3F87B4",
                building = "#C8D0CA",
                buildingOutline = "#AAB4AD",
                restricted = "#C0392B",
                stream = "#4F93B8",
                road = "#A7B0A9",
                footpath = "#C3CAC4",
                service = "#B5BDB6",
                campusOutline = "#7A8C84",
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
                green = "#2F5D3A",
                ground = "#2A2F2B",
                water = "#2E6FA3",
                waterOutline = "#5AA9D6",
                building = "#4A544E",
                buildingOutline = "#6A756E",
                restricted = "#E05A4C",
                stream = "#4F93B8",
                road = "#DCE3DE",
                footpath = "#B7C1BB",
                service = "#C9D2CC",
                campusOutline = "#8FA39A",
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
