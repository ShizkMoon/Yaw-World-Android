package com.campusrun.client.data.teacher

import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.model.TeacherBindingStatus
import kotlinx.coroutines.delay

/**
 * Local demo data. Every teacher below is fictional; the names and departments are not from any
 * real institution. The demo binding is kept in memory only.
 */
class DemoTeacherRepository : TeacherRepository {
    private val teachers = listOf(
        Teacher(
            id = "t-lin-zhixia",
            name = "林知夏",
            title = "副教授",
            department = "体育学院 · 田径教研室",
            campus = "东湖校区",
            rating = 4.9,
            sessionCount = 286,
            tags = listOf("配速稳定", "夜跑"),
            classId = 101,
            teacherMid = 1001,
            isDemo = true,
        ),
        Teacher(
            id = "t-zhou-yan",
            name = "周衍",
            title = "讲师",
            department = "体育学院 · 体能训练中心",
            campus = "东湖校区",
            rating = 4.8,
            sessionCount = 214,
            tags = listOf("新手友好", "节奏跑"),
            classId = 102,
            teacherMid = 1002,
            isDemo = true,
        ),
        Teacher(
            id = "t-song-qing",
            name = "宋青",
            title = "教授",
            department = "运动科学学院",
            campus = "南山校区",
            rating = 4.7,
            sessionCount = 191,
            tags = listOf("耐力训练", "晨跑"),
            classId = 103,
            teacherMid = 1003,
            isDemo = true,
        ),
        Teacher(
            id = "t-he-chuan",
            name = "何川",
            title = "助教",
            department = "校田径队",
            campus = "东湖校区",
            rating = 4.6,
            sessionCount = 143,
            tags = listOf("间歇跑", "拉伸"),
            classId = 104,
            teacherMid = 1004,
            isDemo = true,
        ),
        Teacher(
            id = "t-gu-nan",
            name = "顾南",
            title = "副教授",
            department = "体育学院 · 运动康复",
            campus = "西溪校区",
            rating = 4.8,
            sessionCount = 175,
            tags = listOf("康复跑", "低强度"),
            classId = 105,
            teacherMid = 1005,
            isDemo = true,
        ),
        Teacher(
            id = "t-luo-wen",
            name = "罗文",
            title = "讲师",
            department = "体育学院 · 球类教研室",
            campus = "南山校区",
            rating = 4.5,
            sessionCount = 98,
            tags = listOf("周末跑", "轻松"),
            classId = 106,
            teacherMid = 1006,
            isDemo = true,
        ),
    )

    private var bound: Teacher? = null

    override suspend fun currentBinding(): Result<Teacher?> {
        delay(120)
        return Result.success(bound)
    }

    /** Demo data has no semester of its own, so there is never a quit note to show. */
    override suspend fun bindingStatus(): Result<TeacherBindingStatus> =
        Result.success(TeacherBindingStatus.NONE)

    override suspend fun search(query: String): Result<List<Teacher>> {
        delay(320)
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        if (terms.isEmpty()) return Result.success(teachers)
        return Result.success(
            teachers.filter { teacher ->
                val haystack = listOf(
                    teacher.name,
                    teacher.title,
                    teacher.department,
                    teacher.campus,
                    teacher.tags.joinToString(" "),
                ).joinToString(" ")
                terms.all { term -> haystack.contains(term, ignoreCase = true) }
            },
        )
    }

    override suspend fun bind(teacher: Teacher): Result<Unit> {
        delay(180)
        bound = teacher.copy(isBound = true)
        return Result.success(Unit)
    }

    override suspend fun unbind(): Result<Unit> {
        delay(180)
        bound = null
        return Result.success(Unit)
    }
}
