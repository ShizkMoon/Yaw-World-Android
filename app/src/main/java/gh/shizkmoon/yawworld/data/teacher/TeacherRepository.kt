package gh.shizkmoon.yawworld.data.teacher

import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus

/**
 * Teacher discovery and binding.
 *
 * The wire document (`api/v69/student/get/class` → `TeaClassResModel`) is mapped into [Teacher]
 * rows by core's `teacherList` table (`yaw-world-core/protocol/src/api/forms.rs`, 2026-12-17 下放自
 * 这里的 `TeacherMapping`); this side keeps the wording and the two display constants. Bind/unbind
 * paths are confirmed; their request bodies are not —
 * see `.agents/knowledge/login-flow-contract.md` and `.agents/knowledge/client-data-mappings.md`.
 */
interface TeacherRepository {
    /**
     * The teacher this account is currently bound to, or null when nothing is bound.
     *
     * Only a row the server flagged `myTeacher == true` counts as the current binding. When every
     * row is false — which is what a quit semester looks like — this returns null and
     * [bindingStatus] explains why.
     */
    suspend fun currentBinding(): Result<Teacher?>

    /** Semester-level state of the class list; only used for readable notes, never as a gate. */
    suspend fun bindingStatus(): Result<TeacherBindingStatus> = Result.success(TeacherBindingStatus.NONE)

    /** Candidate teachers for the search screen. */
    suspend fun search(query: String): Result<List<Teacher>>

    /**
     * Re-reads `student/get/class` from the server, bypassing and replacing any cache.
     *
     * The page's 刷新 has to mean something: the binding can change elsewhere (web 端, another
     * device) while this process holds a stale list, and without a bypass the read-only cache
     * would replay it forever.
     */
    suspend fun refresh(): Result<Unit> = Result.success(Unit)

    /** Bind [teacher] through `api/v67/student/choose/class`. */
    suspend fun bind(teacher: Teacher): Result<Unit>

    /** Unbind through `api/v43/student/cancel/class`. */
    suspend fun unbind(): Result<Unit>
}

/**
 * The two placeholder values core's `teacherList` table mints (Rust 侧 `teacher_value` 的
 * 「教师」与「未提供课程」), kept here as the display layer's copy: the 我的 page filters the
 * placeholder out of the enrolment line and the account domain rebuilds the bound row with it.
 */
object TeacherMapping {
    const val UNKNOWN_TITLE = "教师"
    const val UNKNOWN_CLASS_NAME = "未提供课程"
}
