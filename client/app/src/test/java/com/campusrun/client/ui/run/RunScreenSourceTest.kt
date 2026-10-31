package com.campusrun.client.ui.run

import com.campusrun.client.data.location.CampusZone
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.RunZoneData
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.run.RunMode
import com.campusrun.client.data.run.track.RunUploadSnapshot
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.UploadState
import com.campusrun.client.ui.run.components.StripAction
import com.campusrun.client.ui.run.components.StripTone
import com.campusrun.client.ui.run.components.UploadKind
import com.campusrun.client.ui.run.components.campusOf
import com.campusrun.client.ui.run.components.chainValue
import com.campusrun.client.ui.run.components.finishedSummary
import com.campusrun.client.ui.run.components.headerLine
import com.campusrun.client.ui.run.components.metricValues
import com.campusrun.client.ui.run.components.statusStripModel
import com.campusrun.client.ui.run.components.teacherHeadline
import com.campusrun.client.ui.run.components.uploadPresentation
import com.campusrun.client.util.UploadCopy
import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The zero-scroll rule is structural, so it is pinned at the source level before anything gets
 * rendered. A future edit that reaches for `LazyColumn` or `verticalScroll` fails here.
 */
class RunScreenSourceTest {
    @Test
    fun theRunScreenAndItsComponentsContainNoScrollContainer() {
        val files = sourceFiles()
        assertTrue("run sources not found: $files", files.isNotEmpty())
        val forbidden = listOf("LazyColumn", "LazyRow", "verticalScroll", "rememberScrollState")
        files.forEach { file ->
            val text = file.readText()
            forbidden.forEach { token ->
                assertFalse(
                    "${file.name} must not use $token on the zero-scroll run screen",
                    text.contains(token),
                )
            }
        }
    }

    @Test
    fun theRootIsAPlainColumn() {
        val screen = sourceFiles().first { it.name == "RunScreen.kt" }.readText()
        val root = screen.substringAfter("fun RunScreen(")
        assertTrue(root.contains("Column("))
        assertFalse(root.substringBefore("RunHeader(").contains("Lazy"))
    }

    @Test
    fun metricValuesUseTheSpecFormat() {
        val values = metricValues(
            RunUiState(
                status = RunStatus.RUNNING,
                elapsedMillis = 65_000,
                distanceMeters = 1_234.0,
                currentPaceSecondsPerKm = 312.0,
                checkpointsPassed = 3,
                checkpointsTotal = 5,
            ),
        )
        assertEquals("01:05", values.time)
        assertEquals("1.23", values.distance)
        assertEquals("5'12\"", values.pace)
        assertEquals("3/5", values.points)
    }

    @Test
    fun aZeroPaceRendersAsADashInsteadOfGarbage() {
        val values = metricValues(RunUiState())
        assertEquals("—", values.pace)
    }

    @Test
    fun theStripCarriesTheChainErrorAndRetryFirst() {
        val model = statusStripModel(
            RunUiState(
                zoneError = "不在有效跑步时间内",
                zoneLoading = true,
                permission = LocationPermission.DENIED,
            ),
        )
        // Loading wins while a refresh is running; the error returns once it fails again.
        assertTrue(model.loading)
        assertEquals(StripTone.NORMAL, model.tone)
    }

    @Test
    fun theStripOffersTheRightRetryForEachBlocker() {
        assertEquals(
            StripAction.RETRY_ZONE,
            statusStripModel(RunUiState(zoneError = "拿不到点位")).action,
        )
        assertEquals(
            StripAction.REQUEST_PERMISSION,
            statusStripModel(RunUiState(permission = LocationPermission.DENIED)).action,
        )
        assertEquals(
            StripAction.OPEN_SETTINGS,
            statusStripModel(
                RunUiState(permission = LocationPermission.DENIED_PERMANENTLY),
            ).action,
        )
    }

    @Test
    fun theChainLineNamesEveryStep() {
        val state = RunUiState(checkpointsTotal = 5, policyMode = com.campusrun.client.data.run.RunMode.RANDOM)
        assertEquals("跑法 ✓ → 围栏 · → 点位 ✓", chainValue(state))
    }

