package com.campusrun.client.ui.profile

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.UploadState
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * P2-1: the 跑步记录 header used to spend its primary position on 清空. It now states what the list
 * contains, derived from each record's own upload snapshot rather than from a channel assumption.
 */
class HistorySummaryTest {
    private fun run(
        id: String,
        state: UploadState?,
        samples: List<TrackSample> = listOf(sample()),
    ) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 31, 7, 0),
        endedAt = LocalDateTime.of(2026, 10, 31, 7, 20),
        durationMillis = 1_200_000,
        distanceMeters = 2_000,
        checkpointsPassed = 2,
        checkpointsTotal = 3,
        coachName = "陈屿",
        zoneName = "江城大学 · 东湖校区",
        samples = samples,
        upload = state?.let {
            RunUploadSnapshot(
                uuid = "u-$id",
                state = it,
                startedAtEpochMillis = 0,
                stoppedAtEpochMillis = 0,
                selDistance = 2000,
                policy = 1,
            )
        },
    )

    @Test
    fun aLiveBuildCountsUploadedPendingAndTheRest() {
        val runs = listOf(
            run("a", UploadState.UPLOADED),
            run("b", UploadState.PENDING),
            run("c", UploadState.REFUSED),
            // A track the queue can never accept is 未上传, not 待上传.
            run("d", UploadState.PENDING, samples = emptyList()),
            run("e", state = null),
        )
        assertEquals("已上传 1 · 待上传 1 · 未上传 3", uploadBreakdown(runs, canUpload = true))
    }

    @Test
    fun aDemoBuildNeverClaimsSomethingIsWaiting() {
        val runs = listOf(run("a", state = null), run("b", UploadState.PENDING))
        assertEquals("已上传 0 · 未上传 2", uploadBreakdown(runs, canUpload = false))
    }

    @Test
    fun anEmptyListIsAnEmptyBreakdown() {
        assertEquals("已上传 0 · 待上传 0 · 未上传 0", uploadBreakdown(emptyList(), canUpload = true))
    }

    private fun sample() = TrackSample(
        point = GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
        timestampMillis = 0,
        accuracyMeters = 5f,
    )
}
