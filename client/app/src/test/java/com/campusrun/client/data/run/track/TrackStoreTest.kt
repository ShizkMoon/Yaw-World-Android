package com.campusrun.client.data.run.track

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.sensor.HeartRateSample
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stored-track codec is plain JSON in SharedPreferences; a regression here loses every run the
 * runner has recorded, so the round trip and the "corrupt blob" path are both pinned.
 */
class TrackStoreTest {
    private fun run(id: String, distance: Int = 1_500) = SavedRun(
        id = id,
        startedAt = LocalDateTime.of(2026, 10, 29, 7, 30, 0),
        endedAt = LocalDateTime.of(2026, 10, 29, 7, 45, 30),
        durationMillis = 930_000,
        distanceMeters = distance,
        checkpointsPassed = 2,
        checkpointsTotal = 4,
        coachName = "林知夏",
        zoneName = "江城大学 · 东湖校区",
        samples = listOf(
            TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
            TrackSample(GeoPoint(30.001, 120.001, CoordinateSystem.GCJ02), 2_000, Float.NaN),
        ),
    )

    @Test
    fun roundTripKeepsEveryFieldAndSample() {
        val original = listOf(run("a"), run("b", distance = 3_000))

        val restored = TrackCodec.decode(TrackCodec.encode(original))

        assertEquals(2, restored.size)
        assertEquals(original, restored)
        assertEquals(2, restored.first().samples.size)
        assertTrue(restored.first().samples[1].accuracyMeters.isNaN())
    }

    /**
     * 上传的两个时刻必须逐位穿过 blob：`startTime`（校准后的 `createTime`）、每行 `flag` 的
     * 原始开跑时刻、`stopTime`（结束瞬间毫秒）。任何一个丢了，下一次从磁盘重建的包体就变了。
     */
    @Test
    fun theUploadClocksSurviveTheRoundTrip() {
        val original = run("clocks").copy(
            startedAtEpochMillis = 1_792_000_000_123L,
            calibratedStartEpochMillis = 1_792_003_600_456L,
            stoppedAtEpochMillis = 1_792_000_930_789L,
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(1_792_000_000_123L, restored.startedAtEpochMillis)
        assertEquals(1_792_003_600_456L, restored.calibratedStartEpochMillis)
        assertEquals(1_792_000_930_789L, restored.stoppedAtEpochMillis)
        assertEquals(original, restored)
    }

    /** 旧 blob 没有这三个键：读回 0 = 未记录，不是解析失败，也不是伪造值。 */
    @Test
    fun aBlobWithoutTheUploadClocksDecodesThemAsZero() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(0L, restored.startedAtEpochMillis)
        assertEquals(0L, restored.calibratedStartEpochMillis)
        assertEquals(0L, restored.stoppedAtEpochMillis)
    }

