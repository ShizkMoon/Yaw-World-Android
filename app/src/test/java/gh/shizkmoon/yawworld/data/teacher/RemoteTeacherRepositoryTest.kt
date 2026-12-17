package gh.shizkmoon.yawworld.data.teacher

import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.FakeGateway
import gh.shizkmoon.yawworld.data.api.replyOf
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `api/v69/student/get/class` read path, end to end through the core `teacherList` table
 * (`.agents/knowledge/api-endpoint-contracts.md` §9): `teacherResModels[] → TeacherResModel{mid,
 * teacherName, campusId, myTeacher, classResModels[]}`, each `ClassResModel{cid, className,
 * myClass, studentCount, maxStudent}`. The field mapping itself is pinned by ywp's `api/forms.rs`
 * tests; what stays on this side is the wire shapes, the semester flags and the empty-list rule.
 */
class RemoteTeacherRepositoryTest {
    @Test
    fun theReadMapsTheWireRowsThroughTheCoreTable() = runTest {
        val repository = RemoteTeacherRepository(FakeClassApi(teacherListBody))

        val teachers = repository.search("").getOrThrow()

        assertEquals(1, teachers.size)
        val lin = teachers.single()
        assertEquals("api-9001", lin.id)
        assertEquals("林知夏", lin.name)
        assertEquals("C-01", lin.staffNo)
        assertEquals(9001, lin.teacherMid)
        assertEquals(401, lin.classId)
        assertEquals("2024 级体育 1 班", lin.className)
        assertEquals(listOf("2024 级体育 1 班", "2024 级体育 2 班"), lin.tags)
        assertTrue(lin.isBound)
        assertEquals(2, lin.classes.size)
        assertEquals(42, lin.classes[0].studentCount)
        assertEquals(50, lin.classes[0].maxStudent)
    }

    @Test
    fun unusableRowsAreDroppedAndDuplicatesCollapse() = runTest {
        val body = """
            {"error":10000,"message":"成功","data":{"teacherResModels":[
              {"mid":0,"teacherName":"没有 id"},
              {"mid":9003,"teacherName":""},
              {"mid":9004,"teacherName":"苏遥"},
              {"mid":9004,"teacherName":"苏遥"}
            ]}}
        """.trimIndent()
        val repository = RemoteTeacherRepository(FakeClassApi(body))

        val teachers = repository.search("").getOrThrow()

        assertEquals(listOf("苏遥"), teachers.map { it.name })
        assertEquals(listOf(9004), teachers.map { it.teacherMid })
    }

    @Test
    fun missingDisplayFieldsStayAtDocumentedDefaultsInsteadOfGuesses() = runTest {
        val body = """
            {"error":10000,"message":"成功","data":{"teacherResModels":[{"mid":7001,"teacherName":"陈默"}]}}
        """.trimIndent()
        val repository = RemoteTeacherRepository(FakeClassApi(body))

        val teacher = repository.search("").getOrThrow().single()

        assertEquals(TeacherMapping.UNKNOWN_TITLE, teacher.title)
        assertEquals(TeacherMapping.UNKNOWN_CLASS_NAME, teacher.className)
        assertNull(teacher.classId)
    }

    @Test
    fun anEmptyTeacherListIsAnErrorNotAnEmptySuccess() = runTest {
        val repository = RemoteTeacherRepository(FakeClassApi("""{"error":10000,"message":"成功","data":{}}"""))

        val result = repository.search("")

        val message = result.exceptionOrNull()!!.message!!
        assertTrue(message, message.contains("老师列表是空的"))
    }

    @Test
    fun aBusinessRefusalKeepsTheServersSentence() = runTest {
        val repository = RemoteTeacherRepository(
            FakeClassApi("""{"error":40100,"message":"请先登录","data":null}"""),
        )

        val result = repository.search("")

        assertTrue(result.exceptionOrNull()!!.message!!.contains("请先登录"))
    }

    // ---- quitClass: the state the run page has to be able to explain ---------------------

    /**
     * The captured quit-semester read (run-start e2e round 2): `quitClass: 1`, not one row
     * `myTeacher`. The page needs a readable reason, and the binding is null, not an error.
     */
    @Test
    fun quitSemesterIsParsedIntoTheBindingStatusAndLeavesNoCurrentBinding() = runTest {
        val repository = RemoteTeacherRepository(FakeClassApi(quitBody))

        val status = repository.bindingStatus().getOrThrow()
        val binding = repository.currentBinding().getOrThrow()

        assertTrue(status.quitClass)
        assertEquals("2026-2027-1", status.semesterName)
        assertEquals("本学期课程已退出（2026-2027-1）", status.sentence())
        // Every myTeacher is false: nothing is the current binding, and that is not an error.
        assertNull(binding)
        assertEquals(2, repository.search("").getOrThrow().size)
    }

    @Test
    fun theOnlyMyTeacherRowIsTheCurrentBinding() = runTest {
        val repository = RemoteTeacherRepository(FakeClassApi(boundBody))

        val binding = repository.currentBinding().getOrThrow()
        val status = repository.bindingStatus().getOrThrow()

        assertEquals("周衍", binding?.name)
        assertFalse(status.quitClass)
        assertNull("a normal semester has no note", status.sentence())
    }

    @Test
    fun theBoundRowsShapeChangeSurvivesTheMapping() = runTest {
        // 绑定老师的 classResModels 只剩 myClass 的班，计数键是 null（知识库 §老师与选课）。
        val body = """
            {"error":10000,"message":"成功","data":{"quitClass":0,"semesterName":"2026-2027-1","teacherResModels":[
              {"mid":9002,"teacherName":"周衍","myTeacher":true,
               "classResModels":[{"cid":501,"className":"体能训练中心","myClass":true,"maxStudent":null,"studentCount":null}]}
            ]}}
        """.trimIndent()
        val repository = RemoteTeacherRepository(FakeClassApi(body))

        val binding = repository.currentBinding().getOrThrow()

        assertEquals("周衍", binding?.name)
        assertEquals(listOf("体能训练中心"), binding?.classes?.map { it.className })
        assertEquals(501, binding?.classId)
    }

    private class FakeClassApi(private val body: String) : FakeGateway() {
        override suspend fun studentClass(): ApiReply = replyOf(body)
    }

    private companion object {
        val teacherListBody = """
            {"error":10000,"message":"成功","data":{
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
            }}
        """.trimIndent()

        val quitBody = """
            {"error":10000,"message":"成功","data":{
              "quitClass": 1,
              "semesterName": "2026-2027-1",
              "teacherResModels": [
                {"mid": 9001, "teacherName": "林知夏", "myTeacher": false,
                 "classResModels": [{"cid": 401, "className": "田径", "myClass": false}]},
                {"mid": 9002, "teacherName": "周衍", "myTeacher": false,
                 "classResModels": [{"cid": 402, "className": "体能训练中心", "myClass": false}]}
              ]
            }}
        """.trimIndent()

        val boundBody = """
            {"error":10000,"message":"成功","data":{
              "quitClass": 0,
              "semesterName": "2026-2027-1",
              "teacherResModels": [
                {"mid": 9001, "teacherName": "林知夏", "myTeacher": false},
                {"mid": 9002, "teacherName": "周衍", "myTeacher": true}
              ]
            }}
        """.trimIndent()
    }
}
