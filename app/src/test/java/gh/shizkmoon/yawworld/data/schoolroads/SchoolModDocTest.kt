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
 * `validTime` 判定的口径：窗口两端含、记录两端须落在同一窗口、按结束日解析、没有窗口时为 null；
 * 与 `complete` 合成后就是历史页「无效」标签的判据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchoolModDocTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val zone = ZoneId.systemDefault()

    private val dayWindow = docWithWindows("06:00:00" to "21:00:00")

    @Test
    fun aRunInsideTheWindowIsCovered() {
        val (start, stop) = runStartingAt("08:00:00", 1800)
        assertEquals(true, dayWindow.coversRun(start, stop, zone))
    }

    @Test
    fun bothEdgesAreInclusive() {
        val (start, stop) = runStartingAt("06:00:00", 15 * 3600L)
        assertEquals(true, dayWindow.coversRun(start, stop, zone))
    }

    @Test
    fun aRunCrossingEitherEdgeIsOutside() {
        val (lateStart, lateStop) = runStartingAt("20:50:00", 1800)
        assertEquals(false, dayWindow.coversRun(lateStart, lateStop, zone))
        val (earlyStart, earlyStop) = runStartingAt("05:50:00", 1800)
        assertEquals(false, dayWindow.coversRun(earlyStart, earlyStop, zone))
    }

    @Test
    fun aRunWhollyOutsideIsOutside() {
        val (start, stop) = runStartingAt("03:30:00", 1200)
        assertEquals(false, dayWindow.coversRun(start, stop, zone))
    }

    /** 窗口按记录结束那一天解析：跨午夜的记录，开跑时刻落在结束日窗口开始之前。 */
    @Test
    fun windowsResolveOnTheDayTheRunEnds() {
        val (start, stop) = runStartingAt("23:50:00", 1200)
        assertEquals(false, dayWindow.coversRun(start, stop, zone))
    }

    /** 两端各在一个窗口里、中间隔着窗外时间：没有哪一个窗口装下整条记录。 */
    @Test
    fun aRunStraddlingTwoWindowsIsOutside() {
        val twoWindows = docWithWindows("06:00:00" to "08:00:00", "17:00:00" to "19:00:00")
        val (morningStart, morningStop) = runStartingAt("07:00:00", 1800)
        assertEquals(true, twoWindows.coversRun(morningStart, morningStop, zone))
        val (straddleStart, straddleStop) = runStartingAt("07:50:00", 9 * 3600L + 30 * 60L)
        assertEquals(false, twoWindows.coversRun(straddleStart, straddleStop, zone))
    }

    @Test
    fun noWindowMeansNoThreshold() {
        assertNull(docWithWindows().coversRun(0L, 1L, zone))
    }

    /** `complete == false` 不等 mod：窗口还没到就已经是无效；complete 的记录此时无从判定。 */
    @Test
    fun anUncompleteRunIsInvalidBeforeTheModArrives() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = schoolModStateOf(dayWindow, mainDispatcherRule.dispatcher)

            assertTrue(state.isInvalidRun(complete = false, startMillis = 0L, stopMillis = 1L))
            assertFalse(state.isInvalidRun(complete = true, startMillis = 0L, stopMillis = 1L))
        }

    /** mod 到了以后，complete 记录由窗口判定：凌晨的无效，白天的不无效。 */
    @Test
    fun theLoadedWindowDecidesCompleteRuns() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val state = schoolModStateOf(dayWindow, mainDispatcherRule.dispatcher)
            state.load("Demo University")
            advanceUntilIdle()

            val (nightStart, nightStop) = runStartingAt("03:30:00", 1200)
            val (dayStart, dayStop) = runStartingAt("08:00:00", 1800)
            assertTrue(state.isInvalidRun(complete = true, startMillis = nightStart, stopMillis = nightStop))
            assertFalse(state.isInvalidRun(complete = true, startMillis = dayStart, stopMillis = dayStop))
        }
}