    /**
     * The resume boundary must survive the blob: the upload is built from the stored run long after
     * the session is gone, and a dropped flag would put the pause's wall-clock gap back into the
     * first post-resume row's pace.
     */
    @Test
    fun theSegmentBoundaryMarkerSurvivesTheRoundTrip() {
        val original = run("segmented").copy(
            samples = listOf(
                TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
                TrackSample(
                    GeoPoint(30.001, 120.001, CoordinateSystem.GCJ02),
                    2_000,
                    Float.NaN,
                    startsNewSegment = true,
                ),
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(false, restored.samples[0].startsNewSegment)
        assertEquals(true, restored.samples[1].startsNewSegment)
        assertEquals(original, restored)
    }

    /**
     * 行类型（`type`）必须随轨迹落盘：上传是在会话消失很久之后从磁盘上的 `SavedRun` 构建的，
     * 丢了 `-1` / `8` 就等于把被拒点伪装成有效点、把恢复点伪装成普通点。
     */
    @Test
    fun theRowTypeSurvivesTheRoundTrip() {
        val original = run("row-types").copy(
            samples = listOf(
                TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
                TrackSample(
                    GeoPoint(30.000_1, 120.0, CoordinateSystem.GCJ02),
                    2_000,
                    120f,
                    rowType = TrackSample.TYPE_REJECTED,
                ),
                TrackSample(
                    GeoPoint(30.001, 120.0, CoordinateSystem.GCJ02),
                    3_000,
                    8f,
                    startsNewSegment = true,
                    rowType = TrackSample.TYPE_RESUMED,
                ),
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(listOf(0, -1, 8), restored.samples.map { it.rowType })
    }

    /**
     * 升级前的点 JSON 没有 `rt` 键：必须读成 `0`（当时那些行实际带的值），不能读成 `-1`——
     * `-1` 在线上是「被拒点」，会让旧轨迹的全部历史点都以无效点身份上传。
     */
    @Test
    fun aLegacyPointWithoutRowTypeDecodesAsZero() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0,"alt":5.0,"seg":true}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(0, restored.samples.single().rowType)
        assertEquals(true, restored.samples.single().startsNewSegment)
        // 升级写回后仍是同一场跑步。
        assertEquals(restored, TrackCodec.decode(TrackCodec.encode(listOf(restored))).single())
    }

    /**
     * 卫星数（行字段 `count`）必须随轨迹落盘：上传是在会话消失之后从磁盘上的 `SavedRun` 构建的，
     * 丢了它就等于每一行都回到「平台没报卫星数」。
     */
    @Test
    fun theSatelliteCountSurvivesTheRoundTrip() {
        val original = run("satellites").copy(
            samples = listOf(
                TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f, satellites = 11),
                TrackSample(GeoPoint(30.001, 120.001, CoordinateSystem.GCJ02), 2_000, 8f),
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(listOf(11, 0), restored.samples.map { it.satellites })
    }

    /**
     * 升级前的点 JSON 没有 `sat` 键：必须读成 `0`（「平台没报」），不能报错、也不能丢整条记录。
     */
    @Test
    fun aLegacyPointWithoutSatellitesDecodesAsZero() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0,"alt":5.0,"seg":true,"rt":-1}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(0, restored.samples.single().satellites)
        assertEquals(TrackSample.TYPE_REJECTED, restored.samples.single().rowType)
    }

    /**
     * 行字段 `locType` / `state` 也必须随轨迹落盘：网络补点行是 4/5，屏幕状态是 1→2→3，上传端
     * 按这两列决定 `bdG` 和那一行的含义。进程重启后拍平成 1/1，同一场跑步重发的包体就和第一次
     * 不一样了。
     */
    @Test
    fun theLocationTypeAndScreenStateSurviveTheRoundTrip() {
        val original = run("row-columns").copy(
            samples = listOf(
                TrackSample(GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02), 1_000, 8f),
                TrackSample(
                    GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
                    2_000,
                    30f,
                    rowType = TrackSample.TYPE_REJECTED,
                    locType = 4,
                    rowState = 2,
                ),
                TrackSample(
                    GeoPoint(30.001, 120.0, CoordinateSystem.GCJ02),
                    3_000,
                    8f,
                    rowState = 3,
                ),
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(listOf(1, 4, 1), restored.samples.map { it.locType })
        assertEquals(listOf(1, 2, 3), restored.samples.map { it.rowState })
    }

    /**
     * 升级前的点 JSON 没有 `lt` / `rs` 键：必须读成 1 / 1（那时每一行都是 GPS 定位、亮屏），
     * 不能报错、不能把整条记录当成损坏。
     */
    @Test
    fun aLegacyPointWithoutTheLocationColumnsDecodesAsGpsOnScreen() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0,"alt":5.0,"rt":-1}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(1, restored.samples.single().locType)
        assertEquals(1, restored.samples.single().rowState)
        assertEquals(TrackSample.TYPE_REJECTED, restored.samples.single().rowType)
    }

    @Test
    fun paceIsDerivedFromDistanceAndDuration() {
        // 930 s for 1.5 km → 620 s/km.
        assertEquals(620.0, run("a").paceSecondsPerKm, 0.5)

        assertEquals(0.0, run("a", distance = 0).paceSecondsPerKm, 0.0)
    }

