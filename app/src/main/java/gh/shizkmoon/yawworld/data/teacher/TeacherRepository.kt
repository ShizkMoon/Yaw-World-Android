package gh.shizkmoon.yawworld.data.teacher

import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import gh.shizkmoon.yawworld.data.model.entity.ClassResModel
import gh.shizkmoon.yawworld.data.model.entity.TeaClassResModel
import gh.shizkmoon.yawworld.data.model.entity.TeacherResModel

/**
 * Teacher discovery and binding.
 *
 * Only the current binding has a confirmed response shape (`api/v69/student/get/class` →
 * `entity.TeaClassResModel`). Candidate search has no standalone endpoint, so it is derived
 * client-side from the same list. Bind/unbind paths are confirmed; their request bodies are not —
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

    /**
     * Whether [bind]/[unbind] may reach the server at all.
     *
     * The live repository is `false`: both write contracts are unconfirmed and the operator keeps
     * the binding read-only. The page renders the button **visible but disabled** with
     * [writesDisabledReason] — never hidden, never a fake success.
     */
    val writesEnabled: Boolean get() = true

    /** The sentence to show under a disabled bind button; null when writes are enabled. */
    val writesDisabledReason: String? get() = null
}

/**
 * `TeaClassResModel` → [Teacher] rows.
 *
 * What the entity actually offers (`.agents/knowledge/api-endpoint-contracts.md` §9, `entity.TeacherResModel`):
 * `mid`, `teacherName`, `campusId`, `myTeacher`, `classResModels[]`.
 * There is **no** title, department, rating, session-count or tag field: the class name stands in
 * for the department (that is the only human-readable grouping the binding carries), title is a
 * constant, and [Teacher.tags] carries the class names rather than invented labels.
 */
object TeacherMapping {
    const val UNKNOWN_TITLE = "教师"
    const val UNKNOWN_DEPARTMENT = "未提供院系"

    fun teachers(model: TeaClassResModel): List<Teacher> =
        model.teacherResModels.orEmpty().mapNotNull(::teacher).distinctBy(Teacher::id)

    fun teacher(row: TeacherResModel): Teacher? {
        if (row.mid == 0) return null
        val name = row.teacherName?.takeIf(String::isNotBlank) ?: return null
        val classes = row.classResModels.orEmpty()
        // The bound class is the one flagged myClass; otherwise the first class the teacher runs.
        val primaryClass: ClassResModel? = classes.firstOrNull { it.myClass } ?: classes.firstOrNull()
        val classNames = classes.mapNotNull { it.className?.takeIf(String::isNotBlank) }
        val department = primaryClass?.className?.takeIf(String::isNotBlank)
            ?: classNames.firstOrNull()
            ?: UNKNOWN_DEPARTMENT
        return Teacher(
            id = "api-${row.mid}",
            name = name,
            title = UNKNOWN_TITLE,
            department = department,
            tags = classNames.distinct(),
            classId = primaryClass?.cid,
            teacherMid = row.mid,
            classes = classes,
            isBound = row.myTeacher,
        )
    }
}
