package com.campusrun.client.data.teacher

import com.campusrun.client.data.model.Teacher
import com.google.gson.JsonObject

/**
 * `POST api/v67/student/choose/class` — the one write on this page whose body was never captured.
 *
 * The Retrofit layer is confirmed (`net/CommonServer.java:801`: `@POST` + a single
 * `@Body RequestBody`, `application/json;charset=utf-8`), the response is `BasicBean<String>`,
 * and the two ids are named by `ClassReqModel{cid, mid}`. What is **not** known is which keys the
 * native `ChooseCourseActivity.uploadData` actually puts on the wire — `.agents/knowledge/api-endpoint-contracts.md` §0 rates that
 * `likely` and forbids treating it as a contract.
 *
 * **Confirmed on 2026-10-30** with a live account: `POST {"cid":<class>,"mid":<teacher>}` answered
 * `{"error":10000,"message":"成功","data":null}` and the next `student/get/class` read came back with
 * that teacher `myTeacher: true` and that class `myClass: true`. See
 * `analysis/findings/2026-10-30-teacher-bind-live.md`.
 *
 * The client still does not take that on faith. It sends the candidates **in order of evidence**,
 * stops at the first one whose effect it can see, and reports the rest. "Can see" means a fresh
 * `student/get/class` read shows `myTeacher == true` for that teacher — a 200 with
 * `error: 10000` proves the request was accepted, not that a binding happened.
 */
internal object ChooseClassContract {
    const val ENDPOINT = "v67/student/choose/class"
    const val CANCEL_ENDPOINT = "v43/student/cancel/class"

    /** One candidate body plus the sentence explaining its evidence. */
    data class Variant(
        val evidence: String,
        val body: JsonObject?,
    )

    /**
     * Candidates for [teacher], strongest evidence first.
     *
     * 1. `{cid, mid}` — `ClassReqModel`'s two fields. Confirmed live on 2026-10-30.
     * 2. `{mid, cid}` — same set, constructor argument order (`this.mid = p1; this.cid = p2`).
     *    Key order should not matter to a JSON server; it is kept as the one regression check
     *    worth spending a call on if the confirmed shape ever stops binding.
     *
     * Empty when the row has no [Teacher.classId] or [Teacher.teacherMid]: a binding without both
     * ids cannot be expressed, and guessing zeros would be a request aimed at nothing.
     */
    fun variants(teacher: Teacher): List<Variant> {
        val classId = teacher.classId ?: return emptyList()
        val mid = teacher.teacherMid ?: return emptyList()
        fun of(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
            pairs.forEach { (key, value) ->
                when (value) {
                    is Int -> addProperty(key, value)
                    is Long -> addProperty(key, value)
                    else -> addProperty(key, value.toString())
                }
            }
        }
        return listOf(
            Variant("ClassReqModel 字段序 cid→mid（2026-10-30 实测确认）", of("cid" to classId, "mid" to mid)),
            Variant("ClassReqModel 构造参数序 mid→cid", of("mid" to mid, "cid" to classId)),
        )
    }

    /** The failure sentence when nothing bound, naming what was tried without inventing a cause. */
    fun exhausted(tried: Int, last: String?): String = buildString {
        append("绑定没有生效：已依次尝试 $tried 种请求体，服务端回读仍是未绑定。")
        if (!last.isNullOrBlank()) append("最后一次：$last")
        append("（$ENDPOINT 的 {cid,mid} 已于 2026-10-30 实测成功，两次都不生效说明服务端状态变了，先回老师页看当前绑定。）")
    }
}
