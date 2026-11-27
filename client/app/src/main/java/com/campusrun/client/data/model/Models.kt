package com.campusrun.client.data.model

import com.campusrun.client.data.model.entity.ClassResModel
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
 * Only [id], [name], [classId], [teacherMid] and [isBound] come from the server
 * (`entity.TeacherResModel` + `ClassResModel`). The remaining slots exist for the demo data and
 * for display defaults; live rows leave [rating]/[sessionCount] at zero and [campus] empty rather
 * than inventing values the endpoint never sends (`.agents/knowledge/client-data-mappings.md` lists this as an unconfirmed area).
 */
data class Teacher(
    val id: String,
    val name: String,
    val title: String,
    val department: String,
    val campus: String = "",
    val rating: Double = 0.0,
    val sessionCount: Int = 0,
    val tags: List<String> = emptyList(),
    val classId: Int? = null,
    val teacherMid: Int? = null,
    /**
     * Every class this teacher runs, in server order. A teacher is not a binding target on its
     * own — `choose/class` takes a `cid` — so the page lets the student pick among these when
     * there is a real choice to make. Empty for demo rows.
     */
    val classes: List<ClassResModel> = emptyList(),
    val isDemo: Boolean = false,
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
    /** The sentence to show next to the start button; null when there is nothing to say. */
    fun sentence(): String? = if (quitClass) {
        if (semesterName.isNullOrBlank()) {
            "本学期课程已退出，成绩不会记录"
        } else {
            "本学期课程已退出（$semesterName），成绩不会记录"
        }
    } else {
        null
    }

    companion object {
        val NONE = TeacherBindingStatus()
    }
}

enum class RunOrigin {
    DEMO,
    REMOTE,
    LOCAL_UNSYNCED,
}

data class RunRecord(
    val id: String,
    val startedAt: LocalDateTime,
    val distanceMeters: Int,
    val durationMillis: Long,
    val coachName: String,
    val routeName: String,
    val origin: RunOrigin = RunOrigin.DEMO,
    /** 达标（records 列表键 complete）；本机构造的记录没有服务端判定，恒 false。 */
    val complete: Boolean = false,
)

enum class RunStatus {
    IDLE,
    RUNNING,
    PAUSED,
    FINISHED,
}
