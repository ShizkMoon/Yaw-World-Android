package com.campusrun.client.data.location

/**
 * What a position report is worth for run validation.
 *
 * The official app (v7.3.93) does not simply drop fixes that came from a mock provider: the run
 * location chain sets AMap `setMockEnable(true)` and forwards the point anyway, tagging it with
 * `mockGpsStrategy` / `mockGpsProbability` / `disToRealLocation` on `LocationData`. Those three
 * fields are constant literals in the client (`1`, `0`, `0.0`), so the actual decision belongs to
 * `SportJniUtils.isValidPoint(...)` in native code or to the server. This object mirrors that
 * contract on our side: classify the fix, be explicit about what we do and do not know, and never
 * pretend a fix is trustworthy when the platform told us it is not.
 *
 * It is a classifier, not a filter. The caller decides whether to keep collecting.
 */
object LocationSafety {

    /**
     * Confidence levels, ordered least → most trustworthy. `SUSPECT` is not a guess that something
     * is wrong; it is the absence of a signal that something is right.
     */
    enum class Trust {
        /** Platform flagged the fix as coming from a mock provider. */
        MOCK,

        /** No usable accuracy, or worse than [LocationFix.COARSE_ACCURACY_METERS]. */
        COARSE,

        /** Timestamp is too old for a live track. */
        STALE,

        /** Plausible position and timestamp, but accuracy or provider is weaker than GPS. */
        WEAK,

        /** GPS fix, tight accuracy, fresh timestamp. */
        GOOD,
    }

    /**
     * The triage the official app sends to the server, kept here as named fields so the client can
     * describe a fix in the same vocabulary instead of inventing its own.
     *
     * [mockGpsStrategy] and [mockGpsProbability] are sentinels from the original client and carry no
     * local meaning beyond "not locally determined"; we mirror the literal values so a future
     * upload-format implementation does not have to re-derive them.
     */
    data class Verdict(
        val trust: Trust,
        val mockGpsStrategy: Int = MOCK_GPS_STRATEGY_UNDETERMINED,
        val mockGpsProbability: Int = MOCK_GPS_PROBABILITY_UNKNOWN,
        val disToRealLocation: Double = DIS_TO_REAL_LOCATION_UNAVAILABLE,
        /** Human-readable issues, most severe first. Empty only for [Trust.GOOD]. */
        val issues: List<String> = emptyList(),
    ) {
        val usableForTrack: Boolean
            get() = trust == Trust.GOOD || trust == Trust.WEAK
    }

    /**
     * Literal the official client puts in `LocationData.mockGpsStrategy` on the AMap callback path
     * (`p011o00Ooooo/o000O0Oo.java:80`). It is a constant there too — not a computed flag.
     */
    const val MOCK_GPS_STRATEGY_UNDETERMINED = 1

    /** Literal for `LocationData.mockGpsProbability`; likewise constant in the original client. */
    const val MOCK_GPS_PROBABILITY_UNKNOWN = 0

    /**
     * Literal for `LocationData.disToRealLocation`. A real value would require a second, trusted
     * position to compare against — we do not have one, so we report the same sentinel.
     */
    const val DIS_TO_REAL_LOCATION_UNAVAILABLE = 0.0

    /**
     * Classify [fix] at [nowMillis].
     *
     * Order matters: a mock flag outranks every other property (a mock fix can be perfectly
     * accurate and fresh), and staleness outranks accuracy because an old precise fix is still
     * the wrong place.
     */
    fun assess(
        fix: LocationFix,
        nowMillis: Long,
        staleAfterMillis: Long = LocationFix.STALE_AFTER_MILLIS,
    ): Verdict = when {
        fix.isMock -> Verdict(
            trust = Trust.MOCK,
            issues = listOf(MOCK_ISSUE),
        )

        !fix.point.isValid -> Verdict(
            trust = Trust.COARSE,
            issues = listOf(INVALID_POINT_ISSUE),
        )

        fix.isStale(nowMillis, staleAfterMillis) -> Verdict(Trust.STALE, issues = listOf(STALE_ISSUE))

        fix.accuracyMeters.isNaN() -> Verdict(Trust.COARSE, issues = listOf(NO_ACCURACY_ISSUE))

        fix.isCoarse() -> Verdict(
            trust = Trust.COARSE,
            issues = listOf("精度 ±${fix.accuracyMeters.toInt()} m，不足以区分校门和马路对面"),
        )

        fix.provider != "gps" -> Verdict(Trust.WEAK, issues = listOf(providerIssue(fix.provider)))

        else -> {
            // GPS and tight enough. Cheap devices report 5 m indoors off a cached cell fix, so a
            // fix with no satellites is weak rather than good — but not wrong.
            val satelliteNote =
                if (fix.satellites <= 0) listOf(NO_SATELLITE_ISSUE) else emptyList()
            Verdict(
                trust = if (satelliteNote.isEmpty()) Trust.GOOD else Trust.WEAK,
                issues = satelliteNote,
            )
        }
    }

    private const val MOCK_ISSUE = "系统模拟位置开启，该坐标不是本机真实位置"
    private const val INVALID_POINT_ISSUE = "定位返回了无效坐标"
    private const val STALE_ISSUE = "定位数据已过期，请刷新"
    private const val NO_ACCURACY_ISSUE = "系统未报告定位精度"
    private const val NO_SATELLITE_ISSUE = "GPS 未报告卫星数，可能是缓存定位"

    private fun providerIssue(provider: String): String = when (provider) {
        "network" -> "网络定位，精度和稳定性低于 GPS"
        "fused" -> "融合定位，无法确认是否来自 GPS"
        "passive" -> "被动定位，位置可能长时间未更新"
        else -> "定位来源为 $provider，非 GPS"
    }
}
