package gh.shizkmoon.yawworld.data.profile

import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiErrorText
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.EntityCodec
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.model.entity.BaseUserInfoEntity
import gh.shizkmoon.yawworld.data.model.entity.HomePageInfo
import gh.shizkmoon.yawworld.data.model.entity.SingleSemesterRunInfo
import gh.shizkmoon.yawworld.data.model.entity.UserInfo
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import com.google.gson.JsonObject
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
     * The daily scored-run bounds the server issued for this account (`runModePolicy`:
     * `runRuleModel.minDistance` / `dayGoal`, metres). Both are school+gender configuration —
     * measured 2026-11-25, one campus two accounts: male 1500/8000, female 1000/5000 — so the tab
     * quotes them instead of deriving anything. Null when the policy read failed (out of the
     * `validTime` window the server answers 11016) or carried no rule; the card then omits the
     * line rather than guessing.
     */
    val dailyBounds: DailyBounds? = null,
)

/** The per-day scored-run window of one account, in metres, as `runModePolicy` issued it. */
data class DailyBounds(
    val minDistanceMeters: Int,
    val dayGoalMeters: Double,
)

/**
 * The identity the 我的 tab renders.
 *
 * [displayName] is the nickname (`UserInfo.nickname` → `nick` → `name`); [realName] is
 * `UserInfo.name` and is listed separately because the live acceptance (§4) found the real name
 * nowhere on the page once a nickname existed. [uid] is the account id, string on the wire; the
 * UI masks it and it never reaches a log line.
 */
