package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「写真数」改动（`count`/`bdG`/`radius`/`bdS`）**只改这四个行字段**：距离、签名、10 秒行、行数
 * 一律逐字节不变。
 *
 * 金标是在改动**之前**用同一份输入跑 [RunReportBuilder.build] 抓下来的（2026-11-02），
 * 不是本测试自己的算术。比对方式：每个行对象删掉那四个键后重新序列化，与金标逐字节相等；
 * 其余产物（签名、原始签名、31 个签名字段、`distanceMeters`、`step_freq_json`、
 * `speed_json`、对象键）直接比字符串。
 *
 * 输入刻意覆盖改动可能波及的所有分支：一条被拒行（`type = -1`）、一条恢复基线行
 * （`startsNewSegment`，`bdS` 必须归零）、一条 NaN 精度（`radius` 哨兵）、以及两个相同时间戳
 * （`segmentMilliseconds == 0`）。
 */
class RunReportRowFieldsInvarianceTest {
    private val samples = listOf(
        TrackSample(GeoPoint(30.5000, 114.4, CoordinateSystem.GCJ02), 1_761_792_000_000L, 5f, satellites = 12),
        TrackSample(GeoPoint(30.5009, 114.4, CoordinateSystem.GCJ02), 1_761_792_060_000L, Float.NaN, satellites = 9),
        TrackSample(
            GeoPoint(30.5018, 114.4, CoordinateSystem.GCJ02),
            1_761_792_120_000L,
            8f,
            rowType = TrackSample.TYPE_REJECTED,
        ),
        TrackSample(
            GeoPoint(30.5027, 114.4, CoordinateSystem.GCJ02),
            1_761_792_180_000L,
            7f,
            startsNewSegment = true,
            rowType = TrackSample.TYPE_RESUMED,
            satellites = 14,
        ),
        TrackSample(GeoPoint(30.5036, 114.4, CoordinateSystem.GCJ02), 1_761_792_240_000L, 6f, satellites = 15),
        TrackSample(GeoPoint(30.5045, 114.4, CoordinateSystem.GCJ02), 1_761_792_300_000L, 6f, satellites = 16),
    )

    private fun input() = RunReportInput(
        uuid = "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
        uid = 123456,
        unid = 3001,
        startMillis = 1_761_792_000_000L,
        stopMillis = 1_761_792_300_000L,
        runDurationMillis = 240_000L,
        samples = samples,
        distanceMeters = 1_234.56,
        totalSteps = 1_600,
        selDistance = 1_500,
        policy = 1,
        stepsPerTenSec = listOf(
            StepsPerTenSec(stepsNum = 16, beginTime = 0, endTime = 10_000, flag = 0, id = 0, queueNum = 0, state = 0),
            StepsPerTenSec(stepsNum = 15, beginTime = 10_000, endTime = 20_000, flag = 0, id = 0, queueNum = 0, state = 0),
        ),
        speedPerTenSec = listOf(
            SpeedPerTenSec(distance = 41.5, beginTime = 0, endTime = 10_000, flag = 0, id = 0, queueNum = 0, state = 0),
            SpeedPerTenSec(distance = 40.25, beginTime = 10_000, endTime = 20_000, flag = 0, id = 0, queueNum = 0, state = 0),
        ),
    )

    /** 本次改动允许变化的键。少一个都算回归。 */
    private val changedKeys = setOf("count", "bdG", "radius", "bdS")

    @Test
    fun theSignedNumbersAreByteIdenticalToThePreChangePacket() {
        val report = RunReportBuilder.build(input(), rrid = "0")

        assertEquals(1_234.56, report.distanceMeters, 0.0)
        assertEquals(240L, report.durationSeconds)
        // 2026-11-02 P9：`calorie` 从整场平均改成逐 10 秒累加，本 fixture 有 2 行
        // （41.5 m / 40.25 m @ 54 kg）→ 3 kcal（不是旧值 51）。两个哈希因此重抓；
        // 其余 30 个签名字段逐字节与旧金标相同。
        assertEquals("640366433b202fa405457776174c7200", report.signature)
        assertEquals("3f23a3ae4c5b1ea0e86e9a68d5cc6533", report.originalSign)
        assertEquals("run_data/2025103010/0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f.json", report.objectKey)

        // `totalDis` 与 10 秒行都是签名字段或信封内容，逐字节比对（值本身，不是本测试重算的）。
        assertEquals("1234", report.signFields["totalDis"])
        assertEquals("1234", report.signFields["validDis"])
        assertEquals("31", report.signFields["totalSteps"])
        assertEquals(GOLDEN_SIGN_FIELDS, report.signFields)

        val envelope = JsonParser.parseString(report.envelopeJson).asJsonObject
        assertEquals(GOLDEN_STEP_FREQ, envelope.get("step_freq_json").asString)
        assertEquals(GOLDEN_SPEED, envelope.get("speed_json").asString)
        assertEquals(GOLDEN_STEP_FREQ_TEXT, gunzip(envelope.get("step_freq_json").asString))
        assertEquals(GOLDEN_SPEED_TEXT, gunzip(envelope.get("speed_json").asString))
    }

