package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * `isInvalidRun` 的门接线：`complete == false` 不等 mod；complete 的记录由 `modCovers` 的
 * `inValidTime` 判定（窗口两端含、只审开跑时刻——这两条的口径钉在 core 的测试里，这里只
 * 钉「门输出怎么变成无效标记」）。canned 门回放 core 的应答形状。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchoolModDocTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /** canned 门：把传进来的 `startMillis` 按 `inValidTime` 的对照表回放。 */
    private fun stateWithCover(covers: Map<Long, Boolean?>, dispatcher: kotlinx.coroutines.CoroutineDispatcher): SchoolModState {
        val door: (String) -> String = { input ->
            val start = coreAnswer(input).get("startMillis")?.asLong ?: 0L
            coreAnswer(
                coreRequest {
                    val value = covers[start]
                    if (value == null) add("inValidTime", com.google.gson.JsonNull.INSTANCE) else addProperty("inValidTime", value)
                    add("inValidDate", com.google.gson.JsonNull.INSTANCE)
                },
            ).toString()
        }
        return schoolModStateOf(docWithWindows("06:00:00" to "21:00:00"), dispatcher, covers = door)
    }

    @Test
    fun anUncompleteRunIsInvalidBeforeTheModArrives() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = stateWithCover(emptyMap(), mainDispatcherRule.dispatcher)

            assertTrue(state.isInvalidRun(complete = false, startMillis = 0L))
            assertFalse(state.isInvalidRun(complete = true, startMillis = 0L))
        }

    /** mod 到了以后，complete 记录由门的判定决定：窗外的无效，窗内不无效，null（没阈值）不无效。 */
    @Test
    fun theDoorAnswerDecidesCompleteRuns() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val inside = runStartAt("08:00:00")
            val outside = runStartAt("03:30:00")
            val state = stateWithCover(
                mapOf(inside to true, outside to false),
                mainDispatcherRule.dispatcher,
            )
            state.load("Demo University")
            advanceUntilIdle()

            assertFalse(state.isInvalidRun(complete = true, startMillis = inside))
            assertTrue(state.isInvalidRun(complete = true, startMillis = outside))
        }

    /** 判定缺席（规则没带 validTime）不减：complete 的记录照旧有效。 */
    @Test
    fun anAbsentVerdictIsNotOutside() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = stateWithCover(mapOf(runStartAt("08:00:00") to null), mainDispatcherRule.dispatcher)
            state.load("Demo University")
            advanceUntilIdle()

            assertEquals(false, state.isInvalidRun(complete = true, startMillis = runStartAt("08:00:00")))
        }
}
