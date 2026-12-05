package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/**
 * `validTime` 判定的口径：只审开跑时刻（拟真链的开始时间 = 当前时刻 − 总用时，倒推出的那一刻
 * 落在窗内即有效；服务端 11016 同口径）、窗口两端含、按开跑那天解析、没有窗口时为 null；
 * 与 `complete` 合成后就是历史页「无效」标记与我的页有效次数的判据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchoolModDocTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val zone = ZoneId.systemDefault()

    private val dayWindow = docWithWindows("06:00:00" to "21:00:00")

    /** 2026-03-10 [time] 开跑的时刻（毫秒）；结束时刻不参与判定，只配对返回便于阅读。 */
    private fun startAt(time: String): Long = runStartingAt(time, 1800).first

    @Test
    fun aStartInsideTheWindowIsCovered() {
        assertEquals(true, dayWindow.coversStart(startAt("08:00:00"), zone))
    }

    @Test
    fun bothEdgesAreInclusive() {
        assertEquals(true, dayWindow.coversStart(startAt("06:00:00"), zone))
        assertEquals(true, dayWindow.coversStart(startAt("21:00:00"), zone))
    }

    @Test
    fun aStartOutsideIsOutside() {
        assertEquals(false, dayWindow.coversStart(startAt("05:50:00"), zone))
        assertEquals(false, dayWindow.coversStart(startAt("21:00:01"), zone))
        assertEquals(false, dayWindow.coversStart(startAt("03:30:00"), zone))
    }

    /** 结束时刻不审：20:50 开跑、21:05 结束的记录仍算窗内（服务端只看开始）。 */
    @Test
    fun theStopTimeIsNotJudged() {
        assertEquals(true, dayWindow.coversStart(startAt("20:50:00"), zone))
    }

    @Test
    fun noWindowMeansNoThreshold() {
        assertNull(docWithWindows().coversStart(0L, zone))
    }

    /** `complete == false` 不等 mod：窗口还没到就已经是无效；complete 的记录此时无从判定。 */
    @Test
    fun anUncompleteRunIsInvalidBeforeTheModArrives() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = schoolModStateOf(dayWindow, mainDispatcherRule.dispatcher)

            assertTrue(state.isInvalidRun(complete = false, startMillis = 0L))
            assertFalse(state.isInvalidRun(complete = true, startMillis = 0L))
        }

    /** mod 到了以后，complete 记录由开跑时刻判定：凌晨的无效，白天的不无效。 */
    @Test
    fun theLoadedWindowDecidesCompleteRuns() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = schoolModStateOf(dayWindow, mainDispatcherRule.dispatcher)
            state.load("Demo University")
            advanceUntilIdle()

            assertTrue(state.isInvalidRun(complete = true, startMillis = startAt("03:30:00")))
            assertFalse(state.isInvalidRun(complete = true, startMillis = startAt("08:00:00")))
        }
}
