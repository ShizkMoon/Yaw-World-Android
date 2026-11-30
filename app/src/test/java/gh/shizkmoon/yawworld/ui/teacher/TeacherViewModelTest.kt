package gh.shizkmoon.yawworld.ui.teacher

import gh.shizkmoon.yawworld.MainDispatcherRule
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import gh.shizkmoon.yawworld.data.teacher.SelectedTeacherStore
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TeacherViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val teachers = listOf(
        teacher("t1", "林知夏", "田径教研室"),
        teacher("t2", "周衍", "体能训练中心"),
    )

    @Test
    fun searchSelectAndBindUpdateStore() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = SelectedTeacherStore()
            val repository = FakeTeacherRepository(teachers)
            val viewModel = TeacherViewModel(repository = repository, selectedTeacherStore = store)
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.candidates.size)

            viewModel.onQueryChange("林")
            advanceTimeBy(300)
            advanceUntilIdle()
            assertEquals(listOf("林知夏"), viewModel.uiState.value.candidates.map { it.name })

            viewModel.selectPending(teachers.first())
            viewModel.bindSelected()
            advanceUntilIdle()

            assertEquals("林知夏", store.selected.value?.name)
            assertEquals("林知夏", viewModel.uiState.value.boundTeacher?.name)
            assertEquals(listOf("林知夏"), repository.bound.map { it.name })
        }

    @Test
    fun unbindClearsTheBinding() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = SelectedTeacherStore()
            val repository = FakeTeacherRepository(teachers, currentBinding = teachers.first())
            val viewModel = TeacherViewModel(repository = repository, selectedTeacherStore = store)
            advanceUntilIdle()
            assertEquals("林知夏", viewModel.uiState.value.boundTeacher?.name)
            assertEquals("林知夏", store.selected.value?.name)

            viewModel.unbind()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.boundTeacher)
            assertNull(store.selected.value)
            assertEquals(1, repository.unbindCalls)
        }

    @Test
    fun emptySearchAndFailureAreExposed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = TeacherViewModel(
                repository = FakeTeacherRepository(teachers),
                selectedTeacherStore = SelectedTeacherStore(),
            )
            advanceUntilIdle()

            viewModel.onQueryChange("不存在")
            advanceTimeBy(300)
            advanceUntilIdle()
            assertEquals(emptyList<Teacher>(), viewModel.uiState.value.candidates)
            assertNull(viewModel.uiState.value.error)

            val failing = TeacherViewModel(
                repository = FakeTeacherRepository(teachers, fail = true),
                selectedTeacherStore = SelectedTeacherStore(),
            )
            advanceUntilIdle()
            assertEquals("测试网络错误", failing.uiState.value.error)
        }

    @Test
    fun failedBindKeepsTheOldBindingAndSurfacesTheError() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = SelectedTeacherStore()
            val repository = FakeTeacherRepository(teachers, currentBinding = teachers.first())
            val viewModel = TeacherViewModel(repository = repository, selectedTeacherStore = store)
            advanceUntilIdle()

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

            repository.fail = true
            viewModel.selectPending(teachers.last())
            viewModel.bindSelected()
            advanceUntilIdle()

            assertEquals("林知夏", store.selected.value?.name)
            assertEquals("林知夏", viewModel.uiState.value.boundTeacher?.name)
            assertEquals(listOf("测试网络错误"), events)
        }

    /**
     * The old page could only say "还没有绑定老师"; the quit semester that made the run screen
     * unreachable (run-start e2e round 2) also needs a readable reason.
     */
    @Test
    fun aQuitSemesterIsExposedAsANoteOnTheTeacherPage() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = TeacherViewModel(
                repository = FakeTeacherRepository(
                    teachers,
                    status = TeacherBindingStatus(quitClass = true, semesterName = "2026-2027-1"),
                ),
                selectedTeacherStore = SelectedTeacherStore(),
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull("every myTeacher is false: nothing is bound", state.boundTeacher)
            assertTrue(state.binding.quitClass)
            assertEquals("本学期课程已退出（2026-2027-1），成绩不会记录", state.binding.sentence())
        }

    /** A failed status read must not turn the teacher list into an error screen. */
    @Test
    fun aFailedStatusReadKeepsTheListReadableAndFallsBackToNoNote() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val viewModel = TeacherViewModel(
                repository = FakeTeacherRepository(teachers, statusFails = true),
                selectedTeacherStore = SelectedTeacherStore(),
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull(state.error)
            assertEquals(2, state.candidates.size)
            assertNull(state.binding.sentence())
        }

    /**
     * Read-only mode: the page must still show the candidate rows, but the bind control is
     * disabled and a tap explains why — it must not start a request or emit a success.
     */
    @Test
    fun aDisabledBindingExplainsItselfAndNeverPretendsToSucceed() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = SelectedTeacherStore()
            val repository = FakeTeacherRepository(
                teachers,
                writesEnabled = false,
                writesDisabledReason = "绑定/解绑暂未开放",
            )
            val viewModel = TeacherViewModel(repository = repository, selectedTeacherStore = store)
            advanceUntilIdle()

            val events = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

            val state = viewModel.uiState.value
            assertFalse(state.writesEnabled)
            assertEquals("绑定/解绑暂未开放", state.writesDisabledReason)
            assertEquals("the list is still readable", 2, state.candidates.size)

            viewModel.selectPending(teachers.first())
            viewModel.bindSelected()
            advanceUntilIdle()

            assertTrue("nothing was sent", repository.bound.isEmpty())
            assertNull(store.selected.value)
            assertNull(viewModel.uiState.value.boundTeacher)
            // The same reason covers both controls; nothing reports success.
            assertEquals(listOf("绑定/解绑暂未开放"), events)

            viewModel.unbind()
            advanceUntilIdle()
            assertEquals(0, repository.unbindCalls)
            assertEquals("the reason is repeated for the other control", "绑定/解绑暂未开放", events.last())
        }

    /**
     * 刷新绕过缓存：reload 每次都要真的重读服务端（绑定可能在别处变动），而不是命中仓库
     * 的进程内缓存后原样重放——老师页「刷新按钮没有途径刷新列表」的直接原因。
     */
    @Test
    fun reloadRefreshesBeforeReadingSoTheServerTruthIsFresh() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = FakeTeacherRepository(teachers, currentBinding = teachers.first())
            val viewModel = TeacherViewModel(
                repository = repository,
                selectedTeacherStore = SelectedTeacherStore(),
            )
            advanceUntilIdle()
            assertEquals(1, repository.refreshCalls)

            viewModel.reload()
            advanceUntilIdle()
            assertEquals("the second reload also bypasses the cache", 2, repository.refreshCalls)
        }

    /**
     * 本机存储跟随服务端真相（null 也是真相）：服务端解绑后（currentBinding 为 null），
     * reload 必须清掉本机持久化的老师，否则「我的」页仍显示已绑定——数据源脱钩的直接原因。
     */
    @Test
    fun aBindingDroppedOnTheServerClearsThePersistedStore() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val store = SelectedTeacherStore()
            store.select(teachers.first()) // 本机残留：服务端已解绑，但这里还写着

            val repository = FakeTeacherRepository(teachers, currentBinding = null)
            val viewModel = TeacherViewModel(repository = repository, selectedTeacherStore = store)
            advanceUntilIdle()

            assertNull("the server has no binding", viewModel.uiState.value.boundTeacher)
            assertNull("the persisted copy follows the server", store.selected.value)
        }

    private fun teacher(id: String, name: String, department: String) = Teacher(
        id = id,
        name = name,
        title = "讲师",
        department = department,
        tags = emptyList(),
    )

    private class FakeTeacherRepository(
        private val teachers: List<Teacher>,
        var fail: Boolean = false,
        private val currentBinding: Teacher? = null,
        private var status: TeacherBindingStatus = TeacherBindingStatus.NONE,
        var statusFails: Boolean = false,
        override val writesEnabled: Boolean = true,
        override val writesDisabledReason: String? = null,
    ) : TeacherRepository {
        val bound = mutableListOf<Teacher>()
        var unbindCalls = 0
            private set
        var refreshCalls = 0
            private set
        private var binding: Teacher? = currentBinding

        override suspend fun currentBinding(): Result<Teacher?> {
            if (fail) return Result.failure(IllegalStateException("测试网络错误"))
            return Result.success(binding)
        }

        override suspend fun bindingStatus(): Result<TeacherBindingStatus> =
            if (statusFails) {
                Result.failure(IllegalStateException("测试状态读取失败"))
            } else {
                Result.success(status)
            }

        override suspend fun refresh(): Result<Unit> {
            refreshCalls++
            return Result.success(Unit)
        }

        override suspend fun search(query: String): Result<List<Teacher>> {
            if (fail) return Result.failure(IllegalStateException("测试网络错误"))
            return Result.success(
                teachers.filter { teacher ->
                    teacher.name.contains(query, ignoreCase = true) ||
                        teacher.department.contains(query, ignoreCase = true)
                },
            )
        }

        override suspend fun bind(teacher: Teacher): Result<Unit> {
            if (fail) return Result.failure(IllegalStateException("测试网络错误"))
            binding = teacher
            bound += teacher
            return Result.success(Unit)
        }

        override suspend fun unbind(): Result<Unit> {
            if (fail) return Result.failure(IllegalStateException("测试网络错误"))
            unbindCalls++
            binding = null
            return Result.success(Unit)
        }
    }
}
