package com.campusrun.client.data.teacher

import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.Teacher
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * Bind/unbind are verified, not assumed.
 *
 * `api/v67/student/choose/class`'s body was never captured (docs/26 §0.1), so the repository may
 * not treat a `200` as a binding: it re-reads `student/get/class` and only reports success when the
 * server flags that teacher `myTeacher`. These tests drive that loop through the [TeacherRepository]
 * seam and count requests, so "returned an error" cannot stand in for "nothing was sent".
 */
class TeacherBindingTest {
    private val wang = Teacher(
        id = "api-17530",
        name = "王红娟",
        title = TeacherMapping.UNKNOWN_TITLE,
        department = "周三 12 节体适能",
        classId = 1257037,
        teacherMid = 17530,
    )

    @Test
    fun bindSendsCidAndMidAndSucceedsOnlyAfterTheReadShowsTheTeacherBound() = runTest {
        val api = ScriptedApi(reads = listOf(unbound, boundTo(wang)))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
        assertEquals("one write, then one verification read", 1, api.chooseCalls)
        assertEquals(2, api.classCalls)
        val body = api.chooseBodies.single()
        assertEquals(1257037, body["cid"].asInt)
        assertEquals(17530, body["mid"].asInt)
    }

    /** The trap the whole design exists for: the server accepts and nothing binds. */
    @Test
    fun a200ThatDoesNotChangeTheBindingIsAFailureNotASuccess() = runTest {
        val api = ScriptedApi(reads = List(12) { unbound })
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()!!.message!!
        assertTrue(message, message.contains("没有生效"))
        assertTrue("names the contract and the verification date", message.contains("2026-10-30"))
        assertTrue("tried more than one shape", api.chooseCalls > 1)
    }

    @Test
    fun theSecondBodyShapeIsTriedWhenTheFirstOneBindsNothing() = runTest {
        // Only the second shape (mid→cid) is accepted by this scripted server.
        val api = ScriptedApi(reads = listOf(unbound, unbound, boundTo(wang)))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
        assertEquals(2, api.chooseCalls)
        assertEquals(setOf("cid", "mid"), api.chooseBodies[1].keySet())
        assertTrue(
            "second variant must lead with mid: ${api.chooseBodies[1]}",
            api.chooseBodies[1].toString().startsWith("""{"mid":"""),
        )
    }

    @Test
    fun aBusinessRefusalStopsTheWalkAndKeepsTheServersSentence() = runTest {
        val api = ScriptedApi(reads = listOf(unbound)) { refused() }
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        val message = result.exceptionOrNull()!!.message!!
        assertTrue(message, message.contains("绑定被服务端拒绝"))
        assertTrue(message, message.contains("当前不在选课时间"))
        assertEquals("a refusal is final, no second guess", 1, api.chooseCalls)
    }

    @Test
    fun aTransportFailureIsNotRetriedWithAnotherShape() = runTest {
        val api = ScriptedApi(reads = listOf(unbound)) { throw java.io.IOException("timeout") }
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        assertTrue(result.isFailure)
        assertEquals(1, api.chooseCalls)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("没有发出去"))
    }

    @Test
    fun bindingTheWrongTeacherIsReportedAndNotRetried() = runTest {
        val other = wang.copy(id = "api-2", name = "林知夏", teacherMid = 2)
        val api = ScriptedApi(reads = listOf(unbound, boundTo(other)))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        val message = result.exceptionOrNull()!!.message!!
        assertTrue(message, message.contains("林知夏"))
        assertTrue(message, message.contains("王红娟"))
        assertEquals(1, api.chooseCalls)
    }

    @Test
    fun aRowWithoutIdsSendsNothing() = runTest {
        val api = ScriptedApi(reads = listOf(unbound))

        val result = RemoteTeacherRepository(api).bind(wang.copy(classId = null))

        assertTrue(result.isFailure)
        assertEquals(0, api.chooseCalls)
        assertEquals(0, api.classCalls)
    }

    @Test
    fun aFailedVerificationReadIsNotTreatedAsAHalfBinding() = runTest {
        // First read (cache warm-up) succeeds; every read after the write fails.
        val api = ScriptedApi(reads = listOf(unbound, null, null, null, null))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.bind(wang)

        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull()!!.message!!.contains("已绑定"))
    }

    @Test
    fun unbindSucceedsWhenTheReadShowsNothingBound() = runTest {
        val api = ScriptedApi(reads = listOf(boundTo(wang), unbound))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.unbind()

        assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
        assertEquals(1, api.cancelCalls)
    }

    @Test
    fun anAcceptedUnbindThatLeavesTheBindingInPlaceIsAFailure() = runTest {
        val api = ScriptedApi(reads = listOf(boundTo(wang), boundTo(wang)))
        val repository = RemoteTeacherRepository(api)
        repository.search("").getOrThrow()

        val result = repository.unbind()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("王红娟"))
    }

    @Test
    fun thePageIsToldWritesAreOpen() {
        val repository = RemoteTeacherRepository(ScriptedApi(reads = listOf(unbound)))

        assertTrue(repository.writesEnabled)
        assertNull(repository.writesDisabledReason)
    }

    /** Nothing may call the write paths except through the verification loop. */
    private class ScriptedApi(
        reads: List<String?>,
        private val writeOutcome: (index: Int) -> Response<ResponseBody> = { accepted() },
    ) : SportsWorldApi by FakeSportsWorldApi() {
        private val queue = ArrayDeque(reads)
        private var lastRead: String? = null

        var classCalls = 0
            private set
        var chooseCalls = 0
            private set
        var cancelCalls = 0
            private set
        val chooseBodies = mutableListOf<JsonObject>()

        override suspend fun studentClass(): Response<ResponseBody> {
            classCalls++
            val next = queue.removeFirstOrNull() ?: lastRead
            if (next == null) return Response.error(500, "{}".toResponseBody(JSON))
            lastRead = next
            return Response.success(next.toResponseBody(JSON))
        }

        override suspend fun chooseStudentClass(body: RequestBody): Response<ResponseBody> {
            val buffer = Buffer().also { body.writeTo(it) }
            chooseBodies += JsonParser.parseString(buffer.readUtf8()).asJsonObject
            chooseCalls++
            return writeOutcome(chooseCalls - 1)
        }

        override suspend fun cancelStudentClass(): Response<ResponseBody> {
            cancelCalls++
            return accepted()
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()

        // Fresh body per call: a ResponseBody can only be read once.
        fun accepted(): Response<ResponseBody> =
            Response.success("""{"error":10000,"message":"成功","data":"1"}""".toResponseBody(JSON))

        fun refused(): Response<ResponseBody> =
            Response.success("""{"error":40103,"message":"当前不在选课时间","data":null}""".toResponseBody(JSON))

        fun classBody(myTeacherMid: Int?): String = buildString {
            append("""{"error":10000,"message":"成功","data":{"quitClass":0,"semesterName":"2026-2027-1","teacherResModels":[""")
            listOf(17530 to "王红娟", 2 to "林知夏").forEachIndexed { index, (mid, name) ->
                if (index > 0) append(',')
                append(
                    """{"mid":$mid,"teacherName":"$name","campusId":"11942","myTeacher":${mid == myTeacherMid},""" +
                        """"classResModels":[{"cid":${mid + 1250000},"className":"周三 12 节体适能","myClass":false,"studentCount":42,"maxStudent":50}]}""",
                )
            }
            append("]}}")
        }

        val unbound: String = classBody(null)

        fun boundTo(teacher: Teacher): String = classBody(teacher.teacherMid)
    }
}