    @Test
    fun everyRowKeepsItsPreChangeValueOutsideTheFourChangedKeys() {
        // `queueNum` 单独一行断言：没有 `timeInterval` 时官方不启用分段，号必须是 0，不是行号。
        val rowsWithQueueNum = JsonParser.parseString(
            JsonParser.parseString(RunReportBuilder.build(input(), rrid = "0").locJson)
                .asJsonObject.get("allLocJson").asString,
        ).asJsonArray
        assertEquals(
            "timeInterval=0 → 每一行 queueNum=0",
            List(GOLDEN_ROWS.size) { 0 },
            rowsWithQueueNum.map { it.asJsonObject.get("queueNum").asInt },
        )

        val report = RunReportBuilder.build(input(), rrid = "0")
        val rows = JsonParser.parseString(report.locJson)
            .asJsonObject.get("allLocJson").asString
            .let { JsonParser.parseString(it).asJsonArray }

        assertEquals("row count is part of the contract", GOLDEN_ROWS.size, rows.size())
        rows.forEachIndexed { index, element ->
            val row = element.asJsonObject
            assertTrue("row $index must still carry the changed keys", row.keySet().containsAll(changedKeys))
            row.keySet().filter { it in changedKeys }.forEach { row.remove(it) }
            assertEquals("row $index outside $changedKeys", GOLDEN_ROWS[index], row.toString())
        }
    }

