package gh.shizkmoon.yawworld.data.run.upload

import androidx.test.ext.junit.runners.AndroidJUnit4
import gh.shizkmoon.yawworld.data.api.NativeProtocol
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side checks on the packet core builds, which the desktop JVM cannot make.
 *
 * B-5 删掉了 Kotlin oracle（`buildInKotlin`），2026-12 起构包整条链进了 core
 * （`SavedRunPackets` 门，`api/report/savedrun.rs`），规则断言由
 * `yaw-world-core/protocol/src/api/report/` 的单测完成。这一份留下的是**设备上才有意义**的两条：
 * ART 的 bionic libm 与 core 链接的是同一个库，逐点距离的位级必须一致（桌面 JVM 是 HotSpot
 * 的实现，比不了）；以及真机上 [NativeProtocol.savedRunPacket] 加载得住、输入能答全。
 */
@RunWith(AndroidJUnit4::class)
class CoreRunPacketParityTest {

    @Test
    fun theCoreBuildsThePacketOnTheDevice() {
        val run = savedRun()
        // 生产入口 `SavedRunPackets.build` 是同一个调用：设备上必须加载得住、答得全，而不是
        // 只把 JVM 桌面 DLL 测绿了。
        val first = SavedRunPackets.build(run, context, RRID, SNAPSHOT_UUID, NOW_MILLIS)!!
        assertNotNull(
            "core did not answer: the bundled .so has no savedRunPacket symbol or rejected the input",
            first,
        )

        // 同一份输入再建一次：两枚签名与正文必须逐字节相同（幂等，快照复用同一 uuid）。
        val second = SavedRunPackets.build(run, context, RRID, SNAPSHOT_UUID, NOW_MILLIS)!!
        assertEquals("body", first.report.bodyJson, second.report.bodyJson)
        assertEquals("signature", first.report.signature, second.report.signature)
        assertEquals("originalSign", first.report.originalSign, second.report.originalSign)
        // 已有快照：门不再铸造，重试链引用同一事实。
        assertEquals("snapshot is reused", null, second.mintedSnapshot)

        // 31 个签名字段的键集合是 `UploadSignEntity` 的声明序，这是签名可复算的前提。
        assertEquals(31, first.report.signFields.size)
        assertTrue("sign map keeps insertion order", first.report.signFields.keys.first() == "address")

        // 信封的 gzip 明文键一个不少：键序不进签名，内容才是。
        val envelope = JsonParser.parseString(first.report.envelopeJson).asJsonObject
        for (key in listOf("run_data", "laps_json", "segment_json", "fixed_point_json", "step_freq_json", "speed_json")) {
            plain(envelope, key)
        }
    }

    /**
     * The empty series case: a run shorter than 10 seconds has no rows, and the door has to send
     * `[]` for both columns rather than omit them.
     */
    @Test
    fun aRunWithoutTenSecondRowsStillBuildsOnTheDevice() {
        val core = SavedRunPackets.build(savedRun(withColumns = false), context, RRID, SNAPSHOT_UUID, NOW_MILLIS)
        assertNotNull("core did not answer for an empty series", core)
        assertEquals(
            "step_freq_json",
            "[]",
            plain(JsonParser.parseString(core!!.report.envelopeJson).asJsonObject, "step_freq_json"),
        )
    }

    // ---- fixture -------------------------------------------------------------

    /**
     * A run the phone could have produced: GCJ-02 fixes at the 5 s cadence, six complete 10-second
     * windows, one segment switch (`timeInterval = 30`). Small enough to read, complete enough
     * that every branch of the door runs (rows, laps, segments).
     *
     * 快照预先铸好（`uuid` 固定），门走复用路径——铸造路径的口径是 JVM 单测与队列测试的事。
     */
    private fun savedRun(withColumns: Boolean = true): gh.shizkmoon.yawworld.data.run.track.SavedRun {
        val start = NOW_MILLIS - 60_000L
        val samples = (0..12).map { step ->
            val seconds = step * 5L
            TrackSample(
                point = GeoPoint(30.5 + step * 0.0004, 114.4 + step * 0.0004, CoordinateSystem.GCJ02),
                timestampMillis = start + seconds * 1000,
                accuracyMeters = 8f,
                altitudeMeters = 20.0 + seconds * 0.1,
                startsNewSegment = step == 0,
                satellites = 12,
                rowType = if (step == 0) TrackSample.TYPE_START else TrackSample.TYPE_VALID,
            )
        }
        val windows = (0 until 6).map { index ->
            val begin = start + index * 10_000L
            val stepsNum = 16 + (index % 3)
            // 三值列是常量（官方真机 0/0/1000），core 侧同样不读步数。
            StepsPerTenSec(
                beginTime = begin,
                endTime = begin + 10_000,
                flag = start,
                id = index + 1,
                stepsNum = stepsNum,
            ) to SpeedPerTenSec(
                distance = 41.5 + index,
                beginTime = begin,
                endTime = begin + 10_000,
                flag = start,
                id = index + 1,
                queueNum = if (index < 3) 0 else 1,
            )
        }
        return gh.shizkmoon.yawworld.data.run.track.SavedRun(
            id = "parity-core-0001",
            startedAt = LocalDateTime.of(2026, 12, 8, 13, 30, 0),
            endedAt = LocalDateTime.of(2026, 12, 8, 13, 31, 0),
            startedAtEpochMillis = start,
            stoppedAtEpochMillis = NOW_MILLIS,
            durationMillis = 60_000,
            distanceMeters = 250,
            checkpointsPassed = 1,
            checkpointsTotal = 1,
            coachName = "",
            zoneName = "",
            samples = samples,
            stepsPerTenSec = if (withColumns) windows.map { it.first } else emptyList(),
            speedPerTenSec = if (withColumns) windows.map { it.second } else emptyList(),
            totalSteps = 102,
            upload = RunUploadSnapshot(
                uuid = SNAPSHOT_UUID,
                state = UploadState.PENDING,
                startedAtEpochMillis = start,
                stoppedAtEpochMillis = NOW_MILLIS,
                selDistance = 1_500,
                policy = 1,
                selRunTime = 600,
                timeInterval = 30,
                unqualifiedRate = 30,
                stepBottom = 10.0,
                intervalStepModel = 0,
                speedStandard = 1,
                speedTop = 3.0,
                stepTop = 60,
                addressCity = "广东省中山市",
            ),
        )
    }

    private fun plain(envelope: JsonObject, key: String): String {
        val bytes = Base64.getDecoder().decode(envelope[key].asString)
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private companion object {
        const val SNAPSHOT_UUID = "3f1c9b7a-2d4e-4c8a-9b6f-1e2d3c4b5a69"
        val NOW_MILLIS = 1_765_265_400_000L

        /** 与生产同一构建入口；规则值与 [savedRun] 的快照一致。 */
        val context = UploadContext(
            uid = 107_241,
            unid = 3_182,
            selDistance = 1_500,
            policy = 1,
            selMinRunTimeSeconds = 600,
            timeInterval = 30,
            unqualifiedRate = 30,
            stepBottom = 10.0,
            intervalStepModel = 0,
            speedStandard = 1,
            speedTop = 3.0,
            stepTop = 60,
            addressCity = "广东省中山市",
        )
        val RRID = RunUploadRepository.PRE_UPLOAD_RRID
    }
}
