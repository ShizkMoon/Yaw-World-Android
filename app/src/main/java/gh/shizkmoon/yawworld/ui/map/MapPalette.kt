package gh.shizkmoon.yawworld.ui.map

import androidx.compose.ui.graphics.Color

/**
 * Map paint colours, one field per drawn element.
 *
 * Every value is an opaque `#RRGGBB` parsed once at use time; alpha lives where it is applied, so
 * a palette swap is a data swap and the draw code never branches on theme.
 */
data class MapPalette(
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
        val light = MapPalette(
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

        val dark = MapPalette(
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

        fun colorOf(hex: String): Color = try {
            Color(android.graphics.Color.parseColor(hex))
        } catch (_: IllegalArgumentException) {
            Color.White
        }
    }
}
