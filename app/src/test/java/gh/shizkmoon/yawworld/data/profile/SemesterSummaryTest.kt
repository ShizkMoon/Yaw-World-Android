package gh.shizkmoon.yawworld.data.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SemesterSummaryTest {
    @Test
    fun progressIsClampedBetweenZeroAndHundred() {
        assertEquals(50, SemesterSummary.of(30.0, 60.0, 12, 10).progressPercent)
        assertEquals(0, SemesterSummary.of(0.0, 60.0, 0, 0).progressPercent)
        assertEquals(100, SemesterSummary.of(90.0, 60.0, 30, 30).progressPercent)
    }

    @Test
    fun missingOrZeroGoalMeansNoProgressBar() {
        assertNull(SemesterSummary.of(12.0, null, 5, 5).progressPercent)
        assertNull(SemesterSummary.of(12.0, 0.0, 5, 5).progressPercent)
    }

    @Test
    fun countsAreKeptAsSentIncludingNulls() {
        val summary = SemesterSummary.of(12.5, 60.0, semesterCount = 7, semesterValidCount = null)

        assertEquals(12.5, summary.distanceKm, 0.0)
        assertEquals(60.0, summary.goalKm!!, 0.0)
        assertEquals(7, summary.semesterCount)
        assertNull(summary.semesterValidCount)
    }
}
