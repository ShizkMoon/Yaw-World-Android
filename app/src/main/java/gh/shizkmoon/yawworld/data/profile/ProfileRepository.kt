package gh.shizkmoon.yawworld.data.profile

import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.EntityCodec
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.model.entity.BaseUserInfoEntity
import gh.shizkmoon.yawworld.data.model.entity.HomePageInfo
import gh.shizkmoon.yawworld.data.model.entity.UserInfo
import com.google.gson.JsonObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException

/**
 * What the 我的 tab shows.
 *
 * [semester] is null until `api/v55/runnings/recordssummary/semester` answers, and [semesterError]
 * carries the reason when it does not — the profile never invents a mileage number. [userError]
 * is set when both user endpoints failed and [user] is the signed-in identity from this launch.
 * [teacherCount] / [teacherError] are the `student/get/class` read that the tab quotes; the two
 * are mutually exclusive (a count with no error, or an error with no count).
 */
data class ProfileSnapshot(
    val user: ProfileUser,
    val semester: SemesterSummary? = null,
    val semesterError: String? = null,
    val userError: String? = null,
    val teacherCount: TeacherCount? = null,
    val teacherError: String? = null,
    /**
     * The mod's `validDate` as the semester's calendar span, the date bar's denominator. Null
     * when the mod is not loaded or predates the field; the card then omits the bar.
     */
    val semesterWindow: SemesterWindow? = null,
)