data class ProfileUser(
    val displayName: String,
    val school: String,
    val studentNo: String,
    val department: String? = null,
    val campus: String? = null,
    val enrollmentYear: String? = null,
    val realName: String? = null,
    val uid: String? = null,
    /**
     * `UserInfo.weight` in kg; null when the profile has none. Drives the packet's `calorie`.
     * Never shown on the tab: the value is student-entered and drifts from any real measurement,
     * so the packet keeps signing with it (as the official client does) but the page does not
     * present it as a fact (2026-11-26).
     */
    val weightKg: Double? = null,
    /** `UserInfo.sex == 1`. Picks 67 kg vs 54 kg when [weightKg] is null, as `o0000O0O` does. */
    val male: Boolean = false,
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
    val runCount: Int?,
    val validCount: Int?,
    /** Percent 0–100, computed locally when a goal exists. */
    val progressPercent: Int?,
    /** Same value as [distanceKm] when mapped from `semesterValidDis`; null when the caller has none. */
    val validKm: Double? = null,
    /** The semester's name as the server sends it (`SingleSemesterRunInfo.sname` / `SemesterInfo.sname`). */
    val semesterName: String? = null,
) {
    companion object {
        fun of(distanceKm: Double, goalKm: Double?, runCount: Int?, validCount: Int?): SemesterSummary =
            SemesterSummary(
                distanceKm = distanceKm,
                goalKm = goalKm,
                runCount = runCount,
                validCount = validCount,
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
        school = user.campusName?.takeIf(String::isNotBlank) ?: fallback.school,
        studentNo = user.username?.takeIf(String::isNotBlank) ?: fallback.studentNo,
        department = user.depart?.takeIf(String::isNotBlank),
        campus = user.campusName?.takeIf(String::isNotBlank),
        enrollmentYear = user.enrollmentYear.takeIf { it > 0 }?.toString(),
        realName = user.name?.takeIf(String::isNotBlank),
        uid = user.uid?.takeIf(String::isNotBlank) ?: fallback.uid,
        weightKg = user.weight.toDouble().takeIf { it > 0.0 } ?: fallback.weightKg,
        male = user.sex == MALE_SEX,
        sex = user.sex.takeIf { it != ProfileUser.SEX_UNSET } ?: fallback.sex,
    )

    fun fromBaseUserInfo(entity: BaseUserInfoEntity, fallback: ProfileUser): ProfileUser = ProfileUser(
        displayName = entity.name?.takeIf(String::isNotBlank) ?: fallback.displayName,
        school = entity.campusName?.takeIf(String::isNotBlank) ?: fallback.school,
        // The base model has no student number; keep the one from this launch's session.
        studentNo = fallback.studentNo,
        department = entity.departmentName?.takeIf(String::isNotBlank),
        campus = entity.campusName?.takeIf(String::isNotBlank),
        enrollmentYear = entity.enrollmentYear.takeIf { it > 0 }?.toString(),
        realName = entity.name?.takeIf(String::isNotBlank),
        uid = entity.uid?.takeIf(String::isNotBlank) ?: fallback.uid,
        // The base model carries neither body metrics nor sex, so the launch's values survive.
        weightKg = fallback.weightKg,
        male = fallback.male,
        sex = fallback.sex,
    )

    /**
     * `SingleSemesterRunInfo` holds four ints; the two distances (`semesterDis`, `semesterValidDis`)
     * are metres.
     *
     * The card counts the graded distance only: `distanceKm` and `validKm` both come from
     * `semesterValidDis / 1000.0`, and the progress bar divides that by the goal. `semesterDis` (all
     * kilometres this semester, valid or not) is deliberately dropped. `.agents/knowledge/api-endpoint-contracts.md` §3.2 and `.agents/knowledge/api-endpoint-contracts.md`
     * `recordssummary/semester` agree on the two fields, and the graded one is what the school
     * scores.
     *
     * Unit caveat: `.agents/knowledge/api-endpoint-contracts.md` §3.2 records the field names as static-only, so "metres" rests on the
     * sibling convention (`semesterValidDis` ≤ `semesterDis`, same as `RunHistoryBean.totalDis`
     * which the adapter renders as a distance). A km-scale value would render 60 000 km instead of
     * 60 km — visible, not silent, and listed as unconfirmed in `.agents/knowledge/client-data-mappings.md`.
     */
    fun semester(
        info: SingleSemesterRunInfo,
        goalKm: Double? = null,
        semesterName: String? = null,
    ): SemesterSummary = SemesterSummary(
        distanceKm = info.semesterValidDis / 1000.0,
        goalKm = goalKm,
        runCount = info.semesterCount,
        validCount = info.semesterValidCount,
        progressPercent = goalKm
            ?.takeIf { it > 0.0 }
            ?.let { goal -> ((info.semesterValidDis / 1000.0 / goal) * 100).toInt().coerceIn(0, 100) },
        validKm = info.semesterValidDis / 1000.0,
        semesterName = info.sname?.takeIf(String::isNotBlank)
            ?: semesterName?.takeIf(String::isNotBlank),
    )

    /**
     * The "no data for this semester" object: every counter 0 and no semester name. The live
     * server returns exactly this for `{"sid":0}`, and it says nothing about the contract — the
     * caller must have sent the wrong `sid` (or the semester is genuinely empty).
     */
    fun isAllZero(info: SingleSemesterRunInfo): Boolean =
        info.semesterDis <= 0 &&
            info.semesterCount <= 0 &&
            info.semesterValidDis <= 0 &&
            info.semesterValidCount <= 0 &&
            info.sname.isNullOrBlank()

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }
}