    @Test
    fun missingOrCorruptJsonReadsAsEmptyInsteadOfCrashing() {
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode(null))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode(""))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode("not json"))
        assertEquals(emptyList<SavedRun>(), TrackCodec.decode("""{"unexpected":true}"""))
    }

    @Test
    fun entriesWithUnparseableTimestampsAreSkippedIndividually() {
        val good = TrackCodec.encode(listOf(run("good")))
        val broken = """[{"id":"broken","startedAt":"nope","endedAt":"nope","durationMillis":1,"distanceMeters":1,"checkpointsPassed":0,"checkpointsTotal":0,"coachName":"x","zoneName":"y"}]"""

        val mixed = broken.dropLast(1) + "," + good.removePrefix("[")

        val restored = TrackCodec.decode(mixed)
        assertEquals(listOf("good"), restored.map { it.id })
    }

    @Test
    fun theSensorFieldsSurviveTheRoundTrip() {
        val original = run("with-sensors").copy(
            totalSteps = 1_742,
            heartSamples = listOf(
                HeartRateSample(timestampMillis = 1_792_000_060_000L, bpm = 128),
                HeartRateSample(timestampMillis = 1_792_000_120_000L, bpm = 131),
            ),
            stepCounterAvailable = true,
            stepDetectorAvailable = false,
            heartRateSensorAvailable = true,
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(2, restored.heartSamples.size)
        assertEquals(131, restored.heartSamples.last().bpm)
        assertTrue(restored.stepCounterAvailable)
        assertTrue(restored.heartRateSensorAvailable)
    }

    /** `step_freq_json` / `speed_json` 的行必须原样过一遍磁盘，上传端才拿得到它们。 */
    @Test
    fun theTenSecondRowsSurviveTheRoundTrip() {
        val original = run("ten-sec").copy(
            stepsPerTenSec = listOf(
                StepsPerTenSec(
                    stepsNum = 12,
                    beginTime = 1_000L,
                    endTime = 11_000L,
                    flag = 1_000L,
                    maxDiff = 0f,
                    minDiff = 1_000f,
                    avgDiff = 0f,
                    state = 0,
                    queueNum = 0,
                    id = 0,
                ),
            ),
            speedPerTenSec = listOf(
                SpeedPerTenSec(distance = 25.5, beginTime = 1_000L, endTime = 11_000L, flag = 1_000L),
            ),
        )

        val restored = TrackCodec.decode(TrackCodec.encode(listOf(original))).single()

        assertEquals(original, restored)
        assertEquals(1_000f, restored.stepsPerTenSec.single().minDiff, 0f)
        assertEquals(25.5, restored.speedPerTenSec.single().distance, 0.0)
    }

    /** 旧 blob 没有这两个键，必须读成空列表（官方对 <10 秒的跑步也返回空数组）。 */
    @Test
    fun aLegacyBlobWithoutTenSecondRowsDecodesAsEmpty() {
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(emptyList<StepsPerTenSec>(), restored.stepsPerTenSec)
        assertEquals(emptyList<SpeedPerTenSec>(), restored.speedPerTenSec)
    }

    @Test
    fun aLegacyBlobWithoutSensorFieldsDecodesWithHonestDefaults() {
        // The shape written before step/heart collection existed: no sensor keys at all.
        val legacy = """[{"id":"local-old","startedAt":"2026-10-29T07:30:00","endedAt":"2026-10-29T07:45:30",
            "durationMillis":930000,"distanceMeters":1500,"checkpointsPassed":2,"checkpointsTotal":4,
            "coachName":"林知夏","zoneName":"江城大学 · 东湖校区",
            "points":[{"lat":30.0,"lng":120.0,"t":1000,"acc":8.0}]}]""".trimIndent()

        val restored = TrackCodec.decode(legacy).single()

        assertEquals(0, restored.totalSteps)
        assertEquals(emptyList<HeartRateSample>(), restored.heartSamples)
        org.junit.Assert.assertFalse(restored.stepCounterAvailable)
        org.junit.Assert.assertFalse(restored.stepDetectorAvailable)
        org.junit.Assert.assertFalse(restored.heartRateSensorAvailable)
        org.junit.Assert.assertNull(restored.upload)
        assertEquals(1, restored.samples.size)

        // The upgraded blob must read back as the same run: defaults are now written explicitly.
        val upgraded = TrackCodec.decode(TrackCodec.encode(listOf(restored))).single()
        assertEquals(restored, upgraded)
    }
}