/** The mod's scored-run season (`validDate`): the date range the semester card measures against. */
data class SemesterWindow(
    val start: LocalDate,
    val end: LocalDate,
) {
    /** 0 before the span, 1 after it, the elapsed fraction inside it. */
    fun fraction(today: LocalDate): Float {
        val total = ChronoUnit.DAYS.between(start, end)
        if (total <= 0L) return 1f
        val elapsed = ChronoUnit.DAYS.between(start, today)
        return (elapsed.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * The identity the 我的 tab renders.
 *
 * [displayName] is the nickname (`UserInfo.nickname` → `nick` → `name`); [name] is
 * `UserInfo.name` and is listed separately because the live acceptance (§4) found the real name
 * nowhere on the page once a nickname existed. [uid] is the account id, string on the wire; the
 * UI masks it and it never reaches a log line.
 */
data class ProfileUser(
    val displayName: String,
    val campusName: String,
    val username: String,
    val department: String? = null,
    val campus: String? = null,
    val enrollmentYear: String? = null,
    val name: String? = null,
    val uid: String? = null,
    /**
     * `UserInfo.weight` in kg; null when the profile has none. Drives the packet's `calorie`.
     * Never shown on the tab: the value is student-entered and drifts from any real measurement,
     * so the packet keeps signing with it (as the official client does) but the page does not
     * present it as a fact (2026-11-26).
     */
    val weight: Double? = null,
    /**
     * `UserInfo.sex` as the wire sent it: 1 male, 0 female, -1 unset. The tab's identity line
     * renders 男/女 only for the two known values and nothing for -1 — an unknown sex must not
     * read as one of them.
     */
    val sex: Int = SEX_UNSET,
) {
    /** 男 / 女 for the two values the server sends; null when the sex is unset (-1). */
    val genderLabel: String?
        get() = when (sex) {
            SEX_MALE -> "男"
            SEX_FEMALE -> "女"
            else -> null
        }

    companion object {
        const val SEX_MALE = 1
        const val SEX_FEMALE = 0
        const val SEX_UNSET = -1
    }
}

/** `teacherResModels` as the tab quotes it: how many teachers offer classes, how many are bound. */
data class TeacherCount(
    val total: Int,
    val bound: Int,
)

data class SemesterSummary(
    /**
     * 计入成绩里程（公里），服务端字段是 `semesterValidDis`（米）。学期的总里程 `semesterDis`
     * 不在这个对象里：卡片的大数字和进度条只认计入成绩的那部分。
     */
    val distanceKm: Double,
    /** Target kilometres, null when the server did not send a goal. */
    val goalKm: Double?,
    val semesterCount: Int?,
    val semesterValidCount: Int?,
    /** Percent 0–100, computed locally when a goal exists. */
    val progressPercent: Int?,
    /** Same value as [distanceKm] when mapped from `semesterValidDis`; null when the caller has none. */
    val validKm: Double? = null,
    /** The semester's name as the server sends it (`SingleSemesterRunInfo.sname` / `SemesterInfo.sname`). */
    val sname: String? = null,
) {
    companion object {
        fun of(distanceKm: Double, goalKm: Double?, semesterCount: Int?, semesterValidCount: Int?): SemesterSummary =
            SemesterSummary(
                distanceKm = distanceKm,
                goalKm = goalKm,
                semesterCount = semesterCount,
                semesterValidCount = semesterValidCount,
                progressPercent = goalKm
                    ?.takeIf { it > 0.0 }
                    ?.let { goal -> ((distanceKm / goal) * 100).toInt().coerceIn(0, 100) },
            )
    }
}

/**
 * Mapping from the recovered entity classes to the tab's view model. Pure functions on purpose:
 * the unit tests pin the mapping without a server, and the repository only does I/O.
 *
 * Field provenance (`.agents/knowledge/api-endpoint-contracts.md` §9, `entity.database.UserInfo` / `entity.mine.BaseUserInfoEntity`):
 *  - display name: `nickname` → `nick` → `name` (UserInfo), `name` (BaseUserInfoEntity);
 *  - real name: `name` (UserInfo only);
 *  - school/campus: `campusName` in both;
 *  - department: `depart` (UserInfo), `departmentName` (BaseUserInfoEntity);
 *  - student number: `username` (UserInfo only — the base entity has no student number);
 *  - enrolment year: `enrollmentYear` is an `int` in both, 0 means "not set";
 *  - account id: `uid`, a **string** on the wire (live acceptance §6.1).
 */
object ProfileMapping {
    /** `UserInfo.sex == 1`, the value `o0000O0O.OooO0O0()` reads for its 67 kg fallback. */
    const val MALE_SEX = 1

    fun fromUserInfo(user: UserInfo, fallback: ProfileUser): ProfileUser = ProfileUser(
        displayName = firstNonBlank(user.nickname, user.nick, user.name)
            ?: fallback.displayName,
        campusName = user.campusName?.takeIf(String::isNotBlank) ?: fallback.campusName,
        username = user.username?.takeIf(String::isNotBlank) ?: fallback.username,
        department = user.depart?.takeIf(String::isNotBlank),
        campus = user.campusName?.takeIf(String::isNotBlank),
        enrollmentYear = user.enrollmentYear.takeIf { it > 0 }?.toString(),
        name = user.name?.takeIf(String::isNotBlank),
        uid = user.uid?.takeIf(String::isNotBlank) ?: fallback.uid,
        weight = user.weight.toDouble().takeIf { it > 0.0 } ?: fallback.weight,
        sex = user.sex.takeIf { it != ProfileUser.SEX_UNSET } ?: fallback.sex,
    )

    fun fromBaseUserInfo(entity: BaseUserInfoEntity, fallback: ProfileUser): ProfileUser = ProfileUser(
        displayName = entity.name?.takeIf(String::isNotBlank) ?: fallback.displayName,
        campusName = entity.campusName?.takeIf(String::isNotBlank) ?: fallback.campusName,
        // The base model has no student number; keep the one from this launch's session.
        username = fallback.username,
        department = entity.departmentName?.takeIf(String::isNotBlank),
        campus = entity.campusName?.takeIf(String::isNotBlank),
        enrollmentYear = entity.enrollmentYear.takeIf { it > 0 }?.toString(),
        name = entity.name?.takeIf(String::isNotBlank),
        uid = entity.uid?.takeIf(String::isNotBlank) ?: fallback.uid,
        // The base model carries neither body metrics nor sex, so the launch's values survive.
        weight = fallback.weight,
        sex = fallback.sex,
    )

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }
}

/**
 * One-line, user-facing reasons for the semester card. Kept as an object so the wording that the
 * live acceptance asked for — "哪个接口失败、可重试" — is unit-tested rather than buried in
 * string literals at the call site. The read names are Chinese on purpose: which read broke is
 * said in words the card can show, never as an endpoint path.
 */
object SemesterMessages {
    const val HOME_PAGE = "学期首页"
    const val SEMESTER_INFO = "学期信息"
    const val RUN_SUMMARY = "学期里程汇总"

    fun noSemesterId(detail: String): String =
        "本学期里程无法查询：$detail。点「刷新」重试。"

    fun noRecords(label: String): String =
        "本学期（$label）还没有跑步记录，没有里程可显示。"

    fun summaryFailed(label: String, detail: String): String =
        "本学期（$label）的跑步数据没有读到：$detail。点「刷新」重试。"

    /** One readable line for a failed read: the status or the server's own sentence. */
    fun describeFailure(read: String, error: Throwable): String =
        ApiErrorText.forDisplay(error, read)
}

interface ProfileRepository {
    suspend fun load(): Result<ProfileSnapshot>
}

/**
 * Live profile, decoded through the recovered entity classes instead of guessed key names.
 *
 * User:
 *  - `GET api/v70400/user/info` → `entity.database.UserInfo` (`CommonServer.getSplashUserInfo`),
 *    57 fields, the richest source; `username` there is the 5-digit student number;
 *  - fallback `GET api/v76/user/homePageBaseUserInfo?uid=` → `entity.mine.BaseUserInfoEntity`
 *    (no student number, hence the fallback chain).
 *
 * Semester, in this order:
 *  1. `POST api/v77/home/page {}` → `semesterInfoModel`, the one place the live account gives a
 *     non-zero goal (metres) *and* the current `sid`;
 *  2. `POST api/v41/running/getPersonalSemesterInfo {"sid":0}` → `sid` when home/page failed (its
 *     `semesterGoal` is 0 on the live account and is deliberately not read);
 *  3. `POST api/v55/runnings/recordssummary/semester {"sid":<sid>}` → the mileage. `sid = 0` is
 *     not a "whole school" view: the live server answers it with an all-zero object, so a missing
 *     `sid` is reported as such instead of being sent as 0.
 *
 * Teachers: the `student/get/class` read is delegated to [teacherCount] (the container's cached
 * `TeacherRepository`) so the tab quotes the same 36 rows the 老师 page shows instead of issuing a
 * second, divergent call.
 */
class RemoteProfileRepository(
    private val api: SportsWorldApi,
    private val uid: () -> String?,
    private val fallback: ProfileSnapshot,
    private val teacherCount: (suspend () -> Result<TeacherCount>)? = null,
    /**
     * The session's school mod: its `validTime` window decides which complete runs the server
     * actually credits, so the 有效次数 derivation reads it. Null (tests) = complete-only.
     */
    private val modState: gh.shizkmoon.yawworld.data.schoolroads.SchoolModState? = null,
    /**
     * The account domain: what this read learns (sex, weight, campus fields) is merged into the
     * uid's cached profile, and the cached facts stand in when a read fails (2026-12-06 账号域
     * 整改). Null (tests) = no persistence, the read stands alone as before.
     */
    private val accountStore: gh.shizkmoon.yawworld.data.account.AccountDomain? = null,
    /** 学期卡成表门（[gh.shizkmoon.yawworld.data.api.NativeCore.semesterCard]），单测注入 canned 应答。 */
    internal val semesterCard: (String) -> String = { input ->
        gh.shizkmoon.yawworld.data.api.NativeCore.semesterCard(input)
    },
) : ProfileRepository {
    override suspend fun load(): Result<ProfileSnapshot> = runCatching {
        val userResult = fetchUser()
        val semesterResult = fetchSemester()
        val teacherResult = fetchTeacherCount()
        abortOnSessionRejection(listOfNotNull(userResult, semesterResult, teacherResult))
        // The session's account id is a valid fallback: the tab only ever shows it masked, and
        // "uid 无处展示" was one of the acceptance's complaints even when user/info failed.
        val user = (userResult.getOrNull() ?: fallback.user)
            .let { resolved -> resolved.uid?.let { resolved } ?: resolved.copy(uid = uid()) }
        persistIntoAccount(user)
        ProfileSnapshot(
            user = user,
            semester = semesterResult.getOrNull(),
            semesterError = semesterResult.exceptionOrNull()?.message,
            userError = userResult.exceptionOrNull()?.message,
            teacherCount = teacherResult?.getOrNull(),
            semesterWindow = semesterWindowOf(),
            // The tab renders `message`; the cause is the real error (HTTP status / text).
            teacherError = teacherResult?.exceptionOrNull()?.let { error ->
                SemesterMessages.describeFailure(
                    "老师门数",
                    error.cause ?: error,
                ) + "。点「刷新」重试。"
            },
        )
        }.recoverCatching { error ->
            if (error is CancellationException) throw error
            throw ApiException(
                SemesterMessages.describeFailure("用户信息", error) + "。点「刷新」重试。",
                code = (error as? ApiException)?.code,
                cause = error,
            )
        }

    /**
     * A session-level refusal (401 / kicked) anywhere above makes the whole snapshot moot: the
     * tab is about to hand over to the login screen, so rethrow immediately instead of folding
     * the refusal into per-card error text that would render behind the login screen.
     */
    private fun abortOnSessionRejection(results: List<Result<*>>) {
        val rejected = results.firstNotNullOfOrNull { result ->
            (result.exceptionOrNull() as? ApiException)?.takeIf { it.isSessionRejection }
        }
        if (rejected != null) throw rejected
    }

    /**
     * Merges what this read learned into the account store. Best-effort and silent: the cache is
     * a convenience for the run pages' gender/weight reads, never a precondition of the tab.
     */
    private suspend fun persistIntoAccount(user: ProfileUser) {
        val domain = accountStore ?: return
        val sessionUid = user.uid?.toIntOrNull() ?: return
        runCatching {
            domain.update(sessionUid = sessionUid) { profile ->
                profile.copy(
                    sex = user.sex.takeIf { it != ProfileUser.SEX_UNSET } ?: profile.sex,
                    weight = user.weight ?: profile.weight,
                    campusName = user.campusName.takeIf(String::isNotBlank) ?: profile.campusName,
                    displayName = user.displayName.takeIf(String::isNotBlank) ?: profile.displayName,
                    studentNo = user.username.takeIf(String::isNotBlank) ?: profile.studentNo,
                )
            }
        }
    }

    private suspend fun fetchUser(): Result<ProfileUser> {
        val full = runCatching {
            val envelope = ApiEnvelopes.read(api.userInfo())
            val info = EntityCodec.decodeObject(envelope.data, UserInfo::class.java, USER_INFO_ENDPOINT)
            ProfileMapping.fromUserInfo(info, fallback.user)
        }.getOrElse { fullError ->
            if (fullError is CancellationException) throw fullError
            return fetchBaseUser(fullError)
        }
        return Result.success(full)
    }

    private suspend fun fetchBaseUser(firstError: Throwable): Result<ProfileUser> {
        val userId = uid()?.takeIf(String::isNotBlank) ?: return Result.failure(
            ApiException(
                "${ApiErrorText.forDisplay(firstError, "用户信息")}。点「刷新」重试。",
                code = (firstError as? ApiException)?.code,
                cause = firstError,
            ),
        )
        return try {
            val envelope = ApiEnvelopes.read(api.homePageBaseUserInfo(userId))
            val entity = EntityCodec.decodeObject(
                envelope.data,
                BaseUserInfoEntity::class.java,
                BASE_USER_ENDPOINT,
            )
            Result.success(ProfileMapping.fromBaseUserInfo(entity, fallback.user))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(
                ApiException(
                    "${ApiErrorText.forDisplay(error, "用户信息")}。点「刷新」重试。",
                    code = (error as? ApiException)?.code,
                    cause = error,
                ),
            )
        }
    }

    /**
     * `student/get/class` through the container's cached teacher repository.
     *
     * A missing lambda means "this build has no teacher source" (a composition without one) and
     * yields `null` here — the tab then omits the row entirely rather than printing "0 位".
     */
    private suspend fun fetchTeacherCount(): Result<TeacherCount>? {
        val counter = teacherCount ?: return null
        return try {
            counter()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(ApiException(TEACHER_FAILED, cause = error))
        }
    }

    /** The current semester as `home/page` (or, failing that, `v41`) reports it. */
    /** 门读出的学期上下文：两侧来源分开记，`sid` 的取舍在门判定后由调用方合并。 */
    internal data class SemesterContext(
        val homeSid: Int?,
        val personalSid: Int?,
        val homeNote: List<String>?,
        val personalNote: List<String>?,
        val sname: String?,
    )

    private suspend fun fetchSemester(): Result<SemesterSummary> = try {
        val notes = mutableListOf<String>()
        // 编排留在 Kotlin（哪个端点、要不要 v41 兜底、翻页），成表一次进门：home/page 的
        // semesterInfoModel 解析、v41 的 sid、汇总的映射、records 自己数出的次数、mod 的
        // validDate 进度条——全部在 [gh.shizkmoon.yawworld.data.api.NativeCore.semesterCard]。
        val homeData = runCatching { homePageData() }
            .getOrElse { error -> notes += SemesterMessages.describeFailure(SemesterMessages.HOME_PAGE, error); null }
        var context = semesterContextOf(homeData, null)
        var personalData: com.google.gson.JsonElement? = null
        if ((context.homeSid ?: 0) <= 0) {
            personalData = runCatching { personalSemesterData() }
                .getOrElse { error -> notes += SemesterMessages.describeFailure(SemesterMessages.SEMESTER_INFO, error); null }
            context = semesterContextOf(homeData, personalData)
        }
        val sid = context.homeSid ?: context.personalSid
            ?: throw ApiException(
                SemesterMessages.noSemesterId(
                    (notes + (context.homeNote ?: emptyList()) + (context.personalNote ?: emptyList()))
                        .joinToString("；").ifBlank {
                            "${SemesterMessages.HOME_PAGE} 与 ${SemesterMessages.SEMESTER_INFO} 都没有返回学期号"
                        },
                ),
            )
        val label = context.sname?.takeIf(String::isNotBlank) ?: "sid=$sid"
        val summaryData = try {
            summaryData(sid)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw ApiException(
                SemesterMessages.summaryFailed(
                    label,
                    SemesterMessages.describeFailure(SemesterMessages.RUN_SUMMARY, error),
                ),
                cause = error,
            )
        }
        // 服务器自己的两个计数键恒 0（死字段），条数从 records 自己数：翻页留 Kotlin（网络），
        // 数数进门；读失败不挡里程，门收不到 records 时回落到服务端字段。
        val records = runCatching { semesterRecords(sid) }.getOrNull()
        val answer = gh.shizkmoon.yawworld.data.api.coreAnswer(
            semesterCard(
                gh.shizkmoon.yawworld.data.api.coreRequest {
                    add("homePageData", homeData ?: com.google.gson.JsonNull.INSTANCE)
                    add("personalData", personalData ?: com.google.gson.JsonNull.INSTANCE)
                    add("summaryData", summaryData ?: com.google.gson.JsonNull.INSTANCE)
                    add("records", records)
                    addProperty("mod", modState?.state?.value?.text.orEmpty())
                    addProperty("sex", 1)
                    addProperty(
                        "zoneOffsetSeconds",
                        java.time.ZoneId.systemDefault().rules.getOffset(java.time.Instant.now()).totalSeconds,
                    )
                    addProperty("nowMillis", System.currentTimeMillis())
                },
            ),
        )
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            throw ApiException(error.asString)
        }
        val summary = answer.get("summary")?.takeIf { it.isJsonObject }?.asJsonObject
        if (summary == null) {
            throw ApiException(SemesterMessages.noRecords(label))
        }
        val goalKm = summary.get("goalKm")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asDouble
        val semesterCounts = summary.get("semesterCount")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt
        val semesterValid = summary.get("semesterValidCount")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt
        Result.success(
            SemesterSummary(
                distanceKm = summary.get("distanceKm")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asDouble ?: 0.0,
                goalKm = goalKm,
                semesterCount = semesterCounts,
                semesterValidCount = semesterValid,
                progressPercent = summary.get("progressPercent")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asInt,
                validKm = summary.get("validKm")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asDouble,
                sname = summary.get("sname")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString,
            ),
        )
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(ApiException(error.message ?: "学期里程读取失败", cause = error))
    }

    /** 门第一次过：home/page 与（可选）v41 的学期上下文解析（sid、目标、学期名、说明）。 */
    private fun semesterContextOf(
        homeData: com.google.gson.JsonElement?,
        personalData: com.google.gson.JsonElement?,
    ): SemesterContext {
        val answer = gh.shizkmoon.yawworld.data.api.coreAnswer(
            semesterCard(
                gh.shizkmoon.yawworld.data.api.coreRequest {
                    add("homePageData", homeData ?: com.google.gson.JsonNull.INSTANCE)
                    add("personalData", personalData ?: com.google.gson.JsonNull.INSTANCE)
                    add("summaryData", com.google.gson.JsonNull.INSTANCE)
                    addProperty("nowMillis", System.currentTimeMillis())
                },
            ),
        )
        fun member(name: String): com.google.gson.JsonObject? =
            answer.get(name)?.takeIf { it.isJsonObject }?.asJsonObject
        fun sidOf(name: String): Int? =
            member(name)?.get("sid")?.takeIf { it.isJsonPrimitive }?.asInt?.takeIf { it > 0 }
        return SemesterContext(
            homeSid = sidOf("homePage"),
            personalSid = sidOf("personal"),
            homeNote = answer.get("homeNote")?.takeIf { it.isJsonPrimitive }?.asString?.let { listOf(it) },
            personalNote = answer.get("personalNote")?.takeIf { it.isJsonPrimitive }?.asString?.let { listOf(it) },
            sname = member("homePage")?.get("sname")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                ?: member("personal")?.get("sname")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString,
        )
    }

    /** 门里 window 的学期窗（mod `validDate`），给学期卡的日期条。 */
    private fun semesterWindowOf(): gh.shizkmoon.yawworld.data.profile.SemesterWindow? {
        val span = modState?.state?.value?.doc?.policy?.firstNotNullOfOrNull { it.validDate } ?: return null
        val start = runCatching { java.time.LocalDate.parse(span.start) }.getOrNull() ?: return null
        val end = runCatching { java.time.LocalDate.parse(span.end) }.getOrNull() ?: return null
        if (!start.isBefore(end)) return null
        return SemesterWindow(start = start, end = end)
    }

    /** `POST api/v77/home/page` 的 data 原文。 */
    private suspend fun homePageData(): com.google.gson.JsonElement {
        val envelope = ApiEnvelopes.read(api.homePage(emptyBody()))
        return envelope.data ?: com.google.gson.JsonNull.INSTANCE
    }

    /** `POST api/v41/running/getPersonalSemesterInfo {"sid":0}` 的 data 原文。 */
    private suspend fun personalSemesterData(): com.google.gson.JsonElement {
        val envelope = ApiEnvelopes.read(api.semesterInfo(sidBody(0)))
        return envelope.data ?: com.google.gson.JsonNull.INSTANCE
    }

    /**
     * `POST api/v55/runnings/recordssummary/semester {"sid":<current>}` 的 data 原文。
     * 全零对象原样交给门（门的 `summaryAllZero` 说「这学期没有数据」），调用方折成
     * 「没有跑步记录」。
     */
    private suspend fun summaryData(sid: Int): com.google.gson.JsonElement {
        val envelope = ApiEnvelopes.read(api.semesterRunSummary(sidBody(sid)))
        return envelope.data ?: com.google.gson.JsonNull.INSTANCE
    }

    /**
     * 本学期的 records 行，读满所有页（短页即止，与历史页同一规则）。读失败返回 null——
     * 次数是补充数据，不值得让整张学期卡报错。
     */
    private suspend fun semesterRecords(sid: Int): com.google.gson.JsonArray? {
        val rows = com.google.gson.JsonArray()
        var page = 1
        while (true) {
            val envelope = try {
                ApiEnvelopes.read(api.runHistory(recordsBody(page, sid)))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return null
            }
            val pageRows = envelope.data?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            pageRows.forEach { rows.add(it) }
            if (pageRows.size() < COUNT_PAGE_SIZE) break
            page += 1
        }
        return rows
    }

    private fun recordsBody(page: Int, sid: Int): String =
        JsonObject().apply {
            addProperty("pageNum", page)
            addProperty("pageSize", COUNT_PAGE_SIZE)
            addProperty("sid", sid)
            addProperty("type", 1)
        }.toString()

    private fun sidBody(sid: Int): String =
        JsonObject().apply { addProperty("sid", sid) }.toString()

    private fun emptyBody(): String = "{}"

    private companion object {
        const val USER_INFO_ENDPOINT = "v70400/user/info"
        const val TEACHER_FAILED = "老师数据读取失败"
        const val BASE_USER_ENDPOINT = "v76/user/homePageBaseUserInfo"

        /** The records page size the counts read uses; the history page keeps the original's 20. */
        const val COUNT_PAGE_SIZE = 20
    }
}