private fun SingleSemesterRunInfo.isAllZero(): Boolean = ProfileMapping.isAllZero(this)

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
    /** The run-rule read the 跑步 tab already uses; null disables the daily-bounds line. */
    private val runPolicyRepository: RunPolicyRepository? = null,
    /** `selectUnid` of the policy request: the account's campus id (`session.unid`). */
    private val selectUnid: () -> Int = { -1 },
    /**
     * The session's school mod: its `validTime` window decides which complete runs the server
     * actually credits, so the 有效次数 derivation reads it. Null (tests) = complete-only.
     */
    private val modState: gh.shizkmoon.yawworld.data.schoolroads.SchoolModState? = null,
) : ProfileRepository {
    override suspend fun load(): Result<ProfileSnapshot> = runCatching {
        val userResult = fetchUser()
        val semesterResult = fetchSemester()
        val teacherResult = fetchTeacherCount()
        abortOnSessionRejection(listOfNotNull(userResult, semesterResult, teacherResult))
        val dailyBounds = fetchDailyBounds()
        // The session's account id is a valid fallback: the tab only ever shows it masked, and
        // "uid 无处展示" was one of the acceptance's complaints even when user/info failed.
        val user = (userResult.getOrNull() ?: fallback.user)
            .let { resolved -> resolved.uid?.let { resolved } ?: resolved.copy(uid = uid()) }
        ProfileSnapshot(
            user = user,
            semester = semesterResult.getOrNull(),
            semesterError = semesterResult.exceptionOrNull()?.message,
            userError = userResult.exceptionOrNull()?.message,
            teacherCount = teacherResult?.getOrNull(),
            dailyBounds = dailyBounds,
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

    /**
     * The daily scored-run bounds, best-effort. Outside the server's `validTime` window the
     * policy read answers 11016 and the tab omits the line — a refused read says nothing about
     * the bounds, and inventing numbers is what the parser refuses to do for a missing rule.
     */
    private suspend fun fetchDailyBounds(): DailyBounds? {
        val policyRepository = runPolicyRepository ?: return null
        val policy = policyRepository.fetch(selectUnid = selectUnid()).getOrNull() ?: return null
        if (policy.minDistanceMeters <= 0 || policy.dayGoalMeters <= 0.0) return null
        return DailyBounds(policy.minDistanceMeters, policy.dayGoalMeters)
    }

    /** The current semester as `home/page` (or, failing that, `v41`) reports it. */
    internal data class SemesterContext(
        val sid: Int,
        val goalKm: Double?,
        val semesterName: String?,
    ) {
        val label: String get() = semesterName?.takeIf(String::isNotBlank) ?: "sid=$sid"
    }

    private suspend fun fetchSemester(): Result<SemesterSummary> = try {
        val context = fetchSemesterContext()
        val info = fetchRunSummary(context.sid, context.label)
            ?: throw ApiException(SemesterMessages.noRecords(context.label))
        // 服务器自己的两个计数键恒 0（死字段，2026-11-30 实测有 1 次有效跑仍 0），条数只能
        // 从 records 自己数。推导失败不挡里程显示——次数是补充，不是门槛。
        val counts = fetchSemesterCounts(context.sid, context.label)
        Result.success(
            ProfileMapping.semester(info, context.goalKm, context.semesterName)
                .copy(
                    runCount = counts?.runCount ?: info.semesterCount.takeIf { it > 0 },
                    validCount = counts?.validCount ?: info.semesterValidCount.takeIf { it > 0 },
                ),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(ApiException(error.message ?: "学期里程读取失败", cause = error))
    }

    /**
     * 本学期的次数，从 `records` 自己数（`{"sid":<current>}`）。
     *
     * `semesterCount/semesterValidCount` 是服务端死字段恒 0（[[api-endpoint-contracts]] §3.2 实测），
     * 「跑了几次」只能按列表条数与 `complete` 旗标推导。有效次数另减开跑时刻在 mod `validTime`
     * 窗口外的记录——`complete` 只审跑本身，窗外开跑的记录服务端收了却不计里程（11016 语义，
     * 2026-12-05 凌晨那条记录的实证）；mod 未加载时只有 `complete` 可读。读满所有页（短页即止，
     * 与历史页同一规则）；次数读不出来时返回 null，卡片里程照常、次数回落到服务端字段。
     */
    private suspend fun fetchSemesterCounts(sid: Int, label: String): SemesterCounts? {
        var runCount = 0
        var validCount = 0
        var page = 1
        while (true) {
            val body = JsonObject().apply {
                addProperty("pageNum", page)
                addProperty("pageSize", COUNT_PAGE_SIZE)
                addProperty("sid", sid)
                addProperty("type", 1)
            }.toString()
            val envelope = try {
                ApiEnvelopes.read(api.runHistory(body))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // 次数是补充数据：读失败不值得让整张学期卡报错，null 让里程与上限照常显示。
                return null
            }
            val rows = envelope.data?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            runCount += rows.size()
            rows.forEach { row ->
                val obj = row.asJsonObject
                val complete = obj.get("complete")?.takeIf { it.isJsonPrimitive }?.asBoolean
                val valid = complete == true && startedOutsideWindow(obj) != true
                if (valid) validCount += 1
            }
            if (rows.size() < COUNT_PAGE_SIZE) break
            page += 1
        }
        return SemesterCounts(runCount, validCount)
    }

    /** 一条 records 行的开跑时刻（epoch 毫秒）；缺失时返回 null（无从判定，不减）。 */
    private fun startedOutsideWindow(row: JsonObject): Boolean? {
        val raw = row.get("startTime")?.takeIf { it.isJsonPrimitive }?.asLong ?: return null
        if (raw <= 0L) return null
        val startMillis = if (raw > 100_000_000_000L) raw else raw * 1000L
        val doc = modState?.state?.value?.doc ?: return null
        // window 判定 absent（规则没带 validTime）与「在窗内」都不减；只有明确判 false 才减。
        return doc.coversStart(startMillis) == false
    }

    /** The two counts the tab quotes, derived from the records list itself. */
    private data class SemesterCounts(val runCount: Int, val validCount: Int)

    /**
     * `POST api/v55/runnings/recordssummary/semester {"sid":<current>}`.
     *
     * Returns `null` when the server answered with the all-zero object — that is what it does
     * for a semester it has no data for, and the caller turns it into "this semester has no
     * mileage", not "the contract changed".
     */
    private suspend fun fetchRunSummary(sid: Int, label: String): SingleSemesterRunInfo? {
        val envelope = try {
            ApiEnvelopes.read(api.semesterRunSummary(sidBody(sid)))
        } catch (cancelled: CancellationException) {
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
        val info = EntityCodec.decodeObject(
            envelope.data,
            SingleSemesterRunInfo::class.java,
            "semesterSummary",
        )
        return info.takeUnless { it.isAllZero() }
    }

    /**
     * Current semester id, plus the goal when it came from `home/page`.
     *
     * `home/page.semesterInfoModel` is authoritative: it carries the semester the goal belongs to
     * and a non-zero goal (metres). `v41` is only asked when `home/page` yielded no `sid`; its
     * `semesterGoal` is ignored because the live account sends 0 there.
     *
     * Every failure is recorded in [notes] so the thrown message names the endpoint that failed —
     * the live acceptance's complaint was a card that said nothing usable at all.
     */
    private suspend fun fetchSemesterContext(): SemesterContext {
        val notes = mutableListOf<String>()
        val fromHomePage = fetchHomeSemester(notes)
        if (fromHomePage?.sid?.let { it > 0 } == true) return fromHomePage

        // home/page did not name a semester: ask v41 for the id, but keep any goal home/page did
        // send so the progress bar does not disappear for want of an id.
        val fromPersonal = fetchPersonalSemester(notes)
        if (fromPersonal != null) {
            return SemesterContext(
                sid = fromPersonal.sid,
                goalKm = fromHomePage?.goalKm,
                semesterName = fromHomePage?.semesterName ?: fromPersonal.semesterName,
            )
        }
        throw ApiException(
            SemesterMessages.noSemesterId(
                notes.joinToString("；").ifBlank {
                    "${SemesterMessages.HOME_PAGE} 与 ${SemesterMessages.SEMESTER_INFO} 都没有返回学期号"
                },
            ),
        )
    }

    /** `POST api/v77/home/page {}` → `semesterInfoModel`. Any failure is "no context" + a note. */
    private suspend fun fetchHomeSemester(notes: MutableList<String>): SemesterContext? = try {
        val envelope = ApiEnvelopes.read(api.homePage(emptyBody()))
        val page = EntityCodec.decodeObject(
            envelope.data,
            HomePageInfo::class.java,
            "homePage",
        )
        val model = page.semesterInfoModel
        if (model == null) {
                notes += "${SemesterMessages.HOME_PAGE}没有返回学期数据"
            null
        } else {
            val goalMetres = model.semesterGoal.takeIf { it > 0.0 }
            val hasAnyUsefulField = model.sid > 0 || goalMetres != null || !model.sname.isNullOrBlank()
            if (!hasAnyUsefulField) {
                notes += "${SemesterMessages.HOME_PAGE}没有学期号（也没有目标或学期名）"
                null
            } else {
                if (model.sid <= 0) {
                    notes += "${SemesterMessages.HOME_PAGE}没有学期号"
                }
                SemesterContext(
                    sid = model.sid,
                    goalKm = goalMetres?.let { it / 1000.0 },
                    semesterName = model.sname?.takeIf(String::isNotBlank),
                )
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        notes += SemesterMessages.describeFailure(SemesterMessages.HOME_PAGE, error)
        null
    }

    /**
     * Second-choice `sid` source: `POST api/v41/running/getPersonalSemesterInfo {"sid":0}`.
     * Body `{}`/`{"sid":0}` are byte-identical on the live server (live probe §7).
     */
    private suspend fun fetchPersonalSemester(notes: MutableList<String>): SemesterContext? = try {
        val envelope = ApiEnvelopes.read(api.semesterInfo(sidBody(0)))
        val obj = envelope.data as? JsonObject
        if (obj == null) {
            notes += "${SemesterMessages.SEMESTER_INFO}返回的格式不对"
            null
        } else {
            val sid = obj.get("sid")
                ?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asInt }.getOrNull() }
            if (sid == null || sid <= 0) {
                notes += "${SemesterMessages.SEMESTER_INFO}没有给出学期号"
                null
            } else {
                SemesterContext(
                    sid = sid,
                    // `semesterGoal` here is 0 on the live account; not read on purpose.
                    goalKm = null,
                    semesterName = obj.get("sname")
                        ?.takeIf { it.isJsonPrimitive }
                        ?.asString
                        ?.takeIf(String::isNotBlank),
                )
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        notes += SemesterMessages.describeFailure(SemesterMessages.SEMESTER_INFO, error)
        null
    }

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

/**
 * The profile facts `save/record` signs into every packet: the body weight and which fallback
 * applies, and the campus/account ids the upload context needs.
 *
 * Read from the same `api/v70400/user/info` the 我的 tab draws, so the packet cannot disagree with
 * the page. Remembers the last successful answer for the process so a retry loop does not re-read
 * it on every attempt; a failed read is *not* cached, so the next attempt tries again instead of
 * signing with a stale body weight forever.
 */
class RunProfileRepository(private val api: SportsWorldApi) {
    @Volatile
    private var cached: ProfileUser? = null

    suspend fun user(): ProfileUser? {
        cached?.let { return it }
        val info = runCatching {
            val envelope = ApiEnvelopes.read(api.userInfo())
            EntityCodec.decodeObject(envelope.data, UserInfo::class.java, USER_INFO_ENDPOINT)
        }.getOrNull() ?: return null
        val user = ProfileUser(
            displayName = listOfNotNull(info.nickname, info.nick, info.name)
                .firstOrNull(String::isNotBlank)
                .orEmpty(),
            school = info.campusName.orEmpty(),
            studentNo = info.username.orEmpty(),
            uid = info.uid,
            weightKg = info.weight.toDouble().takeIf { it > 0.0 },
            male = info.sex == ProfileMapping.MALE_SEX,
            sex = info.sex,
        )
        cached = user
        return user
    }

    /** Tests and sign-out: forget the cached answer. */
    fun clear() {
        cached = null
    }

    private companion object {
        const val USER_INFO_ENDPOINT = "v70400/user/info"
    }
}
