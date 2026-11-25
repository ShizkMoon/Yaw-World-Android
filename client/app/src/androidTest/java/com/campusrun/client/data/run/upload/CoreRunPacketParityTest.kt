package com.campusrun.client.data.run.upload

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.campusrun.client.data.api.NativeCore
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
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
 * B-5 删掉了 Kotlin oracle（`buildInKotlin`），包体只剩 core 一处实现，字节级的对测由
 * [RunReportCorpusParityTest]（JVM，走桌面 DLL 与语料）完成。这一份留下的是**设备上才有意义**的
 * 两条：ART 的 bionic libm 与 core 链接的是同一个库，逐点距离的位级必须一致（桌面 JVM 是
 * HotSpot 的实现，比不了）；以及真机上 `NativeCore.buildRunPacket` 加载得住、输入能答全。
 */
@RunWith(AndroidJUnit4::class)
class CoreRunPacketParityTest {

    @Test
    fun theCoreBuildsThePacketOnTheDevice() {
        val input = runInput()
        // `CoreRunPacket.build` 与生产入口 `RunReportBuilder.build` 是同一个调用：设备上必须
        // 加载得住、答得全，而不是只把 JVM 桌面 DLL 测绿了。
        val report = RunReportBuilder.build(input, RRID)
        assertNotNull(
            "core did not answer: the bundled .so has no buildRunPacket symbol or rejected the input",
            report,
        )
        val first = report!!

        // 同一份输入再建一次：两枚签名与正文必须逐字节相同（幂等）。
        val second = RunReportBuilder.build(input, RRID)!!
        assertEquals("body", first.bodyJson, second.bodyJson)
        assertEquals("signature", first.signature, second.signature)
        assertEquals("originalSign", first.originalSign, second.originalSign)

        // 31 个签名字段的键集合是 `UploadSignEntity` 的声明序，这是签名可复算的前提。
        assertEquals(31, first.signFields.size)
        assertTrue("sign map keeps insertion order", first.signFields.keys.first() == "address")

        // 信封的 gzip 明文键一个不少：键序不进签名，内容才是。
        val envelope = JsonParser.parseString(first.envelopeJson).asJsonObject
        for (key in listOf("run_data", "laps_json", "segment_json", "fixed_point_json", "step_freq_json", "speed_json")) {
            plain(envelope, key)
        }
    }

    /**
     * The empty series case: a run shorter than 10 seconds has no rows, and both implementations
     * have to send `[]` for both columns rather than omit them.
     */
    @Test
    fun aRunWithoutTenSecondRowsStillBuildsOnTheDevice() {
        val input = runInput().copy(stepsPerTenSec = emptyList(), speedPerTenSec = emptyList())
        val core = RunReportBuilder.build(input, RRID)
        assertNotNull("core did not answer for an empty series", core)
        assertEquals(
            "step_freq_json",
            "[]",
            plain(JsonParser.parseString(core!!.envelopeJson).asJsonObject, "step_freq_json"),
        )
    }

    // ---- fixture -------------------------------------------------------------

    /**
     * A run the phone could have produced: GCJ-02 fixes at the 5 s cadence, six complete 10-second
     * windows, one segment switch (`timeIntervalSeconds = 30`), a checkpoint and a fence. Small
     * enough to read, complete enough that every branch of the packet builder runs (rows, laps,
     * segments, five points).
     */
    private fun runInput(): RunReportInput {
        val start = 1_730_999_000_000L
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
        return RunReportInput(
            uuid = "3f1c9b7a-2d4e-4c8a-9b6f-1e2d3c4b5a69",
            uid = 107_241,
            unid = 3_182,
            startMillis = start,
            stopMillis = start + 60_000,
            runDurationMillis = 60_000,
            samples = samples,
            distanceMeters = 250.0,
            totalSteps = 102,
            address = "广东省深圳市南山区",
            fivePoints = listOf(
                RunFivePoint(
                    id = 66_001,
                    name = "体育馆东门",
                    gcj02 = GeoPoint(30.5002, 114.4002, CoordinateSystem.GCJ02),
                    isFixed = true,
                    passed = true,
                    position = 0,
                ),
            ),
            geoFencesJson = "[]",
            runAreaId = 91,
            selDistance = 1_500,
            policy = 1,
            selRunTime = 600,
            timeIntervalSeconds = 30,
            stepsPerTenSec = windows.map { it.first },
            speedPerTenSec = windows.map { it.second },
            unqualifiedRate = 30,
            openTimeInterval = true,
            stepBottom = 10.0,
            intervalStepModel = 0,
            speedStandard = 1,
            speedTop = 3.0,
            stepTop = 60,
        )
    }

    /**
     * 三角函数的位级对齐（`.agents/knowledge/core-abi-surface.md` §8 第 6 条）：设备上的 ART 与 core 的 `.so` 必须对同一对坐标给出
     * 同一个 f64。两边的 haversine 公式一样，但 `Math.cos`/`cos` 来自不同 libm：ART 是 bionic，
     * core 链接的是同一个 bionic，桌面 JVM 则是 HotSpot 的实现。所以这条只在设备上有意义，
     * 也正是它要钉的东西（JVM 单测里 `System.loadLibrary` 必然失败，比不了）。
     *
     * 判据是「相等」，不是某个字面 bits：JVM 侧 oracle（`core/src/report/rows.rs` 的
     * `haversine_matches_the_java_oracle_bit_for_bit`，`0x402a8710916b1b9f`）测的是桌面 JVM，
     * 与 ART 相差 2 ULP；跨平台的绝对值由那条测试和语料钉，设备上钉的是「core 与 ART 不打架」。
     *
     * 实测（AVD x86_64 API 36，2026-11-23）：两边同为 `0x402a8710916b1ba1`（13.26379827911825 m）。
     * aarch64 待真机：arm64 的 bionic `cos` 与 x86_64 的可以不同，而 core 与 ART 在真机上仍是同一个
     * libm，理论上仍相等，但没跑过就不算数。
     */
    @Test
    fun artTrigAndCoreAgreeOnThePinnedHaversineBits() {
        val from = GeoPoint(22.474531663857494, 113.41360107257938, CoordinateSystem.GCJ02)
        val to = GeoPoint(22.474604142169984, 113.41370359905383, CoordinateSystem.GCJ02)

        val javaMeters = GeoMath.distanceMeters(from, to)
        val javaBits = String.format("0x%016x", java.lang.Double.doubleToRawLongBits(javaMeters))
        val answer = JsonParser.parseString(
            NativeCore.haversineBits(
                """{"from":[${from.latitude},${from.longitude}],""" +
                    """"to":[${to.latitude},${to.longitude}]}""",
            ),
        ).asJsonObject
        val coreBits = answer.get("bits").asString

        assertEquals(
            "ART ($javaBits) and core ($coreBits) disagree on the pinned pair; " +
                "the same samples would count different totalDis metres",
            javaBits,
            coreBits,
        )
        assertEquals(
            "metres",
            javaMeters,
            answer.get("meters").asDouble,
            0.0,
        )
    }

    private fun plain(envelope: JsonObject, key: String): String {
        val bytes = Base64.getDecoder().decode(envelope[key].asString)
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private companion object {
        const val RRID = "parity-core-0001"
    }
}
