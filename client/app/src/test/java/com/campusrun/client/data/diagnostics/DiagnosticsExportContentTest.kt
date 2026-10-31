package com.campusrun.client.data.diagnostics

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.session.RunSessionState
import com.campusrun.client.data.run.session.RunSessionStatus
import com.campusrun.client.data.run.track.CheckpointState
import com.campusrun.client.data.run.track.TrackSample
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the export file looks like, minus the Android pieces (`Build`, `FileProvider`, clipboard).
 *
 * The header has to be enough for triage and nothing more: build, device, Android version, timezone,
 * record count — no account, no uid, no track. These assertions are the desensitisation check the
 * brief asks for, expressed as code so a future header field cannot quietly add a phone number.
 */
class DiagnosticsExportContentTest {

    private fun text(
        snapshot: String = "",
        version: String = "0.2.0-debug (2)",
        isDebug: Boolean = false,
        isDemo: Boolean = false,
        model: String = "Xiaomi 23127PN0CC",
        release: String = "15",
        sdk: Int = 35,
        timezone: String = "Asia/Shanghai",
        records: Int = 3,
        fullLog: String = "",
        sessionLine: String = "",
    ) = DiagnosticsExport.buildExportText(
        snapshot = snapshot,
        version = version,
        isDebug = isDebug,
        isDemo = isDemo,
        deviceModel = model,
        androidRelease = release,
        sdkInt = sdk,
        timezone = timezone,
        recordCount = records,
        exportedAt = "2026-10-31 19:30:00",
        fullLog = fullLog,
        sessionLine = sessionLine,
    )

    @Test
    fun theHeaderNamesTheBuildAndTheDeviceButNothingAboutTheAccount() {
        val header = text(snapshot = DiagnosticsStore.snapshot())

        assertTrue(header.contains("版本: 0.2.0-debug (2)"))
        assertTrue(header.contains("构建: release"))
        assertTrue(header.contains("渠道: Live"))
        assertTrue(header.contains("设备: Xiaomi 23127PN0CC"))
        assertTrue(header.contains("Android: 15 (API 35)"))
        assertTrue(header.contains("时区: Asia/Shanghai"))
        assertTrue(header.contains("本机记录: 3 条"))
        assertTrue(header.contains("导出时间: 2026-10-31 19:30:00"))

        // "不含令牌/手机号/坐标/响应体" appears in the section heading on purpose: it tells the
        // runner (and whoever they send this to) what the file does not hold. Only real values and
        // account fields are forbidden here. The patterns are deliberately specific: a bare
        // "uid=" would match the heading's own "不含令牌…" text and pin nothing.
        listOf(
            "\"token\"",
            "token=",
            "uid=42",
            "latitude",
            "longitude",
            "13800138000",
            "学号:",
        ).forEach { forbidden ->
            assertFalse("export must not contain $forbidden", header.contains(forbidden, ignoreCase = true))
        }
    }

    @Test
    fun aDemoBuildSaysSoInTheChannelLine() {
        assertTrue(text(isDemo = true).contains("渠道: 本地演示（未配置服务器）"))
    }

    @Test
    fun anEmptyStoreSaysSoInsteadOfLeavingASilentGap() {
        assertTrue(text(snapshot = "").contains("（没有日志：本进程还没有写入关键事件"))
    }

    @Test
    fun theFullLogComesFirstThenTheSessionStateThenTheSummary() {
        // Each section answers a different question, and the order is the triage order: what
        // happened, where it ended, what the app decided. A future edit that reorders these turns
        // the first 40 lines of a pasted export into the wrong evidence.
        val body = text(
            snapshot = "10-31 20:47:18 I WireLog ← 404",
            fullLog = "11-01 09:00:00.001 I RunSession: start",
            sessionLine = "状态=IDLE（没有进行中的跑步）",
        )

        val full = body.indexOf("全量日志")
        val session = body.indexOf("会话状态")
        val summary = body.indexOf("最近事件摘要")
        assertTrue("all three headings present", full >= 0 && session >= 0 && summary >= 0)
        assertTrue("full log first", full < session)
        assertTrue("session before summary", session < summary)
        assertTrue(body.contains("11-01 09:00:00.001 I RunSession: start"))
        assertTrue(body.contains("10-31 20:47:18 I WireLog ← 404"))
    }

    @Test
    fun theFullLogHeadingSaysHowManyLinesAndWhatItDoesNotHold() {
        // The export keeps the newest EXPORT_FULL_LOG_LINES; the heading must say that, not the
        // collector's 2 MB cap, or a reader thinks a short file means the app lost its history.
        val heading = text().lines().first { it.startsWith("全量日志") }

        assertTrue(heading, heading.contains("最近 ${DiagnosticsExport.EXPORT_FULL_LOG_LINES} 行"))
        assertTrue(heading, heading.contains("不含令牌/手机号/学号/坐标/响应体"))
    }

    @Test
    fun theSectionHeadingSaysHowManySummaryLinesTheExportCarries() {
        val heading = text().lines().first { it.startsWith("最近事件摘要") }

        assertTrue(heading, heading.contains("最新 ${DiagnosticsExport.EXPORT_LOG_LINES} 条"))
    }

    @Test
    fun aMissingSessionAndFullLogSaySoInsteadOfLeavingABlankGap() {
        val body = text()

        assertTrue(body.contains("（没有全量日志：本进程还没有写下任何一行）"))
        assertTrue(body.contains("状态=未知"))
    }

    @Test
    fun theSessionLineCarriesTheCountersAndTheRecordCount() {
        val point = GeoPoint(30.5, 114.3, CoordinateSystem.GCJ02)
        val sample = TrackSample(point = point, timestampMillis = 0L, accuracyMeters = 5f)
        val line = SessionDiagnostics.summarize(
            RunSessionState(
                status = RunSessionStatus.PAUSED,
                distanceMeters = 1_234.0,
                samples = listOf(sample, sample),
                checkpoints = List(5) {
                    CheckpointState(id = it, name = "点$it", point = point, radiusMeters = 50.0)
                },
                serviceActive = true,
            ),
            recordCount = 2,
        )

        assertTrue(line, line.contains("状态=PAUSED"))
        assertTrue(line, line.contains("已跑=1.23 km"))
        assertTrue(line, line.contains("点数=2"))
        assertTrue(line, line.contains("过点=0/5"))
        assertTrue(line, line.contains("live=是"))
        assertTrue(line, line.contains("服务=active"))
        assertTrue(line, line.contains("本机记录=2 条"))
        // The state carries the samples; the rendered line must carry only their count.
        assertFalse(line, line.contains("30.5"))
        assertFalse(line, line.contains("114.3"))
    }
}
