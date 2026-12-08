package gh.shizkmoon.yawworld.data.model

import gh.shizkmoon.yawworld.data.model.entity.ClassResModel
import java.time.LocalDateTime

data class CampusUser(
    val id: String,
    val displayName: String,
    val school: String,
    val studentNo: String,
)

data class AuthCredentials(
    val account: String,
    val password: String,
)

sealed interface AuthState {
    data object SignedOut : AuthState
    data object GeeTestRequired : AuthState
    data object VerifyingCaptcha : AuthState
    data object SigningIn : AuthState
    data class SignedIn(val user: CampusUser) : AuthState
}

/**
 * A teacher row for the binding screen.
 *
 * Every field here comes from the server (`entity.TeacherResModel` + `ClassResModel`); there is
 * **no** rating or session-count field on the wire, so the client keeps none. The binding
 * is 选老师 + 选课 and nothing else: [className] is the primary class (course) the teacher runs,
 * and [tags] carries every class name the search filters on.
 */
data class Teacher(
    val id: String,
    val name: String,
    val title: String,
    val className: String,
    /**
     * 教职工号，官方「选择授课老师」列表里姓名下方的那串数字。服务端把它放在老师行的
     * `campusId` 键里（2026-12-08 现网核对：号码与官方界面逐行一致）。
     */
    val staffNo: String? = null,
    /** The class names this teacher runs; the search haystack and the card's chips. */
    val tags: List<String> = emptyList(),
    val classId: Int? = null,
    val teacherMid: Int? = null,
    /**
     * Every class this teacher runs, in server order. A teacher is not a binding target on its
     * own — `choose/class` takes a `cid` — so the page lets the student pick among these when
     * there is a real choice to make.
     */
    val classes: List<ClassResModel> = emptyList(),
    /** True for the teacher the account is currently bound to (from this launch's API read). */
    val isBound: Boolean = false,
)

/**
 * What `api/v69/student/get/class` says about this account's semester.
 *
 * [quitClass] is the server's own "this semester's class was quit" flag (the field the response
 * raw body carries). It is a **note**, not a gate: a runner whose class was quit still records on
 * this device, the record just will not count towards a course. [semesterName] is only used to
 * make that sentence readable.
 */
data class TeacherBindingStatus(
    val quitClass: Boolean = false,
    val semesterName: String? = null,
) {
    /** The note beside 「尚未绑定老师」; null when there is nothing to say. */
    fun sentence(): String? = if (quitClass) {
        if (semesterName.isNullOrBlank()) {
            "本学期课程已退出"
        } else {
            "本学期课程已退出（$semesterName）"
        }
    } else {
        null
    }

    companion object {
        val NONE = TeacherBindingStatus()
    }
}

data class RunRecord(
    val id: String,
    val startedAt: LocalDateTime,
    val distanceMeters: Int,
    /**
     * 服务端单条判定里程（records 列表键 validDis，米）。它等于这条记录的判定结果，**不含**
     * 每日上限：同一自然日两条都有效时，各自的 validDis 相加会超过 dayGoal，学期汇总
     * `semesterValidDis` 才按日封顶（2026-12-07 现网实测：12-06 两条 6760 / 5099，学期卡只认
     * 8000）。计入里程的日封顶因此仍在本地做，但单条输入用这个字段而不是 totalDis。
     */
    val validDistanceMeters: Int = distanceMeters,
    val durationMillis: Long,
    val coachName: String,
    val routeName: String,
    /** 达标（records 列表键 complete）；本机构造的记录没有服务端判定，恒 false。 */
    val complete: Boolean = false,
    /**
     * 服务端记录行键 rrid；本机记录没有，null。详情请求的关键参数（实测只发 rrid 即
     * 200），uuid 存在时也必须一起带上，rrid 缺失会被服务端以参数错误拒绝。
     */
    val rrid: Int? = null,
)

enum class RunStatus {
    IDLE,
    RUNNING,
    PAUSED,
    FINISHED,
}
