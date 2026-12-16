package gh.shizkmoon.yawworld.ui.simulator

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.runarea.CheckpointBoard
import gh.shizkmoon.yawworld.data.runarea.SimulatorPointSource
import gh.shizkmoon.yawworld.data.runarea.RunFence
import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModNotPublishedException
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.data.run.upload.RunReport
import gh.shizkmoon.yawworld.data.run.upload.RunUploader
import gh.shizkmoon.yawworld.data.run.upload.SimulatorUpload
import gh.shizkmoon.yawworld.data.run.upload.UploadResult
import gh.shizkmoon.yawworld.data.session.UserSession
import gh.shizkmoon.yawworld.data.simulator.SimulatorParams
import gh.shizkmoon.yawworld.data.simulator.SimulatorParamsStore
import gh.shizkmoon.yawworld.data.account.AccountDomain
import gh.shizkmoon.yawworld.ui.run.MemoryAccountStore
import gh.shizkmoon.yawworld.ui.run.MemoryCampusStore
import gh.shizkmoon.yawworld.ui.run.FakeSessionRepository
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.campus.CampusDocument
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlin.math.roundToInt
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import gh.shizkmoon.yawworld.data.location.TestGeo

/**
 * The record page's plan → record plumbing: what it reads the run area and the school mod from,
 * what it does with the taps, and how the sim's answer becomes a saved record.
 *
 * The sim's own shape is covered by `SimulatorJsonTest` and the sim crate's own tests; here the
 * sim is fed canned answers because the real one is a `.so` the JVM test cannot load — which is
 * exactly the branch the page has to survive.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SimulatorViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now = 1_760_000_000_000L

    // ---- run area ---------------------------------------------------------

    @Test
    fun aStoredRunAreaPaintsTheFenceAndStillAsksForPoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 打卡点不缓存（2026-12-06 用户口径）：缓存命中也照样现取点位，缓存的围栏先画。
            val points = FakePoints(listOf(Result.success(zoneData())))
            val cache = fakeCampusRepository(savedAtMillis = now)
            val viewModel = viewModel(points = points, cache = cache, school = "江城大学")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(1, points.loads)
            assertEquals(TestGeo.zone.name, state.zoneName)
            assertEquals(2, state.checkpoints.size)
            assertEquals(listOf(1, 2), state.checkpoints.map { it.order })
            assertTrue(state.fences.single().size >= 3)
            assertFalse(state.loading)
            // 生成 gated on a pick (2026-12-06 用户口径：起点自己选): the run area alone is not
            // enough to plan.
            assertFalse(state.canGenerate)
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertTrue(viewModel.uiState.value.canGenerate)
        }

    @Test
    fun aMissingCampusDocumentRefusesWithoutAskingTheServer() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 官方退化链退役（2026-12-09 用户口径）：没有可用文档（fence/policy 缺失）就无法
            // 规划——页面不问官方链，点位请求一次也不发，checkpoints 留空。
            val points = FakePoints(listOf(Result.success(zoneData())))
            val viewModel = viewModel(points = points, cache = null)
            advanceUntilIdle()

            assertEquals(0, points.loads)
            assertTrue(viewModel.uiState.value.checkpoints.isEmpty())
            assertFalse(viewModel.uiState.value.loading)
        }

    /**
     * 必经点（`isFixed`）跟到本页的点列上：官方 App 拿它换样式，模拟页与跑步页要看到同一个标记。
     */
    @Test
    fun thePagesPointListKeepsTheServersFixedFlag() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val points = FakePoints(listOf(Result.success(zoneDataWithAFixedPoint())))
            val viewModel = viewModel(points = points)
            advanceUntilIdle()

            assertEquals(
                listOf(true, false),
                viewModel.uiState.value.checkpoints.map { it.isFixed },
            )
        }

    @Test
    fun aFailedLoadKeepsTheCachedFence() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 打卡点不缓存：缓存命中也现取点位；这次现取失败，缓存的围栏留在屏上。
            val points = FakePoints(listOf(Result.failure(IllegalStateException("校园区接口超时"))))
            val cache = fakeCampusRepository(savedAtMillis = now)
            val viewModel = viewModel(points = points, cache = cache, school = "江城大学")
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertTrue(viewModel.uiState.value.fences.single().size >= 3)
        }

    @Test
    fun thePageAsksForTheRunAreaOnceHoweverOftenItIsComposed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val points = FakePoints(listOf(Result.success(zoneData())))
            val viewModel = viewModel(points = points)
            advanceUntilIdle()
            assertEquals(1, points.loads)

            // A second entry into 模拟, a rotation, a recomposition: all of them call ensureZone.
            viewModel.ensureZone()
            viewModel.ensureZone()
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
        }

    @Test
    fun aFailedLoadIsNotRetriedByTheNextComposition() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // A failed load already spent its point request; re-asking on every entry would spend
            // the whole quota. Only 重新加载 does that.
            val points = FakePoints(listOf(Result.failure(IllegalStateException("校园区接口超时"))))
            val viewModel = viewModel(points = points)
            advanceUntilIdle()

            viewModel.ensureZone()
            advanceUntilIdle()

            assertEquals(1, points.loads)
        }

    @Test
    fun aBoardHitInheritsTheRunPagePointsWithoutSpendingARequest() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 继承契约（2026-12-06 用户口径）：实跑页请求到的打卡点由模拟页继承。白板命中时
            // 本页一次请求都不花，画的就是实跑页拿到的那组点。
            val board = CheckpointBoard()
            board.publish(zoneData(), schoolDigest = "", requestedAtMillis = now, anchor = null)
            val points = FakePoints(listOf(Result.success(zoneData())))
            // school=null → digest 也是 blank：白板契约「blank digest 只匹配 blank」，模拟页
            // 继承不要求本地文档可用。
            val viewModel = viewModel(points = points, board = board, school = null)
            advanceUntilIdle()

            assertEquals(0, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
            assertEquals(TestGeo.zone.name, viewModel.uiState.value.zoneName)
            assertFalse(viewModel.uiState.value.loading)
        }

    @Test
    fun aForeignDigestBoardEntryIsIgnored() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 白板按校名 digest 匹配：别的校区的答案不能画到本页。
            val board = CheckpointBoard()
            board.publish(zoneData(), schoolDigest = "another-school", requestedAtMillis = now, anchor = null)
            val points = FakePoints(listOf(Result.success(zoneData())))
            val viewModel = viewModel(points = points, board = board, school = "江城大学")
            advanceUntilIdle()

            assertEquals(1, points.loads)
        }

    @Test
    fun aPageFetchedAnswerIsPublishedBackToTheBoard() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 本页先进了 App、自己发的请求：答案回写白板，下一次进页（或别的页面）继承它。
            val digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf("江城大学")
            val board = CheckpointBoard()
            val anchor = GeoPoint(30.0030, 120.0030, CoordinateSystem.GCJ02)
            val points = FakePoints(listOf(Result.success(zoneData())))
            val viewModel = viewModel(points = points, board = board, anchor = anchor)
            advanceUntilIdle()

            assertEquals(1, points.loads)
            val entry = board.entryFor(digest)!!
            assertEquals(2, entry.data.checkpoints.size)
            assertEquals(anchor, entry.anchor)
        }

    @Test
    fun aPageWithPointsNeverSpendsAnotherRequest() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 一次性（2026-12-09 用户口径：一组点贯穿整次 App 使用）：页面已有打卡点时，
            // 「请求打卡点」这个动作不存在——按钮此刻就是「生成」，重复按不花配额。
            val digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf("江城大学")
            val board = CheckpointBoard()
            board.publish(zoneData(), schoolDigest = digest, requestedAtMillis = now, anchor = null)
            val points = FakePoints(listOf(Result.success(zoneData())))
            val viewModel = viewModel(points = points, board = board)
            advanceUntilIdle()
            assertEquals(0, points.loads)
            assertTrue(viewModel.uiState.value.checkpoints.isNotEmpty())

            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertTrue(viewModel.uiState.value.canGenerate)
            assertFalse(viewModel.uiState.value.canRequestPoints)

            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(0, points.loads)
        }

    @Test
    fun aFailedFirstLoadStaysQuietAndTheOneShotRequestFillsThePoints() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 刷新打卡点退役（2026-12-09 用户口径）：页面对失败加载的回答就是「请求打卡点」。
            // 首次现取失败不弹窗（进页不是用户动作，弹窗属于点了按钮的人），细节在日志里；
            // 选好起点按下「请求打卡点」，成功即画点、回写白板、按钮变回「生成」。
            val digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf("江城大学")
            val board = CheckpointBoard()
            val points = FakePoints(listOf(
                Result.failure(IllegalStateException("校园区接口超时")),
                Result.success(zoneData()),
            ))
            val viewModel = viewModel(points = points, board = board)
            advanceUntilIdle()

            assertEquals(1, points.loads)
            assertNull(viewModel.uiState.value.pointDialog)
            assertTrue(viewModel.uiState.value.checkpoints.isEmpty())
            // 文档可用（缓存围栏还在），选了起点按钮就是「请求打卡点」。
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertTrue(viewModel.uiState.value.canRequestPoints)

            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(2, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
            assertTrue(viewModel.uiState.value.canGenerate)
            assertFalse(viewModel.uiState.value.canRequestPoints)
            assertNull(viewModel.uiState.value.pointDialog)
            // 成功的答案回写白板：下一次进页继承，不再花请求。
            assertEquals(2, board.entryFor(digest)!!.data.checkpoints.size)
        }

    @Test
    fun aFailedOneShotRequestPutsItsSentenceInADialogAndKeepsThePin() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 「请求打卡点」失败（2026-12-09 用户口径：失败弹窗报错）：弹窗带服务端/传输的原句，
            // 关掉它起点还在、按钮仍是「请求打卡点」，再按一次再问。
            val board = CheckpointBoard()
            val picked = GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02)
            val points = FakePoints(listOf(
                Result.failure(IllegalStateException("校园区接口超时")),
                Result.failure(IllegalStateException("校园区接口超时")),
                Result.success(zoneData()),
            ))
            val viewModel = viewModel(points = points, board = board)
            advanceUntilIdle()
            viewModel.setStartPoint(picked)

            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(2, points.loads)
            assertEquals("校园区接口超时", viewModel.uiState.value.pointDialog)
            assertEquals(picked, viewModel.uiState.value.startPoint)
            assertTrue(viewModel.uiState.value.canRequestPoints)

            viewModel.dismissPointDialog()
            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(3, points.loads)
            assertEquals(2, viewModel.uiState.value.checkpoints.size)
            assertNull(viewModel.uiState.value.pointDialog)
            assertEquals(picked, viewModel.uiState.value.startPoint)
        }

    @Test
    fun aScoringWindowRefusalStillAnswersThroughTheDialog() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 11016 不再有按钮态（2026-12-09：非计分时段的拒绝交给弹窗转述服务端原句）：
            // 按钮仍是「请求打卡点」，时段开了再按一次就能拿到点位，不必重开 App。
            val points = FakePoints(listOf(
                Result.failure(ApiException("当前不在跑步有效时段", code = 11016)),
                Result.failure(ApiException("当前不在跑步有效时段", code = 11016)),
                Result.success(zoneData()),
            ))
            val viewModel = viewModel(points = points)
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(2, points.loads)
            assertEquals("当前不在跑步有效时段", viewModel.uiState.value.pointDialog)
            assertTrue(viewModel.uiState.value.canRequestPoints)

            viewModel.dismissPointDialog()
            viewModel.requestCheckpoints()
            advanceUntilIdle()

            assertEquals(2, viewModel.uiState.value.checkpoints.size)
            assertTrue(viewModel.uiState.value.canGenerate)
        }

    // ---- start point prefill ----------------------------------------------

    @Test
    fun theStartPinPrefillsFromTheInheritedAnchorOnce() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 预填（2026-12-06 用户口径：把定位点代入模拟页的起跑点）：白板答案带 anchor 时，
            // 进页把图钉放到实跑页请求时的定位处；只填一次，用户挪过就不再动。
            val board = CheckpointBoard()
            val anchor = GeoPoint(30.0030, 120.0030, CoordinateSystem.GCJ02)
            board.publish(zoneData(), schoolDigest = "", requestedAtMillis = now, anchor = anchor)
            val viewModel = viewModel(points = FakePoints(listOf(Result.success(zoneData()))), board = board, school = null)
            advanceUntilIdle()

            assertEquals(anchor, viewModel.uiState.value.startPoint)

            // A second entry must not drag the pin: it is a suggestion the runner now owns.
            viewModel.clearStartPoint()
            viewModel.ensureZone()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.startPoint)
        }

    @Test
    fun aUserPickedPinSurvivesTheBoardPrefill() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 用户已选起点（2026-12-06 用户口径：起点自己选）：预填只进空位，绝不覆盖。
            // 起点在跑区回答落地之前就放好了，继承链随后跑完，图钉仍是用户的那颗。
            val board = CheckpointBoard()
            val anchor = GeoPoint(30.0030, 120.0030, CoordinateSystem.GCJ02)
            board.publish(zoneData(), schoolDigest = "", requestedAtMillis = now, anchor = anchor)
            val viewModel = viewModel(points = FakePoints(listOf(Result.success(zoneData()))), board = board, school = null)
            val picked = GeoPoint(30.0050, 120.0050, CoordinateSystem.GCJ02)
            viewModel.setStartPoint(picked)
            advanceUntilIdle()

            assertEquals(picked, viewModel.uiState.value.startPoint)
        }

    @Test
    fun aBoardEntryWithoutAnchorLeavesThePinEmpty() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 没有定位（实跑页没拿到 fix 就取了点）：预填没有原料，图钉留空等用户自己选。
            val board = CheckpointBoard()
            board.publish(zoneData(), schoolDigest = "", requestedAtMillis = now, anchor = null)
            val viewModel = viewModel(points = FakePoints(listOf(Result.success(zoneData()))), board = board, school = null)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.startPoint)
        }

    // ---- start point -------------------------------------------------------

    @Test
    fun aTapSetsAndMovesTheSingleStartPointAndClearEmptiesIt() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040))
            viewModel.setStartPoint(GeoPoint(30.0060, 120.0060))
            assertEquals(30.0060, viewModel.uiState.value.startPoint!!.latitude, 1e-9)

            viewModel.clearStartPoint()
            assertNull(viewModel.uiState.value.startPoint)

            // Clearing with nothing set is a no-op, not an error.
            viewModel.clearStartPoint()
            assertNull(viewModel.uiState.value.startPoint)
        }

    @Test
    fun aTapOutsideTheFenceIsRefusedAndOneInsideIsKept() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // 30.05 / 120.05 is a kilometre off the demo square's corner. The refusal keeps the
            // old pin (none here) and is silent on the page — only the log hears about it.
            viewModel.setStartPoint(GeoPoint(30.0500, 120.0500, CoordinateSystem.GCJ02))
            assertNull(viewModel.uiState.value.startPoint)

            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertEquals(30.0040, viewModel.uiState.value.startPoint!!.latitude, 1e-9)
        }

    // ---- generating (preview) ---------------------------------------------

    @Test
    fun generatingWithoutAStartPointFailsFastWithoutCallingTheSim() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(simulate = { error("the sim must not be called") })
            advanceUntilIdle()

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.FAILED, state.phase)
            assertNull(state.preview)
        }

    @Test
    fun generatingDrawsTheTrackAndWritesNothing() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(simulate = { SIM_ANSWER })
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.PREVIEWED, state.phase)
            assertTrue(state.canUpload)
            assertNull(state.uploadState)

            val preview = state.preview!!
            assertEquals(5, preview.track.size)
            assertEquals(1348L, preview.durationSeconds)
            // The preview carries the sim's own numbers, and the qualification verdict with them
            // (the verdict is the simPreview door's canned answer here; the real arithmetic is
            // the sim crate's `sim_preview_json` tests).
            assertEquals(2_247, preview.distanceMeters)
            assertEquals(143, preview.cadenceSpm) // fixture's mean moving cadence
            assertTrue(preview.qualified)
        }

    @Test
    fun aSecondGenerateReRollsInsteadOfUploadingTheFirst() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val seeds = mutableListOf<String>()
            val viewModel = viewModel(
                simulate = { request ->
                    seeds += request
                    SIM_ANSWER
                },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            val first = viewModel.uiState.value.preview!!
            viewModel.generate()
            advanceUntilIdle()
            val second = viewModel.uiState.value.preview!!

            // Two taps are two different plans: the sim's seed advances once per tap.
            assertNotEquals(seeds[0], seeds[1])
            assertEquals(first.durationSeconds, second.durationSeconds)
        }

    @Test
    fun aGenerateTapCachesTheSlidersAndTheNextLaunchRestoresThem() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = MemoryParamsStore()
            val viewModel = viewModel(
                simulate = { SIM_ANSWER },
                paramsStore = store,
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            viewModel.setDistanceKm(5f)
            viewModel.setPhysio("runSpeedMps", 2.1f)

            viewModel.generate()
            advanceUntilIdle()

            // The accepted tap wrote both halves, exactly as the request carries them.
            assertEquals(SimulatorPhase.PREVIEWED, viewModel.uiState.value.phase)
            assertEquals(1, store.writes)
            assertEquals(5f, store.stored!!.distanceKm!!, 1e-4f)
            assertEquals(2.1f, store.stored!!.physio!!.getValue("runSpeedMps"), 1e-4f)

            // The next ViewModel (the next launch) restores them; the other sliders stay default.
            val restored = viewModel(
                simulate = { SIM_ANSWER },
                paramsStore = store,
            )
            advanceUntilIdle()
            val state = restored.uiState.value
            assertEquals(5f, state.distanceKm, 1e-4f)
            assertEquals(
                2.1f,
                state.physio.first { it.key == "runSpeedMps" }.value,
                1e-4f,
            )
            assertEquals(
                PhysioParams.DEFAULTS.first { it.key == "staminaM" }.default,
                state.physio.first { it.key == "staminaM" }.value,
                1e-4f,
            )
        }

    @Test
    fun aGenerateTapThatDetoursIntoAskingPointsDoesNotCache() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 取点失败、页面无点位：生成键兼职「请求打卡点」改道（2026-12-09 口径），弹窗报错，
            // 这次点击没有受理任何生成计划——滑杆参数不写缓存。
            val store = MemoryParamsStore()
            val points = FakePoints(listOf(Result.failure(IllegalStateException("10603"))))
            val viewModel = viewModel(points = points, paramsStore = store)
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            assertEquals(0, store.writes)
            assertTrue(viewModel.uiState.value.pointDialog != null)
        }

    @Test
    fun restoreClampsStaleCacheIntoTheCurrentBands() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 缓存里躺着一次塞到边界外的旧值（距离 30 km、跑速 99 m/s）：恢复时夹回当前边界，
            // 距离还随 mod 规则带到达后的 observer 再夹一次，表单永远携带可执行的值。
            val store = MemoryParamsStore(
                SimulatorParams(distanceKm = 30f, physio = mapOf("runSpeedMps" to 99f)),
            )
            val viewModel = viewModel(paramsStore = store)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(state.distanceBandKm.endInclusive, state.distanceKm, 1e-4f)
            assertEquals(5.0f, state.physio.first { it.key == "runSpeedMps" }.value, 1e-4f)
        }

    @Test
    fun changingThePlanDropsThePreviewSoUploadCannotSendTheOldRoute() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(simulate = { SIM_ANSWER })
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canUpload)

            viewModel.setDistanceKm(5f)

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.IDLE, state.phase)
            assertNull(state.preview)
            assertFalse(state.canUpload)
            viewModel.upload()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.uploadState)
        }

    @Test
    fun aPickedStartPointAlsoInvalidatesThePreview() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(simulate = { SIM_ANSWER })
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canUpload)

            // Moving the pin (a second tap on the map) drops the preview with the old origin.
            viewModel.setStartPoint(GeoPoint(30.0060, 120.0060, CoordinateSystem.GCJ02))

            assertEquals(SimulatorPhase.IDLE, viewModel.uiState.value.phase)
            assertNull(viewModel.uiState.value.preview)
        }

    @Test
    fun rePickingTheStartDropsThePreviewAndCanGenerateWaitsForANewPin() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(simulate = { SIM_ANSWER })
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            viewModel.generate()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canUpload)

            // 重选起点 (the top bar's button): the pin leaves, and with it the drawn plan —
            // 生成 stays grey until another tap on the map puts a pin down.
            viewModel.clearStartPoint()
            val state = viewModel.uiState.value
            assertNull(state.startPoint)
            assertEquals(SimulatorPhase.IDLE, state.phase)
            assertNull(state.preview)
            assertFalse(state.canGenerate)
            viewModel.upload()
            advanceUntilIdle()

            // Clearing with nothing set is a no-op, not an error.
            viewModel.clearStartPoint()
            assertNull(viewModel.uiState.value.startPoint)
        }

    @Test
    fun thePickedStartPointReachesTheSimRequest() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val requests = mutableListOf<String>()
            val viewModel = viewModel(simulate = { request ->
                requests += request
                SIM_ANSWER
            })
            advanceUntilIdle()

            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            viewModel.generate()
            advanceUntilIdle()

            // The pick rides the request as the sim's start (GCJ-02 [lng, lat]).
            assertTrue(requests.single().contains("\"start\":[120.004,30.004]"))
            assertFalse(requests.single().contains("\"start\":[120.0,30.0]"))
        }

    @Test
    fun aRefusedPlanStaysOffTheMap() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // The door passes the record's own refusal through verbatim — the page then fails the
            // same way a simRun refusal would.
            val viewModel = viewModel(
                simulate = {
                    """{"error":"target mileage 9000 m outside the rules' bounds [1500, 8000] m"}"""
                },
                simPreview = { request ->
                    com.google.gson.JsonParser.parseString(request).asJsonObject
                        .get("raw")?.asString ?: "{}"
                },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.FAILED, state.phase)
            assertNull(state.preview)
            assertFalse(state.canUpload)
        }

    @Test
    fun generatingWithoutTheModFailsWithoutCallingTheSim() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val brokenMods = object : SchoolModRepository {
                override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> =
                    Result.failure(IllegalStateException("mod 清单下载失败"))
            }
            val viewModel = viewModel(
                simulate = { error("the sim must not be called") },
                mods = brokenMods,
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.FAILED, state.phase)
        }

    @Test
    fun theModLoadsForTheSignedInSchoolAndTheSimSeesIt() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val mods = FakeSchoolMods()
            var seenMod = ""
            val viewModel = viewModel(
                school = "Demo University Main Campus",
                cache = fakeCampusRepository(savedAtMillis = now, school = "Demo University Main Campus"),
                mods = mods,
                simulate = { request ->
                    seenMod = request
                    SIM_ANSWER
                },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            assertEquals(listOf("Demo University Main Campus"), mods.requests)
            viewModel.generate()
            advanceUntilIdle()

            // The sim's request carries the campus document (the mod text of record now) and the
            // sex the profile said. The campus name no longer rides the document — it lives in
            // the session, the file is addressed by its digest.
            // The sim's request carries the mod state's live text — the same document the history
            // page judges by, not the campus file whose policy the official chain may have folded
            // into its half shape (2026-12-16). The two fixtures' distance bands differ on
            // purpose: the mod's [[1000,…]] proves which text the sim saw (the request embeds the
            // mod text as a JSON string field, so the quote marks arrive escaped).
            assertTrue(seenMod.contains("[[1000,"))
            assertTrue(!seenMod.contains("Demo University Main Campus"))
            assertTrue(seenMod.contains("\"sex\":1"))
            assertEquals(SimulatorPhase.PREVIEWED, viewModel.uiState.value.phase)
        }

    @Test
    fun aModWithoutRoadsCannotPlanAndSaysSo() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // 2026-12-08 用户口径：退化路线彻底废弃，模拟只走路网。没有 roads 的 mod 不生成轨迹，
            // 页面把按钮显示成「无路网」，与选没选起点无关。
            val roadLess = object : SchoolModRepository {
                override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> =
                    Result.success(SchoolModPick(ROADLESS_MOD_JSON, "testref"))
            }
            val viewModel = viewModel(
                mods = roadLess,
                simulate = { error("the sim must not be called") },
            )
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.noRoads)
            assertFalse(viewModel.uiState.value.canGenerate)

            // A start point does not lift the gate: there is nothing to plan a route on.
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertFalse(viewModel.uiState.value.canGenerate)
        }

    @Test
    fun aLengthNoRunnerCanChooseIsClamped() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // The mod's band (1.5..8) has arrived: anything below the floor clamps to it, not to
            // the page's own 0.5 km fall-back.
            viewModel.setDistanceKm(0.01f)
            val state = viewModel.uiState.value

            assertEquals(state.distanceBandKm.start, state.distanceKm, 1e-6f)
            assertEquals(1.5f, state.distanceKm, 1e-4f)
        }

    @Test
    fun theSliderRidesTheModSRuleBandOnceItLoads() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // MOD_JSON's male side: minDistance 1500, dayGoal 8000 — the band the sim enforces.
            val band = viewModel.uiState.value.distanceBandKm
            assertEquals(1.5f, band.start, 1e-4f)
            assertEquals(8f, band.endInclusive, 1e-4f)
        }

    @Test
    fun theDefaultTargetSitsAtTheBandSTop() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // 2026-12-05 用户口径：目标里程默认值拉满——mod 的 dayGoal（这里是 8 km）。
            assertEquals(viewModel.uiState.value.distanceBandKm.endInclusive, viewModel.uiState.value.distanceKm, 1e-4f)
            assertEquals(8f, viewModel.uiState.value.distanceKm, 1e-4f)
        }

    @Test
    fun aTargetOutsideTheNewBandIsClampedIntoIt() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel()
            advanceUntilIdle()

            // Default 8 km already sits at the band's top; push the target down to the floor,
            // then back up past the band — the clamp must keep it inside.
            viewModel.setDistanceKm(1.5f)
            viewModel.setDistanceKm(12f)

            assertEquals(8f, viewModel.uiState.value.distanceKm, 1e-4f)
        }

    @Test
    fun anUnqualifiedPreviewGreysTheUploadGate() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // A record whose pace is slower than the rule band: the preview shows, the upload
            // button greys out, and tapping upload does nothing. The verdict is the door's canned
            // answer for the slow fixture (the arithmetic lives in the sim crate's tests).
            val viewModel = viewModel(
                simulate = { SLOW_ANSWER },
                simPreview = { if (it.contains("2500")) SLOW_PREVIEW_ANSWER else SIM_PREVIEW_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.PREVIEWED, state.phase)
            val preview = state.preview!!
            assertTrue(preview.paceTooSlow)
            assertFalse(preview.qualified)
            // The gate is the page's own rule: 上传 does not send an unqualified record.
            viewModel.upload()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.uploadState)
        }

    @Test
    fun theSexComesFromTheProfile() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val sexes = mutableListOf<Int>()
            val viewModel = viewModel(
                profile = FakeProfile(sex = 0),
                simulate = { request ->
                    sexes += Regex("\"sex\":(\\d+)").find(request)!!.groupValues[1].toInt()
                    SIM_ANSWER
                },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            assertEquals(listOf(0), sexes)
        }

    /** 当天额度已经用完：预览计入 0，上传门槛灰掉，不能靠再跑一条把上限顶开。 */
    @Test
    fun aDayWhoseDailyBudgetIsSpentCannotUploadAnotherRun() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = viewModel(
                simulate = { SIM_ANSWER },
                simPreview = { CAPPED_PREVIEW_ANSWER },
                creditedToday = { 8000 },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()

            assertEquals(SimulatorPhase.PREVIEWED, viewModel.uiState.value.phase)
            assertEquals(0, viewModel.uiState.value.preview!!.creditedMeters)
            assertFalse(viewModel.uiState.value.canUpload)
            viewModel.upload()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.uploadState)
        }

    // ---- uploading the preview --------------------------------------------

    @Test
    fun uploadingSendsExactlyThePreviewedTrackAndWritesNothing() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = GatedUploader()
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                session = session(),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            val preview = viewModel.uiState.value.preview!!
            viewModel.upload()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.SENDING, state.phase)
            // The route being sent is the one that was on the map, and it is no longer a preview:
            // there is nothing left for 上传 to send until the next 生成.
            assertNull(state.preview)
            assertFalse(state.canUpload)
            assertEquals(UploadState.PENDING, state.uploadState)

            val report = uploader.reports.single()
            val input = report.reportInput!!
            assertEquals(preview.distanceMeters, report.distanceMeters.roundToInt())
            val samples = input.getAsJsonArray("samples")
            val fivePoints = input.getAsJsonArray("fivePoints")
            assertEquals(preview.track.size, samples.size())
            assertEquals(preview.track.map { it.latitude }, samples.map { it.asJsonObject.get("lat").asDouble })
            assertEquals(1_348_000L, input.get("runDurationMillis")?.takeIf { it.isJsonPrimitive }?.asLong)
            assertEquals(3001, input.get("unid").asInt)
            // 起跑/收尾两行由报文层覆盖为 5/6；门输入侧读存档形状，这里钉门把存档点带全。
            assertEquals(5, samples.first().asJsonObject.get("rowType").asInt)
            assertEquals(6, samples.last().asJsonObject.get("rowType").asInt)
            // Every mandatory point was visited, in the server's order.
            assertEquals(2, fivePoints.size())
            assertEquals(listOf(0, 1), fivePoints.map { it.asJsonObject.get("position").asInt })
            assertTrue(fivePoints.all { it.asJsonObject.get("passed").asBoolean })
            assertEquals(listOf(11, 12), fivePoints.map { it.asJsonObject.get("id").asInt })

            uploader.gate.complete(UploadResult.Uploaded())
            advanceUntilIdle()
            assertEquals(UploadState.UPLOADED, viewModel.uiState.value.uploadState)
        }

    @Test
    fun uploadBeforeGenerateDoesNothing() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = GatedUploader()
            val viewModel = viewModel(upload = simulatorUpload(uploader), simulate = { SIM_ANSWER })
            advanceUntilIdle()

            viewModel.upload()
            advanceUntilIdle()

            assertEquals(0, uploader.calls)
            assertEquals(SimulatorPhase.IDLE, viewModel.uiState.value.phase)
        }

    @Test
    fun withoutASessionNothingLeavesThePhone() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = GatedUploader()
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            advanceUntilIdle()

            assertEquals(SimulatorPhase.SENT, viewModel.uiState.value.phase)
            assertNull(viewModel.uiState.value.uploadState)
            assertEquals(0, uploader.calls)
        }

    @Test
    fun theRecordIsSentFromMemoryAndReportedBack() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = GatedUploader()
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                session = session(),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            advanceUntilIdle()

            assertEquals(SimulatorPhase.SENDING, viewModel.uiState.value.phase)
            assertEquals(UploadState.PENDING, viewModel.uiState.value.uploadState)
            assertEquals(1, uploader.calls)
            assertEquals(3001, uploader.reports.single().reportInput?.get("unid")?.asInt)

            uploader.gate.complete(UploadResult.Uploaded())
            advanceUntilIdle()

            assertEquals(SimulatorPhase.SENT, viewModel.uiState.value.phase)
            assertEquals(UploadState.UPLOADED, viewModel.uiState.value.uploadState)
            assertFalse(viewModel.uiState.value.canRetryUpload)
        }

    @Test
    fun aFailedSendSurfacesInADialogAndRetriesByHandAfterTheCooldown() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = ScriptedUploader(
                UploadResult.Failed("timeout"),
                UploadResult.Failed("timeout"),
            )
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                session = session(),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            runCurrent()

            // 自动重试已退役（2026-12-07 用户口径）：一次失败就是一次发送，原因进弹窗，
            // 重新上传先冷却再激活。
            assertEquals(1, uploader.calls)
            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.SENT, state.phase)
            assertEquals(UploadState.PENDING, state.uploadState)
            assertEquals("timeout", state.uploadDialog)
            assertFalse(state.canRetryUpload)

            viewModel.retryUpload()
            runCurrent()
            // 冷却没走完，重发是空操作。
            assertEquals(1, uploader.calls)

            advanceTimeBy(SimulatorViewModel.RETRY_COOLDOWN_MILLIS)
            runCurrent()
            assertTrue(viewModel.uiState.value.canRetryUpload)

            viewModel.retryUpload()
            runCurrent()
            // 重发是同一条记录：同一个 uuid，服务端的去重键不变；这条又失败了，
            // 弹窗随之再置一次。
            assertEquals(2, uploader.calls)
            assertEquals(1, uploader.reports.map { it.reportInput?.get("uuid")?.asString }.distinct().size)
            assertEquals("timeout", viewModel.uiState.value.uploadDialog)
        }

    @Test
    fun aServerRefusalPutsItsOwnSentenceInTheDialog() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = ScriptedUploader(
                UploadResult.Refused(
                    "当前时间段不允许跑步",
                    subject = "save/record error=11016",
                ),
            )
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                session = session(),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            runCurrent()

            // 拒绝也走弹窗：主语在前，服务端原句在后。
            assertEquals(1, uploader.calls)
            assertEquals(
                "save/record error=11016\n当前时间段不允许跑步",
                viewModel.uiState.value.uploadDialog,
            )
            assertFalse(viewModel.uiState.value.canRetryUpload)

            advanceTimeBy(SimulatorViewModel.RETRY_COOLDOWN_MILLIS)
            runCurrent()
            viewModel.retryUpload()
            runCurrent()
            assertEquals(2, uploader.calls)
            assertEquals(1, uploader.reports.map { it.reportInput?.get("uuid")?.asString }.distinct().size)
        }

    @Test
    fun anUploadedRecordGreysTheButtonAndNothingLeftToSend() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val uploader = GatedUploader()
            val viewModel = viewModel(
                upload = simulatorUpload(uploader),
                session = session(),
                simulate = { SIM_ANSWER },
            )
            advanceUntilIdle()
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))

            viewModel.generate()
            advanceUntilIdle()
            viewModel.upload()
            advanceUntilIdle()
            uploader.gate.complete(UploadResult.Uploaded())
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(SimulatorPhase.SENT, state.phase)
            assertEquals(UploadState.UPLOADED, state.uploadState)
            assertFalse(state.canRetryUpload)
            assertFalse(state.canUpload)
            // 记录已随成功释放：再按这个键没有可发的东西。
            viewModel.retryUpload()
            runCurrent()
            assertEquals(1, uploader.calls)
        }

    // ---- school road network ---------------------------------------------

    @Test
    fun theSchoolNetworkLoadsForTheSignedInSchool() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(Result.success(sampleSchoolRoads()))
            val viewModel = viewModel(school = "Demo University Main Campus", schoolRoads = roads)
            advanceUntilIdle()

            assertEquals(listOf("Demo University Main Campus"), roads.requests)
            val state = viewModel.uiState.value
            assertEquals("GDPU ZS", state.schoolRoads?.label)
            assertFalse(state.schoolRoadsLoading)
        }

    @Test
    fun aBlankSchoolIsStillHandedToTheRepository() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            // The page does not second-guess the source: a debug build's on-device document applies
            // even with no school, so the repository is the one that decides.
            val roads = FakeSchoolRoads(
                Result.failure(IllegalStateException("个人信息里没有学校，拿不到校内路网")),
            )
            val viewModel = viewModel(school = null, schoolRoads = roads)
            advanceUntilIdle()

            assertEquals(listOf(""), roads.requests)
            val state = viewModel.uiState.value
            assertNull(state.schoolRoads)
            assertFalse(state.schoolRoadsLoading)
        }

    @Test
    fun anUnpublishedSchoolKeepsThePageWorking() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(
                Result.failure(SchoolModNotPublishedException("abc")),
            )
            val viewModel = viewModel(
                school = "不存在大学",
                cache = fakeCampusRepository(savedAtMillis = now, school = "不存在大学"),
                schoolRoads = roads,
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull(state.schoolRoads)
            assertFalse(state.schoolRoadsLoading)
            // The run area is unaffected: one failing source must not take the other with it.
            assertFalse(state.loading)
            // canGenerate still wants a start point; the failed roads source is irrelevant to it.
            assertFalse(state.canGenerate)
            viewModel.setStartPoint(GeoPoint(30.0040, 120.0040, CoordinateSystem.GCJ02))
            assertTrue(viewModel.uiState.value.canGenerate)
        }

    @Test
    fun theNetworkIsAskedForOnceUnlessForced() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val roads = FakeSchoolRoads(Result.success(sampleSchoolRoads()))
            val viewModel = viewModel(school = "Demo University Main Campus", schoolRoads = roads)
            advanceUntilIdle()
            assertEquals(1, roads.requests.size)

            // A recomposition calls `ensureSchoolRoads` again; the latch absorbs it.
            viewModel.ensureSchoolRoads()
            advanceUntilIdle()
            assertEquals(1, roads.requests.size)

            // 「重新加载路网」 is the only thing that asks again, and it asks with force.
            viewModel.loadSchoolRoads(force = true)
            advanceUntilIdle()
            assertEquals(2, roads.requests.size)
            assertEquals(listOf(false, true), roads.forces)
        }

    private fun sampleSchoolRoads(): SchoolRoads = SchoolRoads(
        digest = "digest",
        label = "GDPU ZS",
        sourceUrl = "https://example.invalid/map.geojson",
        roads = listOf(
            SchoolRoads.Way(
                name = "Campus Road - Central Avenue",
                points = listOf(
                    GeoPoint(22.4781, 113.4153, CoordinateSystem.GCJ02),
                    GeoPoint(22.4782, 113.4160, CoordinateSystem.GCJ02),
                ),
            ),
        ),
        rings = emptyList(),
        areas = emptyList(),
        frame = null,
    )

    private class FakeSchoolRoads(private val result: Result<SchoolRoads>) : SchoolRoadsRepository {
        val requests = mutableListOf<String>()
        val forces = mutableListOf<Boolean>()

        override suspend fun load(school: String, force: Boolean): Result<SchoolRoads> {
            requests += school
            forces += force
            return result
        }
    }

    private class FakeSchoolMods : SchoolModRepository {
        val requests = mutableListOf<String>()

        override suspend fun load(school: String, force: Boolean, atRef: String?): Result<SchoolModPick> {
            requests += school
            return Result.success(SchoolModPick(MOD_JSON, "testref"))
        }
    }

    /** A process-wide mod state over [repository], on the test's own dispatcher. */
    private fun modsState(repository: SchoolModRepository): SchoolModState =
        SchoolModState(
            repository = repository,
            scope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher),
            // The JVM tests have no native library: the parser is the rule band MOD_JSON pins,
            // read with Gson instead of through core's schoolModParse.
            parse = { text -> parseModForTest(text) },
        )

    /** The parser core would run, in Gson form — enough for the fixture the tests use. */
    private fun parseModForTest(text: String): SchoolModState.SchoolModDoc? = runCatching {
        val root = com.google.gson.JsonParser.parseString(text).asJsonObject
        val policy = root.getAsJsonObject("policy")?.takeIf { it.isJsonObject }
        fun band(sex: Int): SchoolModState.RuleBand {
            val band = policy?.getAsJsonArray("distanceBandBySex")
                ?.get(sex)?.takeIf { it.isJsonArray }?.asJsonArray
            fun bandAt(key: String, at: Int): Double =
                policy?.getAsJsonArray(key)?.get(at)?.asDouble ?: 0.0
            return SchoolModState.RuleBand(
                speedTop = bandAt("paceBand", 0),
                speedBottom = bandAt("paceBand", 1),
                stepTop = bandAt("cadenceBand", 1).toInt(),
                stepBottom = bandAt("cadenceBand", 0),
                minRunTime = policy?.get("minRunSeconds")?.asInt ?: 0,
                dayGoal = band?.get(1)?.asDouble ?: 0.0,
            )
        }
        val validTime = policy?.getAsJsonArray("timeWindows")?.mapNotNull { span ->
            val pair = span.takeIf { it.isJsonArray }?.asJsonArray ?: return@mapNotNull null
            SchoolModState.ValidTimeSpan(
                start = pair[0].asString ?: "",
                end = pair[1].asString ?: "",
            )
        }.orEmpty()
        SchoolModState.SchoolModDoc(
            policy = listOf(band(0), band(1)),
            validTime = validTime,
            fencePoints = emptyList(),
        )
    }.getOrNull()

    private class FakeProfile(private val sex: Int) : SimulatorViewModel.GenderSource {
        override suspend fun sex(): Int? = sex
    }

    /** An in-memory [SimulatorParamsStore] that remembers what the page wrote. */
    private class MemoryParamsStore(initial: SimulatorParams? = null) : SimulatorParamsStore {
        var stored: SimulatorParams? = initial
            private set
        var writes = 0
            private set

        override fun read(): SimulatorParams? = stored

        override fun write(params: SimulatorParams) {
            writes++
            stored = params
        }
    }

    // ---- fixtures ---------------------------------------------------------

    private fun zoneData(): RunZoneData = RunZoneData(
        zone = TestGeo.zone,
        checkpoints = TestGeo.zone.checkpoints,
        policy = RunPolicy(
            policy = RunMode.SEQUENCE.policyValue,
            mode = RunMode.SEQUENCE,
            minDistance = 2_000,
            minRunTime = 600,
            timeInterval = 10,
            areas = emptyList(),
        ),
    )

    /** The same answer with its first point marked 必经 (`pointsResModels[].isFixed == 1`). */
    private fun zoneDataWithAFixedPoint(): RunZoneData = zoneData().copy(
        checkpoints = listOf(
            TestGeo.zone.checkpoints[0].copy(isFixed = true),
            TestGeo.zone.checkpoints[1],
        ),
    )

    private fun session() = UserSession(
        token = "t",
        uid = 42,
        account = "13800000000",
        displayName = "跑者",
        school = "江城大学",
        unid = "3001",
    )

    private fun viewModel(
        points: FakePoints = FakePoints(listOf(Result.success(zoneData()))),
        cache: CampusRepository? = fakeCampusRepository(savedAtMillis = now),
        board: CheckpointBoard? = null,
        upload: SimulatorUpload? = null,
        session: UserSession? = null,
        simulate: (String) -> String = { error("the sim must not be called") },
        simPreview: (String) -> String = { SIM_PREVIEW_ANSWER },
        modCovers: (String) -> String = { NO_THRESHOLD_ANSWER },
        simRecord: (String) -> String = { SIM_RECORD_ANSWER },
        school: String? = "江城大学",
        schoolRoads: FakeSchoolRoads? = null,
        mods: SchoolModRepository? = null,
        profile: SimulatorViewModel.GenderSource? = null,
        creditedToday: suspend () -> Int = { 0 },
        anchor: GeoPoint? = null,
        paramsStore: SimulatorParamsStore? = null,
    ) = SimulatorViewModel(
        pointSource = points,
        checkpointBoard = board,
        accountDomain = AccountDomain(
            sessionRepository = FakeSessionRepository(),
            store = MemoryAccountStore(profile = null),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        ).apply { start() },
        campusRepository = cache,
        upload = upload,
        uploadSession = { session },
        uploadUnauthorized = { 0 },
        locationAnchor = { anchor },
        school = { school },
        schoolRoadsRepository = schoolRoads,
        modState = mods?.let { modsState(it) } ?: modsState(FakeSchoolMods()),
        profileRepository = profile ?: FakeProfile(sex = 1),
        creditedTodayMeters = creditedToday,
        paramsStore = paramsStore,
        nowMillis = { now },
        computeDispatcher = mainDispatcherRule.dispatcher,
        simulate = simulate,
        simPreview = simPreview,
        modCovers = modCovers,
        simRecord = simRecord,
        // What `SimulatorScreen`'s LaunchedEffect does on the page's first composition.
    ).also {
        it.ensureZone()
        it.ensureSchoolRoads()
        it.ensureSchoolMod()
    }

    private fun simulatorUpload(uploader: RunUploader): SimulatorUpload =
        SimulatorUpload(
            uploader = uploader,
            uuid = { "0b7c1f7e-8a2b-4c1d-9e3f-2a5b6c7d8e9f" },
            clock = { now },
        )

    /** Answers the script in order; the last answer repeats once the list is exhausted. */
    private class FakePoints(answers: List<Result<RunZoneData>>) : SimulatorPointSource {
        private val answers = ArrayDeque(answers)
        var loads = 0
            private set

        override suspend fun load(policy: RunPolicy, fence: RunFence, anchor: GeoPoint?): Result<RunZoneData> {
            loads++
            return if (answers.size > 1) answers.removeFirst() else answers.first()
        }
    }

    /** A [CampusRepository] over one stored fence/policy document (no sources at all). */
    private fun fakeCampusRepository(
        savedAtMillis: Long,
        school: String = "江城大学",
    ): CampusRepository = CampusRepository(
        store = MemoryCampusStore(
            CampusDocument(
                school = school,
                digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf(school),
                savedAtMillis = savedAtMillis,
                policy = com.google.gson.JsonParser.parseString(
                    """{"paceBand":[2.17,10.0],"cadenceBand":[60,300],
                       "distanceBandBySex":[[2000,5000.0],[2000,8000.0]],
                       "minRunSeconds":360,"runMode":1,"allowOutsideFence":false}""",
                ).asJsonObject,
                fenceId = 1,
                fence = TestGeo.zone.boundary,
                fenceStamp = CampusDocument.Stamp(at = savedAtMillis, from = CampusDocument.FROM_SERVER),
                policyStamp = CampusDocument.Stamp(at = savedAtMillis, from = CampusDocument.FROM_SERVER),
            ),
        ),
        mods = object : SchoolModRepository {
            override suspend fun load(school: String, force: Boolean, atRef: String?): Result<gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick> =
                Result.failure(IllegalStateException("no mods in the unit tests"))
        },
        runPolicyRepository = object : gh.shizkmoon.yawworld.data.run.RunPolicyRepository {
            override suspend fun fetch(selectUnid: Int): Result<gh.shizkmoon.yawworld.data.run.RunPolicy> =
                Result.failure(IllegalStateException("no policy"))
        },
        runFenceRepository = object : gh.shizkmoon.yawworld.data.runarea.RunFenceRepository {
            override suspend fun load(): Result<gh.shizkmoon.yawworld.data.runarea.RunFenceSet> =
                Result.failure(IllegalStateException("no fence"))
        },
    )

    private class GatedUploader : RunUploader {
        val gate = CompletableDeferred<UploadResult>()
        val reports = mutableListOf<RunReport>()
        var calls = 0
            private set

        override suspend fun upload(report: RunReport): UploadResult {
            calls++
            reports += report
            return gate.await()
        }
    }

    /** Answers the script in order; the last answer repeats once the list is exhausted. */
    private class ScriptedUploader(vararg answers: UploadResult) : RunUploader {
        private val answers = ArrayDeque(answers.toList())
        val reports = mutableListOf<RunReport>()
        var calls = 0
            private set

        override suspend fun upload(report: RunReport): UploadResult {
            calls++
            reports += report
            return if (answers.size > 1) answers.removeFirst() else answers.first()
        }
    }

    private companion object {
        /**
         * The sim's answer: 5 fixes over 1348 s, pace 2247 m / 1348 s ≈ 600 s/km = 10'00"/km —
         * exactly the rule band's slow bound (`speedBottom` 10.0 min/km), inside it. Cadence mean
         * 143 spm, inside 60-300 per-10 s (×6 = 360-1800 spm? no: 60*6=360..300*6=1800 — band is
         * generous), so the preview qualifies.
         */
        val SIM_ANSWER = """
            {
              "seed": 42,
              "total_m": 2246.90524329375,
              "total_sec": 1348.0,
              "fixes": [
                {"t": 0.0, "lng": 120.0010, "lat": 30.0010, "alt": 32.1, "steps": 11,
                 "receiver": {"acc": 3.79, "speed": 0.0, "sats": 48, "type": 5, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 300.0, "lng": 120.0011, "lat": 30.0011, "alt": 32.0, "steps": 16,
                 "receiver": {"acc": 6.1, "speed": 2.4, "sats": 47, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 600.0, "lng": 120.0012, "lat": 30.0012, "alt": 31.9, "steps": 23,
                 "receiver": {"acc": 5.8, "speed": 2.5, "sats": 44, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 1200.0, "lng": 120.0013, "lat": 30.0013, "alt": 31.8, "steps": 23,
                 "receiver": {"acc": 6.2, "speed": 0.0, "sats": 41, "type": 0, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}},
                {"t": 1348.0, "lng": 120.0013, "lat": 30.0013, "alt": 31.8, "steps": 23,
                 "receiver": {"acc": 6.2, "speed": 0.0, "sats": 41, "type": 6, "bdG": 1, "locType": 1, "rowState": 1, "stepDistance": 0.0}}
              ],
              "pace_series": [1.8, 1.8, 1.8],
              "cadence_series": [142.02, 145.31, 142.03, 0.0],
              "stamina_series": [1200, 1180, 1150, 1150],
              "points_ll": [[120.0010, 30.0010]],
              "day_goal_m": 8000.0,
              "gender": "male",
              "limit_state": "track",
              "track_m": 400.0
            }
        """

        /** The same fixture with a pace beyond the rule band (slower than 10 min/km). */
        val SLOW_ANSWER = SIM_ANSWER.replace(
            "\"total_sec\": 1348.0",
            "\"total_sec\": 2500.0",
        )

        /**
         * The `simPreview` answer for [SIM_ANSWER]: the six cells and their verdicts. The real
         * arithmetic lives in the sim crate's `sim_preview_json` tests; here the door is canned.
         */
        val SIM_PREVIEW_ANSWER = """
            {"distanceMeters":2247,"durationSeconds":1348,"paceSecondsPerKm":600,"cadenceSpm":143,
             "creditedMeters":2247,"startEpochMillis":1759998652000,
             "paceTooSlow":false,"paceTooFast":false,"cadenceTooLow":false,"cadenceTooHigh":false,
             "outsideValidTime":false,"outsideValidDate":false,"qualified":true}
        """.trimIndent()

        /** The same, for [SLOW_ANSWER]: 2500 s over 2246.9 m ≈ 1113 s/km, slower than the band. */
        val SLOW_PREVIEW_ANSWER = """
            {"distanceMeters":2247,"durationSeconds":2500,"paceSecondsPerKm":1113,"cadenceSpm":143,
             "creditedMeters":0,"startEpochMillis":1759997500000,
             "paceTooSlow":true,"paceTooFast":false,"cadenceTooLow":false,"cadenceTooHigh":false,
             "outsideValidTime":false,"outsideValidDate":false,"qualified":false}
        """.trimIndent()

        /** [SIM_PREVIEW_ANSWER] with the day's budget spent: the same run, credited 0. */
        val CAPPED_PREVIEW_ANSWER = SIM_PREVIEW_ANSWER.replace("\"creditedMeters\":2247", "\"creditedMeters\":0")

        /**
         * `modCovers` 的「无阈值」应答：两个判定都是 null（规则没带 validTime/validDate），
         * 键省略即与「判定缺席」同形，由 [NO_THRESHOLD_ANSWER] 以显式 null 摆出来。
         */
        val NO_THRESHOLD_ANSWER = """{"inValidTime":null,"inValidDate":null}"""

        /**
         * `simRecord` 的 canned 应答：与 [SIM_ANSWER] 同一条 2247 m 记录的 app 形状（fixes 5 s
         * 网格、累计步数），供 [gh.shizkmoon.yawworld.data.run.track.SimRecordBuilder] 读回。
         */
        val SIM_RECORD_ANSWER = """
            {"samples":[
              {"latitude":30.5000,"longitude":114.4000,"timestampMillis":1759998652000,"accuracyMeters":null,"altitudeMeters":null,"satellites":0,"provider":"gps","speedMetersPerSecond":0.0,"rowType":0,"locType":1,"rowState":1,"stepDistanceMeters":0.0},
              {"latitude":30.5009,"longitude":114.4009,"timestampMillis":1759998655000,"accuracyMeters":5.0,"altitudeMeters":11.0,"satellites":18,"provider":"gps","speedMetersPerSecond":1.9,"rowType":0,"locType":1,"rowState":1,"stepDistanceMeters":0.0}
            ],
             "stepsPerTenSec":[{"avgDiff":0.0,"beginTime":1759998652000,"endTime":1759998662000,"flag":1759998652000,"id":1,"maxDiff":0.0,"minDiff":1000.0,"queueNum":0,"state":0,"stepsNum":39}],
             "speedPerTenSec":[{"beginTime":1759998652000,"distance":2247.0,"endTime":1759998662000,"flag":1759998652000,"id":1,"queueNum":0,"state":0}],
             "totalSteps":39,"distanceMeters":2247,"durationSeconds":1348,"paceSecondsPerKm":600,"avgCadenceSpm":143,
             "startPoint":{"latitude":30.5,"longitude":114.4}}
        """.trimIndent()

        /** The mod the fake repository hands the page; its rules are the rule band the verdict reads. */
        val MOD_JSON = """
            {"meta": {},
             "policy": {
               "paceBand": [2.17, 10.0], "cadenceBand": [60, 300],
               "distanceBandBySex": [[1000, 5000.0], [1500, 8000.0]]
             },
             "fence": {"points": [[30.0, 120.0], [30.1, 120.0], [30.1, 120.1]]},
             "roads": {"type": "FeatureCollection", "features": [{"type": "Feature",
               "geometry": {"type": "LineString", "coordinates": [[120.0, 30.0], [120.01, 30.01]]}}]}}
        """.trimIndent()

        /** The same mod with no `roads` segment: the campus has no network to plan through. */
        val ROADLESS_MOD_JSON = """
            {"meta": {},
             "policy": {
               "paceBand": [2.17, 10.0], "cadenceBand": [60, 300],
               "distanceBandBySex": [[1000, 5000.0], [1500, 8000.0]]
             },
             "fence": {"points": [[30.0, 120.0], [30.1, 120.0], [30.1, 120.1]]}}
        """.trimIndent()
    }
}
