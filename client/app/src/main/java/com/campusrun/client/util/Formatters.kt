package com.campusrun.client.util

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

fun formatTimer(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0) / 1000).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

fun formatDistance(meters: Int): String =
    String.format(Locale.ROOT, "%.2f km", meters / 1000.0)

fun formatDistance(meters: Double): String =
    String.format(Locale.ROOT, "%.2f km", meters / 1000.0)

/** Pace rendered as `5'12"` when it is a plausible running pace, otherwise a dash. */
fun formatPaceValue(secondsPerKm: Double): String {
    if (secondsPerKm <= 0.0 || secondsPerKm.isNaN() || secondsPerKm > 3_600.0) return "--'--\""
    val totalSeconds = secondsPerKm.roundToInt()
    return String.format(Locale.ROOT, "%d'%02d\"", totalSeconds / 60, totalSeconds % 60)
}

fun formatPace(durationMillis: Long, distanceMeters: Int): String =
    formatPaceValue(Pace.compute(durationMillis, distanceMeters.toDouble()))

fun formatRecordTime(dateTime: LocalDateTime): String {
    val today = LocalDate.now()
    val date = dateTime.toLocalDate()
    val dayLabel = when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> date.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))
    }
    return "$dayLabel ${dateTime.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))}"
}

fun initialsOf(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "?"
    return trimmed.takeLast(1)
}

/** Seconds per kilometre from a duration and a distance, with the degenerate cases pinned to 0. */
object Pace {
    fun compute(durationMillis: Long, distanceMeters: Double): Double {
        if (durationMillis <= 0L || distanceMeters < 1.0) return 0.0
        return durationMillis / 1000.0 / (distanceMeters / 1000.0)
    }
}
