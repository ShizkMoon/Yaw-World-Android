package gh.shizkmoon.yawworld.ui.profile

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.profile.ProfileRepository
import gh.shizkmoon.yawworld.data.profile.ProfileSnapshot
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.profile.SemesterSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The 我的 tab lives for the whole Activity, so a run saved on another tab must push a reload
 * through the track store's change signal — and nothing may poll.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun runsChangedSignalTriggersAReload() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val repository = CountingProfileRepository()
        val signal = MutableStateFlow(0)
        val viewModel = ProfileViewModel(repository, signal)
        advanceUntilIdle()

        assertEquals(1, repository.loads)
        assertEquals(0, viewModel.uiState.value.snapshot?.semester?.runCount)

        signal.value = 1
        advanceUntilIdle()

        assertEquals(2, repository.loads)
        assertEquals(1, viewModel.uiState.value.snapshot?.semester?.runCount)
        assertEquals(0.058, viewModel.uiState.value.snapshot?.semester?.distanceKm ?: -1.0, 1e-9)
    }

    @Test
    fun idleProfileDoesNotReloadOnItsOwn() = runTest(mainDispatcherRule.dispatcher.scheduler) {
        val repository = CountingProfileRepository()
        val viewModel = ProfileViewModel(repository, MutableStateFlow(3))
        advanceUntilIdle()
        assertEquals(1, repository.loads)

        // Ten virtual minutes with no change signal: no polling, no extra loads.
        advanceTimeBy(10 * 60_000L)
        advanceUntilIdle()

        assertEquals(1, repository.loads)
        assertEquals(0, viewModel.uiState.value.snapshot?.semester?.runCount)
    }

    /** Every load reports one more run, so a stale value is visible in the test. */
    private class CountingProfileRepository : ProfileRepository {
        var loads = 0
            private set
        private val runs = mutableListOf<Int>()

        override suspend fun load(): Result<ProfileSnapshot> {
            loads++
            runs += loads - 1
            val count = runs.sum()
            return Result.success(
                ProfileSnapshot(
                    user = ProfileUser("陈屿", "江城大学", "2024 级"),
                    semester = SemesterSummary.of(
                        distanceKm = count * 0.058,
                        goalKm = 60.0,
                        runCount = count,
                        validCount = null,
                    ),
                ),
            )
        }
    }
}
