package com.campusrun.client.data.teacher

import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.Teacher
import com.google.gson.JsonObject
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * The operator's ruling — "老师绑定保持只读" — pinned at the repository, not just in the UI.
 *
 * `bind()`/`unbind()` must fail **before** any request is built: a body-inference bug or a future
 * caller cannot reach `api/v67/student/choose/class` / `api/v43/student/cancel/class` while the
 * contracts are unverified. These tests count the calls, so "returned an error" is not enough.
 *
 * The read side keeps its own guarantees: the endpoint is named in a failure, a failure is not
 * cached (so 「重试」 really re-requests), and an empty list is reported rather than rendered as
 * a silent empty page.
 */
class TeacherReadOnlyTest {
    private val teacher = Teacher(
        id = "api-9001",
        name = "林知夏",
        title = TeacherMapping.UNKNOWN_TITLE,
        department = "田径教研室",
        classId = 401,
        teacherMid = 9001,
    )

    @Test
    fun bindFailsWithTheUnavailableReasonAndNeverCallsTheChooseEndpoint() = runTest {
        val api = RecordingApi()

        val result = RemoteTeacherRepository(api).bind(teacher)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is ApiException)
        assertEquals(RemoteTeacherRepository.BINDING_UNAVAILABLE.message, error!!.message)
        assertEquals("no write request may be built", 0, api.chooseCalls)
        assertEquals(0, api.cancelCalls)
    }

    @Test
    fun unbindAlsoNeverCallsTheCancelEndpoint() = runTest {
        val api = RecordingApi()

        val result = RemoteTeacherRepository(api).unbind()

        assertTrue(result.isFailure)
        assertEquals(RemoteTeacherRepository.BINDING_UNAVAILABLE.message, result.exceptionOrNull()!!.message)
        assertEquals(0, api.cancelCalls)
        assertEquals(0, api.chooseCalls)
    }

    @Test
    fun thePageIsToldWritesAreDisabledBeforeItRendersAnyButton() {
        val repository = RemoteTeacherRepository(RecordingApi())

        assertFalse(repository.writesEnabled)
        val reason = repository.writesDisabledReason
        assertNotNull(reason)
        assertTrue(reason.contains("未开放"))
    }

    /** The inferred `choose/class` payload is kept for a future capture, but nothing sends it. */
    @Test
    fun theAwaitingPayloadKeepsItsInferredShapeWithoutBeingSent() {
        val repository = RemoteTeacherRepository(RecordingApi())

        val body = repository.chooseClassBody(teacher)!!

        assertEquals(setOf("cid", "mid", "className", "teacherName"), body.keySet())
        assertEquals(401, body["cid"].asInt)
        assertEquals(9001, body["mid"].asInt)
        assertEquals("田径教研室", body["className"].asString)
        assertEquals("林知夏", body["teacherName"].asString)

        // Without a binding target there is no payload at all.
        assertNull(repository.chooseClassBody(teacher.copy(classId = null)))
        assertNull(repository.chooseClassBody(teacher.copy(teacherMid = null)))
    }

    @Test
    fun aReadFailureNamesTheEndpointAndSaysItCanBeRetried() = runTest {
        val api = RecordingApi(studentClass = Response.error(500, "{}".toResponseBody(JSON)))

        val result = RemoteTeacherRepository(api).currentBinding()

        val message = result.exceptionOrNull()!!.message!!
        assertTrue(message, message.contains(RemoteTeacherRepository.STUDENT_CLASS_ENDPOINT))
        assertTrue(message, message.contains("HTTP 500"))
        assertTrue(message, message.contains("重试"))
    }

    @Test
    fun aFailedReadIsNotCachedSoRetryIssuesAFreshRequest() = runTest {
        val api = RecordingApi(studentClass = Response.error(500, "{}".toResponseBody(JSON)))
        val repository = RemoteTeacherRepository(api)

        assertTrue(repository.currentBinding().isFailure)
        assertEquals(1, api.classCalls)

        api.studentClass = Response.success(CLASS_BODY.toResponseBody(JSON))
        val binding = repository.currentBinding().getOrThrow()

        assertEquals(2, api.classCalls)
        assertEquals("林知夏", binding?.name)
    }

    /** A business refusal (`error != 10000`) keeps the server's sentence instead of a bare status. */
    @Test
    fun aBusinessRefusalKeepsTheServerMessage() = runTest {
        val api = RecordingApi(
            studentClass = Response.success(
                """{"error":40103,"message":"当前不在选课时间","data":null}""".toResponseBody(JSON),
            ),
        )

        val message = RemoteTeacherRepository(api).search("").exceptionOrNull()!!.message!!

        assertTrue(message, message.contains("业务错误：当前不在选课时间"))
        assertTrue(message, message.contains("重试"))
    }

    @Test
    fun aSuccessfulReadIsCachedSoSwitchingTabsDoesNotRefetch() = runTest {
        val api = RecordingApi()
        val repository = RemoteTeacherRepository(api)

        repository.search("").getOrThrow()
        repository.bindingStatus().getOrThrow()
        repository.currentBinding().getOrThrow()

        assertEquals(1, api.classCalls)
    }

    @Test
    fun anEmptyClassListSaysSoInsteadOfRenderingAnEmptyPage() = runTest {
        val api = RecordingApi(studentClass = Response.success("""{"error":0,"data":{}}""".toResponseBody(JSON)))

        val message = RemoteTeacherRepository(api).search("").exceptionOrNull()!!.message!!

        assertTrue(message, message.contains("teacherResModels"))
        assertTrue(message, message.contains("重试"))
    }

    /** Every 36-row page read is `student/get/class`; writes are counted so "never sent" is real. */
    private class RecordingApi(
        var studentClass: Response<ResponseBody> = Response.success(CLASS_BODY.toResponseBody(JSON)),
    ) : SportsWorldApi by FakeSportsWorldApi() {
        var classCalls = 0
            private set
        var chooseCalls = 0
            private set
        var cancelCalls = 0
            private set

        override suspend fun studentClass(): Response<ResponseBody> {
            classCalls++
            return studentClass
        }

        override suspend fun chooseStudentClass(body: RequestBody): Response<ResponseBody> {
            chooseCalls++
            return Response.success("""{"error":0,"data":true}""".toResponseBody(JSON))
        }

        override suspend fun cancelStudentClass(): Response<ResponseBody> {
            cancelCalls++
            return Response.success("""{"error":0,"data":true}""".toResponseBody(JSON))
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()

        /**
         * Live-shaped (2026-10-30): `campusId` is a string and each teacher carries `classResModels`.
         * `myTeacher` is true here only so a binding exists to read back; the all-false quit
         * semester is covered by `RemoteTeacherRepositoryTest`.
         */
        val CLASS_BODY = """
            {
              "error": 10000,
              "message": "成功",
              "data": {
                "quitClass": 0,
                "semesterName": "2026-2027-1",
                "teacherResModels": [
                  {"mid": 9001, "teacherName": "林知夏", "campusId": "11942", "myTeacher": true,
                   "classResModels": [
                     {"cid": 401, "className": "周三 12 节体适能", "myClass": false, "studentCount": 42, "maxStudent": 50}
                   ]}
                ]
              }
            }
        """.trimIndent()
    }
}
