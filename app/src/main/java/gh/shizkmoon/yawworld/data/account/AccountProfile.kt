package gh.shizkmoon.yawworld.data.account

import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * One account's profile facts, cached per uid (2026-12-06 用户口径：这学期的体育选课和老师、
 * uid、校区等都视为个人资料一起缓存).
 *
 * The field names follow the official keys where the wire has one: [sex]/[weight]/[campusName]
 * are `user/info`'s, [Enrolment]'s keys are `student/get/class` + `choose/class`'s (AGENTS.md
 * §2.5). [enrolment] is null = the account has no binding on record — the honest state until the
 * teacher page or a re-read proves otherwise.
 */
data class AccountProfile(
    val uid: Int,
    val savedAtMillis: Long = 0L,
    /** `session.unid` / `user/info.unid`: the campus id. Empty when unknown. */
    val unid: String = "",
    /** `user/info.campusName`: the campus as the session spells it. */
    val campusName: String = "",
    /** `user/info.nickname` (→ `nick` → `name`): what the app shows. */
    val displayName: String = "",
    /** `user/info.username`: the 5-digit student number. */
    val studentNo: String = "",
    /** `user/info.sex`: 1 male, 0 female, -1 unset. */
    val sex: Int = -1,
    /** `user/info.weight` in kg; null when the profile has none. */
    val weight: Double? = null,
    /** The semester's PE enrolment (teacher binding included); null when unbound. */
    val enrolment: Enrolment? = null,
) {
    /**
     * The semester's enrolment snapshot: which teacher's class the account is bound through.
     *
     * This is the local mirror of a server-side fact ([teacherName] etc. ride the run records as
     * a snapshot); the live source stays `student/get/class`, re-read on every teacher page
     * entry (2026-12-06 用户口径：老师仓库不缓存，必须每次现查，改绑属于低频操作).
     */
    data class Enrolment(
        /** `mid`: the teacher id `choose/class` takes. */
        val mid: Int,
        /** `cid`: the class id the binding went through. */
        val cid: Int,
        val teacherName: String,
        val className: String,
        /** `myTeacher` of the bound row: the server's own "this is the binding" flag. */
        val myTeacher: Boolean = true,
        /** `quitClass` of the class list: a note, never a gate. */
        val quitClass: Boolean = false,
        /** `semesterName` of the class list, for the quit-semester sentence. */
        val semesterName: String? = null,
    )

    /** The teacher binding exists and the server still counts it. */
    val isBound: Boolean get() = enrolment?.myTeacher == true && enrolment.quitClass == false

    /** The bound teacher's name, or null when unbound. */
    val teacherName: String? get() = enrolment?.takeIf { isBound }?.teacherName
}

/** JSON (de)serialisation for [AccountProfile], split out so the round trip is testable. */
internal object AccountCodec {
    private val gson = Gson()

    fun encode(profile: AccountProfile): String {
        val root = JsonObject().apply {
            addProperty("schemaVersion", SCHEMA_VERSION)
            addProperty("uid", profile.uid)
            addProperty("savedAt", profile.savedAtMillis)
            addProperty("unid", profile.unid)
            addProperty("campusName", profile.campusName)
            addProperty("displayName", profile.displayName)
            addProperty("studentNo", profile.studentNo)
            addProperty("sex", profile.sex)
            profile.weight?.let { addProperty("weight", it) }
            profile.enrolment?.let { enrolment ->
                add("enrolment", JsonObject().apply {
                    addProperty("mid", enrolment.mid)
                    addProperty("cid", enrolment.cid)
                    addProperty("teacherName", enrolment.teacherName)
                    addProperty("className", enrolment.className)
                    addProperty("myTeacher", enrolment.myTeacher)
                    addProperty("quitClass", enrolment.quitClass)
                    enrolment.semesterName?.let { addProperty("semesterName", it) }
                })
            }
        }
        return root.toString()
    }

    fun decode(text: String?): AccountProfile? {
        if (text.isNullOrBlank()) return null
        val root = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: return null
        if (root.get("schemaVersion")?.takeIf { it.isJsonPrimitive }?.asInt != SCHEMA_VERSION) return null
        val uidElement = root.get("uid")
        val uid = if (uidElement != null && uidElement.isJsonPrimitive) {
            runCatching { uidElement.asInt }.getOrNull()
        } else {
            null
        } ?: return null
        fun str(key: String): String =
            root.get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        fun enrolmentIntOf(obj: JsonObject, key: String): Int {
            val element = obj.get(key) ?: return 0
            if (!element.isJsonPrimitive) return 0
            return runCatching { element.asInt }.getOrNull() ?: 0
        }
        val enrolment = root.getAsJsonObject("enrolment")?.let { obj ->
            AccountProfile.Enrolment(
                mid = enrolmentIntOf(obj, "mid"),
                cid = enrolmentIntOf(obj, "cid"),
                teacherName = obj.get("teacherName")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
                className = obj.get("className")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
                myTeacher = obj.get("myTeacher")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                quitClass = obj.get("quitClass")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                semesterName = obj.get("semesterName")?.takeIf { it.isJsonPrimitive }?.asString,
            )
        }
        fun longOf(key: String): Long {
            val element = root.get(key) ?: return 0L
            if (!element.isJsonPrimitive) return 0L
            return runCatching { element.asLong }.getOrNull() ?: 0L
        }
        fun intOf(key: String, fallback: Int): Int {
            val element = root.get(key) ?: return fallback
            if (!element.isJsonPrimitive) return fallback
            return runCatching { element.asInt }.getOrNull() ?: fallback
        }
        fun doubleOf(key: String): Double? {
            val element = root.get(key) ?: return null
            if (!element.isJsonPrimitive) return null
            return runCatching { element.asDouble }.getOrNull()
        }
        return AccountProfile(
            uid = uid,
            savedAtMillis = longOf("savedAt"),
            unid = str("unid"),
            campusName = str("campusName"),
            displayName = str("displayName"),
            studentNo = str("studentNo"),
            sex = intOf("sex", -1),
            weight = doubleOf("weight"),
            enrolment = enrolment,
        )
    }

    const val SCHEMA_VERSION = 1
}
