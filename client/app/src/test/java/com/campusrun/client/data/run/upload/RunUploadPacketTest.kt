package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.UploadState
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * How a stored run turns into an upload packet and how the outcome turns back into state.
 *
 * The uuid is the server's key: it is minted once, before the first attempt, and every retry must
 * reuse it, otherwise a lost response becomes two records. That is the property pinned here.
 */
class RunUploadPacketTest {
    private val start = 1_792_000_000_000L
    private val stop = start + 930_000L
    private val uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f"

    private fun run(upload: RunUploadSnapshot? = null, samples: List<TrackSample>? = null) = SavedRun(
        id = "local-1",
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
        durationMillis = 930_000,
        distanceMeters = 1_616,
        checkpointsPassed = 1,
        checkpointsTotal = 2,
        coachName = "王红娟",
        zoneName = "江城大学",
        samples = samples ?: listOf(
            TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), start, 6f),
            TrackSample(GeoPoint(30.501, 114.402, CoordinateSystem.GCJ02), start + 60_000, 6f),
            TrackSample(GeoPoint(30.502, 114.404, CoordinateSystem.GCJ02), stop, 6f),
        ),
        totalSteps = 1_742,
        unid = 3001,
        runAreaId = 88,
        freedomElectronicFence = true,
        fivePoints = listOf(
            RunFivePoint(
                id = 7,
                name = "图书馆",
                gcj02 = GeoPoint(30.5005, 114.4005, CoordinateSystem.GCJ02),
                isFixed = true,
                passed = true,
                position = 1,
            ),
        ),
        upload = upload,
    )

    private val context = UploadContext(uid = 123456, unid = 3001, selDistance = 2000, policy = 1, teacherName = "王红娟")

    @Test
    fun theSnapshotIsMintedOnceAndRetriesReuseIt() {
        val first = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)

        assertNotNull(first)
        assertEquals(uuid, first!!.uuid)
        assertEquals(UploadState.PENDING, first.state)
        assertEquals(start, first.startedAtEpochMillis)
        assertEquals(stop, first.stoppedAtEpochMillis)

        val retried = RunUploadPacket.snapshotOf(
            run(upload = first.copy(state = UploadState.PENDING, message = "网络中断")),
            context,
            uuid = { "a-new-uuid-must-not-appear" },
            now = stop + 60_000,
        )
        assertEquals("a retry keeps the uuid the server may already have seen", uuid, retried?.uuid)
    }

    @Test
    fun thePacketIsBuiltFromTheStoredRunAndTheSnapshot() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val input = RunUploadPacket.inputOf(run(upload = snapshot), snapshot, uid = context.uid)

        assertEquals(uuid, input.uuid)
        assertEquals(123456, input.uid)
        assertEquals(3001, input.unid)
        assertEquals(start, input.startMillis)
        assertEquals(stop, input.stopMillis)
        assertEquals(1_616.0, input.distanceMeters, 0.0)
        assertEquals(1_742, input.totalSteps)
        assertEquals(2000, input.selDistance)
        assertEquals(1, input.policy)
        assertEquals(3001, input.unid)
        assertEquals(88, input.runAreaId)
        assertEquals(true, input.freedomElectronicFence)
        assertEquals(listOf("图书馆"), input.fivePoints.map { it.name })
    }

    @Test
    fun thePacketUsesTheSnapshotsRuleValuesNotTheCurrentOnes() {
        // The policy may have moved on since the run; the record must quote the rule it ran under.
        val snapshot = RunUploadSnapshot(
            uuid = uuid,
            state = UploadState.PENDING,
            startedAtEpochMillis = start,
            stoppedAtEpochMillis = stop,
            selDistance = 1_500,
            policy = 0,
        )

        val input = RunUploadPacket.inputOf(run(upload = snapshot), snapshot, uid = 1)

        assertEquals(1_500, input.selDistance)
        assertEquals(0, input.policy)
    }

    @Test
    fun aRunWithNoTrackHasNothingToUpload() {
        assertNull(RunUploadPacket.snapshotOf(run(samples = emptyList()), context, uuid = { uuid }, now = stop))
    }

    @Test
    fun anAcceptedUploadIsMarkedUploadedAndKeepsTheSameUuid() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val after = RunUploadPacket.apply(run(upload = snapshot), UploadResult.Uploaded(duplicate = true))

        assertEquals(UploadState.UPLOADED, after.upload?.state)
        assertEquals(uuid, after.upload?.uuid)
        assertNull(after.upload?.message)
    }

    @Test
    fun aRefusalIsTerminalAndKeepsTheServersSentence() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val after = RunUploadPacket.apply(run(upload = snapshot), UploadResult.Refused("当前时间段不允许跑步"))

        assertEquals(UploadState.REFUSED, after.upload?.state)
        assertEquals("当前时间段不允许跑步", after.upload?.message)
    }

    @Test
    fun aTransportFailureStaysPendingSoItCanBeRetried() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val after = RunUploadPacket.apply(run(upload = snapshot), UploadResult.Failed("轨迹上传失败"))

        assertEquals(UploadState.PENDING, after.upload?.state)
        assertEquals("轨迹上传失败", after.upload?.message)
    }
}
