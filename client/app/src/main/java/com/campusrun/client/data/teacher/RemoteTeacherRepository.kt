package com.campusrun.client.data.teacher

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiErrorText
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.ConfirmedEndpoints
import com.campusrun.client.data.api.EntityCodec
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.data.model.TeacherBindingStatus
import com.campusrun.client.data.model.entity.TeaClassResModel
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Live teacher binding.
 *
 * Evidence (business dex, `net/CommonServer.java`):
 *  - `GET  api/v69/student/get/class`     → `BasicBean<TeaClassResModel>`  (response shape known)
 *  - `POST api/v67/student/choose/class`  → `BasicBean<String>`            (body NOT known)
 *  - `POST api/v43/student/cancel/class`  → `BasicBean<String>`            (no body)
 *
 * The response now decodes straight into `entity.TeaClassResModel` (docs/16 §9): the class lists
 * `teacherResModels` → `TeacherResModel{mid, teacherName, myTeacher, classResModels[]}` and each
 * class carries `cid`/`className`/`myClass`. No key probing is left over from the dex-stripped era.
 *
 * The choose/class body is inferred from `ChooseCourseEvt(cid, className, mid, teacherName)`.
 * It is sent with both the inferred `{cid, mid}` fields and a TODO marker so a captured request
 * can replace it; a wrong body must produce a visible server error, never a silent success.
 *
 * **Writes are disabled.** The operator ruled the teacher binding read-only for now, so [bind] and
 * [unbind] return [BINDING_UNAVAILABLE] *before* any request is built and never reach the right
 * API. The payload is kept so a future capture can re-enable it without rediscovering the shape;
 * nothing calls `chooseStudentClass` / `cancelStudentClass` (see [chooseClassBody] / [cancelClassRequest]).
 */
