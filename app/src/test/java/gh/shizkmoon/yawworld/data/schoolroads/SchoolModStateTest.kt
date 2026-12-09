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
 * 学校模组状态的缓存优先读取：普通读取缓存优先、不上写校级缓存——写回只发生在显式
 * 下载（模组弹窗的切版本）之后。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchoolModStateTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aCacheFirstReadNeitherForcesNorSyncs() =
        runTest(mainDispatcherRule.dispatcher.scheduler) {
            val repository = RecordingModRepository()
            val synced = mutableListOf<Pair<String, String>>()
            val state = stateOf(repository) { school, pick -> synced += school to pick.ref }
            state.load("Demo University")
            advanceUntilIdle()
            assertEquals("newest", state.state.value.ref)
            // 缓存优先的读取不上写校级缓存：内容没有变。
            assertEquals(emptyList<Pair<String, String>>(), synced)
            assertEquals(listOf(false to null), repository.calls)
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
