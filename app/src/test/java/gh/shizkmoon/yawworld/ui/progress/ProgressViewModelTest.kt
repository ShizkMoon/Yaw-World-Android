package gh.shizkmoon.yawworld.ui.progress

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.progress.BestRecords
import gh.shizkmoon.yawworld.data.progress.ProgressCalendarDay
import gh.shizkmoon.yawworld.data.progress.ProgressSource
import gh.shizkmoon.yawworld.data.progress.ProgressStats
import gh.shizkmoon.yawworld.data.schoolroads.docWithWindows
import gh.shizkmoon.yawworld.data.schoolroads.schoolModStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun stats(distance: Long) = ProgressStats(
        totalDistanceMeters = distance,
        weekDistanceMeters = distance,
        calendar = List(7) { ProgressCalendarDay(20468L + it, it + 1, it == 3, it == 3) },
        weekBest = BestRecords(8500, 3900, 360.0),
        monthBest = BestRecords(10_000, 4200, 360.0),
    )

    private class CountingSource : ProgressSource {
        var loads = 0
            private set

        override suspend fun load(): Result<ProgressStats> {
            loads++
            return Result.success(
                ProgressStats(
                    totalDistanceMeters = loads.toLong(),
                    weekDistanceMeters = loads.toLong(),
                    calendar = emptyList(),
                    weekBest = BestRecords(null, null, null),
                    monthBest = BestRecords(null, null, null),
                ),
            )
        }
    }

    @Test
    fun runsSavedSignalTriggersAReload() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = CountingSource()
        val signal = MutableStateFlow(0)
        val viewModel = ProgressViewModel(source, signal)
        advanceUntilIdle()
        assertEquals(1, source.loads)
        assertEquals(1L, viewModel.uiState.value.stats?.totalDistanceMeters)

        signal.value = 1
        advanceUntilIdle()
        assertEquals(2, source.loads)
        assertEquals(2L, viewModel.uiState.value.stats?.totalDistanceMeters)
    }

    @Test
    fun aLateModDocTriggersOneReload() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val source = CountingSource()
        val gate = CompletableDeferred<Unit>()
        val modState = schoolModStateOf(
            doc = docWithWindows("06:00:00" to "21:00:00"),
            dispatcher = mainDispatcherRule.dispatcher,
            gate = gate,
        )
        val viewModel = ProgressViewModel(source, MutableStateFlow(0), modState)
        advanceUntilIdle()
        assertEquals(1, source.loads)

        modState.load("江城大学")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, source.loads)
        assertEquals(2L, viewModel.uiState.value.stats?.totalDistanceMeters)
    }

    @Test
    fun bestDurationLabelRoundsDownToWholeMinutes() {
        assertEquals("—", bestDurationLabel(null))
        assertEquals("45 s", bestDurationLabel(45))
        assertEquals("1 min", bestDurationLabel(60))
        assertEquals("65 min", bestDurationLabel(3900))
    }
}