    @Test
    fun uploadCopyCoversPendingUploadedAndFailed() {
        assertEquals(
            UploadCopy.STATUS_PENDING,
            uploadPresentation(
                RunUiState(
                    uploadSupported = true,
                    upload = UploadState.PENDING,
                    samples = listOf(trackSample()),
                ),
            ).text,
        )
        assertEquals(
            UploadCopy.STATUS_UPLOADED,
            uploadPresentation(
                RunUiState(
                    uploadSupported = true,
                    upload = UploadState.UPLOADED,
                    samples = listOf(trackSample()),
                ),
            ).text,
        )
        val refused = uploadPresentation(
            RunUiState(
                uploadSupported = true,
                upload = UploadState.REFUSED,
                uploadMessage = "当前时间段不允许跑步",
                samples = listOf(trackSample()),
            ),
        )
        assertEquals(UploadCopy.STATUS_FAILED, refused.text)
        assertTrue(refused.isError)
        assertTrue(refused.showRetry)
        // The server's sentence goes to the sheet, never under the one-line label.
        assertEquals("当前时间段不允许跑步", refused.message)

        val exhausted = uploadPresentation(
            RunUiState(
                uploadSupported = true,
                upload = UploadState.PENDING,
                uploadExhausted = true,
                uploadMessage = "网络中断",
                samples = listOf(trackSample()),
            ),
        )
        assertEquals(UploadCopy.STATUS_FAILED, exhausted.text)
        assertTrue(exhausted.showRetry)
    }

    /**
     * The coordinator's constraint on the FINISHED panel: the upload area is one line of at most
     * [UploadCopy.MAX_STATUS_CHARS] characters, in every branch. A longer string on a 360 dp phone
     * either wraps (eating the gap above the nav bar) or ellipsises mid-word.
     */
    @Test
    fun everyFinishedUploadBranchIsASingleShortLine() {
        val branches = listOf(
            "pending" to RunUiState(
                uploadSupported = true,
                upload = UploadState.PENDING,
                samples = listOf(trackSample()),
            ),
            "uploaded" to RunUiState(
                uploadSupported = true,
                upload = UploadState.UPLOADED,
                samples = listOf(trackSample()),
            ),
            "refused" to RunUiState(
                uploadSupported = true,
                upload = UploadState.REFUSED,
                uploadMessage = "当前时间段不允许跑步",
                samples = listOf(trackSample()),
            ),
            "exhausted" to RunUiState(
                uploadSupported = true,
                upload = UploadState.PENDING,
                uploadExhausted = true,
                samples = listOf(trackSample()),
            ),
            "demo" to RunUiState(samples = listOf(trackSample())),
            "no track" to RunUiState(uploadSupported = true),
        )
        branches.forEach { (name, state) ->
            val text = uploadPresentation(state).text
            assertTrue(
                "$name: 「$text」 is ${text.length} chars, over ${UploadCopy.MAX_STATUS_CHARS}",
                text.length <= UploadCopy.MAX_STATUS_CHARS,
            )
            assertFalse("$name: 「$text」 must be one line", text.contains('\n'))
        }
    }

    /** A token run still has samples, so it is uploadable — only an empty track is not. */
    @Test
    fun aTinyRunIsStillUploadable() {
        val tiny = SavedRun(
            id = "r-tiny",
            startedAt = LocalDateTime.of(2026, 10, 31, 7, 0),
            endedAt = LocalDateTime.of(2026, 10, 31, 7, 0, 5),
            durationMillis = 5_000,
            distanceMeters = 30,
            checkpointsPassed = 0,
            checkpointsTotal = 3,
            coachName = "未绑定",
            zoneName = "江城大学 · 东湖校区",
            samples = listOf(trackSample()),
            upload = null,
        )
        assertEquals(
            UploadKind.PENDING,
            uploadPresentation(
                RunUiState(uploadSupported = true, upload = UploadState.PENDING, lastRun = tiny),
            ).kind,
        )
        assertEquals(
            UploadKind.LOCAL_ONLY,
            uploadPresentation(RunUiState(uploadSupported = false, lastRun = tiny)).kind,
        )
    }

    /**
     * P0-2: the demo build has no queue (`AppContainer.runUploadQueue` is null), so "待上传（会自动
     * 重试）" was a promise nothing could keep. It must say the record stayed on the phone, and the
     * retry affordance must not exist.
     */
    @Test
    fun aDemoBuildSaysTheRecordIsLocalInsteadOfPretendingToQueueIt() {
        val demo = uploadPresentation(RunUiState(samples = listOf(trackSample())))
        assertEquals(UploadKind.LOCAL_ONLY, demo.kind)
        assertEquals(UploadCopy.STATUS_LOCAL_ONLY, demo.text)
        // One line only: no second sentence under the label.
        assertEquals(null, demo.message)
        assertFalse(demo.isError)
        assertFalse("a demo build has nothing to retry", demo.showRetry)
        assertFalse(demo.text.contains("待上传"))
        assertFalse(demo.text.contains("重试"))
    }

