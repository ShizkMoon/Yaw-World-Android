package gh.shizkmoon.yawworld.ui.run

import gh.shizkmoon.yawworld.data.runarea.CampusZone
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.location.LocationFix
import gh.shizkmoon.yawworld.data.location.LocationPermission
import gh.shizkmoon.yawworld.data.location.LocationState
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.ui.run.components.StatusStripModel
import gh.shizkmoon.yawworld.ui.run.components.StripAction
import gh.shizkmoon.yawworld.ui.run.components.StripTone
import gh.shizkmoon.yawworld.ui.run.components.stripIsVisible
import gh.shizkmoon.yawworld.ui.run.components.UploadKind
import gh.shizkmoon.yawworld.ui.run.components.SecondaryNotice
import gh.shizkmoon.yawworld.ui.run.components.DotRole
import gh.shizkmoon.yawworld.ui.run.components.campusOf
import gh.shizkmoon.yawworld.ui.run.components.finishedSummary
import gh.shizkmoon.yawworld.ui.run.components.secondaryNotice
import gh.shizkmoon.yawworld.ui.run.components.metricValues
import gh.shizkmoon.yawworld.ui.run.components.runPill
import gh.shizkmoon.yawworld.ui.run.components.statusStripModel
import gh.shizkmoon.yawworld.ui.run.components.uploadPresentation
import gh.shizkmoon.yawworld.util.UploadCopy
import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /**
     * The run console now moves on springs and nothing else. A `keyframes` pulse or a bezier tween
     * is a fixed-length animation: it starts from rest every time, so an interrupted transition
     * stutters. The only durations left in `ui/run` are the hold's linear sweep, which is a progress
     * indicator rather than motion.
     */
    @Test
    fun theRunScreenMovesOnSpringsNotKeyframesOrBeziers() {
        val forbidden = listOf("keyframes(", "CubicBezierEasing", "FastOutSlowInEasing")
        sourceFiles().forEach { file ->
            // Doc comments are allowed to name what is banned (they explain why); only code counts.
            val code = stripComments(file.readText())
            forbidden.forEach { token ->
                assertFalse("${file.name} must not use $token: use YawMotion's six springs", code.contains(token))
            }
        }
        val controls = stripComments(sourceFiles().first { it.name == "RunControls.kt" }.readText())
        assertTrue("the primary control must enter on a spatial spring", controls.contains("YawMotion.fastSpatial()"))
        assertTrue("its fade must use the effects family", controls.contains("YawMotion.effects()"))
        // Zero-scroll is a red line and stays one: `animateContentSize` moves every sibling below it.
        sourceFiles().forEach { file ->
            assertFalse(
                "${file.name} must not use animateContentSize on the run console",
                stripComments(file.readText()).contains("animateContentSize"),
            )
        }
    }

    /**
     * C1/C3: the brand bar (product name + "第三方客户端" + channel badge) and the header line
     * ("老师 · 校区") are gone. The campus is on the page's TopAppBar, the coach is on 我的, and
     * the state is a pill floating on the map plus the button's own label. The old header pill is
     * not coming back — it is `RunStatePill` now, at the map's top-left, and it only exists while
     * the run is live.
     */
    @Test
    fun theBrandBarAndHeaderLineAreGoneAndTheStateFloatsOnTheMap() {
        val screen = stripComments(sourceFiles().first { it.name == "RunScreen.kt" }.readText())
        assertTrue("the run page carries its own app bar", screen.contains("RunTopBar("))
        val allRunSources = sourceFiles().joinToString("\n") { stripComments(it.readText()) }
        listOf("RunHeader(", "headerLine(", "RunStatusPill", "run_status_pill", "run_header").forEach { gone ->
            assertFalse("$gone must not come back to the run console", allRunSources.contains(gone))
        }
        assertFalse(
            "the deleted header helper must not survive as dead code",
            sourceFiles().any { it.name == "RunHeader.kt" },
        )
        // The pill floats over the map, inside the map's Box, at top-start.
        assertTrue("the pill stays on the console", screen.contains("RunStatePill("))
        val box = screen.substringAfter("testTag(\"campus_map\")").substringBefore("RunMetrics(")
        assertTrue("the pill is aligned inside the map box", box.contains("Alignment.TopStart"))
    }

    /**
     * 准备 / 已完成 were the AI-flavoured labels: the button already says 开始跑步 and 开始下一次,
     * and at those two moments nothing is moving that a floating word could explain. RUNNING and
     * PAUSED are the two states a silent console cannot say by itself.
     */
    @Test
    fun theStatePillOnlyExistsWhileTheRunIsLive() {
        assertNull("IDLE is the button's label, not a pill", runPill(RunStatus.IDLE))
        assertNull("FINISHED is the button's label, not a pill", runPill(RunStatus.FINISHED))
        assertEquals("进行中", runPill(RunStatus.RUNNING)?.text)
        assertEquals(DotRole.PRIMARY, runPill(RunStatus.RUNNING)?.dotRole)
        assertEquals("已暂停", runPill(RunStatus.PAUSED)?.text)
        assertEquals(DotRole.SECONDARY, runPill(RunStatus.PAUSED)?.dotRole)
    }

    /**
     * The panel floats over the page as a Material 3 `ElevatedCard`: the console column stops
     * `PANEL_FLOAT_GAP` above the bottom edge, `CARD_GAP` of page colour sits between the map and
     * the card, and every corner is `MaterialTheme.shapes.large`. A hand-written radius or shadow
     * here is how the old skin crept back in.
     *
     * The gesture inset is **not** the panel's. `Scaffold` reserves it in the bottom-bar slot while
     * a run hides the tabs (`YawWorldApp`), and the panel already sits inside that padding. The
     * panel used to pad by `navigationBarsPadding` as well, which doubled it: the console rode one
     * gesture bar too high and its button landed under the system pill.
     */
    @Test
    fun theBottomPanelFloatsAsACardAndDoesNotClaimTheGestureInsetTwice() {
        val screen = stripComments(sourceFiles().first { it.name == "RunScreen.kt" }.readText())
        assertTrue(
            "the panel is an M3 card, not a bare Surface with a hand-drawn shadow",
            screen.contains("ElevatedCard("),
        )
        assertTrue(
            "its corners come from the theme, not from a radius literal",
            screen.contains("shape = MaterialTheme.shapes.large"),
        )
        assertFalse(
            "a radius literal on the run page is a second shape language",
            screen.contains("RoundedCornerShape("),
        )
        assertTrue(
            "the float distance is the page's own, and it clears the gesture bar Scaffold reserved",
            screen.contains("bottom = PANEL_FLOAT_GAP"),
        )
        assertTrue(
            "the gap to the map is the console's card gap",
            screen.contains("top = CARD_GAP"),
        )
        assertFalse(
            "the shell reserves the inset while the tabs are hidden; padding again doubles it",
            screen.contains("navigationBarsPadding"),
        )

        // The other half of the rule lives in the shell, so it is pinned from the file it lives in.
        val shell = listOf(
            File("src/main/java/gh/shizkmoon/yawworld/ui/YawWorldApp.kt"),
            File("app/src/main/java/gh/shizkmoon/yawworld/ui/YawWorldApp.kt"),
            File("../app/src/main/java/gh/shizkmoon/yawworld/ui/YawWorldApp.kt"),
        ).firstOrNull { it.isFile }
            ?.readText()
            ?.let(::stripComments)
        assertTrue("the shell file must be readable from the test's working directory", shell != null)
        assertTrue(
            "with the tabs hidden the shell has to reserve the gesture inset itself",
            shell!!.contains("windowInsetsBottomHeight(WindowInsets.navigationBars)"),
        )

        assertFalse(
            "the strip is a floating card by definition; no arrangement flag is left to pass",
            screen.contains("floating ="),
        )
        val strip = stripComments(sourceFiles().first { it.name == "RunStatus.kt" }.readText())
        assertFalse(
            "a second, in-flow arrangement is the dead branch this pins shut",
            strip.contains("floating: Boolean"),
        )
        assertTrue(
            "the strip is a raised container in the same shape language as the cards",
            strip.contains("shape = MaterialTheme.shapes.large"),
        )
        assertTrue(
            "the strip is composed inside the map's box, not in a band above it",
            screen.substringAfter("testTag(\"campus_map\")").substringBefore("RunMetrics(")
                .contains("FloatingStatusStrip("),
        )
    }

    /** C5: nothing on the run page's main path is 11 sp. labelSmall is dense-list material only. */
    @Test
    fun theRunConsoleUsesNoLabelSmall() {
        sourceFiles().forEach { file ->
            assertFalse(
                "${file.name} places 11 sp text on the main path",
                stripComments(file.readText()).contains("labelSmall"),
            )
        }
    }

    /**
     * The strip's height rule, pinned because getting it wrong once cost the map the whole screen:
     * the one-line slot under the button was `fillMaxSize` inside the console column, so the map's
     * `weight(1f)` divided zero and the map was handed a 0 dp surface — a blank card with no
     * error anywhere. The slot is a fixed height now, and the strip
     * itself may not duplicate a blocker that the slot already states.
     */
    @Test
    fun theProblemStripIsZeroHeightUnlessThereIsAProblemItAloneCanState() {
        val ready = RunUiState(permission = LocationPermission.GRANTED, checkpointsTotal = 3)
        val healthy = StatusStripModel("顺序打卡 · ±5 m", StripTone.SUCCESS, StripAction.NONE)
        assertFalse("a healthy run shows no strip", stripIsVisible(healthy, null))

        val idle = StatusStripModel("顺序打卡 · 等待定位", StripTone.NORMAL, StripAction.NONE)
        assertFalse("an idle sentence is not a problem", stripIsVisible(idle, null))
        val loading = idle.copy(text = "正在加载跑步范围…", loading = true)
        assertTrue("the spinner is the only signal a refresh is running", stripIsVisible(loading, null))

        val error = StatusStripModel("不在有效跑步时间内", StripTone.ERROR, StripAction.RETRY_ZONE)
        assertTrue("a chain error keeps the strip", stripIsVisible(error, secondaryNotice(ready, null)))

        // The blocker under the button wins the sentence; the strip would be its second copy.
        val denied = RunUiState(permission = LocationPermission.DENIED, checkpointsTotal = 3)
        val permission = StatusStripModel("需要定位权限", StripTone.WARNING, StripAction.REQUEST_PERMISSION)
        assertFalse(
            "the permission line under the button already says it",
            stripIsVisible(permission, secondaryNotice(denied, null)),
        )
        val serviceOff = ready.copy(locationState = LocationState.ServiceDisabled)
        val off = StatusStripModel("系统定位已关闭", StripTone.WARNING, StripAction.OPEN_SETTINGS)
        assertFalse(
            "the system-location line under the button already says it",
            stripIsVisible(off, secondaryNotice(serviceOff, null)),
        )
    }

    /** The slot is one line tall; a `fillMaxSize` AnimatedContent in it starves the map's weight. */
    @Test
    fun theSecondarySlotIsExactlyOneLineTall() {
        val code = stripComments(sourceFiles().first { it.name == "RunControls.kt" }.readText())
        assertTrue(
            "the notice slot must set an explicit height",
            code.contains(".height(SECONDARY_SLOT_HEIGHT)"),
        )
    }

    /**
     * C3.5: one sentence under the button, or none. The cases are mutually exclusive by
     * construction — the start blocker wins, the teacher note never joins it, and a live run with
     * nothing to say renders no line at all.
     */
    @Test
    fun theConsoleNeverShowsTwoSecondarySentencesAtOnce() {
        val granted = LocationPermission.GRANTED
        // A startable console: a grant, points on the map and no chain error.
        val ready = RunUiState(permission = granted, checkpointsTotal = 3)
        val unbound = secondaryNotice(ready, teacher = null)
        assertEquals(SecondaryNotice.Kind.BIND_TEACHER, unbound?.kind)
        assertEquals(SecondaryNotice.UNBOUND, unbound?.text)
        assertEquals("去绑定", unbound?.actionLabel)

        val denied = secondaryNotice(
            RunUiState(permission = LocationPermission.DENIED),
            teacher = null,
        )
        assertEquals("a blocker replaces the note instead of stacking on it", SecondaryNotice.Kind.PERMISSION, denied?.kind)
        assertEquals("去允许", denied?.actionLabel)

        assertNull(
            "a live button with a bound coach has nothing to say",
            secondaryNotice(ready, teacher = teacher()),
        )
        assertNull(
            "a running console owns no secondary line",
            secondaryNotice(ready.copy(status = RunStatus.RUNNING), teacher = null),
        )
        // A zone that fails to load is the strip's sentence; the note must not answer a different
        // question in the same 40 dp.
        assertNull(
            "a blocked start is the strip's business",
            secondaryNotice(
                ready.copy(zoneError = "不在有效跑步时间内"),
                teacher = null,
            ),
        )
        // FINISHED reports the upload result, and that is the only line it gets.
        val finished = secondaryNotice(
            RunUiState(status = RunStatus.FINISHED, samples = listOf(trackSample())),
            teacher = null,
        )
        assertEquals(SecondaryNotice.Kind.UPLOAD, finished?.kind)
        assertEquals(UploadCopy.STATUS_LOCAL_ONLY, finished?.text)
    }

    /**
     * 「只有大致位置」与「永久拒绝」属于同一类：应用内再问也改不了，只能去系统设置。文案短，
     * 因为「去设置」已经说了一半（详细说法在 `RunViewModel.COARSE_ONLY_MESSAGE`）。
     */
    @Test
    fun aCoarseOnlyGrantSendsTheRunnerToTheSystemSettings() {
        val notice = secondaryNotice(
            RunUiState(permission = LocationPermission.GRANTED_COARSE),
            teacher = null,
        )
        assertEquals(SecondaryNotice.Kind.PERMISSION, notice?.kind)
        assertEquals(SecondaryNotice.COARSE_ONLY, notice?.text)
        assertEquals("去设置", notice?.actionLabel)
    }

    /**
     * 结束 and 放弃 used to be two 40 dp text buttons side by side under the primary control: under
     * the 48 dp touch-target floor, a thumb-width apart, and both reachable mid-stride. 结束 is now
     * a hold on the primary button and 放弃 only exists inside the finish dialog, so neither tag
     * may reappear on the console.
     *
     * The hold is pinned structurally as well: one `awaitEachGesture` (a `combinedClickable` on a
     * Button means two clickables and every long press would also fire a click), and an
     * `onLongClick` semantics action so the gesture is not pointer-only.
     */
    @Test
    fun theConsoleEndsARunByHoldingAndKeepsAbandonInsideTheDialog() {
        val code = stripComments(sourceFiles().first { it.name == "RunControls.kt" }.readText())
        assertFalse("结束 must not be a text button on the console", code.contains("run_finish"))
        assertFalse("放弃 must not be reachable from the console", code.contains("run_abandon"))
        assertTrue("the hold must be one gesture pipeline", code.contains("awaitEachGesture"))
        assertFalse("a combinedClickable would double-fire", code.contains("combinedClickable"))
        assertTrue("screen readers need a long-click action", code.contains("onLongClick"))
    }

    /** Drop `//` line comments and `/* … */` blocks so a ban only applies to executable code. */
    private fun stripComments(text: String): String {
        val out = StringBuilder()
        var inBlock = false
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                inBlock -> if (trimmed.contains("*/")) inBlock = false
                trimmed.startsWith("/*") -> if (!trimmed.contains("*/")) inBlock = true
                trimmed.startsWith("//") || trimmed.startsWith("*") -> Unit
                else -> out.appendLine(line)
            }
        }
        return out.toString()
    }

    @Test
    fun theRootIsAPlainColumn() {
        val screen = sourceFiles().first { it.name == "RunScreen.kt" }.readText()
        val root = screen.substringAfter("fun RunScreen(")
        assertTrue(root.contains("Column("))
        assertFalse(root.substringBefore("RunTopBar(").contains("Lazy"))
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
    }

    /**
     * 点位 is not a console metric any more: the route draws it, the finish dialog reports it and
     * the status sheet has its row. A row of three equal cells made 距离 and 点位 the same size.
     */
    @Test
    fun theConsoleShowsTwoSecondaryMetricsAndAPointsTallyIsNotOneOfThem() {
        val metrics = stripComments(sourceFiles().first { it.name == "RunMetrics.kt" }.readText())
        assertTrue("时长 stays", metrics.contains("\"metric_time\""))
        assertTrue("配速 stays", metrics.contains("\"metric_pace\""))
        assertFalse("点位 left the console", metrics.contains("metric_points"))
        assertFalse("its wording must not survive either", metrics.contains("SmallMetric(\"点位\""))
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

    /**
     * A 5 s / 30 m run is below `OutdoorRunViewModel.finishRun`'s 30 s / 100 m bound, so the
     * official client builds no packet for it and our queue refuses it too: the panel must not
     * promise a retry. A row that already has a snapshot (sent by an older build) is still the
     * queue's business, and a build with no upload channel was never queued at all.
     */
    @Test
    fun aRunBelowTheOfficialBoundIsNotReportedAsQueued() {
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
        val untouched = uploadPresentation(RunUiState(uploadSupported = true, lastRun = tiny))
        assertEquals(UploadKind.TOO_SHORT, untouched.kind)
        assertEquals(UploadCopy.STATUS_TOO_SHORT, untouched.text)
        assertFalse(untouched.showRetry)
        assertEquals(UploadCopy.STATUS_TOO_SHORT.length <= UploadCopy.MAX_STATUS_CHARS, true)

        // Already attempted by an older build: the snapshot exists, so the queue's state is the
        // truth and a retry is still offered.
        assertEquals(
            UploadKind.PENDING,
            uploadPresentation(
                RunUiState(
                    uploadSupported = true,
                    upload = UploadState.PENDING,
                    lastRun = tiny.copy(
                        upload = RunUploadSnapshot(
                            uuid = "u-short",
                            state = UploadState.PENDING,
                            startedAtEpochMillis = 0,
                            stoppedAtEpochMillis = 0,
                            selDistance = 1500,
                            policy = 1,
                        ),
                    ),
                ),
            ).kind,
        )
        assertEquals(
            UploadKind.LOCAL_ONLY,
            uploadPresentation(RunUiState(uploadSupported = false, lastRun = tiny)).kind,
        )
    }

    /**
     * P0-2: a state with no upload support has no queue behind it, so "待上传（会自动重试）" was a
     * promise nothing could keep. It must say the record stayed on the phone, and the retry
     * affordance must not exist.
     *
     * The demo build this was written for is gone (2026-11-24), but `uploadSupported = false` is
     * still a reachable state — a test harness that injects no queue, and a device where the
     * upload gateway could not be built. The rule it pins is about that state, not about demo mode.
     */
    @Test
    fun aRunWithNoUploadChannelSaysTheRecordIsLocalInsteadOfPretendingToQueueIt() {
        val local = uploadPresentation(RunUiState(samples = listOf(trackSample())))
        assertEquals(UploadKind.LOCAL_ONLY, local.kind)
        assertEquals(UploadCopy.STATUS_LOCAL_ONLY, local.text)
        // One line only: no second sentence under the label.
        assertEquals(null, local.message)
        assertFalse(local.isError)
        assertFalse("nothing to retry without a queue", local.showRetry)
        assertFalse(local.text.contains("待上传"))
        assertFalse(local.text.contains("重试"))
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
        )
        // A finished run that never got a fix, with no upload channel (no queue → 未上传).
        val finishedNoFix = statusStripModel(
            RunUiState(
                status = RunStatus.FINISHED,
                policyMode = RunMode.SEQUENCE,
                zone = zone,
                permission = LocationPermission.GRANTED,
                locationState = LocationState.Idle,
            ),
        )
        assertEquals("本次已完成", finishedNoFix.text)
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
        assertEquals("本次已完成", finishedUploaded.text)
        assertFalse(
            "upload belongs to the line above the button, not to the strip",
            finishedUploaded.text.contains(UploadCopy.WORD_UPLOADED),
        )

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

    /**
     * The finished strip states the run and stops. Upload has its own line directly above the
     * button; repeating it here put the same fact on two lines 40 dp apart.
     */
    @Test
    fun theFinishedStripSaysTheRunIsDoneAndLeavesUploadToItsOwnLine() {
        assertEquals("本次已完成", finishedSummary())
        assertFalse(finishedSummary().contains("上传"))
        assertFalse(finishedSummary().contains("待上传"))
        val model = statusStripModel(
            RunUiState(
                status = RunStatus.FINISHED,
                uploadSupported = true,
                upload = UploadState.UPLOADED,
            ),
        )
        assertEquals("本次已完成", model.text)
    }

    /** The campus half of a zone name is what the app bar shows; the university prefix is cut. */
    @Test
    fun theCampusIsTheOnlyPartOfTheZoneNameTheAppBarShows() {
        assertEquals("南山操场", campusOf("南山操场"))
        assertEquals("东湖校区", campusOf("江城大学·东湖校区"))
        assertEquals("东湖校区", campusOf("江城大学 · 东湖校区"))
        assertNull("no session means no title", campusOf(null))
        assertNull(campusOf("  "))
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

    private fun teacher() = Teacher(
        id = "t-lin-zhixia",
        name = "陈屿",
        title = "教授",
        className = "体适能1班",
    )

    private fun trackSample() = TrackSample(
        point = GeoPoint(30.0000, 120.0000, CoordinateSystem.GCJ02),
        timestampMillis = 0,
        accuracyMeters = 5f,
    )

    private fun sourceFiles(): List<File> {
        val roots = listOf(
            File("src/main/java/gh/shizkmoon/yawworld/ui/run"),
            File("app/src/main/java/gh/shizkmoon/yawworld/ui/run"),
            File("../app/src/main/java/gh/shizkmoon/yawworld/ui/run"),
        )
        val root = roots.firstOrNull { it.isDirectory } ?: return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }
}
