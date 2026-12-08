package gh.shizkmoon.yawworld.ui.history

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.docWithWindows
import gh.shizkmoon.yawworld.data.schoolroads.schoolModStateOf
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 学期分组的数据状态：学期区间进 ListState（页面据此两级分组），读失败时列表照常、
 * 区间为空（页面回退按日分组）——分组是展示增强，不是数据门槛。
 *
 * 记录的无效标记同一层测：`complete == false` 先标，mod 的 validTime 晚到后窗外的达标记录补标。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunHistoryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /** One records page with two rows, shaped like the live list (2026-11-30 export). */
    private class TwoRowGateway : FakeGateway() {
        override suspend fun runHistory(body: String): ApiReply = replyOf(
            """{"error":10000,"message":"成功","data":[""" +
                """{"rrid":11,"uuid":"u-11","sportType":1,"totalTime":720,"totalDis":2100.0,""" +
                """"startTime":1769769600,"stopTime":1770179200,"complete":true},""" +
                """{"rrid":12,"uuid":"u-12","sportType":1,"totalTime":650,"totalDis":1800.0,""" +
                """"startTime":1770000000,"stopTime":1770409600,"complete":false}]}""",
        )
    }

    /**
     * 三条记录：凌晨的达标记录（窗外）、白天的达标记录（窗内）、一条未达标记录。时刻相对
     * 设备时区写出，机器在哪个时区都成立；详情接口按请求里的 rrid 交回同一条。
     */
    private class ThreeRunGateway : FakeGateway() {
        private fun epochSecond(time: String): Long =
            LocalDateTime.parse("2026-03-10T$time").atZone(ZoneId.systemDefault()).toEpochSecond()

        private fun row(rrid: Int, uuid: String, start: String, seconds: Int, complete: Boolean) =
            """{"rrid":$rrid,"uuid":"$uuid","sportType":1,"totalTime":$seconds,"totalDis":2100.0,""" +
                """"startTime":${epochSecond(start)},"stopTime":${epochSecond(start) + seconds},""" +
                """"complete":$complete}"""

        private val rows = listOf(
            row(21, "u-21", "03:30:00", 1200, true),
            row(22, "u-22", "08:00:00", 1800, true),
            row(23, "u-23", "08:00:00", 1800, false),
        )

        override suspend fun runHistory(body: String): ApiReply =
            replyOf("""{"error":10000,"message":"成功","data":[${rows.joinToString(",")}]}""")

        override suspend fun runRecord(body: String): ApiReply {
            val rrid = Regex(""""rrid":(\d+)""").find(body)!!.groupValues[1].toInt()
            val row = rows.first { it.startsWith("""{"rrid":$rrid,""") }
            return replyOf("""{"error":10000,"message":"成功","data":$row}""")
        }
    }

    @Test
    fun refreshCarriesTheSemesterSpansNewestFirst() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val span2025 = RunHistoryViewModel.SemesterSpan(9500, "2025-2026-2", 1_740_000_000_000, 1_750_000_000_000)
        val span2026 = RunHistoryViewModel.SemesterSpan(9617, "2026-2027-1", 1_760_000_000_000, 1_770_000_000_000)
        val viewModel = RunHistoryViewModel(
            repository = RunHistoryRepository(TwoRowGateway()),
            semesterSpans = { listOf(span2025, span2026) },
            historyForm = emptyDoor(),
        )
        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.list.value
        assertEquals(listOf("2026-2027-1", "2025-2026-2"), state.semesters.map { it.name })
        assertEquals("records still arrive", 2, state.records.size)
    }

    /** 学期清单读失败（或未接线）时列表照常，区间为空让页面回退按日分组。 */
    @Test
    fun aFailedSemesterReadKeepsTheListAndLeavesTheSpansEmpty() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = RunHistoryViewModel(
                repository = RunHistoryRepository(TwoRowGateway()),
                semesterSpans = { error("home/page 挂了") },
                historyForm = emptyDoor(),
            )
            viewModel.refresh()
            advanceUntilIdle()

            val state = viewModel.list.value
            assertTrue("the records still load", state.records.isNotEmpty())
            assertTrue(state.semesters.isEmpty())
        }

    /** 默认只展开最新学期，点 header 切换展开/收起——旧学期安静躺着。 */
    @Test
    fun theNewestSemesterStartsExpandedAndHeadersToggleIt() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val span2025 = RunHistoryViewModel.SemesterSpan(9500, "2025-2026-2", 1_740_000_000_000, 1_750_000_000_000)
            val span2026 = RunHistoryViewModel.SemesterSpan(9617, "2026-2027-1", 1_760_000_000_000, 1_770_000_000_000)
        val viewModel = RunHistoryViewModel(
            repository = RunHistoryRepository(TwoRowGateway()),
            semesterSpans = { listOf(span2025, span2026) },
            historyForm = emptyDoor(),
        )
        viewModel.refresh()
        advanceUntilIdle()

        assertEquals("最新学期默认展开", setOf(9617), viewModel.list.value.expandedSemesters)

            viewModel.toggleSemester(9617)
            assertEquals("点 header 收起", emptySet<Int>(), viewModel.list.value.expandedSemesters)

            viewModel.toggleSemester(9500)
            assertEquals("旧学期可单独展开", setOf(9500), viewModel.list.value.expandedSemesters)

            viewModel.toggleSemester(9617)
            assertEquals("两个学期可同时展开", setOf(9500, 9617), viewModel.list.value.expandedSemesters)
        }

    /** 未达标的记录先标出来；mod 的窗口晚到后，窗外的达标记录补上标记，窗内的始终不标。 */
    @Test
    fun theInvalidMarkFollowsCompleteFirstAndTheWindowOnceTheModArrives() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val gate = CompletableDeferred<Unit>()
            val modState = schoolModStateOf(
                doc = docWithWindows("06:00:00" to "21:00:00"),
                dispatcher = mainDispatcherRule.dispatcher,
                gate = gate,
            )
            modState.load("Demo University")
            val viewModel = RunHistoryViewModel(
                repository = RunHistoryRepository(ThreeRunGateway()),
                modState = modState,
                // The core door's canned answers, keyed on whether the mod text has arrived:
                // without a mod only `complete == false` is invalid; with it the 03:30 start
                // (outside 06:00..21:00) is too. The real window arithmetic is ywp 的 credited 测试.
                historyForm = { request ->
                    val text = com.google.gson.JsonParser.parseString(request).asJsonObject
                        .get("mod")?.asString.orEmpty()
                    if (text.isBlank()) NO_MOD_ANSWER else WITH_MOD_ANSWER
                },
            )
            viewModel.refresh()
            advanceUntilIdle()
            assertEquals("窗口未到时只有 complete=false 算无效", setOf("u-23"), viewModel.list.value.invalidIds)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals("窗口到了以后凌晨那条补标，白天那条不标", setOf("u-21", "u-23"), viewModel.list.value.invalidIds)
        }

    /** 详情页与列表同一口径：凌晨那条无效，白天那条不无效。 */
    @Test
    fun theDetailCarriesTheSameVerdictAsTheList() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val modState = schoolModStateOf(
                doc = docWithWindows("06:00:00" to "21:00:00"),
                dispatcher = mainDispatcherRule.dispatcher,
                // 详情页的无效口径要走真判定门：mod 原文由 fixtures 生成，core 读窗口。
                covers = { input -> gh.shizkmoon.yawworld.data.api.NativeSession.modCovers(input) },
            )
            modState.load("Demo University")
            advanceUntilIdle()
            val viewModel = RunHistoryViewModel(
                repository = RunHistoryRepository(ThreeRunGateway()),
                modState = modState,
            )

            viewModel.open("u-21", 21)
            advanceUntilIdle()
            assertEquals("u-21", viewModel.detail.value.detail?.uuid)
            assertTrue("凌晨的达标记录不计里程", viewModel.detail.value.invalid)

            viewModel.open("u-22", 22)
            advanceUntilIdle()
            assertEquals("u-22", viewModel.detail.value.detail?.uuid)
            assertFalse("白天窗口内的记录有效", viewModel.detail.value.invalid)
        }

    /**
     * 真机上 viewModelScope 的调度器立即执行：构造过程中订阅的第一次发射同步跑到，订阅块
     * 排在状态流之前就会在这里空指针。这个用例用同样不排队的调度器构造，把时序搬进 JVM 测试。
     * 协程体里抛出的异常只交给线程的未捕获处理器、不会从构造函数冒出来，所以截下来断言。
     */
    @Test
    fun constructingOnAnImmediateDispatcherReachesOnlyInitializedState() {
        val uncaught = mutableListOf<Throwable>()
        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> uncaught += error }
        Dispatchers.setMain(ImmediateMain)
        try {
            val modState = schoolModStateOf(docWithWindows("06:00:00" to "21:00:00"), ImmediateMain)
            val viewModel = RunHistoryViewModel(
                repository = RunHistoryRepository(ThreeRunGateway()),
                modState = modState,
            )
            assertEquals(emptySet<String>(), viewModel.list.value.invalidIds)
            assertFalse(viewModel.detail.value.invalid)
        } finally {
            Dispatchers.resetMain()
            thread.uncaughtExceptionHandler = previousHandler
        }
        assertTrue("构造期间的订阅抛出了异常：$uncaught", uncaught.isEmpty())
    }

    /** 同一天两条有效跑共用日上限：6.76 + 5.10 只计 8.00（真机 12.06 的形状）。 */
    @Test
    fun twoValidRunsOnOneDayShareTheDailyCap() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val modState = SchoolModState(
                repository = object : SchoolModRepository {
                    override suspend fun load(
                        school: String,
                        force: Boolean,
                        atRef: String?,
                    ): Result<SchoolModPick> = Result.success(SchoolModPick(POLICY_MOD_JSON, "ref"))
                },
                scope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher),
                parse = { docWithWindows("06:00:00" to "21:00:00") },
            )
            modState.load("Demo University")
            val viewModel = RunHistoryViewModel(
                repository = RunHistoryRepository(SameDayGateway()),
                modState = modState,
                // The cap arithmetic itself is ywp 的 credited 测试（6760/1240/合计 8000 一条
                // 不差地平移了过去）；这里钉的是接线：请求带 mod 文本、应答按 id 落进状态。
                historyForm = { SAME_DAY_ANSWER },
            )
            viewModel.refresh()
            advanceUntilIdle()

            val credited = viewModel.list.value.creditedMeters
            assertEquals(6760, credited["u-31"])
            assertEquals(1240, credited["u-32"])
            assertEquals(8000, credited.values.sum())
        }

    companion object {
        private val POLICY_MOD_JSON = """
            {"policy":[
              {"minDistance":1000,"dayGoal":5000.0},
              {"minDistance":1500,"dayGoal":8000.0}
            ]}
        """.trimIndent()

        /**
         * The core door's stand-in: it maps the request's raw bean rows into the history rows the
         * page renders (the same `id`/`startedAtMillis`/`validDistanceMeters`/`complete` contract
         * the real door answers), with no window to invalidate on.
         */
        private fun emptyDoor(): (String) -> String = { request ->
            val records = com.google.gson.JsonParser.parseString(request).asJsonObject
                .get("records")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: com.google.gson.JsonArray()
            val rows = records.mapNotNull { element ->
                val bean = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val start = bean.get("startTime")?.takeIf { it.isJsonPrimitive }?.asLong ?: return@mapNotNull null
                val uuid = bean.get("uuid")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
                val rrid = bean.get("rrid")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                val totalDis = bean.get("totalDis")?.takeIf { it.isJsonPrimitive }?.asDouble?.toInt() ?: 0
                """{"id":"${uuid ?: "remote-$rrid"}","startedAtMillis":${if (start > 100_000_000_000L) start else start * 1000},""" +
                    """"distanceMeters":$totalDis,"validDistanceMeters":$totalDis,""" +
                    """"durationMillis":${(bean.get("totalTime")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L) * 1000},""" +
                    """"complete":${bean.get("complete")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false},"rrid":$rrid,""" +
                    """"credited":$totalDis,"invalid":false}"""
            }
            """{"rows":[${rows.joinToString(",")}],"creditedTotal":${records.size() * 2100}}"""
        }

        /**
         * 门答的行形状（`historyForm`：成表 + 逐条 credited/invalid 一起回）。时刻与 ThreeRunGateway
         * 的行一致（03:30 / 08:00 / 08:00，设备时区），机器在哪个时区都成立。
         */
        private fun rowOf(id: String, rrid: Int, time: String, credited: Int, invalid: Boolean, complete: Boolean) =
            """{"id":"$id","startedAtMillis":${LocalDateTime.parse("2026-03-10T$time").atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()},""" +
                """"distanceMeters":2100,"validDistanceMeters":2100,"durationMillis":${1_200_000L},""" +
                """"complete":$complete,"rrid":$rrid,"credited":$credited,"invalid":$invalid}"""

        /** The door's answer while the mod is still loading: only `complete == false` is invalid. */
        private val NO_MOD_ANSWER = """
            {"rows":[
              ${rowOf("u-21", 21, "03:30:00", 2100, false, true)},
              ${rowOf("u-22", 22, "08:00:00", 2100, false, true)},
              ${rowOf("u-23", 23, "08:00:00", 0, true, false)}
            ],"creditedTotal":4200}
        """.trimIndent()

        /** The same list with the mod in: the 03:30 start sits outside 06:00..21:00. */
        private val WITH_MOD_ANSWER = """
            {"rows":[
              ${rowOf("u-21", 21, "03:30:00", 2100, true, true)},
              ${rowOf("u-22", 22, "08:00:00", 2100, false, true)},
              ${rowOf("u-23", 23, "08:00:00", 0, true, false)}
            ],"creditedTotal":4200}
        """.trimIndent()

        /** 2026-12-06 同日两跑：6.76 km 与 5.10 km，同上限分摊后的计入值。 */
        private val SAME_DAY_ANSWER = """
            {"rows":[
              {"id":"u-31","startedAtMillis":${LocalDateTime.parse("2026-12-06T13:36:00").atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()},"distanceMeters":6760,"validDistanceMeters":6760,"durationMillis":3150000,"complete":true,"rrid":31,"credited":6760,"invalid":false},
              {"id":"u-32","startedAtMillis":${LocalDateTime.parse("2026-12-06T15:55:00").atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()},"distanceMeters":5100,"validDistanceMeters":5100,"durationMillis":2865000,"complete":true,"rrid":32,"credited":1240,"invalid":false}
            ],"creditedTotal":8000}
        """.trimIndent()

        /** 2026-12-06 同日两跑：13:36 的 6.76 km 与 15:55 的 5.10 km，都 complete。 */
        private class SameDayGateway : FakeGateway() {
            private fun epochSecond(time: String): Long =
                LocalDateTime.parse("2026-12-06T$time")
                    .atZone(ZoneId.systemDefault()).toEpochSecond()

            override suspend fun runHistory(body: String): ApiReply = replyOf(
                """{"error":10000,"message":"成功","data":[""" +
                    """{"rrid":31,"uuid":"u-31","sportType":1,"totalTime":3150,"totalDis":6760.0,""" +
                    """"validDis":6760.0,""" +
                    """"startTime":${epochSecond("13:36:00")},"complete":true},""" +
                    """{"rrid":32,"uuid":"u-32","sportType":1,"totalTime":2865,"totalDis":5100.0,""" +
                    """"validDis":5100.0,""" +
                    """"startTime":${epochSecond("15:55:00")},"complete":true}]}""",
            )
        }

        /**
         * 与真机 `Dispatchers.Main.immediate` 同样的行为：已在调用线程上就不排队，直接执行。
         * 测试库的 `UnconfinedTestDispatcher` 照样走事件队列，构造期间的同步启动只有这里能演出来。
         */
        private object ImmediateMain : MainCoroutineDispatcher() {
            override val immediate: MainCoroutineDispatcher get() = this
            override fun isDispatchNeeded(context: CoroutineContext): Boolean = false
            override fun dispatch(context: CoroutineContext, block: Runnable) { block.run() }
        }
    }
}
