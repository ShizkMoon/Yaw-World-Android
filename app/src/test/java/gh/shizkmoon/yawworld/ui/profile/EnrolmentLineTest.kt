package gh.shizkmoon.yawworld.ui.profile

import gh.shizkmoon.yawworld.data.model.Teacher
import org.junit.Assert.assertEquals
import org.junit.Test

/** 学期卡的选课行：「【老师】：课程」，没绑定说「未选课」；没有课程名时只报老师。 */
class EnrolmentLineTest {
    private fun teacher(name: String = "张三", department: String) = Teacher(
        id = "api-1",
        name = name,
        title = "教师",
        department = department,
        teacherMid = 1,
        isBound = true,
    )

    @Test
    fun anUnboundSemesterReadsAsNoEnrolment() {
        assertEquals("未选课", enrolmentLine(null))
    }

    @Test
    fun aBoundTeacherCarriesTheClassNameAfterTheColon() {
        assertEquals("【张三】：篮球1班", enrolmentLine(teacher(department = "篮球1班")))
    }

    @Test
    fun aTeacherWithoutAClassNameDropsTheColon() {
        assertEquals("【张三】", enrolmentLine(teacher(department = "未提供院系")))
        assertEquals("【张三】", enrolmentLine(teacher(department = " ")))
    }
}
