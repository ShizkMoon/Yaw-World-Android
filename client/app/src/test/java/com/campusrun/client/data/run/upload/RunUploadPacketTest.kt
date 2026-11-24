package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.UploadState
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private fun run(
        upload: RunUploadSnapshot? = null,
        samples: List<TrackSample>? = null,
        complete: Boolean = true,
        unCompleteReason: Int = 0,
        endedAt: LocalDateTime = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
    ) = SavedRun(
        id = "local-1",
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = endedAt,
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
        complete = complete,
        unCompleteReason = unCompleteReason,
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

    /**
     * `stopTime` is the finish wall clock, not the run clock.
     *
     * The fixture pauses: the run clock (`durationMillis`) is 10 minutes, but the last fix is 15
     * minutes after the start and finish is at 20 minutes. The dex stamps `stopTime` with
     * `System.currentTimeMillis()` at finish (`OooOo.Oooo0oO`), so the signed value must be the
     * wall-clock finish instant — at least `durationMillis` after the start, and not
     * `startedAt + durationMillis`, which is what the old build signed.
     */
    @Test
    fun theStopTimeIsTheFinishWallClockEvenAfterAPause() {
        val pausedStart = 1_793_230_200_000L // 2026-10-29 07:30:00 Asia/Shanghai
        val lastSample = pausedStart + 900_000L
        val finishWallClock = pausedStart + 1_200_000L
        assertEquals(
            "fixture sanity: start is 07:30 Asia/Shanghai on 2026-10-29",
            1_793_230_200_000L,
            LocalDateTime.of(2026, 10, 29, 7, 30).atZone(ZoneId.of("Asia/Shanghai"))
                .toInstant().toEpochMilli(),
        )
        val paused = run(
            samples = listOf(
                TrackSample(GeoPoint(30.5, 114.4, CoordinateSystem.GCJ02), pausedStart, 6f),
                TrackSample(GeoPoint(30.501, 114.402, CoordinateSystem.GCJ02), lastSample, 6f),
            ),
            endedAt = Instant.ofEpochMilli(finishWallClock)
                .atZone(ZoneId.systemDefault())
                .toLocalDateTime(),
        ).copy(durationMillis = 600_000L, stoppedAtEpochMillis = 0L)

        val snapshot = RunUploadPacket.snapshotOf(
            paused,
            context,
            uuid = { uuid },
            now = finishWallClock + 1_000,
        )!!

        assertEquals(finishWallClock, snapshot.stoppedAtEpochMillis)
        assertTrue(
            "stopTime - startTime must cover the run clock",
            snapshot.stoppedAtEpochMillis - snapshot.startedAtEpochMillis >= paused.durationMillis,
        )
        assertNotEquals(
            "stopTime must not be the paused run clock",
            pausedStart + paused.durationMillis,
            snapshot.stoppedAtEpochMillis,
        )

        val report = RunReportBuilder.build(
            RunUploadPacket.inputOf(paused.copy(upload = snapshot), snapshot, uid = context.uid),
            rrid = "0",
        )!!
        assertEquals(finishWallClock.toString(), report.signFields["stopTime"])
        assertEquals(
            finishWallClock,
            JsonParser.parseString(report.bodyJson).asJsonObject.get("stopTime").asLong,
        )
    }

    /**
     * 新记录：`stoppedAtEpochMillis` > 0 时 `stopTime` **逐位等于**它——不做时区换算、不做上下界
     * 替换，毫秒也不截断。官方 `OooOo.java:537` 就是 `System.currentTimeMillis()` 原样落库。
     *
     * 这里故意用一个非整秒、且比 `endedAt` 早 7 秒的毫秒值：任何「重新推导」都会对不上。
     */
    @Test
    fun aStoredStopInstantIsSignedBitForBit() {
        val finish = 1_793_230_200_789L // 非整秒
        val stored = run().copy(
            stoppedAtEpochMillis = finish,
            endedAt = Instant.ofEpochMilli(finish + 7_000L)
                .atZone(ZoneId.systemDefault())
                .toLocalDateTime(),
        )

        val snapshot = RunUploadPacket.snapshotOf(stored, context, uuid = { uuid }, now = finish)!!

        assertEquals(finish, snapshot.stoppedAtEpochMillis)
        val input = RunUploadPacket.inputOf(stored.copy(upload = snapshot), snapshot, uid = context.uid)
        assertEquals(finish, input.stopMillis)
        val report = RunReportBuilder.build(input, rrid = "0")!!
        assertEquals(finish.toString(), report.signFields["stopTime"])
        assertEquals(finish, JsonParser.parseString(report.bodyJson).asJsonObject.get("stopTime").asLong)
    }

    /**
     * `startTime` 取校准后的开跑时刻（`createTime`），而每行 `flag` 是建记录那刻的
     * `SportRecord.timestamp`，比它早 2.7..3.7 s。两者不相等是官方正常形态，不许为了「一致」
     * 把 flag 改成 `startTime`：相等就是客户端每一条包体都自带的指纹。
     */
    @Test
    fun theCalibratedStartIsStartTimeWhileFlagStaysBeforeIt() {
        val rawStart = start
        val calibrated = start + 3_600_000L
        val stored = run().copy(
            startedAtEpochMillis = rawStart,
            calibratedStartEpochMillis = calibrated,
        )

        val snapshot = RunUploadPacket.snapshotOf(stored, context, uuid = { uuid }, now = stop)!!

        assertEquals(calibrated, snapshot.startedAtEpochMillis)
        val input = RunUploadPacket.inputOf(stored.copy(upload = snapshot), snapshot, uid = context.uid)
        assertEquals(calibrated, input.startMillis)
        assertEquals(RunUploadPacket.flagStamp(rawStart), input.flagMillis)
        // 窗口是相对**原始**开跑时刻的：`gmttime` 校准把 `startTime` 挪多少是会话的事，
        // `flag` 永远贴着手机钟那一条。这里校准差 1 h，就是为了把两者分开看。
        assertTrue(
            "flag − rawStart = ${input.flagMillis - rawStart}",
            (input.flagMillis - rawStart) in -3_664L..-2_686L,
        )
        assertNotEquals(rawStart, input.flagMillis)

        val report = RunReportBuilder.build(input, rrid = "0")!!
        assertEquals(calibrated.toString(), report.signFields["startTime"])
        assertEquals(input.flagMillis, JsonParser.parseString(report.locJson).asJsonObject
            .get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }
            .get(0).asJsonObject.get("flag").asLong)
    }

    /**
     * `flag − startTime` 的窗口：真机 24 条全在 −3664..−2686，同一版本那 10 条在 −3664..−2859。
     * 客户端每一份包体都必须落在这个区间里，无论开跑时刻是哪一个；同一个 start 重算两次同值。
     */
    @Test
    fun theFlagOffsetLandsInTheDeviceWindowForEveryStartTime() {
        for (offset in 0L until 2_000L) {
            val startMillis = 1_600_000_000_000L + offset * 4_321_987L
            val flag = RunUploadPacket.flagStamp(startMillis)
            assertTrue(
                "start $startMillis: offset ${flag - startMillis}",
                (flag - startMillis) in -3_664L..-2_686L,
            )
            assertEquals(flag, RunUploadPacket.flagStamp(startMillis))
        }
    }

    /**
     * A stored `endedAt` that cannot be the finish — here from before the run even started —
     * falls back to `startedAt + durationMillis`, so a legacy/incoherent row still signs a
     * `stopTime` at or after `startTime`.
     */
    @Test
    fun anEndedAtThatCannotBeTheFinishFallsBackToTheRunClock() {
        val fromBeforeTheStart = LocalDateTime.of(2026, 1, 1, 0, 0, 0)

        val snapshot = RunUploadPacket.snapshotOf(
            run(endedAt = fromBeforeTheStart),
            context,
            uuid = { uuid },
            now = stop,
        )!!

        assertEquals(stop, snapshot.stoppedAtEpochMillis)
        assertEquals(stop, start + 930_000L)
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
        // The paused-excluded run clock travels with the packet (900 s of run time in a 930 s
        // wall-clock span; see [theStopTimeIsTheFinishWallClockEvenAfterAPause] for a real pause).
        assertEquals(930_000L, input.runDurationMillis)
    }

    /**
     * A retry must price the packet with the same run clock as the first attempt. `snapshotOf`
     * reuses the stored snapshot, and `inputOf` reads `run.durationMillis`, which no upload state
     * change rewrites — so the Nth retry cannot drop to 0 (the wall-clock fallback) or pick up a
     * span that grew while the queue was backing off.
     */
    @Test
    fun everyRetryStillCarriesTheRunsOwnClock() {
        val first = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!
        val runAfterFailure = RunUploadPacket.apply(run(upload = first), UploadResult.Failed("network"))
        val retried = RunUploadPacket.snapshotOf(runAfterFailure, context, uuid = { "unused" }, now = stop + 900_000)

        assertEquals("the snapshot is kept, only its state changes", first.uuid, retried!!.uuid)
        assertEquals(930_000L, RunUploadPacket.inputOf(runAfterFailure, retried).runDurationMillis)
        assertEquals(
            930L,
            RunReportBuilder.build(RunUploadPacket.inputOf(runAfterFailure, retried), rrid = "0")!!
                .durationSeconds,
        )
    }

    /**
     * A legacy row with no stored clock reads back as 0, not as "unknown": `runDurationMillis` is
     * null so `durationSeconds` falls back to the wall-clock span, which is the only clock such a
     * row has. This is the one path where the packet's `totalTime` may include pauses.
     */
    @Test
    fun aLegacyRowWithNoRunClockFallsBackToTheWallClockSpan() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!
        val legacy = run(upload = snapshot).copy(durationMillis = 0L)

        assertEquals(null, RunUploadPacket.inputOf(legacy, snapshot).runDurationMillis)
        assertEquals(
            930L,
            RunReportBuilder.build(RunUploadPacket.inputOf(legacy, snapshot), rrid = "0")!!
                .durationSeconds,
        )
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

    /**
     * The three fields the earlier builds hardcoded. `selRunTime` comes from the snapshot and is
     * minted from `UploadContext.selMinRunTimeSeconds` (`RunRuleModel.minRunTime`); `complete` /
     * `unCompleteReason` are the verdict stored on the run by `RunCompletion.outcomeOf`. If any of
     * them is dropped here the packet silently claims a complete run under a rule with no minimum.
     */
    @Test
    fun thePacketForwardsTheRunsVerdictAndTheRulesMinimumTime() {
        val snapshot = RunUploadPacket.snapshotOf(
            run(),
            context.copy(selMinRunTimeSeconds = 600),
            uuid = { uuid },
            now = stop,
        )!!

        val input = RunUploadPacket.inputOf(
            run(upload = snapshot, complete = false, unCompleteReason = 3),
            snapshot,
            uid = context.uid,
        )

        assertEquals(600, snapshot.selRunTime)
        assertEquals(600, input.selRunTime)
        assertEquals(false, input.complete)
        assertEquals(3, input.unCompleteReason)
    }

    /**
     * `SportRecord.unauthorized` 通过 [UploadContext] 从权限实况一路走到 `RunReportInput`；
     * 漏掉这一行，正文和签名就会退回固定 0。缺省 0 只为不读权限的旧调用保留。
     */
    @Test
    fun thePacketForwardsThePermissionVerdict() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        assertEquals(
            0,
            RunUploadPacket.inputOf(run(upload = snapshot), snapshot, uid = context.uid, unauthorized = 0).unauthorized,
        )
        assertEquals(
            1,
            RunUploadPacket.inputOf(
                run(upload = snapshot),
                snapshot,
                uid = context.uid,
                unauthorized = 1,
            ).unauthorized,
        )
    }

    /**
     * `RunRuleModel.timeInterval` 必须从起跑规则一路带到包体：`UploadContext` → 落盘快照 →
     * `RunReportInput`。它决定每行 `queueNum`；链路任何一段断了，上传行的号会静默退回 0，
     * 而且要到进程重启后才看得出来。
     */
    @Test
    fun theRuleTimeIntervalReachesThePacketThroughTheSnapshot() {
        val snapshot = RunUploadPacket.snapshotOf(
            run(),
            context.copy(timeIntervalSeconds = 30),
            uuid = { uuid },
            now = stop,
        )!!

        val input = RunUploadPacket.inputOf(run(upload = snapshot), snapshot, uid = context.uid)

        assertEquals(30, snapshot.timeIntervalSeconds)
        assertEquals(30, input.timeIntervalSeconds)
    }

    /**
     * 已采集好的 10 秒行必须原样进入 `RunReportInput`；信封里它们经 gzip+Base64 后仍是可解析的
     * JSON 数组，而不是之前的 `[]`。这样「采集 → 落盘 → 上传」这条链在最后一步不再断掉。
     */
    @Test
    fun theStoredTenSecondRowsReachTheEnvelope() {
        val stepRows = listOf(
            StepsPerTenSec(stepsNum = 18, beginTime = start, endTime = start + 10_000, flag = start),
            StepsPerTenSec(stepsNum = 22, beginTime = start + 10_000, endTime = start + 20_000, flag = start),
        )
        val speedRows = listOf(
            SpeedPerTenSec(distance = 23.5, beginTime = start, endTime = start + 10_000, flag = start),
            SpeedPerTenSec(distance = 27.0, beginTime = start + 10_000, endTime = start + 20_000, flag = start),
        )
        val stored = run().copy(stepsPerTenSec = stepRows, speedPerTenSec = speedRows)
        val snapshot = RunUploadPacket.snapshotOf(stored, context, uuid = { uuid }, now = stop)!!

        val input = RunUploadPacket.inputOf(stored, snapshot, uid = context.uid)
        assertEquals(stepRows, input.stepsPerTenSec)
        assertEquals(speedRows, input.speedPerTenSec)

        val envelope = RunReportBuilder.build(input, rrid = "0")!!.envelopeJson
        val steps = JsonParser.parseString(envelope).asJsonObject
            .get("step_freq_json").asString
            .let(::plaintext)
            .let { JsonParser.parseString(it).asJsonArray }
        val speeds = JsonParser.parseString(envelope).asJsonObject
            .get("speed_json").asString
            .let(::plaintext)
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals(2, steps.size())
        assertEquals(2, speeds.size())
        assertEquals(18, steps.get(0).asJsonObject.get("stepsNum").asInt)
        assertEquals(22, steps.get(1).asJsonObject.get("stepsNum").asInt)
        assertEquals(start, steps.get(0).asJsonObject.get("flag").asLong)
        assertEquals(23.5, speeds.get(0).asJsonObject.get("distance").asDouble, 0.0)
        assertEquals(27.0, speeds.get(1).asJsonObject.get("distance").asDouble, 0.0)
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
    fun aRefusalTheServerAskedToRetryStaysPending() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val after = RunUploadPacket.apply(
            run(upload = snapshot),
            UploadResult.Refused("成绩上传失败，请稍后继续上传", subject = "save/record error=-10000", retryable = true),
        )

        assertEquals(UploadState.PENDING, after.upload?.state)
        assertEquals("成绩上传失败，请稍后继续上传", after.upload?.message)
    }

    @Test
    fun aTransportFailureStaysPendingSoItCanBeRetried() {
        val snapshot = RunUploadPacket.snapshotOf(run(), context, uuid = { uuid }, now = stop)!!

        val after = RunUploadPacket.apply(run(upload = snapshot), UploadResult.Failed("轨迹上传失败"))

        assertEquals(UploadState.PENDING, after.upload?.state)
        assertEquals("轨迹上传失败", after.upload?.message)
    }

    /** 信封值 = gzip+Base64 的明文；与 `RunReportBuilderTest.plain` 同一套解码。 */
    private fun plaintext(encoded: String): String {
        val raw = Base64.getDecoder().decode(encoded)
        return GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