    /**
     * P0-2, live side: a run with no samples never gets a snapshot (`RunUploadPacket.snapshotOf`
     * returns null) and is dropped by the queue, so it must not read as pending-with-retry.
     */
    @Test
    fun aRunWithNoTrackIsNeverReportedAsPending() {
        val live = uploadPresentation(RunUiState(uploadSupported = true))
        assertEquals(UploadKind.NO_TRACK, live.kind)
        assertEquals(UploadCopy.STATUS_NO_TRACK, live.text)
        assertFalse(live.showRetry)
        assertFalse(live.isError)

        // A stored run with no samples is the same statement even if a stale snapshot survived.
        val staleSnapshot = SavedRun(
            id = "r-empty",
            startedAt = LocalDateTime.of(2026, 10, 31, 7, 0),
            endedAt = LocalDateTime.of(2026, 10, 31, 7, 1),
            durationMillis = 60_000,
            distanceMeters = 0,
            checkpointsPassed = 0,
            checkpointsTotal = 3,
            coachName = "未绑定",
            zoneName = "江城大学 · 东湖校区",
            samples = emptyList(),
            upload = RunUploadSnapshot(
                uuid = "u1",
                state = UploadState.PENDING,
                startedAtEpochMillis = 0,
                stoppedAtEpochMillis = 0,
                selDistance = 2000,
                policy = 1,
            ),
        )
        val stored = uploadPresentation(
            RunUiState(uploadSupported = true, upload = UploadState.PENDING, lastRun = staleSnapshot),
        )
        assertEquals(UploadKind.NO_TRACK, stored.kind)
        assertFalse(stored.showRetry)
    }

