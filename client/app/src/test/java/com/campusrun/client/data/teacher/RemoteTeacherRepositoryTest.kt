package com.campusrun.client.data.teacher

import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.entity.TeaClassResModel
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the `api/v69/student/get/class` contract against `entity.TeaClassResModel`
 * (docs/16 §9): `teacherResModels[] → TeacherResModel{mid, teacherName, campusId, myTeacher,
 * classResModels[]}`, each `ClassResModel{cid, className, myClass, studentCount, maxStudent}`.
 */
class RemoteTeacherRepositoryTest {
    private val gson = Gson()

    private fun model(json: String) =
        gson.fromJson(JsonParser.parseString(json), TeaClassResModel::class.java)

    @Test
    fun modelDecodesTopLevelFieldsAndTeacherRows() {
        val root = model(
            """
            {
              "startTime": 1756684800000,
              "endTime": 1769875200000,
              "systemTime": 1759000000000,
              "semesterName": "2026-2027 学年第一学期",
              "quitClass": 0,
              "teacherResModels": [
                {
                  "mid": 9001,
                  "teacherName": "林知夏",
                  "campusId": "C-01",
                  "myTeacher": true,
                  "classResModels": [
                    {"cid": 401, "className": "2024 级体育 1 班", "studentCount": 42, "maxStudent": 50, "myClass": true},
                    {"cid": 402, "className": "2024 级体育 2 班", "studentCount": 38, "maxStudent": 50, "myClass": false}
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals("2026-2027 学年第一学期", root.semesterName)
        assertEquals(1756684800000L, root.startTime)
        assertEquals(1, root.teacherResModels!!.size)

        val teachers = TeacherMapping.teachers(root)

        assertEquals(1, teachers.size)
        val lin = teachers.single()
        assertEquals("api-9001", lin.id)
        assertEquals("林知夏", lin.name)
        assertEquals(9001, lin.teacherMid)
        assertEquals(401, lin.classId)
        assertTrue(lin.isBound)
    }

    @Test
    fun myClassWinsOverTheFirstClassAndItsNameBecomesTheDepartment() {
        val root = model(
            """
            {
              "teacherResModels": [
                {
                  "mid": 9002,
                  "teacherName": "周衍",
                  "myTeacher": false,
                  "classResModels": [
                    {"cid": 500, "className": "备用班", "myClass": false},
                    {"cid": 501, "className": "体能训练中心", "myClass": true}
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val teacher = TeacherMapping.teachers(root).single()

        // No myClass flag is false for every row here: the flagged class is the binding target.
        assertEquals(501, teacher.classId)
        assertEquals("体能训练中心", teacher.department)
        assertEquals(listOf("备用班", "体能训练中心"), teacher.tags)
        assertEquals(false, teacher.isBound)
    }

    @Test
    fun rowsWithoutMidOrNameAreDroppedAndDuplicatesCollapse() {
        val root = model(
            """
            {
              "teacherResModels": [
                {"mid": 0, "teacherName": "没有 id"},
                {"mid": 9003, "teacherName": ""},
                {"mid": 9004, "teacherName": "苏遥"},
                {"mid": 9004, "teacherName": "苏遥"}
              ]
            }
            """.trimIndent(),
        )

        val teachers = TeacherMapping.teachers(root)

        assertEquals(listOf("苏遥"), teachers.map { it.name })
        assertEquals(listOf(9004), teachers.map { it.teacherMid })
    }

    @Test
    fun missingDisplayFieldsStayAtDocumentedDefaultsInsteadOfGuesses() {
        val root = model("""{"teacherResModels":[{"mid": 7001, "teacherName": "陈默"}]}""")

        val teacher = TeacherMapping.teachers(root).single()

        assertEquals(TeacherMapping.UNKNOWN_TITLE, teacher.title)
        assertEquals(TeacherMapping.UNKNOWN_DEPARTMENT, teacher.department)
        // campusId is an id, not a name: never shown as a campus.
        assertEquals("", teacher.campus)
        assertEquals(0.0, teacher.rating, 0.0)
        assertEquals(0, teacher.sessionCount)
        assertNull(teacher.classId)
        assertEquals(false, teacher.isDemo)
    }

    @Test
    fun absentTeacherListIsNotAnEmptySuccess() {
        val empty = model("{}")

        assertNull(empty.teacherResModels)
        assertTrue(TeacherMapping.teachers(empty).isEmpty())
    }

    // ---- quitClass: the state the run page has to be able to explain ---------------------

    /**
     * The captured quit-semester read (run-start e2e round 2): `quitClass: 1`, 36 teacher rows, not
     * one of them `myTeacher`. `quitClass` was already decoded by `TeaClassResModel` but nothing
     * read it, so the page could only say "还没有绑定老师".
     */
    @Test
    fun quitSemesterIsParsedIntoTheBindingStatusAndLeavesNoCurrentBinding() = runTest {
        val body = """
            {
              "error": 0,
              "message": "ok",
              "data": {
                "quitClass": 1,
                "semesterName": "2026-2027-1",
                "teacherResModels": [
                  {"mid": 9001, "teacherName": "林知夏", "myTeacher": false,
                   "classResModels": [{"cid": 401, "className": "田径", "myClass": false}]},
                  {"mid": 9002, "teacherName": "周衍", "myTeacher": false,
                   "classResModels": [{"cid": 402, "className": "体能训练中心", "myClass": false}]}
                ]
              }
            }
        """.trimIndent()
        val repository = RemoteTeacherRepository(FakeClassApi(body))

        val status = repository.bindingStatus().getOrThrow()
        val binding = repository.currentBinding().getOrThrow()

        assertTrue(status.quitClass)
        assertEquals("2026-2027-1", status.semesterName)
        assertEquals("本学期课程已退出（2026-2027-1），成绩不会记录", status.sentence())
        // Every myTeacher is false: nothing is the current binding, and that is not an error.
        assertNull(binding)
        assertEquals(2, repository.search("").getOrThrow().size)
    }

    @Test
    fun theOnlyMyTeacherRowIsTheCurrentBinding() = runTest {
        val body = """
            {
              "error": 0,
              "message": "ok",
              "data": {
                "quitClass": 0,
                "semesterName": "2026-2027-1",
                "teacherResModels": [
                  {"mid": 9001, "teacherName": "林知夏", "myTeacher": false},
                  {"mid": 9002, "teacherName": "周衍", "myTeacher": true}
                ]
              }
            }
        """.trimIndent()
        val repository = RemoteTeacherRepository(FakeClassApi(body))

        val binding = repository.currentBinding().getOrThrow()
        val status = repository.bindingStatus().getOrThrow()

        assertEquals("周衍", binding?.name)
        assertFalse(status.quitClass)
        assertNull("a normal semester has no note", status.sentence())
    }

    private class FakeClassApi(private val body: String) : SportsWorldApi by FakeSportsWorldApi() {
        override suspend fun studentClass(): Response<ResponseBody> =
            Response.success(body.toResponseBody("application/json".toMediaType()))
    }
}

/** The mapping tests never touch the network; any call is a test bug. */
internal class FakeSportsWorldApi : SportsWorldApi {
    override suspend fun checkGeeUse(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun geeValidate(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun login(authorization: String, body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun homePageBaseUserInfo(uid: String): Response<ResponseBody> = unsupported()
    override suspend fun logout(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun userInfo(): Response<ResponseBody> = unsupported()
    override suspend fun studentClass(): Response<ResponseBody> = unsupported()
    override suspend fun cancelStudentClass(): Response<ResponseBody> = unsupported()
    override suspend fun chooseStudentClass(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun runHistory(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun runRecord(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun saveRunRecord(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun campusZoneList(unid: String): Response<ResponseBody> = unsupported()
    override suspend fun destinationRunPoints(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun runModePolicy(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun runDistancePoints(
        distance: Int,
        body: RequestBody,
    ): Response<ResponseBody> = unsupported()
    override suspend fun runGeoFences(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun semesterRunSummary(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun semesterInfo(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun homePage(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun obsTemporaryUrl(body: RequestBody): Response<ResponseBody> = unsupported()
    override suspend fun serverTime(): Response<ResponseBody> = unsupported()
    override suspend fun uploadOriginalSign(body: RequestBody): Response<ResponseBody> = unsupported()

    private fun unsupported(): Nothing = error("network must not be used by parsing tests")
}