class RemoteTeacherRepository(
    private val api: SportsWorldApi,
) : TeacherRepository {
    private val mutex = Mutex()
    private var cached: TeacherBinding? = null

    /**
     * One `student/get/class` answer: the candidate rows plus the semester flags the page needs to
     * explain itself. `quitClass` sat decoded-but-unread in `entity.TeaClassResModel` until the
     * run-gate fix; a runner whose class was quit could not tell why nothing would be recorded.
     */
    private data class TeacherBinding(
        val teachers: List<Teacher>,
        val status: TeacherBindingStatus,
    )

    override suspend fun currentBinding(): Result<Teacher?> = try {
        Result.success(load().teachers.firstOrNull { it.isBound })
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("老师绑定读取失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    override suspend fun bindingStatus(): Result<TeacherBindingStatus> = try {
        Result.success(load().status)
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("老师绑定读取失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    override suspend fun search(query: String): Result<List<Teacher>> = try {
        val teachers = load().teachers
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        Result.success(
            if (terms.isEmpty()) {
                teachers
            } else {
                teachers.filter { teacher ->
                    val haystack = listOf(
                        teacher.name,
                        teacher.title,
                        teacher.department,
                        teacher.campus,
                        teacher.tags.joinToString(" "),
                    ).joinToString(" ")
                    terms.all { term -> haystack.contains(term, ignoreCase = true) }
                }
            },
        )
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("老师列表加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    override val writesEnabled: Boolean = false

    override val writesDisabledReason: String = BINDING_UNAVAILABLE.message.orEmpty()

    /**
     * Disabled on purpose: the write contract is unconfirmed and the operator keeps this read-only.
     *
     * The early return is the whole guarantee — no `cid`/`mid` check, no body construction, no
     * `chooseStudentClass` call. [chooseClassBody] is the awaiting-verification payload.
     */
    override suspend fun bind(teacher: Teacher): Result<Unit> = Result.failure(BINDING_UNAVAILABLE)

    /**
     * Disabled on purpose, same as [bind]: `api/v43/student/cancel/class` has no captured request
     * and the operator keeps the binding read-only, so this never calls [SportsWorldApi.cancelStudentClass].
     */
    override suspend fun unbind(): Result<Unit> = Result.failure(BINDING_UNAVAILABLE)

    /**
     * `api/v67/student/choose/class` body, awaiting a real capture.
     *
     * Inferred from `ChooseCourseEvt(cid, className, mid, teacherName)`. Kept (and unit-tested for
     * shape only) so re-enabling [bind] is a matter of deleting the early return instead of
     * rediscovering the fields. **Not called** while binding is read-only.
     */
    internal fun chooseClassBody(teacher: Teacher): JsonObject? {
        val classId = teacher.classId ?: return null
        val mid = teacher.teacherMid ?: return null
        return JsonObject().apply {
            addProperty("cid", classId)
            addProperty("mid", mid)
            addProperty("className", teacher.department)
            addProperty("teacherName", teacher.name)
        }
    }

    /**
     * The `student/get/class` read behind every accessor, cached until a write (none exist).
     *
     * A failed read is not cached, so a retry from the page issues a fresh request instead of
     * replaying the failure forever.
     */
    private suspend fun load(): TeacherBinding = mutex.withLock {
        cached ?: loadBinding().also { cached = it }
    }

    private suspend fun loadBinding(): TeacherBinding {
        val envelope = try {
            ApiEnvelopes.read(api.studentClass())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            // An HTTP failure already reads `HTTP 500: …`; a business refusal (`error != 10000`)
            // is different: tag it as such so the page does not reduce it to a bare status.
            throw ApiException(readFailure(error), cause = error)
        } catch (error: Exception) {
            throw ApiException(readFailure(error), cause = error)
        }
        val model = EntityCodec.decodeObject(
            envelope.data,
            TeaClassResModel::class.java,
            ConfirmedEndpoints.STUDENT_CLASS,
        )
        val rows = model.teacherResModels.orEmpty()
        if (rows.isEmpty()) {
            throw ApiException("老师列表是空的：$STUDENT_CLASS_ENDPOINT 的 teacherResModels 没有条目。点「重试」再试一次。")
        }
        return TeacherBinding(
            teachers = TeacherMapping.teachers(model),
            // quitClass is `1` on the captured quit-semester read (e2e round 2); decode the int once
            // here so the pages never compare raw numbers.
            status = TeacherBindingStatus(
                quitClass = model.quitClass == 1,
                semesterName = model.semesterName?.takeIf(String::isNotBlank),
            ),
        )
    }

    internal companion object {
        const val STUDENT_CLASS_ENDPOINT = "v69/student/get/class"

        /**
         * One sentence naming the read that failed and what to do.
         *
         * `ApiEnvelopes` raises two shapes with a `code`: a transport failure whose message starts
         * `HTTP <status>: …` (the body is quoted only in that message, never here) and a business
         * refusal (`error != 10000`) whose message is the server's own sentence. The first is
         * reduced to its status, the second is shown as a business error and kept verbatim.
         */
        fun readFailure(error: Throwable): String {
            val message = error.message?.takeIf(String::isNotBlank)
            val isHttp = error is ApiException && message?.startsWith("HTTP ") == true
            val detail = when {
                isHttp -> ApiErrorText.forEndpoint(STUDENT_CLASS_ENDPOINT, error)
                error is ApiException && error.code != null ->
                    "业务错误：${message ?: "接口返回错误码 ${error.code}"}"
                else -> ApiErrorText.forEndpoint(STUDENT_CLASS_ENDPOINT, error)
            }
            return "老师列表没有读到：$detail。点「重试」再试一次。"
        }

        /**
         * The single sentence for a disabled write. The UI renders it next to a disabled button;
         * no code path may turn it into a success.
         */
        val BINDING_UNAVAILABLE = ApiException(
            "绑定/解绑暂未开放：服务端写接口（v67/student/choose/class、v43/student/cancel/class）的请求体尚未验证，客户端保持只读；老师列表仍可查看。",
        )
    }
}
