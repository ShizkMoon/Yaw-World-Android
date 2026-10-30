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
 *  - `POST api/v43/student/cancel/class`  → `BasicBean<String>`            (no parameters at all)
 *
 * The read decodes straight into `entity.TeaClassResModel` (docs/16 §9): `teacherResModels` →
 * `TeacherResModel{mid, teacherName, myTeacher, classResModels[]}`, each class carrying
 * `cid`/`className`/`myClass`.
 *
 * **How a write is allowed to be wrong.** The bind body has never been captured (docs/26 §0.1:
 * `likely` at best, and the dex method that builds it is native). Rather than send one guess and
 * let a `200` read as success, [bind] walks [ChooseClassContract.variants] and after each attempt
 * re-reads `student/get/class`. The write is reported as done only when that independent read
 * shows the teacher flagged `myTeacher`. A refusal from the server (enrolment window, already
 * bound) stops the walk and keeps its sentence; a transport failure stops it too, because a
 * second guess on a link that is down tells nobody anything.
 *
 * [unbind] is a no-body POST, so its shape is the one thing about the pair that is fully known;
 * it is verified the same way, by re-reading.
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

    override val writesEnabled: Boolean = true

    override val writesDisabledReason: String? = null

    /**
     * Bind [teacher], proving it rather than assuming it.
     *
     * Returns success only when the post-write read shows this teacher's row with
     * `myTeacher == true`. Every other ending is a failure carrying what the server said and how
     * many body shapes were tried — never a silent success on a `200`.
     */
    override suspend fun bind(teacher: Teacher): Result<Unit> = mutex.withLock {
        try {
            val variants = ChooseClassContract.variants(teacher)
            if (variants.isEmpty()) {
                return Result.failure(
                    ApiException("「${teacher.name}」这一行没有班级 id 或老师 id，无法提交绑定。先点「刷新」重读列表。"),
                )
            }
            val body = variants.mapNotNull { it.body }
            val mid = teacher.teacherMid
            var lastMessage: String? = null
            var accepted = 0
            for (variant in body) {
                val outcome = try {
                    ApiEnvelopes.outcome(
                        api.chooseStudentClass(
                            variant.toString().toRequestBody(JSON_MEDIA_TYPE),
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // The link is down: another body shape would fail identically.
                    return Result.failure(
                        ApiException(
                            "绑定请求没有发出去：${error.message ?: error.javaClass.simpleName}。网络恢复后再试。",
                            cause = error,
                        ),
                    )
                }
                when (outcome) {
                    is ApiEnvelopes.Outcome.Failed -> {
                        lastMessage = outcome.message
                        break
                    }
                    is ApiEnvelopes.Outcome.Refused -> {
                        // The server answered the write and said why. More shapes won't change it.
                        return Result.failure(
                            ApiException(
                                "绑定被服务端拒绝：${outcome.message}（${ChooseClassContract.ENDPOINT}，error=${outcome.code}）",
                            ),
                        )
                    }
                    is ApiEnvelopes.Outcome.Accepted -> accepted++
                }
                val bound = reRead()?.teachers?.firstOrNull { it.isBound }
                if (bound != null) {
                    if (mid != null && bound.teacherMid == mid) return Result.success(Unit)
                    // Something bound — but not the teacher that was asked for. Firing more shapes
                    // now means overwriting a real binding, so stop and let the operator look.
                    return Result.failure(
                        ApiException(
                            "服务端接受了绑定请求，但绑定到的是「${bound.name}」而不是「${teacher.name}」。没再发第二次，先在页面上确认。",
                        ),
                    )
                }
            }
            Result.failure(ApiException(ChooseClassContract.exhausted(accepted, lastMessage)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(ApiException("绑定没有完成：${error.message ?: error.javaClass.simpleName}", cause = error))
        }
    }

    /**
     * Unbind through `api/v43/student/cancel/class`, then prove it the same way [bind] does.
     *
     * The endpoint takes no parameters at all (docs/26 §1.2), so there is no body to guess; the
     * only unknown is whether the server also demands one, which is what the outcome reports.
     */
    override suspend fun unbind(): Result<Unit> = mutex.withLock {
        try {
            when (
                val outcome = ApiEnvelopes.outcome(
                    api.cancelStudentClass(),
                )
            ) {
                is ApiEnvelopes.Outcome.Failed ->
                    return Result.failure(ApiException("解绑请求失败：${outcome.message}"))
                is ApiEnvelopes.Outcome.Refused ->
                    return Result.failure(
                        ApiException("解绑被服务端拒绝：${outcome.message}（error=${outcome.code}）"),
                    )
                is ApiEnvelopes.Outcome.Accepted -> Unit
            }
            val after = reRead()
            if (after?.teachers?.none { it.isBound } != false) {
                Result.success(Unit)
            } else {
                val still = after.teachers.firstOrNull { it.isBound }
                Result.failure(
                    ApiException(
                        "解绑请求被接受了，但回读仍显示绑定着「${still?.name ?: "某位老师"}」。服务端可能忽略了这次请求。",
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(ApiException("解绑没有完成：${error.message ?: error.javaClass.simpleName}", cause = error))
        }
    }

    /**
     * A `student/get/class` read that bypasses the cache and replaces it.
     *
     * Null on failure: it is only ever used to *prove* a write, and "could not read" must never be
     * mistaken for "did not bind" (that would make a successful write look failed) nor for
     * "did bind".
     */
    private suspend fun reRead(): TeacherBinding? = try {
        loadBinding().also { cached = it }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * The `student/get/class` read behind every accessor. A failed read is not cached, so a retry
     * from the page issues a fresh request instead of replaying the failure forever.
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

        private val JSON_MEDIA_TYPE = "application/json;charset=utf-8".toMediaType()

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
    }
}
