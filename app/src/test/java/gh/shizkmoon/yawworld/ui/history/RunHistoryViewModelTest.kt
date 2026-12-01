package gh.shizkmoon.yawworld.ui.history

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 学期分组的数据状态：学期区间进 ListState（页面据此两级分组），读失败时列表照常、
 * 区间为空（页面回退按日分组）——分组是展示增强，不是数据门槛。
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

    @Test
    fun refreshCarriesTheSemesterSpansNewestFirst() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val span2025 = RunHistoryViewModel.SemesterSpan(9500, "2025-2026-2", 1_740_000_000_000, 1_750_000_000_000)
        val span2026 = RunHistoryViewModel.SemesterSpan(9617, "2026-2027-1", 1_760_000_000_000, 1_770_000_000_000)
        val viewModel = RunHistoryViewModel(
            repository = RunHistoryRepository(TwoRowGateway()),
            semesterSpans = { listOf(span2025, span2026) },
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
}