    /** P1-2: the strip speaks in plain words; 顺序跑/随机跑 belong to the sheet only. */
    @Test
    fun theStripUsesPlainWordsInsteadOfModeJargon() {
        val running = statusStripModel(
            RunUiState(
                policyMode = RunMode.SEQUENCE,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Active(
                    fix = LocationFix(
                        point = GeoPoint(30.25, 120.12, CoordinateSystem.GCJ02),
                        accuracyMeters = 5f,
                        provider = "gps",
                        timestampMillis = 0,
                    ),
                ),
                accuracyMeters = 5f,
            ),
        )
        assertEquals("顺序打卡 · ±5 m", running.text)
        assertFalse(running.text.contains("顺序跑"))

        val zone = RunZoneData(
            zone = CampusZone(
                id = 1,
                name = "江城大学 · 东湖校区",
                boundary = emptyList(),
            ),
            checkpoints = emptyList(),
            isDemo = true,
        )
        val idle = statusStripModel(
            RunUiState(
                policyMode = RunMode.RANDOM,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("自由打卡 · 等待定位", idle.text)
        assertFalse(idle.text.contains("随机跑"))
        assertFalse(
            "the campus is in the header; the strip must not repeat it",
            idle.text.contains("东湖校区"),
        )

        val paused = statusStripModel(
            RunUiState(
                status = RunStatus.PAUSED,
                policyMode = RunMode.RANDOM,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("已暂停", paused.text)
        assertFalse(
            "the header already names the campus; the strip must not repeat it",
            paused.text.contains("东湖校区"),
        )
    }

    /**
     * Release-gate finding (c): the strip described the run *mode* in every state, so a finished
     * run with no fix read 「顺序打卡 · 等待定位」 and a paused one 「顺序打卡 · 已暂停」. A finished
     * run is not locating anything and the mode is sheet material; PAUSED is already the pill's
     * word, so the strip says it once and stops.
     */
    @Test
    fun theStripDescribesTheStateNotTheRunMode() {
        val zone = RunZoneData(
            zone = CampusZone(id = 1, name = "江城大学 · 东湖校区", boundary = emptyList()),
            checkpoints = emptyList(),
            isDemo = true,
        )
        // A finished run that never got a fix, in the demo build (no queue → 未上传).
        val finishedNoFix = statusStripModel(
            RunUiState(
                status = RunStatus.FINISHED,
                policyMode = RunMode.SEQUENCE,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("本次已完成 · 未上传", finishedNoFix.text)
        assertEquals(StripTone.NORMAL, finishedNoFix.tone)
        assertEquals(StripAction.NONE, finishedNoFix.action)

        // Live, the server has it: same sentence, the other word, taken from UploadCopy.
        val finishedUploaded = statusStripModel(
            RunUiState(
                status = RunStatus.FINISHED,
                policyMode = RunMode.SEQUENCE,
                permission = LocationPermission.GRANTED,
                uploadSupported = true,
                upload = UploadState.UPLOADED,
            ),
        )
        assertEquals("本次已完成 · 已上传", finishedUploaded.text)
        assertTrue(finishedUploaded.text.contains(UploadCopy.WORD_UPLOADED))

        val paused = statusStripModel(
            RunUiState(
                status = RunStatus.PAUSED,
                policyMode = RunMode.SEQUENCE,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("已暂停", paused.text)

        val idle = statusStripModel(
            RunUiState(
                status = RunStatus.IDLE,
                policyMode = RunMode.SEQUENCE,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("顺序打卡 · 等待定位", idle.text)

        val running = statusStripModel(
            RunUiState(
                status = RunStatus.RUNNING,
                policyMode = RunMode.SEQUENCE,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Acquiring,
            ),
        )
        assertEquals("正在获取 GPS 信号", running.text)

        // Mode jargon never appears on FINISHED/PAUSED, and no ended state promises a fix.
        listOf(finishedNoFix, finishedUploaded, paused).forEach { model ->
            listOf("顺序打卡", "自由打卡", "顺序跑", "随机跑", "等待定位", "正在获取").forEach { word ->
                assertFalse("「${model.text}」 must not contain $word", model.text.contains(word))
            }
        }
    }

    /** The strip's word for upload state is the same word the panel and the pill use. */
    @Test
    fun theFinishedStripBorrowsTheUploadWordsInsteadOfWritingItsOwn() {
        assertEquals("本次已完成 · 未上传", finishedSummary(uploaded = false))
        assertEquals("本次已完成 · 已上传", finishedSummary(uploaded = true))
        assertFalse(finishedSummary(uploaded = false).contains("待上传"))
    }

    /** P1-1: one header line, coach + campus, and the product name never appears a second time. */
    @Test
    fun theHeaderLineCarriesTheCoachAndTheCampusAndNothingElse() {
        assertEquals(
            "陈屿 老师 · 东湖校区",
            headerLine(teacherHeadline("陈屿"), campusOf("江城大学 · 东湖校区")),
        )
        assertEquals("未绑定老师", headerLine(teacherHeadline(null), campusOf(null)))
        assertEquals("未绑定老师 · 东湖校区", headerLine(teacherHeadline(null), "东湖校区"))
        assertFalse(headerLine(teacherHeadline(null), campusOf(null)).contains("校园跑"))
        // A zone name without the university prefix is used as-is instead of being cut apart.
        assertEquals("南山操场", campusOf("南山操场"))
        assertEquals("东湖校区", campusOf("江城大学·东湖校区"))
    }

    /**
     * P0-1: the old pages claimed the track never leaves the phone. They are channel-aware now, and
     * the demo sentence is allowed to say so ("不会上传") — what must never come back is the
     * unconditional claim that was shown to Live users too.
     */
    @Test
    fun theRunCopyNeverClaimsTheRecordStaysOnTheDeviceUnconditionally() {
        val banned = listOf(
            "只保存在本机",
            "仅在本机",
            "不上传服务器",
            "演示模式，不发送",
            "轨迹只保存在",
        )
        sourceFiles().forEach { file ->
            val text = file.readText()
            banned.forEach { copy ->
                assertFalse("${file.name} still contains legacy local-only copy: $copy", text.contains(copy))
            }
        }
    }

    private fun trackSample() = TrackSample(
        point = GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
        timestampMillis = 0,
        accuracyMeters = 5f,
    )

    private fun sourceFiles(): List<File> {
        val roots = listOf(
            File("src/main/java/com/campusrun/client/ui/run"),
            File("app/src/main/java/com/campusrun/client/ui/run"),
            File("../app/src/main/java/com/campusrun/client/ui/run"),
        )
        val root = roots.firstOrNull { it.isDirectory } ?: return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }
}
