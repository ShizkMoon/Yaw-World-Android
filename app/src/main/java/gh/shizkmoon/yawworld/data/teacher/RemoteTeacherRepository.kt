package gh.shizkmoon.yawworld.data.teacher

import com.google.gson.JsonArray
import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.model.TeacherBindingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Live teacher binding.
 *
 * Evidence (business dex, `net/CommonServer.java`):
 *  - `GET  api/v69/student/get/class`     → `BasicBean<TeaClassResModel>`  (response shape known)
 *  - `POST api/v67/student/choose/class`  → `BasicBean<String>`            (body NOT known)
 *  - `POST api/v43/student/cancel/class`  → `BasicBean<String>`            (no parameters at all)
 *
 * The read goes through core's `teacherList` table (`yaw-world-core/protocol/src/api/forms.rs`): the
 * `TeaClassResModel` data document in, the `Teacher` rows plus `quitClass`/`semesterName`/the
 * bound row out — `.agents/knowledge/api-endpoint-contracts.md` §9 has the wire keys.
 *
 * **How a write is allowed to be wrong.** The bind body has never been captured (`.agents/knowledge/api-endpoint-contracts.md` §0.1:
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
                        teacher.className,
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

    override suspend fun refresh(): Result<Unit> = try {
        load()
        Result.success(Unit)
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("老师绑定读取失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    /**
     * Bind [teacher], proving it rather than assuming it.
     *
     * Returns success only when the post-write read shows this teacher's row with
     * `myTeacher == true`. Every other ending is a failure carrying what the server said and how
     * many body shapes were tried — never a silent success on a `200`.
     */
    override suspend fun bind(teacher: Teacher): Result<Unit> = mutex.withLock {
        try {
            val bodies = ChooseClassContract.variants(teacher)
            if (bodies.isEmpty()) {
                return Result.failure(
                    ApiException("「${teacher.name}」这一行缺少班级或老师信息，无法提交绑定。先点「刷新」重读列表。"),
                )
            }
            val mid = teacher.teacherMid
            var lastMessage: String? = null
            var accepted = 0
            for (body in bodies) {
                val outcome = try {
                    ApiEnvelopes.outcome(
                        api.chooseStudentClass(body.toString()),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // The link is down: another body shape would fail identically.
                    return Result.failure(
                        ApiException("绑定请求没有发出去，网络恢复后再试。", cause = error),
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
                            ApiException("绑定被服务端拒绝：${outcome.message}"),
                        )
                    }
                    is ApiEnvelopes.Outcome.Accepted -> accepted++
                }
                val bound = loadBinding().teachers.firstOrNull { it.isBound }
                if (bound != null) {
                    if (mid != null && bound.teacherMid == mid) return Result.success(Unit)
                    // Something bound — but not the teacher that was asked for. Firing more shapes
                    // now means overwriting a real binding, so stop and let the operator look.
                    return Result.failure(
                        ApiException(
                            "服务端接受了绑定请求，但绑定到的是「${bound.name}」而不是「${teacher.name}」。没有继续提交，请回老师页确认当前绑定。",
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
            Result.failure(ApiException(error.message ?: "绑定没有完成，请稍后再试。", cause = error))
        }
    }

    /**
     * Unbind through `api/v43/student/cancel/class`, then prove it the same way [bind] does.
     *
     * `CommonServer.cancelChooseTeacher` declares no `@Body` (`CommonServer.java:186-188`), so
     * the call goes out with the header block alone: no params, no body, no envelope. The only
     * unknown left is whether the server accepts that, which is what the outcome reports.
     */
    override suspend fun unbind(): Result<Unit> = mutex.withLock {
        try {
            when (
                val outcome = ApiEnvelopes.outcome(
                    api.cancelStudentClass(""),
                )
            ) {
                is ApiEnvelopes.Outcome.Failed ->
                    return Result.failure(ApiException("解绑请求失败：${outcome.message}"))
                is ApiEnvelopes.Outcome.Refused ->
                    return Result.failure(
                        ApiException("解绑被服务端拒绝：${outcome.message}"),
                    )
                is ApiEnvelopes.Outcome.Accepted -> Unit
            }
            val after: TeacherBinding? = try {
                loadBinding()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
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
            Result.failure(ApiException(error.message ?: "解绑没有完成，请稍后再试。", cause = error))
        }
    }

    /**
     * A `student/get/class` read that bypasses the cache and replaces it.
     *
     * Null on failure: it is only ever used to *prove* a write, and "could not read" must never be
     * mistaken for "did not bind" (that would make a successful write look failed) nor for
     * "did bind".
     */
    /**
     * The `student/get/class` read behind every accessor. Deliberately uncached (2026-12-06
     * 用户口径：老师仓库不缓存，必须每次现查，改绑属于低频操作): every accessor costs one
     * request, and `refresh` is simply a fresh read like the others.
     */
    private suspend fun load(): TeacherBinding = mutex.withLock {
        loadBinding()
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
        // 成表在 core（`teacherList`）：`TeaClassResModel` 文档原样进，行表 + quitClass/
        // semesterName + 绑定行一起回（口径在 ywp `api/forms.rs` 的 `teacher_list`）。
        val answer = coreAnswer(
            NativeData.teacherList(
                coreRequest { add("data", envelope.data ?: com.google.gson.JsonNull.INSTANCE) },
            ),
        )
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            throw ApiException(error.asString)
        }
        val teachers = teacherRowsOf(answer.getAsJsonArray("teachers"))
        if (teachers.isEmpty()) {
            throw ApiException("老师列表是空的，点「重试」再试一次。")
        }
        return TeacherBinding(
            teachers = teachers,
            // quitClass is `1` on the captured quit-semester read (e2e round 2); decoded once
            // here so the pages never compare raw numbers.
            status = TeacherBindingStatus(
                quitClass = answer.get("quitClass")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                semesterName = answer.textAt("semesterName").takeIf(String::isNotBlank),
            ),
        )
    }

    /** core 的行文档 → [Teacher]；JSON 形状即 core 的合同，读不出的行如实丢弃。 */
    private fun teacherRowsOf(rows: JsonArray?): List<Teacher> {
        if (rows == null) return emptyList()
        return rows.mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val teacher = Teacher(
                id = row.textAt("id"),
                name = row.textAt("name"),
                title = row.textAt("title"),
                className = row.textAt("className"),
                staffNo = row.textAt("staffNo").takeIf(String::isNotBlank),
                tags = row.get("tags")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { it.takeIf { tag -> tag.isJsonPrimitive }?.asString }
                    ?.filter(String::isNotBlank)
                    .orEmpty(),
                classId = row.get("classId")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt,
                teacherMid = row.get("teacherMid")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt,
                classes = row.get("classes")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { classElement ->
                    val cls = classElement.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    gh.shizkmoon.yawworld.data.model.entity.ClassResModel().apply {
                        cid = cls.get("cid")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                        className = cls.textAt("className").takeIf(String::isNotBlank)
                        myClass = cls.get("myClass")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                        maxStudent = cls.get("maxStudent")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt ?: 0
                        studentCount = cls.get("studentCount")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt ?: 0
                    }
                }.orEmpty(),
                isBound = row.get("isBound")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
            )
            teacher.takeIf { it.id.isNotBlank() && it.name.isNotBlank() }
        }
    }

    internal companion object {
        /**
         * One sentence naming the read that failed and what to do.
         *
         * `ApiEnvelopes` raises two shapes with a `code`: a transport failure whose message starts
         * `HTTP <status>: …` (the body is quoted only in that message, never here) and a business
         * refusal (`error != 10000`) whose message is the server's own sentence. The first is
         * reduced to a readable status line, the second is kept verbatim; neither carries an
         * endpoint path.
         */
        fun readFailure(error: Throwable): String {
            val message = error.message?.takeIf(String::isNotBlank)
            val isHttp = error is ApiException && message?.startsWith("HTTP ") == true
            val detail = when {
                isHttp -> ApiErrorText.forDisplay(error, "老师列表")
                error is ApiException && error.code != null ->
                    message ?: "接口返回错误码 ${error.code}"
                else -> ApiErrorText.forDisplay(error, "老师列表")
            }
            return "$detail。点「重试」再试一次。"
        }
    }
}