    private fun gunzip(base64: String): String =
        GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(base64))).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    private companion object {
        /** 31 个签名字段，改动前后必须完全相同。 */
        val GOLDEN_SIGN_FIELDS: Map<String, String> = mapOf(
            "address" to "",
            "avgPower" to "305",
            "avgStepFreq" to "8",
            // P9 之后：两行 10 秒数据（41.5 m + 40.25 m）逐段累加 = 3 kcal；旧金标是整场平均的 51。
            "calorie" to "3",
            "complete" to "true",
            "errorCode" to "-999",
            "faceCheck" to "0",
            "geeToken" to "",
            "getPrize" to "false",
            "goalId" to "0",
            "policy" to "1",
            "selDistance" to "1500",
            "selRunTime" to "0",
            "selectedUnid" to "3001",
            "speed" to "3240",
            "sportType" to "1",
            "startTime" to "1761792000000",
            // Unchanged by the 2026-11-02 envelope/laps/avgStepFreq pass: `CreditRunPIml.java:527`
            // reads `OooO0oO()` → the uninitialised `OooOOOO` (0), so the signed status stays 0.
            "status" to "0",
            "stopTime" to "1761792300000",
            "themeId" to "-1",
            "totalAscent" to "0",
            "totalDis" to "1234",
            "totalSteps" to "31",
            "totalTime" to "240",
            "uid" to "123456",
            "unCompleteReason" to "0",
            "unauthorized" to "0",
            "useMobilityTools" to "0",
            "uuid" to "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f",
            "validDis" to "1234",
            "validTime" to "240",
        )

        /**
         * 改动前抓取的行，已删掉 `count`/`bdG`/`radius`/`bdS` 四个键。
         *
         * `queueNum` 的取值后来单独改过（行号 → 分析分段号，见 `AnalysisQueueNumTest` 与
         * `RunDataQueueNumTest`）：本输入没有 `timeInterval`（= 0，分段不启用），官方口径下每一行
         * 都是 0，所以这里已把旧的行号金标改成同样的 0；它仍逐字节参与比对，不再是豁免键。
         *
         * `stepDistance` 也单独改过（2026-11-02，P4：累计步数×0.7 → 官方 `Oooo00O` 的累计位移
         * 累加器）。本输入每一跳都在前进、没有负 hop、没有伪步补偿，官方算法下整列恒 0.0，
         * 旧金标 373.1 / 746.9 / 1120.0 已按新算法重抓；它同样仍逐字节参与比对。
         * 这一列不变量本身由 `RunReportBuilderStepDistanceTest` 覆盖。
         */
        val GOLDEN_ROWS: List<String> = listOf(
            "{\"avgSpeed\":0.0,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:40:00\",\"id\":0,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":0.0,\"state\":1,\"stepDistance\":0.0,\"totalDis\":0.0,\"totalTime\":0,\"type\":5,\"validDis\":0.0,\"validTime\":0}",
            "{\"avgSpeed\":1.67,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5009,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:41:00\",\"id\":1,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":9.99,\"state\":1,\"stepDistance\":0.0,\"totalDis\":411.52,\"totalTime\":48,\"type\":0,\"validDis\":411.52,\"validTime\":48}",
            "{\"avgSpeed\":0.0,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5018,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:42:00\",\"id\":2,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":0.0,\"state\":1,\"stepDistance\":0.0,\"totalDis\":411.52,\"totalTime\":96,\"type\":-1,\"validDis\":411.52,\"validTime\":96}",
            "{\"avgSpeed\":0.0,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5027,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:43:00\",\"id\":3,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":0.0,\"state\":1,\"stepDistance\":0.0,\"totalDis\":411.52,\"totalTime\":144,\"type\":8,\"validDis\":411.52,\"validTime\":144}",
            "{\"avgSpeed\":1.67,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5036,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:44:00\",\"id\":4,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":9.99,\"state\":1,\"stepDistance\":0.0,\"totalDis\":823.04,\"totalTime\":192,\"type\":0,\"validDis\":823.04,\"validTime\":192}",
            "{\"avgSpeed\":1.67,\"bdA\":0.0,\"bdD\":0.0,\"coorType\":\"gcj02\",\"dtr\":0.0,\"flag\":1761792000000,\"gLat\":30.5045,\"gLng\":114.4,\"gainTime\":\"2025-10-30 10:45:00\",\"id\":5,\"im\":\"\",\"lat\":-1.0,\"lng\":-1.0,\"locType\":0,\"locationId\":\"\",\"mp\":\"\",\"queueNum\":0,\"ra\":\"\",\"speed\":9.99,\"state\":1,\"stepDistance\":0.0,\"totalDis\":1234.56,\"totalTime\":240,\"type\":6,\"validDis\":1234.56,\"validTime\":240}"
        )

        const val GOLDEN_STEP_FREQ = "H4sIAAAAAAAA/4uuViouSS0o9ivNVbIyNNNRSkpNz8wLycxNVbIy0FFKzUuBsA0NgEBHKS0nMR0skZtY4ZKZlgZk64F4mXkQHkgZSCCxLB1JurgksQRiXmFpamkq2C4gJzMFSNXqoLjAFMUFUFvhrjCimStiAUXld6QJAQAA"
        const val GOLDEN_SPEED = "H4sIAAAAAAAA/4uuVkrJLC5JzEtOVbIyMdQz1VFKSk3PzAvJzAUKGOgopealQNiGBkCgo5SWk5gOlgBqKoEoKSxNLU31K80FczJTgFStDoqxBnpGqOZCzYKbbUSK2bEA8NPak7QAAAA="
        const val GOLDEN_STEP_FREQ_TEXT = "[{\"stepsNum\":16,\"beginTime\":0,\"endTime\":10000,\"flag\":0,\"maxDiff\":0.0,\"minDiff\":1000.0,\"avgDiff\":0.0,\"state\":0,\"queueNum\":0,\"id\":0},{\"stepsNum\":15,\"beginTime\":10000,\"endTime\":20000,\"flag\":0,\"maxDiff\":0.0,\"minDiff\":1000.0,\"avgDiff\":0.0,\"state\":0,\"queueNum\":0,\"id\":0}]"
        const val GOLDEN_SPEED_TEXT = "[{\"distance\":41.5,\"beginTime\":0,\"endTime\":10000,\"flag\":0,\"state\":0,\"queueNum\":0,\"id\":0},{\"distance\":40.25,\"beginTime\":10000,\"endTime\":20000,\"flag\":0,\"state\":0,\"queueNum\":0,\"id\":0}]"
    }
}
