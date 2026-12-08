package gh.shizkmoon.yawworld.data.schoolroads

import gh.shizkmoon.yawworld.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * 我的页刷新按钮的模组部分：重新下载必须停在选手选定的 ref 上，不能自己跳回清单的默认版本。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchoolModStateTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun reDownloadAsksForTheSelectedRefInsteadOfTheNewest() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = RecordingModRepository()
            val synced = mutableListOf<Pair<String, String>>()
            val state = stateOf(repository) { school, pick -> synced += school to pick.ref }
            state.load("Demo University")
            advanceUntilIdle()
            assertEquals("newest", state.state.value.ref)
            // 缓存优先的读取不上写校级缓存：内容没有变。
            assertEquals(emptyList<Pair<String, String>>(), synced)

            state.reDownload("Demo University")
            advanceUntilIdle()

            // (force, atRef)：第一次是缓存优先的普通读取，第二次是选定 ref 的强制下载。
            assertEquals(listOf(false to null, true to "newest"), repository.calls)
            assertEquals(listOf("Demo University" to "newest"), synced)
        }

    @Test
    fun reDownloadWithoutALoadedVersionFallsBackToTheNewest() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = RecordingModRepository()
            val state = stateOf(repository)

            state.reDownload("Demo University")
            advanceUntilIdle()

            assertEquals(listOf(true to null), repository.calls)
        }

    private fun stateOf(
        repository: SchoolModRepository,
        onDownloaded: suspend (String, SchoolModPick) -> Unit = { _, _ -> },
    ) = SchoolModState(
        repository = repository,
        scope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher),
        parse = { docWithWindows() },
        onDownloaded = onDownloaded,
    )

    /** 回放每次读取的参数；没指定 ref 时按清单默认版本（最后一个）回答。 */
    private class RecordingModRepository : SchoolModRepository {
        val calls = mutableListOf<Pair<Boolean, String?>>()

        override suspend fun load(
            school: String,
            force: Boolean,
            atRef: String?,
        ): Result<SchoolModPick> {
            calls += force to atRef
            return Result.success(SchoolModPick("""{"policy":[]}""", atRef ?: "newest"))
        }
    }
}
