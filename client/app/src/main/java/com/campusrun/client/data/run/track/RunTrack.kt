package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint

/** One accepted GPS sample. Always stored in GCJ-02, which is what the campus backend speaks. */
data class TrackSample(
    val point: GeoPoint,
    val timestampMillis: Long,
    /** Reported accuracy in metres; [Float.NaN] when the platform did not say. */
    val accuracyMeters: Float,
) {
    init {
        require(point.system == CoordinateSystem.GCJ02) { "track samples must be GCJ-02" }
    }
}

/**
 * Track filtering and distance accumulation.
 *
 * The rules are deliberately conservative and local: we cannot reproduce the official
 * `SportJniUtils.isValidPoint` thresholds (they live in libswsport.so), so the tracker only
 * rejects samples that are physically impossible or that the platform itself marked unusable,
 * and it keeps a running total instead of re-walking the list on every fix.
 */
object TrackMath {
    /**
     * A single hop longer than this between two consecutive accepted samples is a GPS jump, not a
     * run. At a 1 Hz sampling rate the fastest human sprint covers ~12 m per second.
     */
    const val MAX_HOP_METERS = 150.0

    /** Fixes worse than this cannot distinguish "on the track" from "across the road". */
    const val MAX_ACCURACY_METERS = 100f

    /** Two samples closer than this are jitter; keeping them adds noise to the polyline. */
    const val MIN_SAMPLE_SPACING_METERS = 0.5

    fun isAcceptableAccuracy(accuracyMeters: Float): Boolean =
        accuracyMeters.isNaN() || accuracyMeters <= MAX_ACCURACY_METERS

    /** Distance added by [next] if it were appended to a track whose last sample is [last]. */
    fun incrementMeters(last: TrackSample?, next: TrackSample): Double {
        if (last == null) return 0.0
        if (next.point.system != CoordinateSystem.GCJ02) return 0.0
        val distance = GeoMath.distanceMeters(last.point, next.point)
        return if (distance <= MAX_HOP_METERS) distance else 0.0
    }

    fun pathLengthMeters(samples: List<TrackSample>): Double {
        var total = 0.0
        for (index in 1 until samples.size) {
            total += incrementMeters(samples[index - 1], samples[index])
        }
        return total
    }
}

/** Why a sample was not appended. Surfaced so the UI can explain, not just silently drop. */
enum class SampleRejection {
    MOCK,
    LOW_ACCURACY,
    IMPLAUSIBLE,
    TOO_CLOSE,
    NONE,
}

data class TrackAppendResult(
    val appended: Boolean,
    val rejection: SampleRejection,
    val addedMeters: Double,
)

/**
 * Mutable, in-memory track for one run. Not thread-safe by itself; the view model owns it and
 * appends from the main dispatcher.
 */
class RunTrack(
    private val maxHopMeters: Double = TrackMath.MAX_HOP_METERS,
    private val minSpacingMeters: Double = TrackMath.MIN_SAMPLE_SPACING_METERS,
) {
    private val _samples = ArrayList<TrackSample>()
    val samples: List<TrackSample> get() = _samples

    var distanceMeters: Double = 0.0
        private set

    var rejected: Int = 0
        private set

    fun last(): TrackSample? = _samples.lastOrNull()

    /**
     * Append [sample]. Mock fixes are refused: the official app forwards them, but we never upload
     * a track, so keeping fake points would only corrupt the distance shown to the runner.
     */
    fun append(sample: TrackSample, isMock: Boolean = false): TrackAppendResult {
        if (isMock) {
            rejected++
            return TrackAppendResult(false, SampleRejection.MOCK, 0.0)
        }
        if (!sample.point.isValid) {
            rejected++
            return TrackAppendResult(false, SampleRejection.IMPLAUSIBLE, 0.0)
        }
        if (!TrackMath.isAcceptableAccuracy(sample.accuracyMeters)) {
            rejected++
            return TrackAppendResult(false, SampleRejection.LOW_ACCURACY, 0.0)
        }
        val previous = _samples.lastOrNull()
        if (previous != null) {
            val raw = GeoMath.distanceMeters(previous.point, sample.point)
            if (raw < minSpacingMeters) {
                return TrackAppendResult(false, SampleRejection.TOO_CLOSE, 0.0)
            }
            if (raw > maxHopMeters) {
                // Jump: keep the point for drawing after the gap closes, but do not count the hop.
                _samples.add(sample)
                return TrackAppendResult(false, SampleRejection.IMPLAUSIBLE, 0.0)
            }
            _samples.add(sample)
            distanceMeters += raw
            return TrackAppendResult(true, SampleRejection.NONE, raw)
        }
        _samples.add(sample)
        return TrackAppendResult(true, SampleRejection.NONE, 0.0)
    }

    /** Used when the runner resumes: the resume point starts a fresh, distance-free baseline. */
    fun resetBaseline(sample: TrackSample) {
        _samples.add(sample)
    }
}
